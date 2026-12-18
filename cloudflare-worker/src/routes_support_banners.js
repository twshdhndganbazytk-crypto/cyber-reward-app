import {
  detectImageFormatFromBytes,
  generateSecureHex,
  jsonResponse,
  normalizeLinkOpenMode,
  normalizePlacements,
  parseBannerPlacements,
  parseOptionalBannerDate,
  requireUserAuth,
  validateBannerImageUrl,
  validateBannerTargetUrl,
  verifyAdminAuth
} from './security.js';
import {
  enrichAdminBannerRow,
  parseJsonObject,
  readJsonBody,
  serializePublicBannerRow,
  toMs
} from './helpers.js';

const MAX_UPLOAD_BYTES = 5 * 1024 * 1024;

export async function handleImageUploadToStorage(request, env, subFolder = 'ad-banners', fieldNames = ['image', 'banner']) {
  let formData;
  try {
    formData = await request.formData();
  } catch {
    return jsonResponse({ success: false, message: 'لطفاً فایل تصویر را به‌صورت multipart/form-data ارسال نمایید.' }, 400);
  }

  let fileEntry = null;
  for (const name of fieldNames) {
    const candidate = formData.get(name);
    if (candidate && typeof candidate === 'object' && typeof candidate.arrayBuffer === 'function') {
      fileEntry = candidate;
      break;
    }
  }
  if (!fileEntry) {
    return jsonResponse({ success: false, message: 'فایل تصویر ارسال نشده است.' }, 400);
  }

  const buffer = await fileEntry.arrayBuffer();
  if (buffer.byteLength > MAX_UPLOAD_BYTES) {
    return jsonResponse({ success: false, message: 'حجم تصویر نباید بیشتر از ۵ مگابایت باشد.' }, 400);
  }

  const bytes = new Uint8Array(buffer);
  const detected = detectImageFormatFromBytes(bytes);
  if (!detected) {
    return jsonResponse({
      success: false,
      message: 'محتوای فایل تصویر معتبر نیست. لطفاً یک تصویر استاندارد JPG، PNG یا WebP انتخاب کنید.'
    }, 400);
  }

  const fileName = `${subFolder === 'banners' ? 'banner' : 'ad_banner'}_${Date.now()}_${generateSecureHex(6)}.${detected.ext}`;
  const objectKey = `${subFolder}/${fileName}`;

  // 1. Try Cloudflare R2 if BANNERS_BUCKET binding is present
  if (env.BANNERS_BUCKET) {
    try {
      await env.BANNERS_BUCKET.put(objectKey, bytes, {
        httpMetadata: { contentType: detected.mime }
      });
      return jsonResponse({
        success: true,
        url: `/uploads/${objectKey}`,
        storage: 'r2',
        message: 'تصویر با موفقیت در فضای ابری Cloudflare R2 ذخیره شد.'
      });
    } catch (err) {
      console.warn('[R2 Upload Warning]', err?.message || err);
    }
  }

  // 2. Optional external storage fallback if explicitly configured
  const supabaseUrl = String(env.SUPABASE_URL || '').trim().replace(/\/+$/, '');
  const serviceRoleKey = String(env.SUPABASE_SERVICE_ROLE_KEY || '').trim();
  if (supabaseUrl && serviceRoleKey) {
    const candidateBuckets = subFolder === 'banners'
      ? ['gift-banners', String(env.SUPABASE_AD_BANNERS_BUCKET || '').trim(), 'ad-banners']
      : [String(env.SUPABASE_AD_BANNERS_BUCKET || '').trim(), 'ad-banners', 'gift-banners'];

    for (const bucketName of candidateBuckets.filter(Boolean)) {
      try {
        const uploadUrl = `${supabaseUrl}/storage/v1/object/${bucketName}/${fileName}`;
        const uploadRes = await fetch(uploadUrl, {
          method: 'POST',
          headers: {
            'Authorization': `Bearer ${serviceRoleKey}`,
            'Content-Type': detected.mime,
            'x-upsert': 'true'
          },
          body: bytes
        });
        if (uploadRes.ok) {
          const publicUrl = `${supabaseUrl}/storage/v1/object/public/${bucketName}/${fileName}`;
          return jsonResponse({
            success: true,
            url: publicUrl,
            storage: 'supabase',
            message: 'تصویر با موفقیت در فضای ابری ذخیره شد.'
          });
        }
      } catch (err) {
        console.warn(`[Storage Upload Warning] bucket=${bucketName}:`, err?.message || err);
      }
    }
  }

  return jsonResponse({
    success: false,
    message: 'فضای ذخیره‌سازی ابری تصاویر (Cloudflare R2) روی Worker پیکربندی نشده است.'
  }, 501);
}

export async function handleSupportAndBannerRoutes(request, env, url, pathname, db) {
  const method = request.method.toUpperCase();

  // ====================================================================
  // Ad Banners Management & Analytics
  // ====================================================================
  if (method === 'POST' && pathname === '/api/admin/ad-banners/upload-image') {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);
    return handleImageUploadToStorage(request, env, 'ad-banners', ['image', 'banner']);
  }

  if (method === 'GET' && pathname === '/api/admin/ad-banners') {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const search = String(url.searchParams.get('search') || '').trim().toLowerCase();
    const statusFilter = String(url.searchParams.get('status') || 'all').trim().toLowerCase();
    const placementFilter = String(url.searchParams.get('placement') || 'all').trim().toLowerCase();

    const results = await db.queryAll(
      `SELECT id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at,
              display_order, click_count, impression_count, placements, placement_stats, created_at, updated_at
       FROM ad_banners ORDER BY display_order ASC, created_at DESC`
    );

    const nowMs = Date.now();
    const allBanners = (results || []).map((r) => enrichAdminBannerRow(r, nowMs));

    const summary = {
      total: allBanners.length,
      activeCount: allBanners.filter((b) => b.computed_status === 'active').length,
      inactiveCount: allBanners.filter((b) => b.computed_status === 'inactive').length,
      scheduledCount: allBanners.filter((b) => b.computed_status === 'scheduled').length,
      expiredCount: allBanners.filter((b) => b.computed_status === 'expired').length,
      totalImpressions: allBanners.reduce((acc, b) => acc + b.impression_count, 0),
      totalClicks: allBanners.reduce((acc, b) => acc + b.click_count, 0)
    };
    summary.avgCtr = summary.totalImpressions > 0
      ? Number(((summary.totalClicks / summary.totalImpressions) * 100).toFixed(2))
      : 0;

    const filtered = allBanners.filter((b) => {
      if (statusFilter !== 'all' && b.computed_status !== statusFilter) return false;
      if (placementFilter !== 'all' && !b.placements.includes(placementFilter)) return false;
      if (search && !`${b.title} ${b.target_url}`.toLowerCase().includes(search)) return false;
      return true;
    });

    return jsonResponse({ success: true, banners: filtered, summary });
  }

  if (method === 'POST' && pathname === '/api/admin/ad-banners') {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ success: false, message: 'فرمت JSON نامعتبر است.' }, 400);

    const title = String(body.title || '').trim();
    if (!title || title.length > 120) {
      return jsonResponse({ success: false, message: 'نام داخلی تبلیغ الزامی است و حداکثر ۱۲۰ کاراکتر می‌تواند باشد.' }, 400);
    }

    const imageCheck = validateBannerImageUrl(body.image_url);
    if (!imageCheck.valid) return jsonResponse({ success: false, message: imageCheck.message }, 400);

    const urlCheck = validateBannerTargetUrl(body.target_url);
    if (!urlCheck.valid) return jsonResponse({ success: false, message: urlCheck.message }, 400);

    const linkOpenMode = normalizeLinkOpenMode(body.link_open_mode);
    if (!linkOpenMode) return jsonResponse({ success: false, message: 'نوع باز شدن لینک باید external یا internal باشد.' }, 400);

    const placementsCheck = normalizePlacements(body.placements);
    if (!placementsCheck.valid) return jsonResponse({ success: false, message: placementsCheck.message }, 400);

    const startCheck = parseOptionalBannerDate(body.start_at);
    if (!startCheck.valid) return jsonResponse({ success: false, message: 'تاریخ شروع نمایش نامعتبر است.' }, 400);

    const endCheck = parseOptionalBannerDate(body.end_at);
    if (!endCheck.valid) return jsonResponse({ success: false, message: 'تاریخ پایان نمایش نامعتبر است.' }, 400);

    if (startCheck.date && endCheck.date && endCheck.date.getTime() <= startCheck.date.getTime()) {
      return jsonResponse({ success: false, message: 'تاریخ پایان نمایش باید بعد از تاریخ شروع باشد.' }, 400);
    }

    const displayOrder = Number.isFinite(Number(body.display_order)) ? Math.max(0, Math.floor(Number(body.display_order))) : 0;
    const isActiveBool = body.is_active === undefined || Boolean(body.is_active);
    const id = `ad_${crypto.randomUUID()}`;
    const placementsJson = JSON.stringify(placementsCheck.placements);
    const nowIso = new Date().toISOString();

    await db.exec(
      `INSERT INTO ad_banners
         (id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at, display_order, click_count, impression_count, placements, placement_stats, created_at, updated_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, 0, 0, $10::jsonb, '{}'::jsonb, $11, $11)`,
      [
        id,
        title,
        imageCheck.url,
        urlCheck.url,
        linkOpenMode,
        isActiveBool,
        startCheck.date ? startCheck.date.toISOString() : null,
        endCheck.date ? endCheck.date.toISOString() : null,
        displayOrder,
        placementsJson,
        nowIso
      ]
    );

    const row = await db.queryOne(`SELECT * FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    return jsonResponse({
      success: true,
      banner: enrichAdminBannerRow(row),
      message: 'بنر تبلیغاتی جدید با موفقیت ثبت شد.'
    }, 201);
  }

  if (method === 'PATCH' && pathname === '/api/admin/ad-banners/reorder') {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const body = await readJsonBody(request);
    const items = Array.isArray(body?.items) ? body.items : (Array.isArray(body?.orders) ? body.orders : null);
    if (!items || items.length === 0) {
      return jsonResponse({ success: false, message: 'لیست ترتیب نمایش ارسال نشده است.' }, 400);
    }

    const nowIso = new Date().toISOString();
    const stmts = items
      .filter((item) => item && item.id)
      .map((item) => {
        const orderVal = Number.isFinite(Number(item.display_order)) ? Math.max(0, Math.floor(Number(item.display_order))) : 0;
        return {
          sql: `UPDATE ad_banners SET display_order = $1, updated_at = $2 WHERE id = $3`,
          params: [orderVal, nowIso, String(item.id)]
        };
      });
    if (stmts.length > 0) await db.transaction(stmts);

    return jsonResponse({ success: true, message: 'ترتیب نمایش بنرها به‌روزرسانی شد.' });
  }

  const bannerUpdateMatch = pathname.match(/^\/api\/admin\/ad-banners\/([^/]+)$/);
  if (method === 'PUT' && bannerUpdateMatch) {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const id = decodeURIComponent(bannerUpdateMatch[1]).trim();
    const existing = await db.queryOne(`SELECT * FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    if (!existing) return jsonResponse({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' }, 404);

    const body = await readJsonBody(request) || {};
    const title = body.title !== undefined ? String(body.title).trim() : existing.title;
    if (!title || title.length > 120) {
      return jsonResponse({ success: false, message: 'نام داخلی تبلیغ الزامی است و حداکثر ۱۲۰ کاراکتر می‌تواند باشد.' }, 400);
    }

    const imageCheck = body.image_url !== undefined ? validateBannerImageUrl(body.image_url) : { valid: true, url: existing.image_url };
    if (!imageCheck.valid) return jsonResponse({ success: false, message: imageCheck.message }, 400);

    const urlCheck = body.target_url !== undefined ? validateBannerTargetUrl(body.target_url) : { valid: true, url: existing.target_url };
    if (!urlCheck.valid) return jsonResponse({ success: false, message: urlCheck.message }, 400);

    const linkOpenMode = body.link_open_mode !== undefined ? normalizeLinkOpenMode(body.link_open_mode) : (existing.link_open_mode || 'external');
    if (!linkOpenMode) return jsonResponse({ success: false, message: 'نوع باز شدن لینک باید external یا internal باشد.' }, 400);

    const placementsCheck = body.placements !== undefined
      ? normalizePlacements(body.placements)
      : { valid: true, placements: parseBannerPlacements(existing.placements) };
    if (!placementsCheck.valid) return jsonResponse({ success: false, message: placementsCheck.message }, 400);

    const startCheck = body.start_at !== undefined
      ? parseOptionalBannerDate(body.start_at)
      : { valid: true, date: existing.start_at ? new Date(existing.start_at) : null };
    if (!startCheck.valid) return jsonResponse({ success: false, message: 'تاریخ شروع نمایش نامعتبر است.' }, 400);

    const endCheck = body.end_at !== undefined
      ? parseOptionalBannerDate(body.end_at)
      : { valid: true, date: existing.end_at ? new Date(existing.end_at) : null };
    if (!endCheck.valid) return jsonResponse({ success: false, message: 'تاریخ پایان نمایش نامعتبر است.' }, 400);

    if (startCheck.date && endCheck.date && endCheck.date.getTime() <= startCheck.date.getTime()) {
      return jsonResponse({ success: false, message: 'تاریخ پایان نمایش باید بعد از تاریخ شروع باشد.' }, 400);
    }

    const isActiveBool = body.is_active !== undefined ? Boolean(body.is_active) : Boolean(existing.is_active);
    const displayOrder = body.display_order !== undefined
      ? (Number.isFinite(Number(body.display_order)) ? Math.max(0, Math.floor(Number(body.display_order))) : 0)
      : Number(existing.display_order || 0);
    const placementsJson = JSON.stringify(placementsCheck.placements);
    const nowIso = new Date().toISOString();

    await db.exec(
      `UPDATE ad_banners
       SET title = $1, image_url = $2, target_url = $3, link_open_mode = $4, is_active = $5,
           start_at = $6, end_at = $7, display_order = $8, placements = $9::jsonb, updated_at = $10
       WHERE id = $11`,
      [
        title,
        imageCheck.url,
        urlCheck.url,
        linkOpenMode,
        isActiveBool,
        startCheck.date ? startCheck.date.toISOString() : null,
        endCheck.date ? endCheck.date.toISOString() : null,
        displayOrder,
        placementsJson,
        nowIso,
        id
      ]
    );

    const updated = await db.queryOne(`SELECT * FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    return jsonResponse({
      success: true,
      banner: enrichAdminBannerRow(updated),
      message: 'تغییرات بنر تبلیغاتی با موفقیت ذخیره شد.'
    });
  }

  const bannerToggleMatch = pathname.match(/^\/api\/admin\/ad-banners\/([^/]+)\/toggle$/);
  if (method === 'PATCH' && bannerToggleMatch) {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const id = decodeURIComponent(bannerToggleMatch[1]).trim();
    const existing = await db.queryOne(`SELECT is_active FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    if (!existing) return jsonResponse({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' }, 404);

    const nextActive = !Boolean(existing.is_active);
    await db.exec(
      `UPDATE ad_banners SET is_active = $1, updated_at = $2 WHERE id = $3`,
      [nextActive, new Date().toISOString(), id]
    );

    const updated = await db.queryOne(`SELECT * FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    return jsonResponse({
      success: true,
      banner: enrichAdminBannerRow(updated),
      message: nextActive ? 'تبلیغ فعال شد.' : 'تبلیغ غیرفعال شد.'
    });
  }

  if (method === 'DELETE' && bannerUpdateMatch) {
    const auth = verifyAdminAuth(request, env, url);
    if (!auth.ok) return jsonResponse({ success: false, message: auth.message }, auth.status);

    const id = decodeURIComponent(bannerUpdateMatch[1]).trim();
    const existing = await db.queryOne(`SELECT id, image_url FROM ad_banners WHERE id = $1 LIMIT 1`, [id]);
    if (!existing) return jsonResponse({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' }, 404);

    await db.exec(`DELETE FROM ad_banners WHERE id = $1`, [id]);

    const oldImg = existing.image_url || '';
    if (oldImg.startsWith('/uploads/') && env.BANNERS_BUCKET) {
      const refCheck = await db.queryOne(`SELECT id FROM ad_banners WHERE image_url = $1 LIMIT 1`, [oldImg]);
      if (!refCheck) {
        const key = oldImg.replace(/^\/uploads\//, '');
        await env.BANNERS_BUCKET.delete(key).catch(() => {});
      }
    }

    return jsonResponse({ success: true, message: 'بنر تبلیغاتی با موفقیت حذف شد.' });
  }

  // Public: Active Ad Banners
  if (method === 'GET' && pathname === '/api/ad-banners/active') {
    const serverNow = Date.now();
    const nowIso = new Date(serverNow).toISOString();
    const requestedPlacement = String(url.searchParams.get('placement') || '').trim().toLowerCase();

    const results = await db.queryAll(
      `SELECT id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at, display_order, placements, updated_at
       FROM ad_banners
       WHERE is_active = true
       ORDER BY display_order ASC, created_at DESC`
    );

    const banners = (results || [])
      .filter((row) => {
        const startMs = toMs(row.start_at, null);
        const endMs = toMs(row.end_at, null);
        if (startMs !== null && startMs > serverNow) return false;
        if (endMs !== null && endMs <= serverNow) return false;
        if (!validateBannerTargetUrl(row.target_url).valid) return false;
        if (requestedPlacement) {
          const placements = parseBannerPlacements(row.placements);
          if (!placements.includes(requestedPlacement)) return false;
        }
        return true;
      })
      .map(serializePublicBannerRow);

    const latestTs = banners.reduce((max, b) => Math.max(max, b.updatedAt || 0), 0);
    const version = `${banners.length}:${latestTs}`;
    return jsonResponse({ success: true, banners, version, serverNow, checkedAt: nowIso }, 200, {
      'Cache-Control': 'no-store, no-cache, must-revalidate, proxy-revalidate',
      'Pragma': 'no-cache',
      'Expires': '0'
    });
  }

  // Public: Record Banner Impression (PostgreSQL persistent deduplication)
  const impMatch = pathname.match(/^\/api\/ad-banners\/([^/]+)\/impression$/);
  if (method === 'POST' && impMatch) {
    const id = decodeURIComponent(impMatch[1]).trim();
    const body = await readJsonBody(request) || {};
    const nowMs = Date.now();
    const viewerKey = String(body.userId || request.headers.get('x-user-id') || request.headers.get('cf-connecting-ip') || 'anon').slice(0, 64);
    const rawPlacement = String(body.placement || '').trim().toLowerCase();
    const validPlacements = ['home', 'leaderboard', 'profile', 'squares'];
    const placement = validPlacements.includes(rawPlacement) ? rawPlacement : null;
    const dedupKey = placement ? `imp:${id}:${placement}:${viewerKey}` : `imp:${id}:${viewerKey}`;

    const existingDedup = await db.queryOne(
      `SELECT expires_at FROM banner_event_dedup WHERE dedup_key = $1 LIMIT 1`,
      [dedupKey]
    );
    if (existingDedup && Number(existingDedup.expires_at) > nowMs) {
      return jsonResponse({ success: true, recorded: false, deduplicated: true });
    }

    const row = await db.queryOne(
      `SELECT id, is_active, start_at, end_at, placement_stats FROM ad_banners WHERE id = $1 LIMIT 1`,
      [id]
    );
    if (!row || !row.is_active) {
      return jsonResponse({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' }, 404);
    }
    const startMs = toMs(row.start_at, null);
    const endMs = toMs(row.end_at, null);
    if ((startMs !== null && startMs > nowMs) || (endMs !== null && endMs <= nowMs)) {
      return jsonResponse({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' }, 404);
    }

    const stats = parseJsonObject(row.placement_stats);
    if (placement) {
      if (!stats[placement] || typeof stats[placement] !== 'object') {
        stats[placement] = { impressions: 0, clicks: 0 };
      }
      stats[placement] = {
        impressions: Number(stats[placement].impressions || 0) + 1,
        clicks: Number(stats[placement].clicks || 0)
      };
    }

    await db.transaction([
      {
        sql: `UPDATE ad_banners SET impression_count = impression_count + 1, placement_stats = $1::jsonb WHERE id = $2`,
        params: [JSON.stringify(stats), id]
      },
      {
        sql: `INSERT INTO banner_event_dedup (dedup_key, expires_at) VALUES ($1, $2)
              ON CONFLICT (dedup_key) DO UPDATE SET expires_at = $2`,
        params: [dedupKey, nowMs + 10000]
      }
    ]);

    return jsonResponse({ success: true, recorded: true });
  }

  // Public: Record Banner Click (PostgreSQL persistent deduplication)
  const clickMatch = pathname.match(/^\/api\/ad-banners\/([^/]+)\/click$/);
  if (method === 'POST' && clickMatch) {
    const id = decodeURIComponent(clickMatch[1]).trim();
    const body = await readJsonBody(request) || {};
    const nowMs = Date.now();
    const tapNonce = String(body.tapNonce || '').trim();
    const viewerKey = String(body.userId || request.headers.get('x-user-id') || request.headers.get('cf-connecting-ip') || 'anon').slice(0, 64);
    const rawPlacement = String(body.placement || '').trim().toLowerCase();
    const validPlacements = ['home', 'leaderboard', 'profile', 'squares'];
    const placement = validPlacements.includes(rawPlacement) ? rawPlacement : null;
    const dedupKey = tapNonce ? `clk:${id}:nonce:${tapNonce}` : (placement ? `clk:${id}:${placement}:${viewerKey}` : `clk:${id}:viewer:${viewerKey}`);

    const existingDedup = await db.queryOne(
      `SELECT expires_at FROM banner_event_dedup WHERE dedup_key = $1 LIMIT 1`,
      [dedupKey]
    );
    if (existingDedup && Number(existingDedup.expires_at) > nowMs) {
      return jsonResponse({ success: true, recorded: false, deduplicated: true });
    }

    const row = await db.queryOne(
      `SELECT id, is_active, start_at, end_at, placement_stats FROM ad_banners WHERE id = $1 LIMIT 1`,
      [id]
    );
    if (!row || !row.is_active) {
      return jsonResponse({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' }, 404);
    }
    const startMs = toMs(row.start_at, null);
    const endMs = toMs(row.end_at, null);
    if ((startMs !== null && startMs > nowMs) || (endMs !== null && endMs <= nowMs)) {
      return jsonResponse({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' }, 404);
    }

    const stats = parseJsonObject(row.placement_stats);
    if (placement) {
      if (!stats[placement] || typeof stats[placement] !== 'object') {
        stats[placement] = { impressions: 0, clicks: 0 };
      }
      stats[placement] = {
        impressions: Number(stats[placement].impressions || 0),
        clicks: Number(stats[placement].clicks || 0) + 1
      };
    }

    await db.transaction([
      {
        sql: `UPDATE ad_banners SET click_count = click_count + 1, placement_stats = $1::jsonb WHERE id = $2`,
        params: [JSON.stringify(stats), id]
      },
      {
        sql: `INSERT INTO banner_event_dedup (dedup_key, expires_at) VALUES ($1, $2)
              ON CONFLICT (dedup_key) DO UPDATE SET expires_at = $2`,
        params: [dedupKey, nowMs + 2000]
      }
    ]);

    return jsonResponse({ success: true, recorded: true });
  }

  return null;
}
