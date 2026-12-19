import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import worker from '../src/index.js';
import { REQUIRED_POSTGRES_TABLES } from '../src/db.js';

/**
 * Translates Worker PostgreSQL SQL + JS params into local SQLite for offline verification
 * when TEST_DATABASE_URL / DATABASE_URL is not configured in the CI container.
 * Also simulates PostgreSQL JSONB object decoding and SQLSTATE codes (23505, 23514).
 */
function createOfflinePgTranslatorClient(sqliteDb) {
  const JSONB_COLS = new Set(['placements', 'placement_stats', 'active_sections', 'additional_images']);
  const BOOL_COLS = new Set([
    'is_vip', 'feedback_reward_claimed', 'notifications_enabled',
    'is_active', 'is_ready_in_myket', 'is_featured', 'is_visible',
    'warning_is_visible', 'is_locked', 'is_marquee'
  ]);

  function translateSql(pgSql) {
    let s = pgSql
      .replace(/::(jsonb|timestamptz|text|integer|bigint|boolean)/gi, '')
      .replace(/\bpublic\./gi, '')
      .replace(/\$(\d+)/g, '?$1')
      .replace(/\bNOW\(\)/gi, "strftime('%Y-%m-%dT%H:%M:%fZ','now')");

    // Only translate literal `= true` / `= false` / `SET ... = true/false` in SQL keywords
    s = s.replace(/\btrue\b/g, '1').replace(/\bfalse\b/g, '0');
    return s;
  }

  function convertParam(p) {
    if (p === undefined || p === null) return null;
    if (typeof p === 'boolean') return p ? 1 : 0;
    if (p instanceof Date) return p.toISOString();
    return p;
  }

  function hydrateRow(row) {
    if (!row) return null;
    const out = {};
    for (const [k, v] of Object.entries(row)) {
      if (JSONB_COLS.has(k) && typeof v === 'string') {
        try {
          out[k] = JSON.parse(v);
        } catch {
          out[k] = v;
        }
      } else if (BOOL_COLS.has(k) && (v === 0 || v === 1)) {
        out[k] = Boolean(v);
      } else {
        out[k] = v;
      }
    }
    return out;
  }

  function wrapPgError(err) {
    const msg = String(err?.message || err);
    if (msg.includes('UNIQUE constraint failed')) {
      const pgErr = new Error(`duplicate key value violates unique constraint (${msg})`);
      pgErr.code = '23505';
      return pgErr;
    }
    if (msg.includes('CHECK constraint failed')) {
      const pgErr = new Error(`new row violates check constraint (${msg})`);
      pgErr.code = '23514';
      return pgErr;
    }
    return err;
  }

  function isInfoSchemaTablesQuery(sql) {
    return /FROM\s+information_schema\.tables/i.test(sql);
  }

  return {
    isConfigured: true,
    async query(pgSql, params = []) {
      if (isInfoSchemaTablesQuery(pgSql)) {
        const rows = sqliteDb
          .prepare(`SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name`)
          .all();
        return { rows, rowCount: rows.length };
      }
      const sql = translateSql(pgSql);
      const cleanParams = params.map(convertParam);
      try {
        const stmt = sqliteDb.prepare(sql);
        const rows = stmt.all(...cleanParams).map(hydrateRow);
        return { rows, rowCount: rows.length };
      } catch (err) {
        throw wrapPgError(err);
      }
    },
    async queryOne(pgSql, params = []) {
      const res = await this.query(pgSql, params);
      return res.rows[0] || null;
    },
    async queryAll(pgSql, params = []) {
      const res = await this.query(pgSql, params);
      return res.rows;
    },
    async exec(pgSql, params = []) {
      const sql = translateSql(pgSql);
      const cleanParams = params.map(convertParam);
      try {
        const stmt = sqliteDb.prepare(sql);
        const info = stmt.run(...cleanParams);
        return { rows: [], rowCount: Number(info.changes || 0) };
      } catch (err) {
        throw wrapPgError(err);
      }
    },
    async transaction(statements) {
      const list = (statements || []).filter(Boolean);
      if (list.length === 0) return [];
      sqliteDb.exec('BEGIN IMMEDIATE');
      try {
        const out = [];
        for (const s of list) {
          const sql = translateSql(s.sql);
          const cleanParams = (s.params || []).map(convertParam);
          const stmt = sqliteDb.prepare(sql);
          const info = stmt.run(...cleanParams);
          out.push({ rows: [], rowCount: Number(info.changes || 0) });
        }
        sqliteDb.exec('COMMIT');
        return out;
      } catch (err) {
        try { sqliteDb.exec('ROLLBACK'); } catch {}
        throw wrapPgError(err);
      }
    }
  };
}

/**
 * Builds SQLite shadow tables matching `0001_initial_neon_schema.sql` + `0002_hardening_and_constraints.sql`
 * purely for offline PG-query verification when no live PostgreSQL instance exists in container.
 */
function setupOfflineSchemaFromNeonFiles(sqliteDb) {
  // Reuse the SQLite base tables for the shadow store + add any missing views/triggers
  const d1Sql1 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/migrations/0001_initial_d1_schema.sql'),
    'utf8'
  );
  const d1Sql2 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/migrations/0002_hardening_and_constraints.sql'),
    'utf8'
  );
  const d1Sql3 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/migrations/0003_squares_marquee_and_polish.sql'),
    'utf8'
  );
  sqliteDb.exec(d1Sql1);
  sqliteDb.exec(d1Sql2);
  sqliteDb.exec(d1Sql3);
  // Sanity-check that Neon SQL files exist and parse structurally
  const neonSql1 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0001_initial_neon_schema.sql'),
    'utf8'
  );
  const neonSql2 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0002_hardening_and_constraints.sql'),
    'utf8'
  );
  const neonSql3 = fs.readFileSync(
    path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0003_squares_marquee_and_polish.sql'),
    'utf8'
  );
  for (const tbl of REQUIRED_POSTGRES_TABLES) {
    assert.ok(
      neonSql1.includes(`CREATE TABLE IF NOT EXISTS public.${tbl}`),
      `Missing table ${tbl} in 0001_initial_neon_schema.sql`
    );
  }
  assert.ok(neonSql2.includes('fn_enforce_nonneg_credits'));
  assert.ok(neonSql2.includes("ERRCODE = '23514'"));
  assert.ok(neonSql2.includes('idx_purchases_user_created'));
  assert.ok(neonSql3.includes('bg_color'));
  assert.ok(neonSql3.includes('text_color'));
  assert.ok(neonSql3.includes('is_marquee'));
}

function createR2Mock() {
  const store = new Map();
  return {
    async put(key, value, options) {
      store.set(key, {
        body: new Uint8Array(value),
        httpMetadata: options?.httpMetadata || {}
      });
    },
    async get(key) {
      return store.get(key) || null;
    },
    async delete(key) {
      store.delete(key);
    }
  };
}

async function runTests() {
  const liveDbUrl = String(process.env.TEST_DATABASE_URL || process.env.DATABASE_URL || '').trim();
  const isLivePg = Boolean(liveDbUrl && liveDbUrl !== 'placeholder');

  let sqliteDb = null;
  let pgPool = null;
  let baseDb = null;

  if (isLivePg) {
    console.log('ℹ️ Running Worker suite against LIVE PostgreSQL URL...');
    const { Pool } = await import('pg');
    pgPool = new Pool({ connectionString: liveDbUrl });
    const sql1 = fs.readFileSync(path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0001_initial_neon_schema.sql'), 'utf8');
    const sql2 = fs.readFileSync(path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0002_hardening_and_constraints.sql'), 'utf8');
    const sql3 = fs.readFileSync(path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations/0003_squares_marquee_and_polish.sql'), 'utf8');
    await pgPool.query(sql1);
    await pgPool.query(sql2);
    await pgPool.query(sql3);
  } else {
    console.log('ℹ️ DATABASE_URL unset: Running Worker Neon PostgreSQL SQL suite against offline PG SQL translator.');
    sqliteDb = new DatabaseSync(':memory:');
    setupOfflineSchemaFromNeonFiles(sqliteDb);
    baseDb = createOfflinePgTranslatorClient(sqliteDb);
  }

  const r2Mock = createR2Mock();
  const { publicKey, privateKey } = crypto.generateKeyPairSync('rsa', {
    modulusLength: 1024,
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' }
  });
  const testMyketPubKey = publicKey.toString('base64');

  function signMyketPayload(payloadObj) {
    const purchaseData = JSON.stringify(payloadObj);
    const signer = crypto.createSign('RSA-SHA1');
    signer.update(purchaseData);
    const signature = signer.sign(privateKey, 'base64');
    return {
      purchaseToken: payloadObj.purchaseToken,
      orderId: payloadObj.orderId || '',
      purchaseData,
      signature
    };
  }

  const ADMIN_KEY = 'TEST_SECURE_ADMIN_KEY_2026';
  const env = {
    ENVIRONMENT: 'test',
    ADMIN_KEY,
    MYKET_PUBLIC_KEY: testMyketPubKey,
    DATABASE_URL: isLivePg ? liveDbUrl : 'postgres://offline-pg-translator',
    ...(baseDb ? { __PG_CLIENT: baseDb } : {}),
    BANNERS_BUCKET: r2Mock,
    ASSETS: {
      async fetch(req) {
        const u = new URL(req.url);
        return new Response(`STATIC:${u.pathname}`, { status: 200 });
      }
    }
  };

  async function req(pathAndQuery, options = {}) {
    const headers = new Headers(options.headers || {});
    let body = options.body;
    if (body && typeof body === 'object' && !(body instanceof FormData) && !(body instanceof Uint8Array)) {
      headers.set('Content-Type', 'application/json');
      body = JSON.stringify(body);
    }
    const request = new Request(`https://api-test.kalametgame.ir${pathAndQuery}`, {
      method: options.method || 'GET',
      headers,
      body
    });
    const response = await worker.fetch(request, env);
    const contentType = response.headers.get('content-type') || '';
    let data = null;
    if (contentType.includes('application/json')) {
      data = await response.json();
    } else {
      data = new Uint8Array(await response.arrayBuffer());
    }
    return { status: response.status, headers: response.headers, data };
  }

  console.log('1. Testing /api/health and /api/health/db (+ /api/health/d1 alias)...');
  const healthRes = await req('/api/health');
  assert.equal(healthRes.status, 200);
  assert.equal(healthRes.data.status, 'ok');
  assert.equal(healthRes.data.database.type, 'Neon PostgreSQL');
  assert.equal(healthRes.data.database.status, 'connected');

  const dbHealthRes = await req('/api/health/db');
  assert.equal(dbHealthRes.status, 200);
  assert.equal(dbHealthRes.data.success, true);
  assert.equal(dbHealthRes.data.database, 'neon-postgresql');
  assert.deepEqual(dbHealthRes.data.missingTables, []);

  const d1AliasHealth = await req('/api/health/d1');
  assert.equal(d1AliasHealth.status, 200);
  assert.equal(d1AliasHealth.data.success, true);

  console.log('2. Testing Admin auth security...');
  const queryLeakRes = await req(`/api/admin/overview?adminKey=${ADMIN_KEY}`);
  assert.equal(queryLeakRes.status, 401);

  const validAdminRes = await req('/api/admin/auth/verify', {
    headers: { 'x-admin-key': ADMIN_KEY }
  });
  assert.equal(validAdminRes.status, 200);
  assert.equal(validAdminRes.data.dbConnected, true);

  console.log('3. Testing User Auth (Register, PBKDF2, Wrong Pass Rejection, Notifications)...');
  const loginRes = await req('/api/auth/login', {
    method: 'POST',
    body: { firstName: 'علی', lastName: 'رضایی', phoneNumber: '09123456789', password: 'MyStrongPassword123' }
  });
  assert.equal(loginRes.status, 200);
  assert.equal(loginRes.data.success, true);
  assert.ok(loginRes.data.user.token.startsWith('SEC_JWT_'));
  const userId = loginRes.data.user.id;
  const userToken = loginRes.data.user.token;

  const wrongPassRes = await req('/api/auth/login', {
    method: 'POST',
    body: { phoneNumber: '09123456789', password: 'WrongPassword' }
  });
  assert.equal(wrongPassRes.status, 401);

  const notifRes = await req('/api/user/settings/notifications', {
    method: 'POST',
    headers: { 'x-user-id': userId, 'Authorization': `Bearer ${userToken}` },
    body: { enabled: false }
  });
  assert.equal(notifRes.status, 200);
  assert.equal(notifRes.data.enabled, false);

  console.log('4. Testing 100 Squares, Ad Completion, Leaderboard & Comp Privacy...');
  const sqRes = await req('/api/squares', {
    headers: { 'x-user-id': userId, 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(sqRes.status, 200);
  assert.equal(sqRes.data.squares.length, 100);

  const adRes = await req('/api/ads/complete', {
    method: 'POST',
    headers: { 'x-user-id': userId, 'Authorization': `Bearer ${userToken}` },
    body: { squareNumber: 5, rewardNonce: 'nonce_pg_sq5', adDurationSeconds: 15 }
  });
  assert.equal(adRes.status, 200);
  assert.equal(adRes.data.awardedPoints, 1);
  assert.equal(adRes.data.newTotalScore, 1);

  const dupSquareRes = await req('/api/ads/complete', {
    method: 'POST',
    headers: { 'x-user-id': userId, 'Authorization': `Bearer ${userToken}` },
    body: { squareNumber: 5, rewardNonce: 'nonce_pg_sq5_b', adDurationSeconds: 15 }
  });
  assert.equal(dupSquareRes.status, 409);

  const lbAuthRes = await req('/api/leaderboard', { headers: { 'Authorization': `Bearer ${userToken}` } });
  assert.equal(lbAuthRes.status, 200);
  assert.ok(String(lbAuthRes.headers.get('cache-control') || '').includes('no-store'));
  assert.equal(lbAuthRes.data.leaderboard[0].totalScore, 1);
  assert.equal(lbAuthRes.data.leaderboard[0].isCurrentUser, true);

  console.log('4b. Testing Colored Scrolling Marquee Announcement & Online Rewards Banner Appearance...');
  const annCreateRes = await req('/api/admin/announcements', {
    method: 'POST',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: {
      title: 'اطلاعیه ویژه مربع‌ها',
      content: 'متن متحرک تست بالای مربع‌ها با پس‌زمینه قرمز و متن سفید',
      type: 'ANNOUNCEMENT',
      isActive: true,
      bgColor: '#DC2626',
      textColor: '#FFFFFF',
      isMarquee: true
    }
  });
  assert.equal(annCreateRes.status, 200);
  assert.equal(annCreateRes.data.announcement.bgColor, '#DC2626');
  assert.equal(annCreateRes.data.announcement.textColor, '#FFFFFF');
  assert.equal(annCreateRes.data.announcement.isMarquee, true);

  const annActiveRes = await req('/api/announcement/active');
  assert.equal(annActiveRes.status, 200);
  assert.ok(annActiveRes.data.announcement);
  assert.equal(annActiveRes.data.announcement.bgColor, '#DC2626');
  assert.equal(annActiveRes.data.announcement.textColor, '#FFFFFF');
  assert.equal(annActiveRes.data.announcement.isMarquee, true);

  const appSaveRes = await req('/api/rewards/admin/appearance', {
    method: 'POST',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: {
      hero_title: 'جایزه آنلاین دوره جدید: گوشی پرچمدار',
      hero_banner_url: 'https://api.kalametgame.ir/api/rewards/banners/test.png',
      is_active: true
    }
  });
  assert.equal(appSaveRes.status, 200);
  const appGetRes = await req('/api/rewards/appearance');
  assert.equal(appGetRes.status, 200);
  assert.ok(String(appGetRes.headers.get('cache-control') || '').includes('no-store'));
  assert.equal(appGetRes.data.appearance.hero_title, 'جایزه آنلاین دوره جدید: گوشی پرچمدار');
  assert.equal(appGetRes.data.appearance.hero_banner_url, 'https://api.kalametgame.ir/api/rewards/banners/test.png');

  console.log('5. Testing Feedback Reward Atomic Transaction & Concurrency Idempotency...');
  const fbRes1 = await req('/api/user/feedback', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: { rating: 5, comment: 'عالی' }
  });
  assert.equal(fbRes1.status, 200);
  assert.equal(fbRes1.data.newTotalScore, 3);

  const fbRes2 = await req('/api/user/feedback', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: { rating: 5, comment: 'تکراری' }
  });
  assert.equal(fbRes2.status, 409);

  const user2Login = await req('/api/auth/login', {
    method: 'POST',
    body: { firstName: 'مریم', lastName: 'احمدی', phoneNumber: '09129998877', password: 'PassUser2' }
  });
  const user2Id = user2Login.data.user.id;
  const user2Token = user2Login.data.user.token;

  console.log('6. Testing Panels Endpoints, Store Catalog & Removed Instant-Unlock Route...');
  const panelsRes = await req('/api/panels');
  assert.equal(panelsRes.status, 200);
  assert.ok(Array.isArray(panelsRes.data.panels));

  const panelMe = await req(`/api/panels/me?userId=${userId}`, {
    headers: { 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(panelMe.status, 200);
  assert.equal(panelMe.data.membership.multiplier, 1);

  const storeProductsRes = await req('/api/store/products');
  assert.equal(storeProductsRes.status, 200);
  assert.equal(storeProductsRes.data.products.length, 4);
  assert.equal(storeProductsRes.data.products.find((p) => p.id === 'pkg_upgrade_silver').priceToman, 70000);
  assert.equal(storeProductsRes.data.products.find((p) => p.id === 'pkg_upgrade_gold').priceToman, 120000);
  assert.equal(storeProductsRes.data.products.find((p) => p.id === 'pkg_squares_100').priceToman, 80000);
  assert.equal(storeProductsRes.data.products.find((p) => p.id === 'pkg_squares_50').priceToman, 45000);
  assert.equal((await req('/api/store/purchases')).status, 401);
  assert.equal((await req('/api/store/verify-purchase', { method: 'POST', body: {} })).status, 401);
  assert.equal((await req('/api/squares/instant-unlock', { method: 'POST', headers: { 'Authorization': `Bearer ${userToken}` }, body: { squareNumber: 10 } })).status, 404);

  console.log('7. Testing Rewards CRUD, Atomic Claim, Double-Refund Prevention...');
  const createRewRes = await req('/api/rewards/admin/rewards', {
    method: 'POST',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: { title: 'بسته اینترنت ۵ گیگ', category_id: 'cat_internet', cost_points: 2, stock_quantity: 5, is_featured: true }
  });
  assert.equal(createRewRes.status, 200);
  const rewardId = createRewRes.data.reward.id;
  assert.equal(createRewRes.data.reward.is_featured, true);

  const claimRes = await req('/api/rewards/claim', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: { reward_id: rewardId, recipient_name: 'علی رضایی', phone: '09123456789', idempotency_key: 'pg_idemp_1' }
  });
  assert.equal(claimRes.status, 200);
  const claimId = claimRes.data.claim.id;

  const userClaimsRes = await req(`/api/rewards/claims/user/${userId}`, {
    headers: { 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(userClaimsRes.status, 200);
  assert.equal(userClaimsRes.data.claims.length, 1);
  assert.equal(userClaimsRes.data.claims[0].reward_title, 'بسته اینترنت ۵ گیگ');

  const reject1 = await req(`/api/rewards/admin/claims/${claimId}`, {
    method: 'PATCH',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: { status: 'REJECTED', admin_notes: 'بازگشت امتیاز' }
  });
  assert.equal(reject1.status, 200);

  const reject2 = await req(`/api/rewards/admin/claims/${claimId}`, {
    method: 'PATCH',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: { status: 'REJECTED', admin_notes: 'دوباره' }
  });
  assert.equal(reject2.status, 200);

  const entAfterReject = await req('/api/competition/current', {
    headers: { 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(entAfterReject.data.userScore, 3);

  console.log('8. Testing Removed Support Routes (404), JSONB Ad Banners & Analytics...');
  const removedTicketRes = await req('/api/support/tickets', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: { subject: 'پیگیری جایزه', category: 'PRIZES', message: 'چه زمانی کد ارسال می‌شود؟' }
  });
  assert.equal(removedTicketRes.status, 404);

  const bannerRes = await req('/api/admin/ad-banners', {
    method: 'POST',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: {
      title: 'بنر نئون تست',
      image_url: 'https://kalametgame.ir/banner.png',
      target_url: 'https://kalametgame.ir/promo',
      link_open_mode: 'external',
      placements: ['home', 'leaderboard']
    }
  });
  assert.equal(bannerRes.status, 201);
  const bannerId = bannerRes.data.banner.id;

  const impRes = await req(`/api/ad-banners/${bannerId}/impression`, {
    method: 'POST',
    body: { userId, placement: 'home' }
  });
  assert.equal(impRes.data.recorded, true);

  const clkRes = await req(`/api/ad-banners/${bannerId}/click`, {
    method: 'POST',
    body: { userId, tapNonce: 'pg_tap_1', placement: 'home' }
  });
  assert.equal(clkRes.data.recorded, true);

  const adminBannersRes = await req('/api/admin/ad-banners', {
    headers: { 'x-admin-key': ADMIN_KEY }
  });
  assert.equal(adminBannersRes.status, 200);
  assert.equal(adminBannersRes.data.banners[0].impression_count, 1);
  assert.equal(adminBannersRes.data.banners[0].click_count, 1);
  assert.equal(adminBannersRes.data.banners[0].placement_stats.home.impressions, 1);
  assert.equal(adminBannersRes.data.banners[0].placement_stats.home.clicks, 1);

  console.log('9. Testing Admin Competition Start-New (Lock + Archive + Cutover Transaction + Failure Recovery)...');
  if (baseDb) {
    let txCalls = 0;
    env.__PG_CLIENT = {
      ...baseDb,
      async transaction(statements) {
        txCalls += 1;
        if (txCalls === 2) {
          throw new Error('SIMULATED_PG_CHUNK_FAILURE');
        }
        return baseDb.transaction(statements);
      }
    };
    const failedStart = await req('/api/admin/competition/start-new', {
      method: 'POST',
      headers: { 'x-admin-key': ADMIN_KEY },
      body: { confirmationPhrase: 'شروع مسابقه جدید', newTitle: 'مسابقه دوم نئون' }
    });
    assert.equal(failedStart.status, 500);
    env.__PG_CLIENT = baseDb;
  }

  const startNewRes = await req('/api/admin/competition/start-new', {
    method: 'POST',
    headers: { 'x-admin-key': ADMIN_KEY },
    body: { confirmationPhrase: 'شروع مسابقه جدید', newTitle: 'مسابقه دوم نئون' }
  });
  assert.equal(startNewRes.status, 200);
  assert.equal(startNewRes.data.archivedCompetition.totalScoreArchived, 3);
  assert.equal(startNewRes.data.newCompetition.competitionNumber, 2);

  const compAfterReset = await req('/api/competition/current', {
    headers: { 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(compAfterReset.data.userScore, 0);

  console.log('10. Testing POST /api/ads/complete-batch (auth, validation, dedup, atomic score increment, idempotency)...');
  const batchUnauth = await req('/api/ads/complete-batch', {
    method: 'POST',
    body: { items: [{ squareNumber: 1, adDurationSeconds: 10, rewardNonce: 'unauth_1' }] }
  });
  assert.equal(batchUnauth.status, 401);

  const batchBadDur = await req('/api/ads/complete-batch', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: { items: [{ squareNumber: 1, adDurationSeconds: 2, rewardNonce: 'short_1' }] }
  });
  assert.equal(batchBadDur.status, 400);

  const batchOk = await req('/api/ads/complete-batch', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: {
      items: [
        { squareNumber: 1, adDurationSeconds: 12, rewardNonce: 'wb_n1' },
        { squareNumber: 2, adDurationSeconds: 15, rewardNonce: 'wb_n2' },
        { squareNumber: 2, adDurationSeconds: 15, rewardNonce: 'wb_n2_dup' },
        { squareNumber: 3, adDurationSeconds: 11, rewardNonce: 'wb_n3' },
        { squareNumber: 4, adDurationSeconds: 1, rewardNonce: 'wb_n4_short' },
        { squareNumber: 5, adDurationSeconds: 20, rewardNonce: 'wb_n5' },
        { squareNumber: 6, adDurationSeconds: 18, rewardNonce: 'wb_n6' }
      ]
    }
  });
  assert.equal(batchOk.status, 200);
  assert.deepEqual(batchOk.data.acceptedSquares, [1, 2, 3, 5, 6]);
  assert.equal(batchOk.data.acceptedCount, 5);
  assert.equal(batchOk.data.awardedPoints, 5);
  assert.equal(batchOk.data.newTotalScore, 5);

  const batchRetry = await req('/api/ads/complete-batch', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${userToken}` },
    body: {
      items: [
        { squareNumber: 1, adDurationSeconds: 12, rewardNonce: 'wb_n1' },
        { squareNumber: 2, adDurationSeconds: 15, rewardNonce: 'wb_n2_retry' },
        { squareNumber: 7, adDurationSeconds: 14, rewardNonce: 'wb_n7' }
      ]
    }
  });
  assert.equal(batchRetry.status, 200);
  assert.deepEqual(batchRetry.data.acceptedSquares, [7]);
  assert.deepEqual(batchRetry.data.skippedSquares, [1, 2]);
  assert.equal(batchRetry.data.acceptedCount, 1);
  assert.equal(batchRetry.data.awardedPoints, 1);
  assert.equal(batchRetry.data.newTotalScore, 6);

  const compAfterBatch = await req('/api/competition/current', {
    headers: { 'Authorization': `Bearer ${userToken}` }
  });
  assert.equal(compAfterBatch.data.userScore, 6);

  console.log('11. Testing Store & Myket RSA-SHA1 Verify Purchase (Silver 3X, Gold 6X, 50/100 Unlock Multiplier Math)...');
  const storeUserLogin = await req('/api/auth/login', {
    method: 'POST',
    body: { firstName: 'نازنین', lastName: 'موسوی', phoneNumber: '09128887766', password: 'StorePass123' }
  });
  assert.equal(storeUserLogin.status, 200);
  const storeToken = storeUserLogin.data.user.token;
  const storeHeaders = { Authorization: `Bearer ${storeToken}` };

  // Invalid signature rejected
  const badSig = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_squares_50',
      purchaseToken: 'wk_bad_sig',
      purchaseData: JSON.stringify({ productId: 'reqabat_unlock_50', purchaseToken: 'wk_bad_sig' }),
      signature: 'aW52YWxpZA=='
    }
  });
  assert.equal(badSig.status, 403);

  // NORMAL (1X) buys 50 squares -> +50 pts
  const wNormal50Signed = signMyketPayload({
    productId: 'reqabat_unlock_50',
    purchaseToken: 'wk_tok_n50',
    orderId: 'wk_ord_n50'
  });
  const wNormal50 = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: { productId: 'pkg_squares_50', ...wNormal50Signed }
  });
  assert.equal(wNormal50.status, 200);
  assert.equal(wNormal50.data.awardedPoints, 50);
  assert.equal(wNormal50.data.newTotalScore, 50);

  // Upgrade to SILVER (3X)
  const wSilver = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_upgrade_silver',
      ...signMyketPayload({ productId: 'reqabat_upgrade_silver', purchaseToken: 'wk_tok_silver' })
    }
  });
  assert.equal(wSilver.status, 200);
  assert.equal(wSilver.data.accountTier, 'SILVER');
  assert.equal(wSilver.data.multiplier, 3);

  // Same-tier SILVER rejected
  const wSilverDup = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_upgrade_silver',
      ...signMyketPayload({ productId: 'reqabat_upgrade_silver', purchaseToken: 'wk_tok_silver_2' })
    }
  });
  assert.equal(wSilverDup.status, 409);

  // SILVER (3X) buys 50 squares -> +150 pts (total 200)
  const wSilver50Signed = signMyketPayload({ productId: 'reqabat_unlock_50', purchaseToken: 'wk_tok_s50' });
  const wSilver50 = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: { productId: 'pkg_squares_50', ...wSilver50Signed }
  });
  assert.equal(wSilver50.status, 200);
  assert.equal(wSilver50.data.awardedPoints, 150);
  assert.equal(wSilver50.data.newTotalScore, 200);

  // Replay token rejected
  const wReplay = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: { productId: 'pkg_squares_50', ...wSilver50Signed }
  });
  assert.equal(wReplay.status, 409);

  // Upgrade to GOLD (6X)
  const wGold = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_upgrade_gold',
      ...signMyketPayload({ productId: 'reqabat_upgrade_gold', purchaseToken: 'wk_tok_gold' })
    }
  });
  assert.equal(wGold.status, 200);
  assert.equal(wGold.data.accountTier, 'GOLD');
  assert.equal(wGold.data.multiplier, 6);

  // Downgrade GOLD -> SILVER rejected
  const wDowngrade = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_upgrade_silver',
      ...signMyketPayload({ productId: 'reqabat_upgrade_silver', purchaseToken: 'wk_tok_down' })
    }
  });
  assert.equal(wDowngrade.status, 409);

  // GOLD (6X) buys 100 squares -> +600 pts (total 800)
  const wGold100 = await req('/api/store/verify-purchase', {
    method: 'POST',
    headers: storeHeaders,
    body: {
      productId: 'pkg_squares_100',
      ...signMyketPayload({ productId: 'reqabat_unlock_100', purchaseToken: 'wk_tok_g100' })
    }
  });
  assert.equal(wGold100.status, 200);
  assert.equal(wGold100.data.awardedPoints, 600);
  assert.equal(wGold100.data.newTotalScore, 800);

  const wEnt = await req('/api/store/user-entitlements', { headers: storeHeaders });
  assert.equal(wEnt.status, 200);
  assert.equal(wEnt.data.entitlements.accountTier, 'GOLD');
  assert.equal(wEnt.data.entitlements.multiplier, 6);

  const wPur = await req('/api/store/purchases', { headers: storeHeaders });
  assert.equal(wPur.status, 200);
  assert.equal(wPur.data.purchases.length, 5);

  if (pgPool) await pgPool.end();
  console.log(
    isLivePg
      ? '✅ ALL CLOUDFLARE WORKER + LIVE NEON POSTGRESQL TESTS PASSED!'
      : '✅ ALL CLOUDFLARE WORKER + NEON POSTGRESQL SQL SUITE PASSED (offline PG-SQL-translator mode)!'
  );
}

runTests().catch((err) => {
  console.error('❌ Worker Neon Test Failed:', err);
  process.exit(1);
});
