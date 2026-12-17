const express = require('express');
const cors = require('cors');
const { Pool } = require('pg');
const crypto = require('crypto');
const path = require('path');
const fs = require('fs');
require('dotenv').config();

const rewardsRouter = express.Router();
rewardsRouter.use(cors());
rewardsRouter.use((req, res, next) => {
  if (req.body !== undefined) return next();
  if (req.method === 'GET' || req.method === 'HEAD' || req.method === 'DELETE') {
    req.body = {};
    return next();
  }
  const contentType = String(req.headers['content-type'] || '').toLowerCase();
  if (contentType.includes('multipart/form-data')) {
    req.body = {};
    return next();
  }
  let data = '';
  req.on('data', chunk => { data += chunk; });
  req.on('error', () => { req.body = {}; next(); });
  req.on('end', () => {
    if (data) {
      try {
        req.body = JSON.parse(data);
      } catch (e) {
        req.body = {};
      }
    } else {
      req.body = {};
    }
    next();
  });
});

const ADMIN_KEY = process.env.ADMIN_KEY;
const connectionString = process.env.DATABASE_URL || process.env.SUPABASE_DB_URL;
let pool = null;

if (connectionString) {
  const isLocalhost = connectionString.includes('localhost') || connectionString.includes('127.0.0.1');
  pool = new Pool({
    connectionString,
    ssl: isLocalhost ? false : { rejectUnauthorized: false },
    max: 10,
    idleTimeoutMillis: 30000,
    connectionTimeoutMillis: 10000
  });
}

const memoryDb = {
  categories: [
    { id: 'cat_recharge', name: 'کارت شارژ', slug: 'recharge-cards', icon: 'smartphone', sort_order: 1, is_active: true },
    { id: 'cat_internet', name: 'بسته‌های اینترنت', slug: 'internet-packages', icon: 'wifi', sort_order: 2, is_active: true },
    { id: 'cat_cash', name: 'جوایز نقدی و هدیه', slug: 'cash-gifts', icon: 'credit-card', sort_order: 3, is_active: true },
  ],
  rewards: [],
  claims: []
};

function isWorkerRuntime() {
  return (
    (typeof process !== 'undefined' && process.env && process.env.WORKER_RUNTIME === 'cloudflare-workers') ||
    (typeof navigator !== 'undefined' && navigator.userAgent === 'Cloudflare-Workers') ||
    Boolean(pool && pool.isD1)
  );
}

function toBool(val, defaultVal = false) {
  if (val === undefined || val === null) return defaultVal;
  if (typeof val === 'boolean') return val;
  if (typeof val === 'number') return val !== 0;
  if (typeof val === 'string') {
    const s = val.trim().toLowerCase();
    if (s === 'true' || s === '1' || s === 't' || s === 'yes') return true;
    if (s === 'false' || s === '0' || s === 'f' || s === 'no' || s === '') return false;
  }
  return Boolean(val);
}

function parseJsonField(val, fallback) {
  const cloneFallback = () => (Array.isArray(fallback) ? [...fallback] : (fallback && typeof fallback === 'object' ? { ...fallback } : fallback));
  if (val === undefined || val === null || val === '') return cloneFallback();
  if (typeof val === 'object') {
    if (Array.isArray(fallback)) return Array.isArray(val) ? val : cloneFallback();
    if (fallback && typeof fallback === 'object') return !Array.isArray(val) ? val : cloneFallback();
    return val;
  }
  if (typeof val === 'string') {
    try {
      const parsed = JSON.parse(val);
      if (parsed === null || parsed === undefined) return cloneFallback();
      if (Array.isArray(fallback) && !Array.isArray(parsed)) return cloneFallback();
      if (fallback && typeof fallback === 'object' && !Array.isArray(fallback) && (typeof parsed !== 'object' || Array.isArray(parsed))) {
        return cloneFallback();
      }
      return parsed;
    } catch (_e) {
      return cloneFallback();
    }
  }
  return cloneFallback();
}

function normalizeCategoryRow(row) {
  if (!row) return row;
  return {
    ...row,
    sort_order: Number(row.sort_order || 0),
    is_active: toBool(row.is_active, true)
  };
}

function normalizeRewardRow(row) {
  if (!row) return row;
  return {
    ...row,
    cost_points: Number(row.cost_points || 0),
    stock_quantity: Number(row.stock_quantity || 0),
    sort_order: Number(row.sort_order || 0),
    additional_images: parseJsonField(row.additional_images, []),
    is_featured: toBool(row.is_featured, false),
    is_active: toBool(row.is_active, true)
  };
}

function normalizeAppearanceRow(row) {
  if (!row) return row;
  const activeSections = parseJsonField(row.active_sections, {
    featured: true,
    categories: true,
    history: true,
    banners: true
  });
  if (activeSections && activeSections.isActive !== undefined) {
    activeSections.isActive = toBool(activeSections.isActive, true);
  }
  return {
    ...row,
    hero_banner_url: row.hero_banner_url || '',
    active_sections: activeSections
  };
}

// Unified Admin Authentication Middleware (Strict header-based, no query string credentials, no hardcoded secrets)
function requireAdminAuth(req, res, next) {
  const configuredKey = process.env.ADMIN_KEY ? process.env.ADMIN_KEY.trim() : '';
  if (!configuredKey) {
    return res.status(401).json({ success: false, message: 'دسترسی غیرمجاز. کلید مدیریت در تنظیمات سرور تعریف نشده است.' });
  }

  // Reject query string credentials for security
  if (req.query.adminKey || req.query.key || req.query.admin_key) {
    return res.status(401).json({ success: false, message: 'ارسال کلید مدیریت در آدرس (Query String) به دلایل امنیتی مجاز نیست. لطفاً از هدر x-admin-key استفاده کنید.' });
  }

  const rawKey = req.headers['x-admin-key'] ||
                 (req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '');
  const adminKey = String(rawKey || '').trim();

  const isValid = Boolean(adminKey && adminKey === configuredKey);

  if (!isValid) {
    return res.status(401).json({ success: false, message: 'دسترسی غیرمجاز. کلید مدیریت نامعتبر است.' });
  }
  next();
}

async function requireUserAuth(req, res, next) {
  try {
    // Reject token passed via query string for security
    if (req.query.token) {
      return res.status(401).json({ success: false, message: 'ارسال توکن در Query String به دلایل امنیتی مجاز نیست. لطفاً از هدر x-auth-token استفاده کنید.' });
    }

    const rawAuth = req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '';
    const token = req.headers['x-auth-token'] || req.headers['x-token'] || rawAuth;
    const headerUserId = req.headers['x-user-id'] || req.body?.user_id;

    if (!token && !headerUserId) {
      return res.status(401).json({ success: false, message: 'لطفاً ابتدا وارد حساب کاربری خود شوید.' });
    }

    let userRow = null;
    if (pool) {
      if (token) {
        // Secure verification using token
        const uRes = await pool.query('SELECT * FROM public.users WHERE auth_token = $1 LIMIT 1', [token]);
        if (uRes.rows.length > 0) {
          userRow = uRes.rows[0];
          // Security Check: Token must belong to the requested userId if provided
          if (headerUserId && userRow.id !== headerUserId) {
            return res.status(403).json({ success: false, message: 'توکن امنیتی با شناسه کاربر مطابقت ندارد.' });
          }
        } else {
          return res.status(401).json({ success: false, message: 'نشست کاربری نامعتبر یا منقضی شده است.' });
        }
      } else if (headerUserId) {
        // Fallback for development/legacy (should be disabled in production)
        const uRes = await pool.query('SELECT * FROM public.users WHERE id = $1', [headerUserId]);
        if (uRes.rows.length > 0) userRow = uRes.rows[0];
      }
    }

    if (!userRow && headerUserId) {
      userRow = { id: headerUserId };
    }

    if (!userRow) {
      return res.status(401).json({ success: false, message: 'کاربر یافت نشد.' });
    }

    req.user = userRow;
    next();
  } catch (err) {
    console.error('[Auth Error]', err.message);
    return res.status(401).json({ success: false, message: 'خطا در احراز هویت کاربر.' });
  }
}

rewardsRouter.get('/categories', async (req, res) => {
  try {
    if (pool) {
      const result = await pool.query('SELECT * FROM public.reward_categories WHERE is_active = true ORDER BY sort_order ASC');
      return res.json({ success: true, categories: result.rows.map(normalizeCategoryRow) });
    }
    return res.json({ success: true, categories: memoryDb.categories.map(normalizeCategoryRow) });
  } catch (err) {
    return res.status(500).json({ success: false, message: 'خطا در دریافت دسته‌بندی‌ها' });
  }
});

rewardsRouter.get('/appearance', async (req, res) => {
  res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
  res.setHeader('Pragma', 'no-cache');
  res.setHeader('Expires', '0');

  if (!pool) {
    return res.status(503).json({ success: false, message: 'اتصال به پایگاه داده برقرار نیست.' });
  }

  try {
    const result = await pool.query('SELECT * FROM public.reward_appearance WHERE id = $1 LIMIT 1', ['default']);
    if (result.rows.length === 0) {
      return res.status(404).json({ success: false, message: 'تنظیمات ظاهری در پایگاه داده یافت نشد.' });
    }
    const row = result.rows[0];
    return res.json({
      success: true,
      appearance: normalizeAppearanceRow(row)
    });
  } catch (err) {
    console.error('[Rewards Error] Failed to fetch appearance from PostgreSQL:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در دریافت تنظیمات ظاهر از پایگاه داده.' });
  }
});

rewardsRouter.get('/', async (req, res) => {
  try {
    const { category, featured, search } = req.query;
    if (pool) {
      let query = `SELECT r.*, c.name as category_name, c.slug as category_slug FROM public.rewards r LEFT JOIN public.reward_categories c ON r.category_id = c.id WHERE r.is_active = true AND r.deleted_at IS NULL`;
      const queryParams = [];
      if (category) {
        queryParams.push(category);
        query += ` AND (r.category_id = $${queryParams.length} OR c.slug = $${queryParams.length})`;
      }
      if (featured === 'true' || featured === '1') query += ` AND r.is_featured = true`;
      if (search) {
        queryParams.push(`%${search}%`);
        query += ` AND (r.title ILIKE $${queryParams.length} OR r.description ILIKE $${queryParams.length})`;
      }
      query += ` ORDER BY r.sort_order ASC, r.created_at DESC`;
      const result = await pool.query(query, queryParams);
      return res.json({ success: true, rewards: result.rows.map(normalizeRewardRow) });
    }
    return res.json({ success: true, rewards: memoryDb.rewards.map(normalizeRewardRow) });
  } catch (err) {
    console.error('[Rewards API Error] GET /api/rewards failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در دریافت لیست جوایز' });
  }
});

rewardsRouter.post('/claim', requireUserAuth, async (req, res) => {
  const client = await (pool ? pool.connect() : null);
  try {
    const userId = req.user.id;
    const { reward_id, recipient_name, phone, shipping_address, idempotency_key } = req.body;
    
    if (!userId || !reward_id) {
      return res.status(400).json({ success: false, message: 'اطلاعات ناقص است.' });
    }

    if (!client) {
      // Memory Fallback (Limited Logic)
      const claimId = 'clm_' + Date.now();
      const trackingCode = 'CLM-' + crypto.randomBytes(4).toString('hex').toUpperCase();
      const newClaim = {
        id: claimId,
        tracking_code: trackingCode,
        user_id: userId,
        reward_id,
        cost_points: 100,
        status: 'PENDING',
        recipient_name: recipient_name || '',
        phone: phone || '',
        shipping_address: shipping_address || '',
        created_at: new Date().toISOString()
      };
      memoryDb.claims.push(newClaim);
      return res.json({ success: true, claim: newClaim, tracking_code: trackingCode });
    }

    if (client.isD1 && typeof client.batch === 'function') {
      // 1. Pre-check Idempotency first so retries return 409 even if score/stock was already deducted
      if (idempotency_key) {
        const idempCheck = await client.query('SELECT id FROM public.reward_claims WHERE idempotency_key = $1 LIMIT 1', [idempotency_key]);
        if (idempCheck.rows.length > 0) {
          return res.status(409).json({ success: false, message: 'این درخواست قبلاً ثبت شده است.' });
        }
      }

      // 2. Fetch Reward (pre-check for user-friendly errors)
      const rewRes = await client.query('SELECT * FROM public.rewards WHERE id = $1', [reward_id]);
      if (rewRes.rows.length === 0) {
        return res.status(404).json({ success: false, message: 'جایزه یافت نشد.' });
      }
      const reward = rewRes.rows[0];

      if (!toBool(reward.is_active, false) || reward.deleted_at) {
        return res.status(400).json({ success: false, message: 'این جایزه در حال حاضر غیرفعال است.' });
      }

      const costPoints = Number(reward.cost_points || 0);
      if (Number(reward.stock_quantity || 0) <= 0) {
        return res.status(400).json({ success: false, message: 'موجودی این جایزه به پایان رسیده است.' });
      }

      // 3. Pre-check User Score
      const scoreRes = await client.query('SELECT total_score FROM public.user_scores WHERE user_id = $1', [userId]);
      let currentScore = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : null;
      if (currentScore === null) {
        const uScoreRes = await client.query('SELECT total_score FROM public.users WHERE id = $1', [userId]);
        currentScore = uScoreRes.rows.length > 0 ? Number(uScoreRes.rows[0].total_score || 0) : 0;
      }

      if (currentScore < costPoints) {
        return res.status(400).json({ success: false, message: `امتیاز شما کافی نیست. (نیاز: ${costPoints}، موجودی: ${currentScore})` });
      }

      // 4. Execute atomic D1 batch relying on CHECK (total_score >= 0), CHECK (stock_quantity >= 0), and UNIQUE(idempotency_key)
      const claimId = 'clm_' + crypto.randomBytes(8).toString('hex');
      const trackingCode = 'CLM-' + crypto.randomBytes(4).toString('hex').toUpperCase();

      try {
        const batchResults = await client.batch([
          {
            text: `INSERT OR IGNORE INTO public.user_scores (user_id, total_score, updated_at)
                   VALUES ($1, COALESCE((SELECT total_score FROM public.users WHERE id = $1), 0), NOW())`,
            params: [userId]
          },
          {
            text: `UPDATE public.user_scores SET total_score = total_score - $1, updated_at = NOW() WHERE user_id = $2`,
            params: [costPoints, userId]
          },
          {
            text: `UPDATE public.users SET total_score = MAX(0, total_score - $1), updated_at = NOW() WHERE id = $2`,
            params: [costPoints, userId]
          },
          {
            text: `UPDATE public.rewards
                   SET stock_quantity = CASE WHEN is_active = 1 AND deleted_at IS NULL THEN stock_quantity - 1 ELSE -1 END,
                       updated_at = NOW()
                   WHERE id = $1`,
            params: [reward_id]
          },
          {
            text: `INSERT INTO public.reward_claims
                   (id, tracking_code, user_id, reward_id, cost_points, status, recipient_name, phone, shipping_address, idempotency_key, created_at, updated_at)
                   VALUES ($1, $2, $3, $4, $5, 'PENDING', $6, $7, $8, $9, NOW(), NOW())
                   RETURNING *`,
            params: [claimId, trackingCode, userId, reward_id, costPoints, recipient_name || '', phone || '', shipping_address || '', idempotency_key || null]
          }
        ]);

        const createdClaim = batchResults[4] && batchResults[4].rows ? batchResults[4].rows[0] : null;
        console.log(`[Reward Claim D1] User ${userId} claimed ${reward.title}. Score Deducted: ${costPoints}`);
        return res.json({
          success: true,
          message: 'درخواست شما با موفقیت ثبت شد و پس از بررسی نهایی پردازش خواهد شد.',
          claim: createdClaim,
          tracking_code: trackingCode
        });
      } catch (batchErr) {
        const errMsg = String(batchErr && batchErr.message ? batchErr.message : batchErr);
        if (/UNIQUE constraint failed/i.test(errMsg) && /idempotency_key/i.test(errMsg)) {
          return res.status(409).json({ success: false, message: 'این درخواست قبلاً ثبت شده است.' });
        }
        if (/CHECK constraint failed/i.test(errMsg)) {
          if (/stock_quantity/i.test(errMsg)) {
            return res.status(400).json({ success: false, message: 'موجودی این جایزه به پایان رسیده است.' });
          }
          if (/total_score/i.test(errMsg)) {
            return res.status(400).json({ success: false, message: 'امتیاز شما کافی نیست.' });
          }
        }
        throw batchErr;
      }
    }

    await client.query('BEGIN');

    // 1. Fetch Reward with lock
    const rewRes = await client.query('SELECT * FROM public.rewards WHERE id = $1 FOR UPDATE', [reward_id]);
    if (rewRes.rows.length === 0) {
      await client.query('ROLLBACK');
      return res.status(404).json({ success: false, message: 'جایزه یافت نشد.' });
    }
    const reward = rewRes.rows[0];

    if (!reward.is_active || reward.deleted_at) {
      await client.query('ROLLBACK');
      return res.status(400).json({ success: false, message: 'این جایزه در حال حاضر غیرفعال است.' });
    }

    // 2. Check Stock
    if (reward.stock_quantity <= 0) {
      await client.query('ROLLBACK');
      return res.status(400).json({ success: false, message: 'موجودی این جایزه به پایان رسیده است.' });
    }

    // 3. Check User Score
    const scoreRes = await client.query('SELECT total_score FROM public.user_scores WHERE user_id = $1 FOR UPDATE', [userId]);
    const currentScore = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : 0;

    if (currentScore < reward.cost_points) {
      await client.query('ROLLBACK');
      return res.status(400).json({ success: false, message: `امتیاز شما کافی نیست. (نیاز: ${reward.cost_points}، موجودی: ${currentScore})` });
    }

    // 4. Check Idempotency (Optional but recommended)
    if (idempotency_key) {
      const idempCheck = await client.query('SELECT id FROM public.reward_claims WHERE idempotency_key = $1 LIMIT 1', [idempotency_key]);
      if (idempCheck.rows.length > 0) {
        await client.query('ROLLBACK');
        return res.status(409).json({ success: false, message: 'این درخواست قبلاً ثبت شده است.' });
      }
    }

    // 5. Deduct Score
    await client.query('UPDATE public.user_scores SET total_score = total_score - $1, updated_at = NOW() WHERE user_id = $2', [reward.cost_points, userId]);
    await client.query('UPDATE public.users SET total_score = total_score - $1, updated_at = NOW() WHERE id = $2', [reward.cost_points, userId]);

    // 6. Deduct Stock
    await client.query('UPDATE public.rewards SET stock_quantity = stock_quantity - 1, updated_at = NOW() WHERE id = $1', [reward_id]);

    // 7. Create Claim
    const claimId = 'clm_' + crypto.randomBytes(8).toString('hex');
    const trackingCode = 'CLM-' + crypto.randomBytes(4).toString('hex').toUpperCase();
    
    const claimRes = await client.query(`
      INSERT INTO public.reward_claims 
      (id, tracking_code, user_id, reward_id, cost_points, status, recipient_name, phone, shipping_address, idempotency_key, created_at, updated_at)
      VALUES ($1, $2, $3, $4, $5, 'PENDING', $6, $7, $8, $9, NOW(), NOW())
      RETURNING *
    `, [claimId, trackingCode, userId, reward_id, reward.cost_points, recipient_name || '', phone || '', shipping_address || '', idempotency_key || null]);

    await client.query('COMMIT');
    
    console.log(`[Reward Claim] User ${userId} claimed ${reward.title}. Score Deducted: ${reward.cost_points}`);

    return res.json({ 
      success: true, 
      message: 'درخواست شما با موفقیت ثبت شد و پس از بررسی نهایی پردازش خواهد شد.',
      claim: claimRes.rows[0], 
      tracking_code: trackingCode 
    });

  } catch (err) {
    if (client && !client.isD1) await client.query('ROLLBACK');
    console.error('[Rewards Claim Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در فرآیند ثبت درخواست جایزه' });
  } finally {
    if (client) client.release();
  }
});

rewardsRouter.get('/claims/user/:userId', requireUserAuth, async (req, res) => {
  try {
    const { userId } = req.params;
    if (pool) {
      const result = await pool.query('SELECT c.*, r.title as reward_title FROM public.reward_claims c LEFT JOIN public.rewards r ON c.reward_id = r.id WHERE c.user_id = $1 ORDER BY c.created_at DESC', [userId]);
      return res.json({ success: true, claims: result.rows });
    }
    const userClaims = memoryDb.claims.filter(c => c.user_id === userId);
    return res.json({ success: true, claims: userClaims });
  } catch (err) {
    console.error('[Rewards API Error] GET /api/rewards/claims/user/:userId failed:', { message: err.message, userId: req.params.userId });
    return res.status(500).json({ success: false, message: 'خطا در دریافت سوابق' });
  }
});

rewardsRouter.get('/admin/rewards', requireAdminAuth, async (req, res) => {
  try {
    if (pool) {
      const result = await pool.query('SELECT r.*, c.name as category_name FROM public.rewards r LEFT JOIN public.reward_categories c ON r.category_id = c.id WHERE r.deleted_at IS NULL ORDER BY r.sort_order ASC');
      return res.json({ success: true, rewards: result.rows.map(normalizeRewardRow) });
    }
    return res.json({ success: true, rewards: memoryDb.rewards.map(normalizeRewardRow) });
  } catch (err) {
    console.error('[Rewards Admin Error] GET /admin/rewards failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در لیست جوایز' });
  }
});

rewardsRouter.post('/admin/rewards', requireAdminAuth, async (req, res) => {
  try {
    const { title, description, category_id, cost_points, stock_quantity, image_url, is_featured, is_active, sort_order } = req.body;
    const id = 'rew_' + Date.now();
    if (pool) {
      const result = await pool.query(`
        INSERT INTO public.rewards (id, title, description, category_id, cost_points, stock_quantity, image_url, is_featured, is_active, sort_order, created_at, updated_at)
        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, NOW(), NOW())
        RETURNING *
      `, [id, title, description || '', category_id || null, cost_points || 0, stock_quantity || 0, image_url || '', !!is_featured, is_active !== false, sort_order || 0]);
      return res.json({ success: true, reward: normalizeRewardRow(result.rows[0]) });
    }
    const newReward = {
      id,
      title,
      description: description || '',
      category_id: category_id || null,
      cost_points: cost_points || 0,
      stock_quantity: stock_quantity || 0,
      image_url: image_url || '',
      additional_images: [],
      is_featured: !!is_featured,
      is_active: is_active !== false,
      sort_order: sort_order || 0
    };
    memoryDb.rewards.push(newReward);
    return res.json({ success: true, reward: normalizeRewardRow(newReward) });
  } catch (err) {
    console.error('[Rewards Admin Error] POST /admin/rewards failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در ایجاد جایزه' });
  }
});

rewardsRouter.put('/admin/rewards/:id', requireAdminAuth, async (req, res) => {
  try {
    const { id } = req.params;
    const { title, description, category_id, cost_points, stock_quantity, image_url, is_featured, is_active, sort_order } = req.body;
    if (pool) {
      const result = await pool.query(`
        UPDATE public.rewards
        SET title = COALESCE($1, title), description = COALESCE($2, description), category_id = COALESCE($3, category_id), cost_points = COALESCE($4, cost_points), stock_quantity = COALESCE($5, stock_quantity), image_url = COALESCE($6, image_url), is_featured = COALESCE($7, is_featured), is_active = COALESCE($8, is_active), sort_order = COALESCE($9, sort_order), updated_at = NOW()
        WHERE id = $10 RETURNING *
      `, [title, description, category_id, cost_points, stock_quantity, image_url, is_featured, is_active, sort_order, id]);
      return res.json({ success: true, reward: result.rows[0] ? normalizeRewardRow(result.rows[0]) : undefined });
    }
    return res.json({ success: true });
  } catch (err) {
    console.error('[Rewards Admin Error] PUT /admin/rewards/:id failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در ویرایش جایزه' });
  }
});

rewardsRouter.delete('/admin/rewards/:id', requireAdminAuth, async (req, res) => {
  try {
    const { id } = req.params;
    if (pool) {
      await pool.query('UPDATE public.rewards SET deleted_at = NOW(), is_active = false WHERE id = $1', [id]);
      return res.json({ success: true });
    }
    return res.json({ success: true });
  } catch (err) {
    console.error('[Rewards Admin Error] DELETE /admin/rewards/:id failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در حذف' });
  }
});

rewardsRouter.get('/admin/claims', requireAdminAuth, async (req, res) => {
  try {
    if (pool) {
      const result = await pool.query('SELECT c.*, r.title as reward_title, u.first_name, u.last_name, u.phone_number as phone FROM public.reward_claims c LEFT JOIN public.rewards r ON c.reward_id = r.id LEFT JOIN public.users u ON c.user_id = u.id ORDER BY c.created_at DESC');
      return res.json({ success: true, claims: result.rows });
    }
    return res.json({ success: true, claims: [] });
  } catch (err) {
    console.error('[Rewards Admin Error] GET /admin/claims failed:', err.message);
    return res.status(500).json({ success: false, message: 'خطا در دریافت درخواست‌ها' });
  }
});

rewardsRouter.patch('/admin/claims/:id', requireAdminAuth, async (req, res) => {
  const client = await (pool ? pool.connect() : null);
  try {
    const { id } = req.params;
    const { status, admin_notes, tracking_number } = req.body;

    if (!client) {
      const c = memoryDb.claims.find(item => item.id === id || item.tracking_code === id);
      if (!c) return res.status(404).json({ success: false, message: 'درخواست جایزه یافت نشد' });
      if (status) c.status = status;
      if (admin_notes !== undefined) c.admin_notes = admin_notes;
      if (tracking_number !== undefined) c.tracking_number = tracking_number;
      c.updated_at = new Date().toISOString();
      return res.json({ success: true, message: 'وضعیت با موفقیت به‌روزرسانی شد', claim: c });
    }

    if (client.isD1 && typeof client.batch === 'function') {
      const claimRes = await client.query('SELECT * FROM public.reward_claims WHERE id = $1', [id]);
      if (claimRes.rows.length === 0) {
        return res.status(404).json({ success: false, message: 'درخواست یافت نشد.' });
      }
      const oldClaim = claimRes.rows[0];
      const normalizedOldStatus = (oldClaim.status || '').toUpperCase();
      const normalizedNewStatus = (status || '').toUpperCase();
      const costPoints = Number(oldClaim.cost_points || 0);

      const batchQueries = [];

      if (normalizedNewStatus === 'REJECTED' && normalizedOldStatus !== 'REJECTED') {
        batchQueries.push(
          {
            text: `UPDATE public.user_scores
                   SET total_score = total_score + $1, updated_at = NOW()
                   WHERE user_id = $2
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $3 AND UPPER(status) != 'REJECTED')`,
            params: [costPoints, oldClaim.user_id, id]
          },
          {
            text: `UPDATE public.users
                   SET total_score = total_score + $1, updated_at = NOW()
                   WHERE id = $2
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $3 AND UPPER(status) != 'REJECTED')`,
            params: [costPoints, oldClaim.user_id, id]
          },
          {
            text: `UPDATE public.rewards
                   SET stock_quantity = stock_quantity + 1, updated_at = NOW()
                   WHERE id = $1
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $2 AND UPPER(status) != 'REJECTED')`,
            params: [oldClaim.reward_id, id]
          }
        );
      } else if (normalizedOldStatus === 'REJECTED' && status && normalizedNewStatus !== 'REJECTED') {
        const scoreRes = await client.query('SELECT total_score FROM public.user_scores WHERE user_id = $1', [oldClaim.user_id]);
        const currentScore = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : 0;
        if (currentScore < costPoints) {
          return res.status(400).json({ success: false, message: 'امتیاز کاربر برای بازگرداندن از حالت رد شده کافی نیست.' });
        }
        batchQueries.push(
          {
            text: `UPDATE public.user_scores
                   SET total_score = total_score - $1, updated_at = NOW()
                   WHERE user_id = $2
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $3 AND UPPER(status) = 'REJECTED')`,
            params: [costPoints, oldClaim.user_id, id]
          },
          {
            text: `UPDATE public.users
                   SET total_score = MAX(0, total_score - $1), updated_at = NOW()
                   WHERE id = $2
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $3 AND UPPER(status) = 'REJECTED')`,
            params: [costPoints, oldClaim.user_id, id]
          },
          {
            text: `UPDATE public.rewards
                   SET stock_quantity = stock_quantity - 1, updated_at = NOW()
                   WHERE id = $1
                     AND EXISTS (SELECT 1 FROM public.reward_claims WHERE id = $2 AND UPPER(status) = 'REJECTED')`,
            params: [oldClaim.reward_id, id]
          }
        );
      }

      batchQueries.push({
        text: `UPDATE public.reward_claims
               SET status = COALESCE($1, status),
                   admin_notes = COALESCE($2, admin_notes),
                   tracking_number = COALESCE($3, tracking_number),
                   updated_at = NOW()
               WHERE id = $4
               RETURNING *`,
        params: [status ?? null, admin_notes ?? null, tracking_number ?? null, id]
      });

      try {
        const batchResults = await client.batch(batchQueries);
        const updatedClaim = batchResults[batchResults.length - 1].rows[0];
        return res.json({ success: true, message: 'درخواست با موفقیت بروزرسانی شد.', claim: updatedClaim });
      } catch (batchErr) {
        if (/CHECK constraint failed/i.test(String(batchErr && batchErr.message))) {
          return res.status(400).json({ success: false, message: 'امتیاز کاربر یا موجودی جایزه برای تغییر وضعیت کافی نیست.' });
        }
        throw batchErr;
      }
    }

    await client.query('BEGIN');

    // 1. Fetch existing claim
    const claimRes = await client.query('SELECT * FROM public.reward_claims WHERE id = $1 FOR UPDATE', [id]);
    if (claimRes.rows.length === 0) {
      await client.query('ROLLBACK');
      return res.status(404).json({ success: false, message: 'درخواست یافت نشد.' });
    }
    const oldClaim = claimRes.rows[0];

    // 2. Handle Rejection Refund (if transitioning TO rejected from a non-rejected state)
    const normalizedOldStatus = (oldClaim.status || '').toUpperCase();
    const normalizedNewStatus = (status || '').toUpperCase();

    if (normalizedNewStatus === 'REJECTED' && normalizedOldStatus !== 'REJECTED') {
      // Return points to user
      await client.query('UPDATE public.user_scores SET total_score = total_score + $1, updated_at = NOW() WHERE user_id = $2', [oldClaim.cost_points, oldClaim.user_id]);
      await client.query('UPDATE public.users SET total_score = total_score + $1, updated_at = NOW() WHERE id = $2', [oldClaim.cost_points, oldClaim.user_id]);
      
      // Return stock to reward
      await client.query('UPDATE public.rewards SET stock_quantity = stock_quantity + 1, updated_at = NOW() WHERE id = $1', [oldClaim.reward_id]);
      
      console.log(`[Refund] Refunded ${oldClaim.cost_points} points to user ${oldClaim.user_id} for claim ${id}`);
    } 
    // 3. Handle Reversal of Rejection (if transitioning FROM rejected to something else - rare but possible)
    else if (oldClaim.status === 'REJECTED' && status && status !== 'REJECTED') {
      // Re-deduct points (ensure user has enough)
      const scoreRes = await client.query('SELECT total_score FROM public.user_scores WHERE user_id = $1 FOR UPDATE', [oldClaim.user_id]);
      const currentScore = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : 0;
      
      if (currentScore < oldClaim.cost_points) {
        await client.query('ROLLBACK');
        return res.status(400).json({ success: false, message: 'امتیاز کاربر برای بازگرداندن از حالت رد شده کافی نیست.' });
      }
      
      await client.query('UPDATE public.user_scores SET total_score = total_score - $1, updated_at = NOW() WHERE user_id = $2', [oldClaim.cost_points, oldClaim.user_id]);
      await client.query('UPDATE public.users SET total_score = total_score - $1, updated_at = NOW() WHERE id = $2', [oldClaim.cost_points, oldClaim.user_id]);
      
      // Re-deduct stock
      await client.query('UPDATE public.rewards SET stock_quantity = stock_quantity - 1, updated_at = NOW() WHERE id = $1', [oldClaim.reward_id]);
    }

    // 4. Update Claim Status
    const result = await client.query(`
      UPDATE public.reward_claims 
      SET status = COALESCE($1, status), 
          admin_notes = COALESCE($2, admin_notes), 
          tracking_number = COALESCE($3, tracking_number), 
          updated_at = NOW() 
      WHERE id = $4 
      RETURNING *
    `, [status, admin_notes, tracking_number, id]);

    await client.query('COMMIT');
    return res.json({ success: true, message: 'درخواست با موفقیت بروزرسانی شد.', claim: result.rows[0] });

  } catch (err) {
    if (client && !client.isD1) await client.query('ROLLBACK');
    console.error('[Admin Claim Update Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در بروزرسانی درخواست.' });
  } finally {
    if (client) client.release();
  }
});

const saveAppearanceHandler = async (req, res) => {
  if (!pool) {
    return res.status(503).json({ success: false, message: 'اتصال به پایگاه داده برقرار نیست. ذخیره تنظیمات امکان‌پذیر نمی‌باشد.' });
  }

  try {
    const { hero_title, hero_subtitle, hero_banner_url, primary_color, active_sections, is_active, terms_text } = req.body;

    let activeSecObj = active_sections;
    if (!activeSecObj) {
      activeSecObj = { isActive: is_active !== false };
    } else if (typeof activeSecObj === 'string') {
      activeSecObj = parseJsonField(activeSecObj, { isActive: is_active !== false });
    }
    const activeSecStr = JSON.stringify(activeSecObj);

    const result = await pool.query(`
      INSERT INTO public.reward_appearance (id, hero_title, hero_subtitle, hero_banner_url, primary_color, active_sections, terms_text, updated_at)
      VALUES ('default', $1, $2, $3, $4, $5, $6, NOW())
      ON CONFLICT (id) DO UPDATE SET 
        hero_title = COALESCE(EXCLUDED.hero_title, reward_appearance.hero_title),
        hero_subtitle = COALESCE(EXCLUDED.hero_subtitle, reward_appearance.hero_subtitle),
        hero_banner_url = COALESCE(EXCLUDED.hero_banner_url, reward_appearance.hero_banner_url),
        primary_color = COALESCE(EXCLUDED.primary_color, reward_appearance.primary_color),
        active_sections = COALESCE(EXCLUDED.active_sections, reward_appearance.active_sections),
        terms_text = COALESCE(EXCLUDED.terms_text, reward_appearance.terms_text),
        updated_at = NOW()
      RETURNING *
    `, [
      hero_title || 'ویترین جوایز و پاداش‌های ارزشمند',
      hero_subtitle || '',
      hero_banner_url || '',
      primary_color || '#10B981',
      activeSecStr,
      terms_text || ''
    ]);

    const savedRow = result.rows && result.rows.length > 0 ? result.rows[0] : null;
    return res.json({
      success: true,
      appearance: savedRow
        ? normalizeAppearanceRow(savedRow)
        : {
            hero_title,
            hero_subtitle,
            hero_banner_url: hero_banner_url || '',
            primary_color,
            active_sections: activeSecObj
          }
    });
  } catch (err) {
    console.error('[Rewards Admin Error] Save appearance failed:', err);
    return res.status(500).json({ success: false, message: 'خطا در ذخیره ظاهر و بنر هدیه: ' + err.message });
  }
};

rewardsRouter.post('/admin/appearance', requireAdminAuth, saveAppearanceHandler);
rewardsRouter.post('/appearance', requireAdminAuth, saveAppearanceHandler);

const multer = require('multer');
const upload = multer({
  limits: { fileSize: 5 * 1024 * 1024 }, // 5MB limit
  fileFilter: (req, file, cb) => {
    const allowed = ['image/jpeg', 'image/png', 'image/webp'];
    if (allowed.includes(file.mimetype)) {
      cb(null, true);
    } else {
      cb(new Error('فقط فرمت‌های JPG، PNG و WebP مجاز هستند.'));
    }
  }
});

// Direct Banner Image Upload Route for Supabase Storage & Local Server with Multer
rewardsRouter.post('/admin/upload-banner', requireAdminAuth, upload.single('banner'), async (req, res) => {
  try {
    if (!req.file) {
      return res.status(400).json({ success: false, message: 'هیچ تصویری با نام فیلد banner ارسال نشده است.' });
    }

    const fileBuffer = req.file.buffer;
    const fileMime = req.file.mimetype;
    const ext = req.file.originalname.split('.').pop() || 'jpg';
    const fileName = `banner_${Date.now()}_${crypto.randomBytes(4).toString('hex')}.${ext}`;

    // Supabase Storage or Local Public Uploads Fallback
    const supabaseUrl = process.env.SUPABASE_URL;
    const serviceRoleKey = process.env.SUPABASE_SERVICE_ROLE_KEY;

    if (supabaseUrl && serviceRoleKey) {
      try {
        const bucketName = 'gift-banners';
        const uploadUrl = `${supabaseUrl}/storage/v1/object/${bucketName}/${fileName}`;
        
        const uploadRes = await fetch(uploadUrl, {
          method: 'POST',
          headers: {
            'Authorization': `Bearer ${serviceRoleKey}`,
            'Content-Type': fileMime,
            'x-upsert': 'true'
          },
          body: fileBuffer
        });

        if (uploadRes.ok) {
          const publicUrl = `${supabaseUrl}/storage/v1/object/public/${bucketName}/${fileName}`;
          return res.json({ success: true, url: publicUrl, message: 'تصویر با موفقیت در فضای ابری ذخیره شد.' });
        } else {
          console.warn('[Supabase Storage Warning] Cloud upload failed, falling back to local server storage.');
        }
      } catch (supErr) {
        console.warn('[Supabase Storage Warning] Cloud upload error, falling back to local storage:', supErr.message);
      }
    }

    if (isWorkerRuntime()) {
      return res.status(501).json({
        success: false,
        storageUnavailable: true,
        message: 'ذخیره‌سازی محلی فایل در محیط Cloudflare Workers پشتیبانی نمی‌شود. لطفاً از Supabase Storage یا Cloudflare R2 استفاده کنید.'
      });
    }

    // Fallback: Save directly to server's public/uploads directory (Node.js / Render / cPanel only)
    const uploadsDir = path.join(__dirname, '../public/uploads/banners');
    if (!fs.existsSync(uploadsDir)) {
      fs.mkdirSync(uploadsDir, { recursive: true });
    }

    const filePath = path.join(uploadsDir, fileName);
    fs.writeFileSync(filePath, fileBuffer);

    const relativeUrl = `/uploads/banners/${fileName}`;
    return res.json({ 
      success: true, 
      url: relativeUrl, 
      message: 'تصویر با موفقیت در فضای سرور ذخیره شد.' 
    });

  } catch (err) {
    console.error('[Upload Banner Error]:', err);
    return res.status(500).json({ success: false, message: 'خطای پردازش تصویر: ' + (err.message || 'خطای نامشخص') });
  }
});

function setPool(newPool) {
  pool = newPool;
}

const app = express();
app.use(cors());
app.use((req, res, next) => {
  if (req.body !== undefined) return next();
  if (req.method === 'GET' || req.method === 'HEAD' || req.method === 'DELETE') {
    req.body = {};
    return next();
  }
  const contentType = String(req.headers['content-type'] || '').toLowerCase();
  if (contentType.includes('multipart/form-data')) {
    req.body = {};
    return next();
  }
  let data = '';
  req.on('data', chunk => { data += chunk; });
  req.on('error', () => { req.body = {}; next(); });
  req.on('end', () => {
    if (data) {
      try {
        req.body = JSON.parse(data);
      } catch (e) {
        req.body = {};
      }
    } else {
      req.body = {};
    }
    next();
  });
});
app.use('/api/rewards', rewardsRouter);

module.exports = { app, rewardsRouter, pool, setPool };
