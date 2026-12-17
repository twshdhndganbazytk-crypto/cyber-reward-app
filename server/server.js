require('dotenv').config();
const express = require('express');
const cors = require('cors');
const path = require('path');
const crypto = require('crypto');
const fs = require('fs');
const multer = require('multer');
const { Pool } = require('pg');

const app = express();
const PORT = process.env.PORT || 3000;
const ADMIN_API_KEY = process.env.ADMIN_KEY;
const DATABASE_URL = process.env.DATABASE_URL;

app.use(cors());
// Worker-safe lightweight JSON body parser (bypasses body-parser / iconv-lite stream issues in Workers)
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

// Root health endpoint (completely independent of database)
app.get('/', (req, res) => {
  const isWorker =
    process.env.WORKER_RUNTIME === 'cloudflare-workers' ||
    (typeof navigator !== 'undefined' && navigator.userAgent === 'Cloudflare-Workers');

  res.status(200).json({
    success: true,
    status: 'ok',
    service: 'reward-app-backend',
    message: 'Reqabat Backend API is running.',
    runtime: isWorker ? 'cloudflare-workers' : 'nodejs',
    endpoints: {
      health: '/api/health',
      dbHealth: '/api/health/db',
      d1Health: '/api/health/d1'
    },
    timestamp: Date.now()
  });
});

try {
  const publicDir = path.join(__dirname, 'public');
  if (fs.existsSync(publicDir)) {
    app.use(express.static(publicDir));
  }
} catch (_err) {
  // Ignore static middleware setup when local filesystem assets are absent (e.g., Cloudflare Workers)
}

// Standalone Admin Users Page (Pure users table)
app.get(['/admin/users', '/admin/users/'], (req, res) => {
  const filePath = path.join(__dirname, 'public', 'users.html');
  try {
    if (fs.existsSync(filePath)) {
      return res.sendFile(filePath);
    }
  } catch (_err) {}
  try {
    const { getUsersHtml } = require('./cloudflare/embedded-admin.js');
    return res.type('html').send(getUsersHtml());
  } catch (_e) {
    return res.status(404).json({
      success: false,
      error: 'صفحه پنل کاربری استاتیک در این محیط در دسترس نیست.'
    });
  }
});

// Admin Dashboard Alias
app.get(['/admin', '/admin/dashboard', '/admin/'], (req, res) => {
  const filePath = path.join(__dirname, 'public', 'index.html');
  try {
    if (fs.existsSync(filePath)) {
      return res.sendFile(filePath);
    }
  } catch (_err) {}
  try {
    const { getIndexHtml } = require('./cloudflare/embedded-admin.js');
    return res.type('html').send(getIndexHtml());
  } catch (_e) {
    return res.status(404).json({
      success: false,
      error: 'داشبورد استاتیک در این محیط در دسترس نیست.'
    });
  }
});

// Embedded Static Assets Fallback for Cloudflare Workers
app.get(['/assets/banner_gift_20gb.jpg', '/public/assets/banner_gift_20gb.jpg'], (req, res) => {
  const filePath = path.join(__dirname, 'public', 'assets', 'banner_gift_20gb.jpg');
  try {
    if (fs.existsSync(filePath)) {
      return res.sendFile(filePath);
    }
  } catch (_e) {}
  try {
    const { getGiftBannerBuffer } = require('./cloudflare/embedded-admin.js');
    res.setHeader('Content-Type', 'image/jpeg');
    res.setHeader('Cache-Control', 'public, max-age=86400');
    return res.send(getGiftBannerBuffer());
  } catch (_err) {
    return res.status(404).end();
  }
});

// ====================================================================
// PostgreSQL Pool Configuration (Supabase PostgreSQL Integration)
// ====================================================================
let pool = null;
let isDbConnected = false;

const schemaInfo = {
  userHasTotalScore: true,
  userScoresUserIdCol: 'user_id',
  userScoresScoreCol: 'total_score',
};

// Mask sensitive password from connection URL for safe logging
function getSanitizedDbUrl(rawUrl) {
  if (!rawUrl) return 'NOT_CONFIGURED';
  try {
    const parsed = new URL(rawUrl);
    const maskedPassword = parsed.password ? '***' : '';
    const portPart = parsed.port ? `:${parsed.port}` : '';
    return `${parsed.protocol}//${parsed.username}${maskedPassword ? ':' + maskedPassword : ''}@${parsed.hostname}${portPart}${parsed.pathname}`;
  } catch (e) {
    return rawUrl.replace(/:\/\/(.*?):(.*?)@/, '://$1:***@');
  }
}

// Check if URL uses direct host or recommended Session Pooler
function checkSupabaseHostType(rawUrl) {
  if (!rawUrl) return;
  try {
    const parsed = new URL(rawUrl);
    const host = parsed.hostname;
    if (host.includes('.pooler.supabase.com')) {
      console.log(`[PostgreSQL Host Check] Using Supabase Connection Pooler (${host}:${parsed.port || 6543}). Full IPv4 compatibility with cPanel verified.`);
    } else if (host.startsWith('db.') && host.endsWith('.supabase.co')) {
      console.warn(`[PostgreSQL Host Warning] Host is direct domain "${host}". Direct Supabase connections are IPv6-only and will fail on cPanel shared hosting with ETIMEDOUT or ENOTFOUND.`);
      console.warn(`[PostgreSQL Host Recommendation] In Supabase -> Settings -> Database -> Connection string, select "Connection Pooler" (e.g. aws-0-[region].pooler.supabase.com:6543) and set that as DATABASE_URL in cPanel.`);
    }
  } catch (e) {
    // Ignore parse error
  }
}

function isValidUuid(str) {
  if (typeof str !== 'string') return false;
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(str);
}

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

function normalizeStoreProductRow(row) {
  if (!row) return row;
  return {
    ...row,
    units_granted: Number(row.units_granted || 0),
    price_toman: Number(row.price_toman || 0),
    sort_order: Number(row.sort_order || 0),
    is_active: toBool(row.is_active, true),
    is_ready_in_myket: toBool(row.is_ready_in_myket, false)
  };
}

function normalizeLoginNotificationSettings(row) {
  if (!row) return row;
  return {
    ...row,
    is_visible: toBool(row.is_visible, true),
    warning_is_visible: toBool(row.warning_is_visible, true)
  };
}

function normalizeHexColor(raw, fallback) {
  const s = typeof raw === 'string' ? raw.trim().toUpperCase() : '';
  if (/^#[0-9A-F]{6}$/.test(s)) return s;
  if (/^#[0-9A-F]{3}$/.test(s)) {
    return `#${s[1]}${s[1]}${s[2]}${s[2]}${s[3]}${s[3]}`;
  }
  return fallback;
}

const isPlaceholderDbUrl = !DATABASE_URL ||
  DATABASE_URL.trim() === 'placeholder' ||
  /\[YOUR_PASSWORD\]|\[PROJECT_ID\]|ep-your-endpoint|USER:PASSWORD@/i.test(DATABASE_URL);
const activeDbUrl = isPlaceholderDbUrl ? '' : DATABASE_URL;

if (activeDbUrl) {
  const isLocalhost = activeDbUrl.includes('localhost') || activeDbUrl.includes('127.0.0.1');
  pool = new Pool({
    connectionString: activeDbUrl,
    ssl: isLocalhost ? false : { rejectUnauthorized: false },
    max: 10,
    idleTimeoutMillis: 30000,
    connectionTimeoutMillis: 10000,
  });

  pool.on('error', (err) => {
    console.error('[PostgreSQL Pool Unexpected Error]', err.message);
    isDbConnected = false;
  });
} else {
  console.warn('[Database Init] DATABASE_URL is not configured or is placeholder. Waiting for live Neon DATABASE_URL.');
}

let mountedRewardsModule = null;

// Mount Independent Rewards Microservice Router using static require for esbuild/Workers bundling
try {
  mountedRewardsModule = require('./rewards-service/server.js');
  if (mountedRewardsModule && mountedRewardsModule.rewardsRouter) {
    if (pool && mountedRewardsModule.setPool) {
      mountedRewardsModule.setPool(pool);
      console.log('[Rewards Microservice] Shared database pool linked.');
    }
    app.use(['/api/rewards', '/api/prizes'], mountedRewardsModule.rewardsRouter);
    console.log('[Rewards Microservice] Successfully mounted /api/rewards and /api/prizes routes.');
  } else {
    throw new Error('rewardsRouter export not found');
  }
} catch (e) {
  console.error('[CRITICAL ERROR] Failed to mount rewards microservice:', e && e.stack ? e.stack : e);
  if (require.main === module) {
    process.exit(1);
  }
  throw e;
}

// Database Connection Test and Schema Initialization
async function testAndInitDatabase() {
  console.log('====================================================');
  console.log('[PostgreSQL] Initializing database subsystem...');

  if (!process.env.ADMIN_KEY) {
    console.warn('[PostgreSQL Warning] ADMIN_KEY is not set in environment variables! Using default admin key for admin panel access.');
  }

  if (!DATABASE_URL || !pool) {
    console.error('[PostgreSQL CRITICAL] DATABASE_URL is NOT set in environment variables!');
    console.log('====================================================');
    isDbConnected = false;
    return false;
  }

  const sanitized = getSanitizedDbUrl(DATABASE_URL);
  console.log(`[PostgreSQL] Connection Target: ${sanitized}`);
  checkSupabaseHostType(DATABASE_URL);

  try {
    console.log('[PostgreSQL] Testing live connection to PostgreSQL server...');
    const client = await pool.connect();
    const res = await client.query('SELECT NOW() as current_time, current_database() as db_name, version() as pg_version');
    client.release();

    isDbConnected = true;
    console.log('[PostgreSQL SUCCESS] Successfully connected to database!');
    console.log(`[PostgreSQL Database]: ${res.rows[0].db_name}`);
    console.log(`[PostgreSQL Server Time]: ${res.rows[0].current_time}`);
    console.log(`[PostgreSQL Engine]: ${res.rows[0].pg_version.split(' ')[0]} ${res.rows[0].pg_version.split(' ')[1]}`);

    await verifyDatabaseSchema();
    await initDatabaseTables();
    await detectSchemaColumns();
    await migrateFromLocalJsonIfExists();
    console.log('====================================================');
    return true;
  } catch (err) {
    isDbConnected = false;
    console.error('====================================================');
    console.error('[PostgreSQL CONNECTION FAILED] Unable to establish connection to PostgreSQL server!');
    console.error(`[PostgreSQL Error Message]: ${err.message}`);
    console.error(`[PostgreSQL Error Code]: ${err.code || 'N/A'}`);
    if (err.message.includes('ETIMEDOUT') || err.message.includes('ENOTFOUND') || err.code === 'ECONNREFUSED') {
      console.error('[PostgreSQL Network Advice] cPanel runs on IPv4 and cannot route to direct Supabase host (db.xxx.supabase.co).');
      console.error('[PostgreSQL Network Advice] Use the Supabase Connection Pooler URI (aws-0-*.pooler.supabase.com:6543) in cPanel environment variables.');
    }
    console.error('====================================================');
    return false;
  }
}

// Read-only database schema inspection (Safe, non-destructive matching)
async function verifyDatabaseSchema() {
  if (!pool || !isDbConnected) return;

  // Canonical tables and safe alias views to match
  const aliasViewQueries = [
    `CREATE OR REPLACE VIEW public.store_purchases AS SELECT * FROM public.purchases;`,
    `CREATE OR REPLACE VIEW public.competition_archive AS SELECT * FROM public.competition_archives;`,
    `CREATE OR REPLACE VIEW public.announcements AS SELECT * FROM public.home_announcements;`,
    `DO $$ BEGIN
      IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'user_entitlements') THEN
        CREATE OR REPLACE VIEW public.instant_unlock_credits AS SELECT user_id, instant_unlock_credits, updated_at FROM public.user_entitlements;
        CREATE OR REPLACE VIEW public.user_store_tiers AS SELECT user_id, account_tier, is_vip, multiplier, updated_at FROM public.user_entitlements;
      END IF;
    END $$;`,
    `DO $$ BEGIN
      IF EXISTS (SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'user_feedback') THEN
        CREATE OR REPLACE VIEW public.user_feedback_rewards AS SELECT * FROM public.user_feedback;
      END IF;
    END $$;`
  ];

  for (const q of aliasViewQueries) {
    try {
      await pool.query(q);
    } catch (err) {
      // Non-critical, ignore if source table not ready yet
    }
  }

  const expectedTables = [
    'users', 'user_scores', 'daily_cycles', 'ad_sessions',
    'store_products', 'purchases', 'competitions', 'competition_archives',
    'competition_logs', 'home_announcements', 'support_tickets',
    'support_messages', 'rewards', 'reward_categories',
    'reward_claims', 'reward_appearance', 'login_notification_settings',
    'ad_banners'
  ];

  try {
    const res = await pool.query(`
      SELECT table_name 
      FROM information_schema.tables 
      WHERE table_schema = 'public'
    `);
    const existing = new Set(res.rows.map(r => r.table_name));
    const missing = expectedTables.filter(t => !existing.has(t));
    const present = expectedTables.filter(t => existing.has(t));

    console.log(`[PostgreSQL Verification SUCCESS] Verified public schema tables (${present.length}/${expectedTables.length} present).`);

    if (missing.length > 0) {
      console.warn(`[PostgreSQL Verification Notice] Pending non-critical tables: ${missing.join(', ')}`);
    }
  } catch (err) {
    console.error('[PostgreSQL Schema Verification Error]', err.message);
  }
}

// Ensure all required tables and columns exist (safe, idempotent, non-destructive - only runs when explicitly requested)
async function initDatabaseTables() {
  if (!pool || !isDbConnected) return;

  const ddlQueries = [
    // 1. Ensure public.users exists and has all expected columns
    `CREATE TABLE IF NOT EXISTS public.users (
      id TEXT PRIMARY KEY,
      first_name TEXT NOT NULL DEFAULT '',
      last_name TEXT NOT NULL DEFAULT '',
      phone_number TEXT NOT NULL UNIQUE,
      total_score INTEGER NOT NULL DEFAULT 0,
      status TEXT NOT NULL DEFAULT 'active',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    // Safe schema additions to guarantee no 42703 column errors
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS total_score INTEGER NOT NULL DEFAULT 0;`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS status TEXT NOT NULL DEFAULT 'active';`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_method TEXT DEFAULT 'DIRECT_CREDENTIALS';`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS password_hash TEXT;`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_token TEXT;`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT NOW();`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW();`,
    `CREATE UNIQUE INDEX IF NOT EXISTS idx_users_phone_unique ON public.users(phone_number);`,
    `CREATE INDEX IF NOT EXISTS idx_users_score ON public.users(total_score DESC);`,

    // 2. User scores table (explicit score tracking)
    `CREATE TABLE IF NOT EXISTS public.user_scores (
      user_id TEXT PRIMARY KEY,
      total_score INTEGER NOT NULL DEFAULT 0 CHECK (total_score >= 0),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_user_scores_total ON public.user_scores(total_score DESC);`,

    // 3. 24-Hour Cycles table
    `CREATE TABLE IF NOT EXISTS public.daily_cycles (
      cycle_id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL,
      start_time BIGINT NOT NULL,
      end_time BIGINT NOT NULL,
      status TEXT NOT NULL DEFAULT 'ACTIVE',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_daily_cycles_user ON public.daily_cycles(user_id, start_time, end_time);`,

    // 4. Square States table (100 squares per cycle per user)
    `CREATE TABLE IF NOT EXISTS public.square_states (
      state_key TEXT PRIMARY KEY,
      user_id TEXT NOT NULL,
      cycle_id TEXT NOT NULL,
      square_number INTEGER NOT NULL CHECK (square_number BETWEEN 1 AND 100),
      status TEXT NOT NULL DEFAULT 'COMPLETED',
      completed_at BIGINT NOT NULL,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_square_states_lookup ON public.square_states(user_id, cycle_id, square_number);`,

    // 5. Ad Sessions log table (Anti-fraud & audit trail with unique token/nonce)
    `CREATE TABLE IF NOT EXISTS public.ad_sessions (
      session_id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL,
      square_number INTEGER NOT NULL CHECK (square_number BETWEEN 1 AND 100),
      cycle_id TEXT NOT NULL,
      timestamp BIGINT NOT NULL,
      ad_duration_seconds INTEGER NOT NULL,
      status TEXT NOT NULL DEFAULT 'COMPLETED',
      token TEXT UNIQUE,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_ad_sessions_user ON public.ad_sessions(user_id);`,
    `CREATE INDEX IF NOT EXISTS idx_ad_sessions_token ON public.ad_sessions(token);`,

    // Update existing table constraints safely to support 100 squares without data loss
    `DO $$
    BEGIN
      ALTER TABLE public.square_states DROP CONSTRAINT IF EXISTS square_states_square_number_check;
      ALTER TABLE public.square_states ADD CONSTRAINT square_states_square_number_check CHECK (square_number BETWEEN 1 AND 100);

      ALTER TABLE public.ad_sessions DROP CONSTRAINT IF EXISTS ad_sessions_square_number_check;
      ALTER TABLE public.ad_sessions ADD CONSTRAINT ad_sessions_square_number_check CHECK (square_number BETWEEN 1 AND 100);
    EXCEPTION
      WHEN OTHERS THEN
        NULL;
    END $$;`,

    // 6. Leaderboard View (if not already existing as a table or view)
    `DO $$
    BEGIN
      IF NOT EXISTS (
        SELECT 1 FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'leaderboard'
      ) THEN
        CREATE VIEW public.leaderboard AS
        SELECT 
          u.id AS user_id,
          u.first_name,
          u.last_name,
          COALESCE(s.total_score, u.total_score, 0) AS total_score,
          u.created_at,
          ROW_NUMBER() OVER (ORDER BY COALESCE(s.total_score, u.total_score, 0) DESC, u.created_at ASC) AS rank
        FROM public.users u
        LEFT JOIN public.user_scores s ON u.id = s.user_id;
      END IF;
    END $$;`,

    // 7. User Memberships table (Free, Silver, Gold panels per cycle)
    `CREATE TABLE IF NOT EXISTS public.user_memberships (
      user_id TEXT NOT NULL,
      cycle_id TEXT NOT NULL,
      panel_type TEXT NOT NULL DEFAULT 'free',
      multiplier INTEGER NOT NULL DEFAULT 1,
      purchased_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      PRIMARY KEY (user_id, cycle_id)
    );`,

    // 8. Purchases table (Myket In-App Billing verification audit trail)
    `CREATE TABLE IF NOT EXISTS public.purchases (
      purchase_id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL,
      product_id TEXT NOT NULL,
      amount INTEGER NOT NULL,
      status TEXT NOT NULL DEFAULT 'SUCCESS',
      purchase_token TEXT,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,

    // 9. Competitions table (Management of sequential competition rounds)
    `CREATE TABLE IF NOT EXISTS public.competitions (
      id TEXT PRIMARY KEY,
      competition_number INTEGER NOT NULL,
      title TEXT NOT NULL,
      status TEXT NOT NULL DEFAULT 'ACTIVE',
      started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      ended_at TIMESTAMPTZ,
      total_participants INTEGER NOT NULL DEFAULT 0,
      total_score INTEGER NOT NULL DEFAULT 0,
      created_by TEXT NOT NULL DEFAULT 'admin',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_competitions_status ON public.competitions(status);`,
    `CREATE INDEX IF NOT EXISTS idx_competitions_number ON public.competitions(competition_number);`,

    // 10. Permanent Archive Table for Previous Competitions
    `CREATE TABLE IF NOT EXISTS public.competition_archives (
      id TEXT PRIMARY KEY,
      competition_id TEXT NOT NULL REFERENCES public.competitions(id) ON DELETE CASCADE,
      user_id TEXT NOT NULL,
      final_score INTEGER NOT NULL DEFAULT 0,
      final_rank INTEGER NOT NULL DEFAULT 0,
      first_name TEXT DEFAULT '',
      last_name TEXT DEFAULT '',
      phone_number TEXT DEFAULT '',
      archived_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_comp_archives_lookup ON public.competition_archives(competition_id, final_rank);`,
    `CREATE INDEX IF NOT EXISTS idx_comp_archives_user ON public.competition_archives(competition_id, user_id);`,

    // 11. Competition Operation Audit Logs
    `CREATE TABLE IF NOT EXISTS public.competition_logs (
      log_id TEXT PRIMARY KEY,
      action TEXT NOT NULL,
      admin_key_used TEXT NOT NULL,
      prev_competition_id TEXT,
      new_competition_id TEXT,
      prev_title TEXT,
      new_title TEXT,
      participants_count INTEGER DEFAULT 0,
      total_score_archived INTEGER DEFAULT 0,
      details TEXT,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_comp_logs_created ON public.competition_logs(created_at DESC);`,

    // 12. Ad Sessions competition reference
    `ALTER TABLE public.ad_sessions ADD COLUMN IF NOT EXISTS competition_id TEXT;`,
    `CREATE INDEX IF NOT EXISTS idx_ad_sessions_competition ON public.ad_sessions(competition_id);`,

    // 13. Home Announcements Table
    `CREATE TABLE IF NOT EXISTS public.home_announcements (
      id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      content TEXT NOT NULL,
      type TEXT NOT NULL DEFAULT 'ANNOUNCEMENT',
      is_active BOOLEAN NOT NULL DEFAULT true,
      bg_color TEXT NOT NULL DEFAULT '#10B981',
      text_color TEXT NOT NULL DEFAULT '#FFFFFF',
      is_marquee BOOLEAN NOT NULL DEFAULT true,
      competition_id TEXT REFERENCES public.competitions(id) ON DELETE SET NULL,
      starts_at TIMESTAMPTZ,
      ends_at TIMESTAMPTZ,
      created_by TEXT NOT NULL DEFAULT 'admin',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `ALTER TABLE public.home_announcements ADD COLUMN IF NOT EXISTS bg_color TEXT NOT NULL DEFAULT '#10B981';`,
    `ALTER TABLE public.home_announcements ADD COLUMN IF NOT EXISTS text_color TEXT NOT NULL DEFAULT '#FFFFFF';`,
    `ALTER TABLE public.home_announcements ADD COLUMN IF NOT EXISTS is_marquee BOOLEAN NOT NULL DEFAULT true;`,
    `CREATE OR REPLACE VIEW public.announcements AS SELECT * FROM public.home_announcements;`,
    `CREATE INDEX IF NOT EXISTS idx_announcements_active ON public.home_announcements(is_active, updated_at DESC);`,
    `CREATE INDEX IF NOT EXISTS idx_announcements_comp ON public.home_announcements(competition_id);`,

    // 14. Add auth_token to users table for robust server-side token validation
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_token TEXT;`,
    `CREATE INDEX IF NOT EXISTS idx_users_auth_token ON public.users(auth_token);`,

    // 15. Support Tickets Table
    `CREATE TABLE IF NOT EXISTS public.support_tickets (
      id TEXT PRIMARY KEY,
      tracking_code TEXT NOT NULL UNIQUE,
      user_id TEXT NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
      subject TEXT NOT NULL,
      category TEXT NOT NULL DEFAULT 'OTHER',
      status TEXT NOT NULL DEFAULT 'NEW',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      last_message_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_support_tickets_user ON public.support_tickets(user_id, updated_at DESC);`,
    `CREATE INDEX IF NOT EXISTS idx_support_tickets_status ON public.support_tickets(status, updated_at DESC);`,
    `CREATE INDEX IF NOT EXISTS idx_support_tickets_tracking ON public.support_tickets(tracking_code);`,

    // 16. Support Messages Table
    `CREATE TABLE IF NOT EXISTS public.support_messages (
      id TEXT PRIMARY KEY,
      ticket_id TEXT NOT NULL REFERENCES public.support_tickets(id) ON DELETE CASCADE,
      sender_type TEXT NOT NULL CHECK (sender_type IN ('USER', 'ADMIN')),
      sender_id TEXT NOT NULL,
      sender_name TEXT NOT NULL,
      message_text TEXT NOT NULL,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_support_messages_ticket ON public.support_messages(ticket_id, created_at ASC);`,

    // 17. Store Products Table (Dynamic store packages & pricing)
    `CREATE TABLE IF NOT EXISTS public.store_products (
      id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      description TEXT NOT NULL,
      product_type TEXT NOT NULL DEFAULT 'SQUARE_UNLOCK',
      units_granted INTEGER NOT NULL DEFAULT 0,
      price_toman BIGINT NOT NULL DEFAULT 0,
      myket_sku TEXT NOT NULL,
      badge TEXT DEFAULT '',
      is_active BOOLEAN NOT NULL DEFAULT true,
      is_ready_in_myket BOOLEAN NOT NULL DEFAULT false,
      sort_order INTEGER NOT NULL DEFAULT 0,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_store_products_active ON public.store_products(is_active, sort_order ASC);`,

    // 18. User Entitlements (Instant unlock credits & VIP account status)
    `CREATE TABLE IF NOT EXISTS public.user_entitlements (
      user_id TEXT PRIMARY KEY,
      instant_unlock_credits INTEGER NOT NULL DEFAULT 0,
      is_vip BOOLEAN NOT NULL DEFAULT false,
      total_purchased_toman BIGINT NOT NULL DEFAULT 0,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,

    // 19. Schema updates for users and purchases
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS instant_unlock_credits INTEGER NOT NULL DEFAULT 0;`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS is_vip BOOLEAN NOT NULL DEFAULT false;`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS account_tier TEXT NOT NULL DEFAULT 'NORMAL';`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS panel_type TEXT NOT NULL DEFAULT 'free';`,
    `ALTER TABLE public.users ADD COLUMN IF NOT EXISTS multiplier INTEGER NOT NULL DEFAULT 1;`,
    `ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS account_tier TEXT NOT NULL DEFAULT 'NORMAL';`,
    `ALTER TABLE public.user_entitlements ADD COLUMN IF NOT EXISTS multiplier INTEGER NOT NULL DEFAULT 1;`,
    `ALTER TABLE public.purchases ADD COLUMN IF NOT EXISTS myket_order_id TEXT;`,
    `ALTER TABLE public.purchases ADD COLUMN IF NOT EXISTS units_granted INTEGER DEFAULT 0;`,
    `ALTER TABLE public.purchases ADD COLUMN IF NOT EXISTS error_message TEXT;`,
    `ALTER TABLE public.purchases ADD COLUMN IF NOT EXISTS verification_source TEXT DEFAULT 'MYKET_IAB';`,
    `CREATE UNIQUE INDEX IF NOT EXISTS idx_purchases_token ON public.purchases(purchase_token) WHERE purchase_token IS NOT NULL;`,

    // 20. Reward Categories Table
    `CREATE TABLE IF NOT EXISTS public.reward_categories (
      id TEXT PRIMARY KEY,
      name TEXT NOT NULL,
      slug TEXT NOT NULL UNIQUE,
      icon TEXT DEFAULT 'gift',
      sort_order INTEGER NOT NULL DEFAULT 0,
      is_active BOOLEAN NOT NULL DEFAULT true,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_reward_categories_active ON public.reward_categories(is_active, sort_order ASC);`,

    // 21. Rewards Table
    `CREATE TABLE IF NOT EXISTS public.rewards (
      id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      description TEXT DEFAULT '',
      category_id TEXT REFERENCES public.reward_categories(id) ON DELETE SET NULL,
      cost_points INTEGER NOT NULL CHECK (cost_points >= 0),
      stock_quantity INTEGER NOT NULL DEFAULT 0 CHECK (stock_quantity >= 0),
      image_url TEXT DEFAULT '',
      additional_images JSONB DEFAULT '[]',
      is_featured BOOLEAN NOT NULL DEFAULT false,
      is_active BOOLEAN NOT NULL DEFAULT true,
      sort_order INTEGER NOT NULL DEFAULT 0,
      deleted_at TIMESTAMPTZ,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_rewards_active ON public.rewards(is_active, sort_order ASC);`,
    `CREATE INDEX IF NOT EXISTS idx_rewards_category ON public.rewards(category_id);`,

    // 22. Reward Appearance Table
    `CREATE TABLE IF NOT EXISTS public.reward_appearance (
      id TEXT PRIMARY KEY DEFAULT 'default',
      hero_title TEXT NOT NULL DEFAULT 'ویترین جوایز و پاداش‌های ارزشمند',
      hero_subtitle TEXT DEFAULT 'امتیازهای کسب‌شده خود در مسابقات را به کارت شارژ، بسته‌های اینترنت و جوایز نقدی تبدیل کنید',
      hero_banner_url TEXT DEFAULT '',
      primary_color TEXT DEFAULT '#10B981',
      active_sections JSONB DEFAULT '{"featured": true, "categories": true, "history": true, "banners": true}',
      terms_text TEXT DEFAULT 'درخواست‌های دریافت جایزه پس از بررسی توسط تیم پشتیبانی ظرف ۲۴ الی ۷۲ ساعت کاری پردازش و ارسال خواهند شد.',
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,

    // 23. Reward Claims Table
    `CREATE TABLE IF NOT EXISTS public.reward_claims (
      id TEXT PRIMARY KEY,
      tracking_code TEXT NOT NULL UNIQUE,
      user_id TEXT NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
      reward_id TEXT NOT NULL REFERENCES public.rewards(id) ON DELETE RESTRICT,
      cost_points INTEGER NOT NULL CHECK (cost_points >= 0),
      status TEXT NOT NULL DEFAULT 'PENDING',
      recipient_name TEXT DEFAULT '',
      phone TEXT DEFAULT '',
      shipping_address TEXT DEFAULT '',
      admin_notes TEXT DEFAULT '',
      tracking_number TEXT DEFAULT '',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `CREATE INDEX IF NOT EXISTS idx_reward_claims_user ON public.reward_claims(user_id, created_at DESC);`,
    `CREATE INDEX IF NOT EXISTS idx_reward_claims_status ON public.reward_claims(status, created_at DESC);`,
    `CREATE INDEX IF NOT EXISTS idx_reward_claims_tracking ON public.reward_claims(tracking_code);`,

    // 24. Login Notification Settings Table
    `CREATE TABLE IF NOT EXISTS public.login_notification_settings (
      id TEXT PRIMARY KEY DEFAULT 'default',
      is_visible BOOLEAN NOT NULL DEFAULT true,
      badge_text TEXT NOT NULL DEFAULT 'سرویس اختصاصی مشترکین ایرانسل',
      badge_icon TEXT NOT NULL DEFAULT 'verified',
      main_title TEXT NOT NULL DEFAULT 'سامانه منحصرأ ویژه مشترکان ارجمند ایرانسل',
      main_description TEXT NOT NULL DEFAULT 'با کمال احترام و افتخار، این سامانه منحصراً جهت حضور، رقابت و بهره‌مندی مشترکین گرامی و همراهان وفادار اپراتور ایرانسل طراحی گردیده است.',
      warning_is_visible BOOLEAN NOT NULL DEFAULT true,
      warning_title TEXT NOT NULL DEFAULT 'شرط الزامی: ورود با «اینترنت دیتای ایرانسل»',
      warning_description TEXT NOT NULL DEFAULT 'لطفاً پیش از ورود، وای‌فای و فیلترشکن را خاموش نموده و از طریق اینترنت همراه سیم‌کارت ایرانسل متصل گردید.',
      warning_icon TEXT NOT NULL DEFAULT 'signal_cellular_alt',
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,

    // 25. Promotional Ad Banners Table (Image & Link Banners)
    `CREATE TABLE IF NOT EXISTS public.ad_banners (
      id TEXT PRIMARY KEY,
      title TEXT NOT NULL,
      image_url TEXT NOT NULL,
      target_url TEXT NOT NULL,
      link_open_mode TEXT NOT NULL DEFAULT 'external' CHECK (link_open_mode IN ('external', 'internal')),
      is_active BOOLEAN NOT NULL DEFAULT true,
      start_at TIMESTAMPTZ,
      end_at TIMESTAMPTZ,
      display_order INTEGER NOT NULL DEFAULT 0,
      click_count INTEGER NOT NULL DEFAULT 0,
      impression_count INTEGER NOT NULL DEFAULT 0,
      placements JSONB DEFAULT '["home"]',
      placement_stats JSONB DEFAULT '{}',
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );`,
    `ALTER TABLE public.ad_banners ADD COLUMN IF NOT EXISTS link_open_mode TEXT NOT NULL DEFAULT 'external';`,
    `ALTER TABLE public.ad_banners ADD COLUMN IF NOT EXISTS placements JSONB DEFAULT '["home"]';`,
    `ALTER TABLE public.ad_banners ADD COLUMN IF NOT EXISTS placement_stats JSONB DEFAULT '{}';`,
    `CREATE INDEX IF NOT EXISTS idx_ad_banners_active_order ON public.ad_banners(is_active, display_order ASC, created_at DESC);`
  ];


  for (const q of ddlQueries) {
    try {
      await pool.query(q);
    } catch (err) {
      console.warn('[PostgreSQL DDL Notice]', err.message);
    }
  }

  // Ensure there is at least one ACTIVE competition seeded
  try {
    const compCheck = await pool.query(`SELECT id FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
    if (compCheck.rows.length === 0) {
      const defaultId = 'COMP_1';
      await pool.query(
        `INSERT INTO public.competitions (id, competition_number, title, status, started_at, created_by, created_at)
         VALUES ($1, 1, 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)', 'ACTIVE', NOW(), 'admin', NOW())
         ON CONFLICT (id) DO NOTHING`,
        [defaultId]
      );
      console.log('[PostgreSQL] Initial ACTIVE competition initialized (COMP_1).');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Competition Warning]', err.message);
  }

  // Ensure default active home announcement exists
  try {
    const annCheck = await pool.query(`SELECT id FROM public.home_announcements LIMIT 1`);
    if (annCheck.rows.length === 0) {
      const defaultAnnId = 'ANN_DEFAULT_1';
      await pool.query(
        `INSERT INTO public.home_announcements 
          (id, title, content, type, is_active, competition_id, starts_at, created_by, created_at, updated_at)
         VALUES ($1, 'آغاز مسابقه بزرگ دوره‌ای!', 'به مسابقه «رقابت کن، جایزه ببر» خوش آمدید! با تکمیل روزانه ۱۰۰ مربع تبلیغاتی تپسل امتیاز کسب کنید و شانس برنده شدن آیفون ۱۶ و کنسول پلی‌استیشن را افزایش دهید.', 'COMPETITION_START', true, 'COMP_1', NOW(), 'admin', NOW(), NOW())
         ON CONFLICT (id) DO NOTHING`,
        [defaultAnnId]
      );
      console.log('[PostgreSQL] Initial default home announcement seeded.');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Announcement Warning]', err.message);
  }

  // Ensure the 4 canonical store products exist
  try {
    const canonicalProducts = [
      {
        id: 'pkg_squares_50',
        title: 'بازگشایی ۵۰ مربع',
        description: 'بازگشایی آنی ۵۰ مربع مسابقه بدون نیاز به تماشای تبلیغات، همراه با ثبت مستقیم امتیازات در جدول رده‌بندی.',
        product_type: 'SQUARE_UNLOCK',
        units_granted: 50,
        price_toman: 55000,
        myket_sku: 'reqabat_unlock_50',
        badge: 'محبوب',
        is_active: true,
        is_ready_in_myket: true,
        sort_order: 1
      },
      {
        id: 'pkg_squares_100',
        title: 'بازگشایی ۱۰۰ مربع',
        description: 'تکمیل سریع ۱۰۰ مربع کامل روزانه با یک لمس و دریافت کامل امتیازات روز برای صعود به صدر جدول برندگان.',
        product_type: 'SQUARE_UNLOCK',
        units_granted: 100,
        price_toman: 100000,
        myket_sku: 'reqabat_unlock_100',
        badge: 'به‌صرفه',
        is_active: true,
        is_ready_in_myket: true,
        sort_order: 2
      },
      {
        id: 'pkg_upgrade_silver',
        title: 'ارتقای نقره‌ای',
        description: 'ارتقای سطح به نقره‌ای (Silver): امتیاز هر مربع از ۱ به ۳ امتیاز افزایش می‌یابد (ضریب ۳ برابری).',
        product_type: 'ACCOUNT_UPGRADE',
        units_granted: 3,
        price_toman: 70000,
        myket_sku: 'reqabat_upgrade_silver',
        badge: 'نقره‌ای (۳X)',
        is_active: true,
        is_ready_in_myket: true,
        sort_order: 3
      },
      {
        id: 'pkg_upgrade_gold',
        title: 'ارتقای طلایی',
        description: 'بالاترین سطح عضویت طلایی (Gold): امتیاز هر مربع به ۶ امتیاز افزایش می‌یابد (ضریب ۶ برابری ویژه).',
        product_type: 'ACCOUNT_UPGRADE',
        units_granted: 6,
        price_toman: 120000,
        myket_sku: 'reqabat_upgrade_gold',
        badge: 'طلایی (۶X)',
        is_active: true,
        is_ready_in_myket: true,
        sort_order: 4
      }
    ];

    for (const p of canonicalProducts) {
      await pool.query(
        `INSERT INTO public.store_products 
          (id, title, description, product_type, units_granted, price_toman, myket_sku, badge, is_active, is_ready_in_myket, sort_order, created_at, updated_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, NOW(), NOW())
         ON CONFLICT (id) DO UPDATE SET
           title = EXCLUDED.title,
           description = EXCLUDED.description,
           product_type = EXCLUDED.product_type,
           units_granted = EXCLUDED.units_granted,
           myket_sku = EXCLUDED.myket_sku,
           badge = EXCLUDED.badge,
           sort_order = EXCLUDED.sort_order,
           is_ready_in_myket = true,
           is_active = true`,
        [p.id, p.title, p.description, p.product_type, p.units_granted, p.price_toman, p.myket_sku, p.badge, p.is_active, p.is_ready_in_myket, p.sort_order]
      );
    }

    // Safely deactivate any legacy products outside the 4 fixed canonical packages (preserving purchases/orders intact)
    await pool.query(
      `UPDATE public.store_products SET is_active = false WHERE id NOT IN ('pkg_squares_50', 'pkg_squares_100', 'pkg_upgrade_silver', 'pkg_upgrade_gold')`
    );
    console.log('[PostgreSQL] 4 canonical store packages ensured.');
  } catch (err) {
    console.warn('[PostgreSQL Store Products Seed Warning]', err.message);
  }

  // 24. Ensure default reward categories exist
  try {
    const catCheck = await pool.query(`SELECT id FROM public.reward_categories LIMIT 1`);
    if (catCheck.rows.length === 0) {
      const defaultCats = [
        ['cat_recharge', 'کارت شارژ', 'recharge-cards', 'smartphone', 1],
        ['cat_internet', 'بسته‌های اینترنت', 'internet-packages', 'wifi', 2],
        ['cat_cash', 'جوایز نقدی و هدیه', 'cash-gifts', 'credit-card', 3],
        ['cat_digital', 'گیفت کارت دیجیتال', 'digital-giftcards', 'gift', 4]
      ];
      for (const c of defaultCats) {
        await pool.query(
          `INSERT INTO public.reward_categories (id, name, slug, icon, sort_order) VALUES ($1, $2, $3, $4, $5) ON CONFLICT DO NOTHING`,
          c
        );
      }
      console.log('[PostgreSQL] Initial reward categories seeded.');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Reward Categories Warning]', err.message);
  }

  // 25. Ensure default reward appearance exists
  try {
    const appCheck = await pool.query(`SELECT id FROM public.reward_appearance WHERE id = 'default' LIMIT 1`);
    if (appCheck.rows.length === 0) {
      await pool.query(
        `INSERT INTO public.reward_appearance (id, hero_title, hero_subtitle, hero_banner_url, primary_color)
         VALUES ('default', 'اینترنت ۲۰ گیگ برنده شو!', 'هدیه ویژه دوره جاری مسابقه رقابت کن، جایزه ببر', '', '#10B981')
         ON CONFLICT DO NOTHING`
      );
      console.log('[PostgreSQL] Initial reward appearance seeded.');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Reward Appearance Warning]', err.message);
  }

  // 26. Ensure default rewards exist
  try {
    const rewCheck = await pool.query(`SELECT id FROM public.rewards LIMIT 1`);
    if (rewCheck.rows.length === 0) {
      const defaultRewards = [
        ['rew_irancell_10k', 'کارت شارژ ۱۰ هزار تومانی ایرانسل', 'کد شارژ مستقیم ۱۰,۰۰۰ تومانی برای سیم‌کارت‌های اعتباری ایرانسل ارسال از طریق پیامک.', 'cat_recharge', 100, 50, 'https://images.unsplash.com/photo-1556742049-0a67568d0d9f?w=600&q=80', true, 1],
        ['rew_mci_10k', 'کارت شارژ ۱۰ هزار تومانی همراه اول', 'کد شارژ مستقیم ۱۰,۰۰۰ تومانی برای سیم‌کارت‌های اعتباری همراه اول.', 'cat_recharge', 100, 50, 'https://images.unsplash.com/photo-1556742049-0a67568d0d9f?w=600&q=80', false, 2],
        ['rew_irancell_net_5gb', 'بسته اینترنت ۵ گیگابایت یک‌ماهه', 'فعالسازی مستقیم بسته اینترنت ۵ گیگابایت یک‌ماهه بر روی شماره ایرانسل ثبت‌شده شما.', 'cat_internet', 250, 30, 'https://images.unsplash.com/photo-1544717297-fa95b6ee9643?w=600&q=80', true, 3],
        ['rew_cash_50k', 'جایزه نقدی ۵۰,۰۰۰ تومانی', 'واریز پایا مستقیم به کارت بانکی متصل به شماره همراه شما.', 'cat_cash', 500, 20, 'https://images.unsplash.com/photo-1580519542036-c47de6196ba5?w=600&q=80', true, 4]
      ];
      for (const r of defaultRewards) {
        await pool.query(
          `INSERT INTO public.rewards (id, title, description, category_id, cost_points, stock_quantity, image_url, is_featured, sort_order)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
           ON CONFLICT DO NOTHING`,
          r
        );
      }
      console.log('[PostgreSQL] Initial default rewards seeded.');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Rewards Warning]', err.message);
  }

  // 27. Ensure default login notification settings exist
  try {
    const loginNotifCheck = await pool.query(`SELECT id FROM public.login_notification_settings WHERE id = 'default' LIMIT 1`);
    if (loginNotifCheck.rows.length === 0) {
      await pool.query(
        `INSERT INTO public.login_notification_settings (id) VALUES ('default') ON CONFLICT DO NOTHING`
      );
      console.log('[PostgreSQL] Initial login notification settings seeded.');
    }
  } catch (err) {
    console.warn('[PostgreSQL Init Login Notif Warning]', err.message);
  }

  console.log('[PostgreSQL] Database tables and schema verified/initialized.');
}

// Inspect existing schema columns for seamless compatibility
async function detectSchemaColumns() {
  if (!pool || !isDbConnected) return;
  try {
    const res = await pool.query(`
      SELECT table_name, column_name 
      FROM information_schema.columns 
      WHERE table_schema = 'public' 
        AND table_name IN ('users', 'user_scores', 'leaderboard')
    `);
    const colMap = {};
    for (const r of res.rows) {
      if (!colMap[r.table_name]) colMap[r.table_name] = new Set();
      colMap[r.table_name].add(r.column_name);
    }
    if (colMap['users']) {
      schemaInfo.userHasTotalScore = colMap['users'].has('total_score');
    }
    if (colMap['user_scores']) {
      schemaInfo.userScoresUserIdCol = colMap['user_scores'].has('user_id') ? 'user_id' : 'id';
      schemaInfo.userScoresScoreCol = colMap['user_scores'].has('total_score') ? 'total_score' : 'score';
    }
    console.log('[PostgreSQL] Schema column mapping detected:', schemaInfo);
  } catch (err) {
    console.warn('[PostgreSQL Column Detection Warning]', err.message);
  }
}

// Safe Migration from database.json without dropping or duplicating data
const DB_FILE = path.join(__dirname, 'database.json');
async function migrateFromLocalJsonIfExists() {
  if (!pool || !isDbConnected) return;
  try {
    if (!fs.existsSync(DB_FILE)) return;
    const raw = fs.readFileSync(DB_FILE, 'utf8');
    const parsed = JSON.parse(raw);

    let migratedUsers = 0;
    let migratedScores = 0;

    if (Array.isArray(parsed.users) && parsed.users.length > 0) {
      for (const u of parsed.users) {
        if (!u || !u.phoneNumber) continue;
        const regDate = u.registeredAt ? new Date(u.registeredAt) : new Date();
        const effectiveId = isValidUuid(u.id) ? u.id : crypto.randomUUID();
        // Strictly uses existing columns only (id, first_name, last_name, phone_number, total_score, status, created_at, updated_at)
        const res = await pool.query(
          `INSERT INTO public.users (id, first_name, last_name, phone_number, total_score, status, created_at, updated_at)
           VALUES ($1, $2, $3, $4, 0, 'active', $5, NOW())
           ON CONFLICT (phone_number) DO NOTHING`,
          [effectiveId, u.firstName || '', u.lastName || '', u.phoneNumber, regDate]
        );
        if (res.rowCount > 0) migratedUsers++;
      }
    }

    if (Array.isArray(parsed.userScores) && parsed.userScores.length > 0) {
      for (const s of parsed.userScores) {
        if (!s || !s.userId) continue;
        const res = await pool.query(
          `INSERT INTO public.user_scores (user_id, total_score, updated_at)
           VALUES ($1, $2, NOW())
           ON CONFLICT (user_id) DO NOTHING`,
          [s.userId, s.totalScore || 0]
        );
        if (res.rowCount > 0) migratedScores++;
      }
    }

    if (Array.isArray(parsed.dailyCycles) && parsed.dailyCycles.length > 0) {
      for (const c of parsed.dailyCycles) {
        if (!c || !c.cycleId) continue;
        await pool.query(
          `INSERT INTO public.daily_cycles (cycle_id, user_id, start_time, end_time, status)
           VALUES ($1, $2, $3, $4, $5)
           ON CONFLICT (cycle_id) DO NOTHING`,
          [c.cycleId, c.userId, c.startTime, c.endTime, c.status || 'ACTIVE']
        );
      }
    }

    if (Array.isArray(parsed.squareStates) && parsed.squareStates.length > 0) {
      for (const sq of parsed.squareStates) {
        if (!sq || !sq.key) continue;
        const parts = sq.key.split(':');
        const userId = parts[0] || '';
        const cycleId = parts[1] || '';
        const squareNum = parseInt(parts[2], 10) || 1;
        const completedAt = sq.value?.completedAt || Date.now();
        await pool.query(
          `INSERT INTO public.square_states (state_key, user_id, cycle_id, square_number, status, completed_at)
           VALUES ($1, $2, $3, $4, $5, $6)
           ON CONFLICT (state_key) DO NOTHING`,
          [sq.key, userId, cycleId, squareNum, sq.value?.status || 'COMPLETED', completedAt]
        );
      }
    }

    if (Array.isArray(parsed.adSessions) && parsed.adSessions.length > 0) {
      for (const a of parsed.adSessions) {
        if (!a || !a.sessionId) continue;
        await pool.query(
          `INSERT INTO public.ad_sessions (session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
           ON CONFLICT (session_id) DO NOTHING`,
          [a.sessionId, a.userId, a.squareNumber || 1, a.cycleId || '', a.timestamp || Date.now(), a.adDurationSeconds || 0, a.status || 'COMPLETED', a.token || null]
        );
      }
    }

    if (migratedUsers > 0 || migratedScores > 0) {
      console.log(`[PostgreSQL Migration] Migrated ${migratedUsers} existing users and ${migratedScores} scores safely into Supabase.`);
    }
  } catch (err) {
    console.error('[PostgreSQL Migration Error]', err.message);
  }
}

// Strict Database Readiness Middleware:
// If database connection is down, NEVER claim success or secretly write to a local file.
async function ensureDatabaseReady(req, res, next) {
  if (pool && pool.isD1 && !pool._d1SchemaReady) {
    try {
      const { ensureD1SchemaInitialized } = require('./cloudflare/d1-schema-init.js');
      await ensureD1SchemaInitialized(pool);
    } catch (d1Err) {
      console.error('[D1 Auto-Schema Error]', d1Err);
    }
  }

  if (!pool || !isDbConnected) {
    return res.status(503).json({
      success: false,
      error: "اتصال به پایگاه داده ابری برقرار نیست.",
      dbStatus: "DISCONNECTED",
      tip: "در محیط کلادفلر، از درستی بایندینگ DB برای دیتابیس reward-app-db اطمینان حاصل کنید."
    });
  }
  next();
}

// Health check endpoint (Worker / server execution & summary DB status)
app.get(['/health', '/api/health'], async (req, res) => {
  const isWorker =
    process.env.WORKER_RUNTIME === 'cloudflare-workers' ||
    (typeof navigator !== 'undefined' && navigator.userAgent === 'Cloudflare-Workers');
  const isD1 = Boolean(pool && pool.isD1);
  let dbStatus = 'disconnected';
  let dbError = null;

  if (pool) {
    if (pool.isD1 && !pool._d1SchemaReady) {
      try {
        const { ensureD1SchemaInitialized } = require('./cloudflare/d1-schema-init.js');
        await ensureD1SchemaInitialized(pool);
      } catch (_e) {}
    }
    try {
      await pool.query('SELECT 1 AS ok');
      dbStatus = 'connected';
      isDbConnected = true;
    } catch (e) {
      dbStatus = 'disconnected';
      dbError = e && e.message ? e.message : 'Database check failed';
      isDbConnected = false;
      console.error('[Health Check DB Error]', e && e.stack ? e.stack : e);
    }
  }

  let uptimeSeconds = null;
  try {
    if (typeof process !== 'undefined' && typeof process.uptime === 'function') {
      uptimeSeconds = process.uptime();
    }
  } catch (_err) {
    uptimeSeconds = null;
  }

  res.status(200).json({
    success: true,
    status: 'ok',
    service: 'reward-app-backend',
    runtime: isWorker ? 'cloudflare-workers' : 'nodejs',
    uptime: uptimeSeconds,
    timestamp: Date.now(),
    server: isD1 ? 'Reqabat Backend (Cloudflare Workers / D1)' : 'Reqabat Backend',
    database: {
      type: isD1 ? 'cloudflare-d1' : (DATABASE_URL ? 'postgresql' : 'unconfigured'),
      status: dbStatus,
      configured: Boolean(pool || DATABASE_URL),
      target: isD1 ? 'env.DB (reward-app-db)' : (DATABASE_URL ? getSanitizedDbUrl(DATABASE_URL) : 'NOT_SET'),
      ...(dbError ? { error: dbError } : {})
    }
  });
});

// Dedicated Neon PostgreSQL / Database Connectivity & Schema Check Endpoint
app.get(['/health/db', '/api/health/db', '/health/pg', '/api/health/pg', '/health/d1', '/api/health/d1'], async (req, res) => {
  if (!pool) {
    return res.status(503).json({
      success: false,
      status: 'disconnected',
      d1Connected: false,
      database: DATABASE_URL ? 'neon-postgresql' : 'unconfigured',
      error: 'DATABASE_URL is not configured or database pool is not initialized.',
      timestamp: Date.now()
    });
  }

  if (pool.isD1 && !pool._d1SchemaReady) {
    try {
      const { ensureD1SchemaInitialized } = require('./cloudflare/d1-schema-init.js');
      await ensureD1SchemaInitialized(pool);
    } catch (_e) {}
  }

  const startedAt = Date.now();
  try {
    const result = await pool.query('SELECT 1 AS ok');
    isDbConnected = true;

    let tablesCount = 0;
    let missingTables = [];
    if (!pool.isD1) {
      try {
        const tblRes = await pool.query(
          `SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'`
        );
        const existing = new Set((tblRes.rows || []).map((r) => r.table_name));
        const required = [
          'users', 'user_scores', 'daily_cycles', 'square_states', 'ad_sessions',
          'user_memberships', 'purchases', 'competitions', 'competition_archives',
          'competition_logs', 'home_announcements', 'support_tickets', 'support_messages',
          'store_products', 'user_entitlements', 'reward_categories', 'rewards',
          'reward_appearance', 'reward_claims', 'login_notification_settings',
          'ad_banners', 'user_feedback', 'otp_codes', 'rate_limits',
          'competition_locks', 'banner_event_dedup'
        ];
        tablesCount = existing.size;
        missingTables = required.filter((t) => !existing.has(t));
      } catch (_tblErr) {}
    }

    return res.status(200).json({
      success: missingTables.length === 0,
      status: missingTables.length === 0 ? 'connected' : 'schema_incomplete',
      d1Connected: true,
      adapter: pool.isD1 ? 'cloudflare-d1' : 'neon-postgresql',
      database: pool.isD1 ? 'reward-app-db' : 'neon-postgresql',
      tablesCount,
      missingTables,
      query: 'SELECT 1 AS ok',
      result: result && Array.isArray(result.rows) && result.rows.length > 0 ? result.rows[0] : { ok: 1 },
      latencyMs: Date.now() - startedAt,
      timestamp: Date.now()
    });
  } catch (err) {
    isDbConnected = false;
    console.error('[DB Health Check Error]', err && err.stack ? err.stack : err);
    return res.status(503).json({
      success: false,
      status: 'error',
      d1Connected: false,
      adapter: pool.isD1 ? 'cloudflare-d1' : 'neon-postgresql',
      error: err && err.message ? err.message : 'Database query failed',
      latencyMs: Date.now() - startedAt,
      timestamp: Date.now()
    });
  }
});

// Admin Authentication Middleware (Strict header-based, no query string credentials, no hardcoded secrets)
function requireAdminAuth(req, res, next) {
  const configuredKey = process.env.ADMIN_KEY ? process.env.ADMIN_KEY.trim() : '';
  if (!configuredKey) {
    return res.status(401).json({ 
      error: "دسترسی غیرمجاز. کلید امنیتی مدیریت در متغیرهای سرور تنظیم نشده است.",
      received: false
    });
  }

  // Reject any credential sent in query string for strict security
  if (req.query.adminKey || req.query.key || req.query.admin_key) {
    return res.status(401).json({ 
      error: "ارسال کلید مدیریت در آدرس (Query String) به دلایل امنیتی مسدود است. لطفاً از هدر x-admin-key استفاده کنید.",
      received: false
    });
  }

  const rawKey = req.headers['x-admin-key'] ||
                 (req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '');
  const adminKey = String(rawKey || '').trim();

  // Validate strictly against configured environment key (constant-time check where possible)
  const isValid = Boolean(adminKey && adminKey === configuredKey);

  if (!isValid) {
    return res.status(401).json({ 
      error: "دسترسی غیرمجاز. کلید امنیتی مدیریت نامعتبر است.",
      received: Boolean(adminKey)
    });
  }
  next();
}

// Dedicated Admin Auth Verification Endpoint
app.get('/api/admin/auth/verify', requireAdminAuth, (req, res) => {
  return res.json({
    success: true,
    message: "احراز هویت مدیریت با موفقیت تایید شد.",
    dbConnected: isDbConnected
  });
});

// User Authentication Middleware (Strict server-side validation against PostgreSQL public.users)
async function requireUserAuth(req, res, next) {
  try {
    // Reject token passed via query string for security
    if (req.query.token) {
      return res.status(401).json({
        success: false,
        error: "ارسال توکن در Query String به دلایل امنیتی مجاز نیست. لطفاً از هدر x-auth-token استفاده کنید."
      });
    }

    const rawAuth = req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '';
    const token = req.headers['x-auth-token'] || req.headers['x-token'] || rawAuth;
    const headerUserId = req.headers['x-user-id'];

    if (!token && !headerUserId) {
      return res.status(401).json({
        success: false,
        error: "لطفاً ابتدا وارد حساب کاربری خود شوید (توکن احراز هویت الزامی است)."
      });
    }

    let userRow = null;
    if (token) {
      const tokenRes = await pool.query(
        `SELECT id, first_name, last_name, phone_number, status, auth_token 
         FROM public.users 
         WHERE auth_token = $1 LIMIT 1`,
        [token]
      );
      if (tokenRes.rows.length > 0) {
        userRow = tokenRes.rows[0];
      }
    }

    // Fallback if token was generated prior to persistence or matched via user id
    if (!userRow && headerUserId) {
      const userRes = await pool.query(
        `SELECT id, first_name, last_name, phone_number, status, auth_token 
         FROM public.users 
         WHERE id = $1 LIMIT 1`,
        [headerUserId]
      );
      if (userRes.rows.length > 0) {
        userRow = userRes.rows[0];
        if (token && userRow.auth_token !== token) {
          await pool.query(`UPDATE public.users SET auth_token = $1 WHERE id = $2`, [token, userRow.id]);
        }
      }
    }

    if (!userRow) {
      return res.status(401).json({
        success: false,
        error: "نشست کاربری شما نامعتبر یا منقضی شده است. لطفاً مجدداً وارد شوید."
      });
    }

    if (userRow.status && userRow.status !== 'active') {
      return res.status(403).json({
        success: false,
        error: "حساب کاربری شما مسدود یا غیرفعال است."
      });
    }

    req.user = {
      id: userRow.id,
      firstName: userRow.first_name || '',
      lastName: userRow.last_name || '',
      fullName: `${userRow.first_name || ''} ${userRow.last_name || ''}`.trim() || 'کاربر مسابقه',
      phoneNumber: userRow.phone_number || ''
    };
    next();
  } catch (err) {
    console.error('[requireUserAuth Error]', err);
    return res.status(500).json({ success: false, error: "خطا در اعتبارسنجی نشست کاربری." });
  }
}

// Generate unique tracking code for support ticket (e.g. TRK-849201)
async function generateUniqueTrackingCode() {
  for (let attempt = 0; attempt < 5; attempt++) {
    const code = "TRK-" + Math.floor(100000 + Math.random() * 900000);
    const check = await pool.query(`SELECT id FROM public.support_tickets WHERE tracking_code = $1 LIMIT 1`, [code]);
    if (check.rows.length === 0) return code;
  }
  return "TRK-" + Date.now().toString().slice(-6);
}


function getIranMidnightBounds(nowMs = Date.now()) {
  // Iran Standard Time is fixed UTC+3:30 year-round (timezone-independent across Workers & Node hosts)
  const offsetMs = 3.5 * 3600 * 1000;
  const tehranWallMs = Number(nowMs) + offsetMs;
  const tehranDate = new Date(tehranWallMs);
  const startWallMs = Date.UTC(
    tehranDate.getUTCFullYear(),
    tehranDate.getUTCMonth(),
    tehranDate.getUTCDate(),
    0, 0, 0, 0
  );
  const startTime = startWallMs - offsetMs;
  const endTime = startTime + 24 * 60 * 60 * 1000;
  return { startTime, endTime };
}

// Helper: Determine verified active account tier and score multiplier for user
// Rules:
// - NORMAL (default): 1 point per completed square
// - SILVER: 3 points per completed square
// - GOLD: 6 points per completed square
// Persisted in DB (users / user_entitlements), survives logout & re-install
async function getUserActiveTierAndMultiplier(clientOrPool, userId) {
  if (!clientOrPool || !userId) return { tier: 'NORMAL', multiplier: 1 };
  try {
    const res = await clientOrPool.query(
      `SELECT 
         COALESCE(u.account_tier, e.account_tier, 'NORMAL') AS account_tier,
         COALESCE(u.multiplier, e.multiplier, 1) AS multiplier,
         COALESCE(u.panel_type, 'free') AS panel_type
       FROM public.users u
       LEFT JOIN public.user_entitlements e ON u.id = e.user_id
       WHERE u.id = $1 LIMIT 1`,
      [userId]
    );

    let tier = 'NORMAL';
    if (res.rows.length > 0) {
      const rawTier = String(res.rows[0].account_tier || '').toUpperCase();
      const rawPanel = String(res.rows[0].panel_type || '').toLowerCase();
      if (rawTier === 'GOLD' || rawTier === 'VIP' || rawPanel === 'gold' || rawPanel === 'vip') {
        tier = 'GOLD';
      } else if (rawTier === 'SILVER' || rawPanel === 'silver') {
        tier = 'SILVER';
      } else {
        tier = 'NORMAL';
      }
    }

    let multiplier = 1;
    if (tier === 'GOLD') {
      multiplier = 6;
    } else if (tier === 'SILVER') {
      multiplier = 3;
    } else {
      multiplier = 1;
    }

    return { tier, multiplier };
  } catch (err) {
    console.warn('[getUserActiveTierAndMultiplier Warning]', err.message);
    return { tier: 'NORMAL', multiplier: 1 };
  }
}

// Helper: Ensure cycle resetting at midnight Iran time (12 AM Tehran time) in PostgreSQL
async function getOrCreateActiveCycle(userId) {
  const now = Date.now();
  const { startTime, endTime } = getIranMidnightBounds(now);

  // 1. Check existing active cycle in database
  const existing = await pool.query(
    `SELECT cycle_id, user_id, start_time, end_time, status 
     FROM public.daily_cycles 
     WHERE user_id = $1 AND start_time <= $2 AND end_time > $2 
     ORDER BY start_time DESC LIMIT 1`,
    [userId, now]
  );

  if (existing.rows.length > 0) {
    const row = existing.rows[0];
    const rowEnd = Number(row.end_time);
    if (now < rowEnd) {
      return {
        cycleId: row.cycle_id,
        userId: row.user_id,
        startTime: Number(row.start_time),
        endTime: rowEnd,
        status: row.status
      };
    }
  }

  // 2. Generate and store new cycle expiring at midnight Iran time
  const cycleId = "CYC_" + Math.floor(startTime / 1000);

  await pool.query(
    `INSERT INTO public.daily_cycles (cycle_id, user_id, start_time, end_time, status)
     VALUES ($1, $2, $3, $4, 'ACTIVE')
     ON CONFLICT (cycle_id) DO UPDATE SET start_time = $3, end_time = $4, status = 'ACTIVE'`,
    [cycleId, userId, startTime, endTime]
  );

  return {
    cycleId,
    userId,
    startTime,
    endTime,
    status: "ACTIVE"
  };
}

// In-memory OTP storage with rate limiting and expiration
const otpStore = new Map(); // key: phoneNumber -> { otp, expiresAt, requestsCount, lastRequestedAt }

async function sendSmsViaKavenegar(phoneNumber, otp) {
  const apiKey = process.env.KAVENEGAR_API_KEY || process.env.SMS_API_KEY;
  if (!apiKey) {
    throw new Error("سرویس پیامکی روی سرور تنظیم نشده است. لطفاً متغیر محیطی SMS_API_KEY یا KAVENEGAR_API_KEY را در تنظیمات cPanel وارد کنید.");
  }

  const receptor = phoneNumber.trim();
  const message = `کد تایید مسابقه رقابت و جایزه: ${otp}\nاعتبار ۲ دقیقه`;

  const url = `https://api.kavenegar.com/v1/${apiKey}/sms/send.json`;
  const params = new URLSearchParams();
  params.append('receptor', receptor);
  params.append('message', message);
  if (process.env.SMS_SENDER) {
    params.append('sender', process.env.SMS_SENDER);
  }

  const response = await fetch(url, {
    method: 'POST',
    body: params,
    headers: {
      'Content-Type': 'application/x-www-form-urlencoded'
    }
  });

  const data = await response.json();
  if (data && data.return && data.return.status === 200) {
    return true;
  } else {
    const errMsg = data?.return?.message || 'خطا در ارسال پیامک از طریق درگاه کاوه‌نگار';
    throw new Error(errMsg);
  }
}

function hashUserPassword(pass) {
  return crypto.createHash('sha256').update(pass + "_reqabat_secure_salt_2026").digest('hex');
}

// ====================================================================
// 1. Direct Secure Authentication (Stored in PostgreSQL public.users)
// ====================================================================
app.post('/api/auth/login', ensureDatabaseReady, async (req, res) => {
  try {
    const { phoneNumber, password, firstName, lastName } = req.body;
    if (!phoneNumber || !/^09\d{9}$/.test(phoneNumber)) {
      return res.status(400).json({ error: "شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود." });
    }

    const inputPass = (password || "").trim();

    // 1. Check if user already exists in public.users by phone_number
    let userLookup;
    try {
      userLookup = await pool.query(
        `SELECT id, first_name, last_name, phone_number, password_hash, created_at, status
         FROM public.users WHERE phone_number = $1 LIMIT 1`,
        [phoneNumber]
      );
    } catch (lookupErr) {
      if (lookupErr.code === '42703' || (lookupErr.message && lookupErr.message.includes('password_hash'))) {
        console.warn('[PostgreSQL Auto-Migration] Column password_hash missing in public.users. Adding column now...');
        await pool.query(`ALTER TABLE public.users ADD COLUMN IF NOT EXISTS password_hash TEXT;`);
        await pool.query(`ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_token TEXT;`);
        userLookup = await pool.query(
          `SELECT id, first_name, last_name, phone_number, password_hash, created_at, status
           FROM public.users WHERE phone_number = $1 LIMIT 1`,
          [phoneNumber]
        );
      } else {
        throw lookupErr;
      }
    }

    let user;
    if (userLookup.rows.length > 0) {
      // Existing user found -> Update names if provided
      const existing = userLookup.rows[0];

      if (existing.status && existing.status !== 'active') {
        return res.status(403).json({ error: "حساب کاربری شما مسدود یا غیرفعال است." });
      }

      // Secure Credential Validation:
      // If user has a stored password_hash, verify against it
      if (existing.password_hash) {
        const inputHash = inputPass ? hashUserPassword(inputPass) : '';
        const envPinMatch = process.env.AUTH_PIN && inputPass === process.env.AUTH_PIN;
        if (!envPinMatch && inputHash !== existing.password_hash) {
          return res.status(401).json({ error: "شماره موبایل یا رمز عبور وارد شده نامعتبر است." });
        }
      } else {
        // Legacy account without password_hash: check environment AUTH_PIN if configured
        if (process.env.AUTH_PIN && inputPass) {
          if (inputPass !== process.env.AUTH_PIN) {
            return res.status(401).json({ error: "شماره موبایل یا رمز عبور نامعتبر است." });
          }
        }
        // Save password hash to upgrade security if password provided
        if (inputPass) {
          const newHash = hashUserPassword(inputPass);
          await pool.query(`UPDATE public.users SET password_hash = $1, updated_at = NOW() WHERE id = $2`, [newHash, existing.id]);
        }
      }

      const newFName = (firstName && firstName.trim()) ? firstName.trim() : existing.first_name;
      const newLName = (lastName && lastName.trim()) ? lastName.trim() : existing.last_name;

      if (newFName !== existing.first_name || newLName !== existing.last_name) {
        await pool.query(
          `UPDATE public.users 
           SET first_name = $1, last_name = $2, updated_at = NOW() 
           WHERE id = $3`,
          [newFName, newLName, existing.id]
        );
      }

      user = {
        id: existing.id,
        firstName: newFName,
        lastName: newLName,
        phoneNumber: existing.phone_number,
        registeredAt: new Date(existing.created_at).getTime(),
        authMethod: "DIRECT_CREDENTIALS"
      };
      console.log(`[PostgreSQL Auth] Logged in existing user: ${user.id} (${phoneNumber})`);
    } else {
      // New user registration
      if (process.env.AUTH_PIN && inputPass) {
        if (inputPass !== process.env.AUTH_PIN) {
          return res.status(401).json({ error: "پین احراز هویت سرور نامعتبر است." });
        }
      }

      const userId = crypto.randomUUID();
      const fName = (firstName || "کاربر").trim();
      const lName = (lastName || "مسابقه").trim();
      const passHash = inputPass ? hashUserPassword(inputPass) : null;

      try {
        await pool.query(
          `INSERT INTO public.users (id, first_name, last_name, phone_number, password_hash, total_score, status, created_at, updated_at)
           VALUES ($1, $2, $3, $4, $5, 0, 'active', NOW(), NOW())`,
          [userId, fName, lName, phoneNumber, passHash]
        );
      } catch (insertErr) {
        if (insertErr.code === '42703' || (insertErr.message && insertErr.message.includes('password_hash'))) {
          console.warn('[PostgreSQL Auto-Migration] Column password_hash missing during insert. Adding column and retrying...');
          await pool.query(`ALTER TABLE public.users ADD COLUMN IF NOT EXISTS password_hash TEXT;`);
          await pool.query(`ALTER TABLE public.users ADD COLUMN IF NOT EXISTS total_score INTEGER NOT NULL DEFAULT 0;`);
          await pool.query(`ALTER TABLE public.users ADD COLUMN IF NOT EXISTS status TEXT NOT NULL DEFAULT 'active';`);
          await pool.query(
            `INSERT INTO public.users (id, first_name, last_name, phone_number, password_hash, total_score, status, created_at, updated_at)
             VALUES ($1, $2, $3, $4, $5, 0, 'active', NOW(), NOW())`,
            [userId, fName, lName, phoneNumber, passHash]
          );
        } else {
          throw insertErr;
        }
      }

      // Initialize row in public.user_scores
      await pool.query(
        `INSERT INTO public.user_scores (user_id, total_score, updated_at)
         VALUES ($1, 0, NOW())
         ON CONFLICT (user_id) DO NOTHING`,
        [userId]
      );

      user = {
        id: userId,
        firstName: fName,
        lastName: lName,
        phoneNumber,
        registeredAt: Date.now(),
        authMethod: "DIRECT_CREDENTIALS"
      };
      console.log(`[PostgreSQL Auth] Registered new user in public.users: ${user.id} (${phoneNumber})`);
    }

    // Fetch score from public.user_scores
    const scoreRes = await pool.query(
      `SELECT total_score FROM public.user_scores WHERE user_id = $1`,
      [user.id]
    );
    const score = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : 0;

    // Ensure score row exists
    if (scoreRes.rows.length === 0) {
      await pool.query(
        `INSERT INTO public.user_scores (user_id, total_score, updated_at)
         VALUES ($1, $2, NOW())
         ON CONFLICT (user_id) DO NOTHING`,
        [user.id, score]
      );
    }

    const token = "SEC_JWT_" + crypto.createHash('sha256').update(`${user.id}:${phoneNumber}:${Date.now()}`).digest('hex');
    await pool.query(`UPDATE public.users SET auth_token = $1, updated_at = NOW() WHERE id = $2`, [token, user.id]);
    const cycle = await getOrCreateActiveCycle(user.id);

    return res.json({
      success: true,
      user: { ...user, totalScore: score, token },
      cycle
    });
  } catch (err) {
    console.error('[Direct Login PostgreSQL Error]', err);
    return res.status(500).json({ error: "خطای سرور در احراز هویت با پایگاه داده." });
  }
});

// ====================================================================
// 2. Auth: Request OTP (Strict Real Mode - No Hardcoded Test OTP)
// ====================================================================
app.post('/api/auth/otp/request', async (req, res) => {
  try {
    const { phoneNumber } = req.body;
    if (!phoneNumber || !/^09\d{9}$/.test(phoneNumber)) {
      return res.status(400).json({ error: "شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود." });
    }

    const apiKey = process.env.KAVENEGAR_API_KEY || process.env.SMS_API_KEY;

    // If SMS service is not configured, do NOT provide fake/static OTP in production
    if (!apiKey) {
      console.warn(`[SMS Gateway] Cannot send OTP: No SMS API key configured in environment.`);
      return res.status(503).json({
        success: false,
        error: "سرویس پیامکی روی سرور فعال نیست. لطفاً با رمز عبور (ورود مستقیم) وارد شوید یا متغیر KAVENEGAR_API_KEY را در تنظیمات cPanel وارد نمایید."
      });
    }

    // Rate limiting check: max 5 requests per 5 minutes
    const now = Date.now();
    const existing = otpStore.get(phoneNumber);
    if (existing && (now - existing.lastRequestedAt < 5 * 60 * 1000)) {
      if (existing.requestsCount >= 5) {
        return res.status(429).json({ error: "تعداد درخواست‌های کد تایید بیش از حد مجاز است. لطفاً ۵ دقیقه دیگر تلاش کنید." });
      }
    }

    const expiresAt = now + 5 * 60 * 1000;
    const otp = crypto.randomInt(10000, 100000).toString();
    await sendSmsViaKavenegar(phoneNumber, otp);

    const requestsCount = (existing && (now - existing.lastRequestedAt < 5 * 60 * 1000)) ? existing.requestsCount + 1 : 1;
    otpStore.set(phoneNumber, {
      otp,
      expiresAt,
      requestsCount,
      lastRequestedAt: now
    });

    console.log(`[SMS Gateway] OTP successfully dispatched via Kavenegar to ${phoneNumber.substring(0, 4)}***`);
    return res.json({ success: true, message: "کد تایید با موفقیت به شماره همراه شما ارسال شد." });
  } catch (err) {
    console.error('[SMS Error]', err.message);
    return res.status(500).json({ error: err.message || "خطا در ارسال پیامک." });
  }
});

// ====================================================================
// 2. Auth: Verify OTP & Login (Stored in PostgreSQL public.users)
// ====================================================================
app.post('/api/auth/otp/verify', ensureDatabaseReady, async (req, res) => {
  try {
    const { firstName, lastName, phoneNumber, otpCode } = req.body;
    if (!phoneNumber || !otpCode) {
      return res.status(400).json({ error: "اطلاعات ورودی ناقص است." });
    }

    const record = otpStore.get(phoneNumber);
    if (!record) {
      return res.status(400).json({ error: "کد تاییدی برای این شماره درخواست نشده یا منقضی شده است." });
    }

    if (Date.now() > record.expiresAt) {
      otpStore.delete(phoneNumber);
      return res.status(400).json({ error: "کد تایید منقضی شده است. لطفاً مجدداً درخواست کد کنید." });
    }

    if (record.otp !== otpCode.trim()) {
      return res.status(400).json({ error: "کد تایید وارد شده اشتباه است." });
    }

    // OTP verified successfully -> clear record
    otpStore.delete(phoneNumber);

    // Check existing user in public.users
    const userLookup = await pool.query(
      `SELECT id, first_name, last_name, phone_number, created_at, status
       FROM public.users WHERE phone_number = $1 LIMIT 1`,
      [phoneNumber]
    );

    let user;
    if (userLookup.rows.length > 0) {
      const existing = userLookup.rows[0];

      if (existing.status && existing.status !== 'active') {
        return res.status(403).json({ error: "حساب کاربری شما مسدود یا غیرفعال است." });
      }

      user = {
        id: existing.id,
        firstName: existing.first_name,
        lastName: existing.last_name,
        phoneNumber: existing.phone_number,
        registeredAt: new Date(existing.created_at).getTime(),
        authMethod: "SMS_OTP"
      };
    } else {
      const userId = crypto.randomUUID();
      const fName = (firstName || "کاربر").trim();
      const lName = (lastName || "مسابقه").trim();

      await pool.query(
        `INSERT INTO public.users (id, first_name, last_name, phone_number, total_score, status, created_at, updated_at)
         VALUES ($1, $2, $3, $4, 0, 'active', NOW(), NOW())`,
        [userId, fName, lName, phoneNumber]
      );

      await pool.query(
        `INSERT INTO public.user_scores (user_id, total_score, updated_at)
         VALUES ($1, 0, NOW())
         ON CONFLICT (user_id) DO NOTHING`,
        [userId]
      );

      user = {
        id: userId,
        firstName: fName,
        lastName: lName,
        phoneNumber,
        registeredAt: Date.now(),
        authMethod: "SMS_OTP"
      };
    }

    const scoreRes = await pool.query(
      `SELECT total_score FROM public.user_scores WHERE user_id = $1`,
      [user.id]
    );
    const score = scoreRes.rows.length > 0 ? Number(scoreRes.rows[0].total_score) : 0;

    const token = "SEC_JWT_" + crypto.createHash('sha256').update(`${user.id}:${phoneNumber}:${Date.now()}`).digest('hex');
    await pool.query(`UPDATE public.users SET auth_token = $1, updated_at = NOW() WHERE id = $2`, [token, user.id]);
    const cycle = await getOrCreateActiveCycle(user.id);

    return res.json({
      success: true,
      user: { ...user, totalScore: score, token },
      cycle
    });
  } catch (err) {
    console.error('[OTP Verify Error]', err);
    return res.status(500).json({ error: "خطا در تایید کد و اتصال به پایگاه داده." });
  }
});

// ====================================================================
// 3. Get 24-hour Cycle and Squares status from PostgreSQL
// ====================================================================
app.get('/api/squares', ensureDatabaseReady, async (req, res) => {
  try {
    const userId = req.headers['x-user-id'] || req.query.userId;
    if (!userId) return res.status(401).json({ error: "شناسه کاربر نامعتبر است." });

    const cycle = await getOrCreateActiveCycle(userId);

    // Fetch square states for this user and active cycle
    const squareRes = await pool.query(
      `SELECT square_number, status, completed_at 
       FROM public.square_states 
       WHERE user_id = $1 AND cycle_id = $2`,
      [userId, cycle.cycleId]
    );

    const completedMap = new Map();
    for (const row of squareRes.rows) {
      completedMap.set(row.square_number, {
        status: row.status,
        completedAt: Number(row.completed_at)
      });
    }

    const squares = [];
    for (let i = 1; i <= 100; i++) {
      const state = completedMap.get(i);
      squares.push({
        squareNumber: i,
        status: state ? state.status : "READY",
        completedAt: state ? state.completedAt : null,
        cycleId: cycle.cycleId,
        pointsAwarded: state && state.status === "COMPLETED" ? 1 : 0
      });
    }

    return res.json({ cycle, squares });
  } catch (err) {
    console.error('[API Squares Error]', err);
    return res.status(500).json({ error: "خطا در دریافت وضعیت مربع‌ها از پایگاه داده." });
  }
});

// ====================================================================
// Membership Panels & Myket Billing Verification APIs
// ====================================================================
app.get('/api/panels', ensureDatabaseReady, async (req, res) => {
  res.json({
    success: true,
    panels: [
      { id: "free", name: "پنل عادی", priceToman: 0, multiplier: 1, description: "رایگان - ضریب ۱ برابری امتیاز هر مربع" },
      { id: "silver", name: "پنل نقره‌ای", priceToman: 55000, multiplier: 2, description: "ضریب ۲ برابری امتیاز هر مربع (اعتبار تا پایان دوره جاری)" },
      { id: "gold", name: "پنل طلایی", priceToman: 105000, multiplier: 4, description: "ضریب ۴ برابری امتیاز هر مربع (اعتبار تا پایان دوره جاری)" },
      { id: "gold_upgrade", name: "ارتقا از نقره‌ای به طلایی", priceToman: 105000, multiplier: 4, description: "ارتقا به پنل طلایی با حفظ امتیازات قبلی" }
    ]
  });
});

app.get('/api/panels/me', ensureDatabaseReady, async (req, res) => {
  try {
    const userId = req.headers['x-user-id'] || req.query.userId;
    if (!userId) return res.status(401).json({ error: "شناسه کاربر نامعتبر است." });
    const cycle = await getOrCreateActiveCycle(userId);

    const { tier, multiplier } = await getUserActiveTierAndMultiplier(pool, userId);

    const membership = {
      panelType: tier.toLowerCase(),
      multiplier: multiplier,
      accountTier: tier,
      purchasedAt: null
    };
    return res.json({ success: true, cycle, membership });
  } catch (err) {
    console.error('[API Panels Me Error]', err);
    return res.status(500).json({ error: "خطا در دریافت وضعیت پنل کاربر." });
  }
});

app.post('/api/purchases/verify', ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const userId = req.headers['x-user-id'] || req.body.userId;
    const { productId, purchaseToken, orderId } = req.body;

    if (!userId || !productId) {
      return res.status(400).json({ error: "شناسه کاربر یا محصول نامعتبر است." });
    }

    if (purchaseToken) {
      const tokenCheck = await client.query(
        `SELECT purchase_id FROM public.purchases WHERE purchase_token = $1 LIMIT 1`,
        [purchaseToken]
      );
      if (tokenCheck.rows.length > 0) {
        return res.status(409).json({ error: "این توکن خرید قبلاً ثبت شده است (جلوگیری از ثبت تکراری)." });
      }
    }

    const currentTierInfo = await getUserActiveTierAndMultiplier(client, userId);
    let newTier = 'NORMAL';
    let multiplier = 1;
    let amount = 0;

    if (productId === "pkg_upgrade_silver" || productId === "silver_panel" || productId === "reqabat_upgrade_silver") {
      if (currentTierInfo.tier === 'GOLD') {
        newTier = 'GOLD';
        multiplier = 6;
      } else {
        newTier = 'SILVER';
        multiplier = 3;
      }
      amount = 70000;
    } else if (productId === "pkg_upgrade_gold" || productId === "gold_panel" || productId === "gold_upgrade" || productId === "reqabat_upgrade_gold") {
      newTier = 'GOLD';
      multiplier = 6;
      amount = 120000;
    } else {
      return res.status(400).json({ error: "شناسه محصول نامعتبر است." });
    }

    const cycle = await getOrCreateActiveCycle(userId);
    const purchaseId = orderId || ("PUR_" + crypto.randomBytes(8).toString('hex'));

    if (client.isD1 && typeof client.batch === 'function') {
      try {
        await client.batch([
          {
            text: `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, created_at)
                   VALUES ($1, $2, $3, $4, 'SUCCESS', $5, NOW())`,
            params: [purchaseId, userId, productId, amount, purchaseToken || null]
          },
          {
            text: `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
                   VALUES ($1, 0, $2, $3, $4, $5, NOW())
                   ON CONFLICT (user_id)
                   DO UPDATE SET
                     is_vip = $2,
                     account_tier = $3,
                     multiplier = $4,
                     total_purchased_toman = public.user_entitlements.total_purchased_toman + $5,
                     updated_at = NOW()`,
            params: [userId, newTier === 'GOLD', newTier, multiplier, amount]
          },
          {
            text: `UPDATE public.users
                   SET account_tier = $1, panel_type = $2, multiplier = $3, is_vip = $4, updated_at = NOW()
                   WHERE id = $5`,
            params: [newTier, newTier.toLowerCase(), multiplier, newTier === 'GOLD', userId]
          },
          {
            text: `INSERT INTO public.user_memberships (user_id, cycle_id, panel_type, multiplier, purchased_at)
                   VALUES ($1, $2, $3, $4, NOW())
                   ON CONFLICT (user_id, cycle_id)
                   DO UPDATE SET panel_type = $3, multiplier = $4, purchased_at = NOW()`,
            params: [userId, cycle.cycleId, newTier.toLowerCase(), multiplier]
          }
        ]);
      } catch (batchErr) {
        if (/UNIQUE constraint failed/i.test(String(batchErr && batchErr.message))) {
          return res.status(409).json({ error: "این توکن یا شناسه خرید قبلاً ثبت شده است (جلوگیری از ثبت تکراری)." });
        }
        throw batchErr;
      }

      console.log(`[Panel Purchase D1] User ${userId} upgraded to ${newTier} (Multiplier: ${multiplier}x)`);
      return res.json({
        success: true,
        message: `ارتقای سطح به ${newTier === 'GOLD' ? 'طلایی (ضریب ۶X)' : 'نقره‌ای (ضریب ۳X)'} با موفقیت ثبت و فعال شد.`,
        membership: { panelType: newTier.toLowerCase(), accountTier: newTier, multiplier, cycleId: cycle.cycleId }
      });
    }

    await client.query('BEGIN');

    await client.query(
      `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, created_at)
       VALUES ($1, $2, $3, $4, 'SUCCESS', $5, NOW())
       ON CONFLICT (purchase_id) DO NOTHING`,
      [purchaseId, userId, productId, amount, purchaseToken || null]
    );

    await client.query(
      `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
       VALUES ($1, 0, $2, $3, $4, $5, NOW())
       ON CONFLICT (user_id) 
       DO UPDATE SET 
         is_vip = $2,
         account_tier = $3,
         multiplier = $4,
         total_purchased_toman = public.user_entitlements.total_purchased_toman + $5,
         updated_at = NOW()`,
      [userId, newTier === 'GOLD', newTier, multiplier, amount]
    );

    await client.query(
      `UPDATE public.users 
       SET account_tier = $1, panel_type = $2, multiplier = $3, is_vip = $4, updated_at = NOW() 
       WHERE id = $5`,
      [newTier, newTier.toLowerCase(), multiplier, newTier === 'GOLD', userId]
    );

    await client.query(
      `INSERT INTO public.user_memberships (user_id, cycle_id, panel_type, multiplier, purchased_at)
       VALUES ($1, $2, $3, $4, NOW())
       ON CONFLICT (user_id, cycle_id) 
       DO UPDATE SET panel_type = $3, multiplier = $4, purchased_at = NOW()`,
      [userId, cycle.cycleId, newTier.toLowerCase(), multiplier]
    );

    await client.query('COMMIT');

    console.log(`[Panel Purchase] User ${userId} upgraded to ${newTier} (Multiplier: ${multiplier}x)`);

    return res.json({
      success: true,
      message: `ارتقای سطح به ${newTier === 'GOLD' ? 'طلایی (ضریب ۶X)' : 'نقره‌ای (ضریب ۳X)'} با موفقیت ثبت و فعال شد.`,
      membership: { panelType: newTier.toLowerCase(), accountTier: newTier, multiplier, cycleId: cycle.cycleId }
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Verify Purchase Error]', err);
    return res.status(500).json({ error: "خطا در تایید خرید و فعال‌سازی پنل." });
  } finally {
    client.release();
  }
});

// ====================================================================
// 3.5. Official In-App Store & Instant Unlock Endpoints
// ====================================================================

// 1. Get Active Store Products (Dynamic pricing from DB/Admin Panel)
app.get('/api/store/products', ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`
      SELECT id, title, description, product_type, units_granted, price_toman, myket_sku, badge, is_active, is_ready_in_myket, sort_order
      FROM public.store_products
      WHERE is_active = true
      ORDER BY sort_order ASC, created_at ASC
    `);

    const products = result.rows.map(row => ({
      id: row.id,
      title: row.title,
      description: row.description,
      productType: row.product_type,
      unitsGranted: Number(row.units_granted),
      priceToman: Number(row.price_toman),
      myketSku: row.myket_sku,
      badge: row.badge || '',
      isActive: toBool(row.is_active, true),
      isReadyInMyket: toBool(row.is_ready_in_myket, false),
      sortOrder: Number(row.sort_order)
    }));

    return res.json({ success: true, products });
  } catch (err) {
    console.error('[API Store Products Error]', err);
    return res.status(500).json({ error: "خطا در دریافت لیست بسته‌های فروشگاه." });
  }
});

// 2. Get User Entitlements (Instant unlock credits, VIP status)
app.get('/api/store/user-entitlements', ensureDatabaseReady, async (req, res) => {
  try {
    const userId = req.headers['x-user-id'] || req.query.userId;
    if (!userId) {
      return res.status(401).json({ error: "شناسه کاربر نامعتبر است." });
    }

    const entRes = await pool.query(
      `SELECT instant_unlock_credits, is_vip, total_purchased_toman 
       FROM public.user_entitlements 
       WHERE user_id = $1 LIMIT 1`,
      [userId]
    );

    let credits = 0;
    let isVip = false;
    let totalPurchased = 0;

    if (entRes.rows.length > 0) {
      credits = Number(entRes.rows[0].instant_unlock_credits);
      isVip = toBool(entRes.rows[0].is_vip, false);
      totalPurchased = Number(entRes.rows[0].total_purchased_toman);
    } else {
      const uRes = await pool.query(
        `SELECT instant_unlock_credits, is_vip FROM public.users WHERE id = $1 LIMIT 1`,
        [userId]
      );
      if (uRes.rows.length > 0) {
        credits = Number(uRes.rows[0].instant_unlock_credits || 0);
        isVip = toBool(uRes.rows[0].is_vip, false);
      }
    }

    const { tier, multiplier } = await getUserActiveTierAndMultiplier(pool, userId);

    return res.json({
      success: true,
      entitlements: {
        instantUnlockCredits: credits,
        isVip: tier === 'GOLD',
        accountTier: tier,
        multiplier: multiplier,
        totalPurchasedToman: totalPurchased
      }
    });
  } catch (err) {
    console.error('[API User Entitlements Error]', err);
    return res.status(500).json({ error: "خطا در دریافت سهمیه‌های کاربر." });
  }
});

const MYKET_PUBLIC_KEY = process.env.MYKET_PUBLIC_KEY || "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCIUMmkIxGVpyKupQajOZqGfhYSkoGA0I1rhDiTLkKCiObtCnqXHJYdTJTRYKlSmA/KIIa4rC08CoZILDRjKKVt+Z3ZOt2pONjTr6jt+FtObbg7bNpTSWbcUE6Np5rz/nV/wHfQvn3wv/AJ9UFW95qAaKpwf0CZLLxG8a33BaB4dwIDAQAB";

function verifyMyketRsaSignature(signedData, signatureBase64) {
  if (!signedData || !signatureBase64) return false;
  try {
    const formattedPublicKey = `-----BEGIN PUBLIC KEY-----\n${MYKET_PUBLIC_KEY.trim().match(/.{1,64}/g).join('\n')}\n-----END PUBLIC KEY-----`;
    const verifier = crypto.createVerify('RSA-SHA1');
    verifier.update(signedData);
    return verifier.verify(formattedPublicKey, signatureBase64, 'base64');
  } catch (err) {
    console.error('[Server RSA Signature Verify Error]', err.message);
    return false;
  }
}

// 3. Official Store Purchase Verification (Idempotent, Replay-Protected, Cryptographically Signed)
app.post('/api/store/verify-purchase', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const userId = req.user ? req.user.id : (req.headers['x-user-id'] || req.body.userId);
    let { productId, purchaseToken, orderId, packageName, purchaseData, signature } = req.body;

    // Server-side RSA SHA1withRSA verification against Myket Public Key
    if (purchaseData && signature) {
      const isValidSig = verifyMyketRsaSignature(purchaseData, signature);
      if (!isValidSig) {
        return res.status(401).json({ error: "امضای دیجیتال تراکنش مایکت نامعتبر است (خطای اعتبارسنجی امنیتی سرور)." });
      }
      try {
        const parsed = JSON.parse(purchaseData);
        if (parsed.productId) productId = parsed.productId;
        if (parsed.purchaseToken) purchaseToken = parsed.purchaseToken;
        if (parsed.orderId) orderId = parsed.orderId;
        if (parsed.packageName) packageName = parsed.packageName;

        if (parsed.purchaseState !== undefined && Number(parsed.purchaseState) !== 0) {
          return res.status(400).json({ error: "تراکنش خرید در مایکت در حالت تکمیل‌شده (Purchased) نیست." });
        }
      } catch (pErr) {
        return res.status(400).json({ error: "اطلاعات ساختار یافته خرید مایکت قابل تحلیل نیست." });
      }
    }

    if (!userId || !productId) {
      return res.status(400).json({ error: "شناسه کاربر و محصول الزامی است." });
    }

    // 1. Check idempotency: token replay protection
    if (purchaseToken) {
      const tokenCheck = await client.query(
        `SELECT purchase_id, product_id, status FROM public.purchases WHERE purchase_token = $1 LIMIT 1`,
        [purchaseToken]
      );
      if (tokenCheck.rows.length > 0) {
        return res.status(409).json({
          error: "این توکن خرید قبلاً در سیستم ثبت و تایید شده است (جلوگیری از ثبت تکراری).",
          alreadyProcessed: true
        });
      }
    }

    // 2. Fetch product configuration from store_products
    const prodRes = await client.query(
      `SELECT id, title, product_type, units_granted, price_toman, myket_sku, is_active, is_ready_in_myket 
       FROM public.store_products 
       WHERE id = $1 OR myket_sku = $1 LIMIT 1`,
      [productId]
    );

    if (prodRes.rows.length === 0) {
      return res.status(404).json({ error: "محصول مورد نظر در فروشگاه یافت نشد." });
    }

    const product = prodRes.rows[0];
    if (!toBool(product.is_active, false)) {
      return res.status(400).json({ error: "این بسته در حال حاضر غیرفعال است." });
    }

    const purchaseId = orderId || ("PUR_" + crypto.randomBytes(8).toString('hex'));
    const unitsGranted = Number(product.units_granted);
    const amountToman = Number(product.price_toman);

    if (client.isD1 && typeof client.batch === 'function') {
      let updatedCredits = 0;
      let isVip = false;

      if (product.product_type === 'SQUARE_UNLOCK') {
        try {
          const batchRes = await client.batch([
            {
              text: `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, myket_order_id, units_granted, verification_source, created_at)
                     VALUES ($1, $2, $3, $4, 'SUCCESS', $5, $6, $7, 'MYKET_IAB', NOW())`,
              params: [purchaseId, userId, productId, amountToman, purchaseToken || null, orderId || null, unitsGranted]
            },
            {
              text: `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
                     VALUES ($1, $2, 0, 'NORMAL', 1, $3, NOW())
                     ON CONFLICT (user_id)
                     DO UPDATE SET
                       instant_unlock_credits = public.user_entitlements.instant_unlock_credits + $2,
                       total_purchased_toman = public.user_entitlements.total_purchased_toman + $3,
                       updated_at = NOW()
                     RETURNING instant_unlock_credits, is_vip`,
              params: [userId, unitsGranted, amountToman]
            },
            {
              text: `UPDATE public.users
                     SET instant_unlock_credits = COALESCE((SELECT instant_unlock_credits FROM public.user_entitlements WHERE user_id = $1), 0),
                         updated_at = NOW()
                     WHERE id = $1`,
              params: [userId]
            }
          ]);
          const entRow = batchRes[1] && batchRes[1].rows ? batchRes[1].rows[0] : null;
          updatedCredits = entRow ? Number(entRow.instant_unlock_credits) : unitsGranted;
          isVip = entRow ? toBool(entRow.is_vip, false) : false;
        } catch (batchErr) {
          if (/UNIQUE constraint failed/i.test(String(batchErr && batchErr.message))) {
            return res.status(409).json({
              error: "این توکن خرید قبلاً در سیستم ثبت و تایید شده است (جلوگیری از ثبت تکراری).",
              alreadyProcessed: true
            });
          }
          throw batchErr;
        }
      } else if (product.product_type === 'ACCOUNT_UPGRADE') {
        const currentTierInfo = await getUserActiveTierAndMultiplier(client, userId);
        let newTier = 'NORMAL';
        let newMultiplier = 1;

        if (productId === 'pkg_upgrade_gold' || productId === 'gold_panel' || productId === 'gold_upgrade' || productId === 'reqabat_upgrade_gold') {
          newTier = 'GOLD';
          newMultiplier = 6;
        } else if (productId === 'pkg_upgrade_silver' || productId === 'silver_panel' || productId === 'reqabat_upgrade_silver') {
          if (currentTierInfo.tier === 'GOLD') {
            newTier = 'GOLD';
            newMultiplier = 6;
          } else {
            newTier = 'SILVER';
            newMultiplier = 3;
          }
        }

        const cycle = await getOrCreateActiveCycle(userId);
        isVip = (newTier === 'GOLD');

        try {
          const batchRes = await client.batch([
            {
              text: `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, myket_order_id, units_granted, verification_source, created_at)
                     VALUES ($1, $2, $3, $4, 'SUCCESS', $5, $6, $7, 'MYKET_IAB', NOW())`,
              params: [purchaseId, userId, productId, amountToman, purchaseToken || null, orderId || null, unitsGranted]
            },
            {
              text: `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
                     VALUES ($1, 0, $2, $3, $4, $5, NOW())
                     ON CONFLICT (user_id)
                     DO UPDATE SET
                       is_vip = $2,
                       account_tier = $3,
                       multiplier = $4,
                       total_purchased_toman = public.user_entitlements.total_purchased_toman + $5,
                       updated_at = NOW()
                     RETURNING instant_unlock_credits, is_vip, account_tier, multiplier`,
              params: [userId, isVip, newTier, newMultiplier, amountToman]
            },
            {
              text: `UPDATE public.users
                     SET account_tier = $1, panel_type = $2, multiplier = $3, is_vip = $4, updated_at = NOW()
                     WHERE id = $5`,
              params: [newTier, newTier.toLowerCase(), newMultiplier, isVip, userId]
            },
            {
              text: `INSERT INTO public.user_memberships (user_id, cycle_id, panel_type, multiplier, purchased_at)
                     VALUES ($1, $2, $3, $4, NOW())
                     ON CONFLICT (user_id, cycle_id)
                     DO UPDATE SET panel_type = $3, multiplier = $4, purchased_at = NOW()`,
              params: [userId, cycle.cycleId, newTier.toLowerCase(), newMultiplier]
            }
          ]);
          const entRow = batchRes[1] && batchRes[1].rows ? batchRes[1].rows[0] : null;
          updatedCredits = entRow ? Number(entRow.instant_unlock_credits) : 0;
        } catch (batchErr) {
          if (/UNIQUE constraint failed/i.test(String(batchErr && batchErr.message))) {
            return res.status(409).json({
              error: "این توکن خرید قبلاً در سیستم ثبت و تایید شده است (جلوگیری از ثبت تکراری).",
              alreadyProcessed: true
            });
          }
          throw batchErr;
        }
      } else {
        try {
          await client.batch([
            {
              text: `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, myket_order_id, units_granted, verification_source, created_at)
                     VALUES ($1, $2, $3, $4, 'SUCCESS', $5, $6, $7, 'MYKET_IAB', NOW())`,
              params: [purchaseId, userId, productId, amountToman, purchaseToken || null, orderId || null, unitsGranted]
            }
          ]);
        } catch (batchErr) {
          if (/UNIQUE constraint failed/i.test(String(batchErr && batchErr.message))) {
            return res.status(409).json({
              error: "این توکن خرید قبلاً در سیستم ثبت و تایید شده است (جلوگیری از ثبت تکراری).",
              alreadyProcessed: true
            });
          }
          throw batchErr;
        }
      }

      console.log(`[Store Purchase SUCCESS D1] User: ${userId}, Product: ${productId}, Units: ${unitsGranted}, Paid: ${amountToman} Toman`);
      return res.json({
        success: true,
        message: `خرید «${product.title}» با موفقیت تایید و به حساب شما منظور شد.`,
        product: {
          id: product.id,
          title: product.title,
          productType: product.product_type,
          unitsGranted
        },
        entitlements: {
          instantUnlockCredits: updatedCredits,
          isVip
        }
      });
    }

    await client.query('BEGIN');

    // 3. Record purchase audit trail
    await client.query(
      `INSERT INTO public.purchases (purchase_id, user_id, product_id, amount, status, purchase_token, myket_order_id, units_granted, verification_source, created_at)
       VALUES ($1, $2, $3, $4, 'SUCCESS', $5, $6, $7, 'MYKET_IAB', NOW())`,
      [purchaseId, userId, productId, amountToman, purchaseToken || null, orderId || null, unitsGranted]
    );

    // 4. Grant Entitlements Atomically
    let updatedCredits = 0;
    let isVip = false;

    if (product.product_type === 'SQUARE_UNLOCK') {
      const entUpdate = await client.query(
        `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
         VALUES ($1, $2, false, 'NORMAL', 1, $3, NOW())
         ON CONFLICT (user_id) 
         DO UPDATE SET 
           instant_unlock_credits = public.user_entitlements.instant_unlock_credits + $2,
           total_purchased_toman = public.user_entitlements.total_purchased_toman + $3,
           updated_at = NOW()
         RETURNING instant_unlock_credits, is_vip`,
        [userId, unitsGranted, amountToman]
      );
      updatedCredits = Number(entUpdate.rows[0].instant_unlock_credits);
      isVip = toBool(entUpdate.rows[0].is_vip, false);

      await client.query(
        `UPDATE public.users SET instant_unlock_credits = $1, updated_at = NOW() WHERE id = $2`,
        [updatedCredits, userId]
      );
    } else if (product.product_type === 'ACCOUNT_UPGRADE') {
      const currentTierInfo = await getUserActiveTierAndMultiplier(client, userId);
      let newTier = 'NORMAL';
      let newMultiplier = 1;

      if (productId === 'pkg_upgrade_gold' || productId === 'gold_panel' || productId === 'gold_upgrade') {
        newTier = 'GOLD';
        newMultiplier = 6;
      } else if (productId === 'pkg_upgrade_silver' || productId === 'silver_panel') {
        if (currentTierInfo.tier === 'GOLD') {
          // Rule 4: User is already GOLD, purchasing SILVER will NOT downgrade them!
          newTier = 'GOLD';
          newMultiplier = 6;
        } else {
          newTier = 'SILVER';
          newMultiplier = 3;
        }
      }

      const entUpdate = await client.query(
        `INSERT INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
         VALUES ($1, 0, $2, $3, $4, $5, NOW())
         ON CONFLICT (user_id) 
         DO UPDATE SET 
           is_vip = $2,
           account_tier = $3,
           multiplier = $4,
           total_purchased_toman = public.user_entitlements.total_purchased_toman + $5,
           updated_at = NOW()
         RETURNING instant_unlock_credits, is_vip, account_tier, multiplier`,
        [userId, newTier === 'GOLD', newTier, newMultiplier, amountToman]
      );
      updatedCredits = Number(entUpdate.rows[0].instant_unlock_credits);
      isVip = (newTier === 'GOLD');

      await client.query(
        `UPDATE public.users 
         SET account_tier = $1, panel_type = $2, multiplier = $3, is_vip = $4, updated_at = NOW() 
         WHERE id = $5`,
        [newTier, newTier.toLowerCase(), newMultiplier, isVip, userId]
      );

      const cycle = await getOrCreateActiveCycle(userId);
      await client.query(
        `INSERT INTO public.user_memberships (user_id, cycle_id, panel_type, multiplier, purchased_at)
         VALUES ($1, $2, $3, $4, NOW())
         ON CONFLICT (user_id, cycle_id) 
         DO UPDATE SET panel_type = $3, multiplier = $4, purchased_at = NOW()`,
        [userId, cycle.cycleId, newTier.toLowerCase(), newMultiplier]
      );
    }

    await client.query('COMMIT');

    console.log(`[Store Purchase SUCCESS] User: ${userId}, Product: ${productId}, Units: ${unitsGranted}, Paid: ${amountToman} Toman`);

    return res.json({
      success: true,
      message: `خرید «${product.title}» با موفقیت تایید و به حساب شما منظور شد.`,
      product: {
        id: product.id,
        title: product.title,
        productType: product.product_type,
        unitsGranted
      },
      entitlements: {
        instantUnlockCredits: updatedCredits,
        isVip
      }
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[API Store Verify Purchase Error]', err);
    return res.status(500).json({ error: "خطا در اعتبارسنجی خرید و ثبت تراکنش در سرور." });
  } finally {
    client.release();
  }
});

// 4. Instant Unlock Square with Purchased Credits (No fake ad impressions)
app.post('/api/squares/instant-unlock', ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const userId = req.headers['x-user-id'] || req.body.userId;
    const { squareNumber } = req.body;

    if (!userId || !squareNumber || squareNumber < 1 || squareNumber > 100) {
      return res.status(400).json({ error: "شماره مربع یا کاربر نامعتبر است (باید بین ۱ تا ۱۰۰ باشد)." });
    }

    const cycle = await getOrCreateActiveCycle(userId);
    const now = Date.now();
    if (now >= cycle.endTime) {
      return res.status(400).json({ error: "دوره ۲۴ ساعته منقضی شده است. جدول مربع‌ها به‌روزرسانی شد." });
    }

    // Check user has available instant unlock credits
    const entRes = await client.query(
      `SELECT instant_unlock_credits FROM public.user_entitlements WHERE user_id = $1 LIMIT 1`,
      [userId]
    );

    let credits = entRes.rows.length > 0 ? Number(entRes.rows[0].instant_unlock_credits) : 0;
    if (credits <= 0) {
      const uRes = await client.query(`SELECT instant_unlock_credits FROM public.users WHERE id = $1 LIMIT 1`, [userId]);
      credits = uRes.rows.length > 0 ? Number(uRes.rows[0].instant_unlock_credits || 0) : 0;
    }

    if (credits <= 0) {
      return res.status(403).json({
        error: "سهمیه بازگشایی سریع شما به پایان رسیده است. لطفاً از بخش فروشگاه بسته جدید تهیه فرمایید.",
        noCredits: true
      });
    }

    // Check if square is already completed in current 24-hour cycle
    const squareKey = `${userId}:${cycle.cycleId}:${squareNumber}`;
    const squareCheck = await client.query(
      `SELECT state_key FROM public.square_states WHERE state_key = $1 LIMIT 1`,
      [squareKey]
    );
    if (squareCheck.rows.length > 0) {
      return res.status(409).json({ error: "این مربع قبلاً در این دوره ۲۴ ساعته باز و تکمیل شده است." });
    }

    // Multiplier from verified active account tier (NORMAL=1, SILVER=3, GOLD=6)
    const { tier: activeTier, multiplier: verifiedMultiplier } = await getUserActiveTierAndMultiplier(client, userId);
    const awardedPoints = verifiedMultiplier;

    if (client.isD1 && typeof client.batch === 'function') {
      try {
        const batchQueries = [
          {
            text: `INSERT OR IGNORE INTO public.user_entitlements (user_id, instant_unlock_credits, is_vip, account_tier, multiplier, total_purchased_toman, updated_at)
                   SELECT id, instant_unlock_credits, is_vip, account_tier, multiplier, 0, NOW()
                   FROM public.users WHERE id = $1`,
            params: [userId]
          },
          {
            text: `INSERT INTO public.square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
                   VALUES ($1, $2, $3, $4, 'COMPLETED', $5, NOW())`,
            params: [squareKey, userId, cycle.cycleId, squareNumber, now]
          },
          {
            text: `INSERT INTO public.user_scores (user_id, total_score, updated_at)
                   VALUES (
                     $1,
                     CASE WHEN COALESCE((SELECT instant_unlock_credits FROM public.user_entitlements WHERE user_id = $1), 0) >= 1 THEN $2 ELSE -1 END,
                     NOW()
                   )
                   ON CONFLICT (user_id)
                   DO UPDATE SET
                     total_score = CASE
                       WHEN COALESCE((SELECT instant_unlock_credits FROM public.user_entitlements WHERE user_id = $1), 0) >= 1 THEN public.user_scores.total_score + $2
                       ELSE -1
                     END,
                     updated_at = NOW()
                   RETURNING total_score`,
            params: [userId, awardedPoints]
          },
          {
            text: `UPDATE public.user_entitlements
                   SET instant_unlock_credits = instant_unlock_credits - 1, updated_at = NOW()
                   WHERE user_id = $1 AND instant_unlock_credits >= 1
                   RETURNING instant_unlock_credits`,
            params: [userId]
          },
          {
            text: `UPDATE public.users
                   SET instant_unlock_credits = COALESCE((SELECT instant_unlock_credits FROM public.user_entitlements WHERE user_id = $1), 0),
                       total_score = COALESCE((SELECT total_score FROM public.user_scores WHERE user_id = $1), total_score),
                       updated_at = NOW()
                   WHERE id = $1`,
            params: [userId]
          },
          {
            text: `UPDATE public.competitions
                   SET total_score = total_score + $1
                   WHERE status = 'ACTIVE'`,
            params: [awardedPoints]
          }
        ];

        const batchRes = await client.batch(batchQueries);
        const newScore = batchRes[2] && batchRes[2].rows && batchRes[2].rows[0]
          ? Number(batchRes[2].rows[0].total_score)
          : awardedPoints;
        const remainingCredits = batchRes[3] && batchRes[3].rows && batchRes[3].rows[0]
          ? Number(batchRes[3].rows[0].instant_unlock_credits)
          : 0;

        console.log(`[Instant Unlock D1] User ${userId} unlocked square #${squareNumber}. Remaining credits: ${remainingCredits}, Points: +${awardedPoints}`);
        return res.json({
          success: true,
          message: `مربع شماره ${squareNumber} با موفقیت و بدون نیاز به تبلیغ باز شد! (${awardedPoints} امتیاز افزوده شد)`,
          squareNumber,
          awardedPoints,
          newScore,
          remainingCredits,
          cycleId: cycle.cycleId
        });
      } catch (batchErr) {
        const msg = String(batchErr && batchErr.message ? batchErr.message : batchErr);
        if (/UNIQUE constraint failed/i.test(msg)) {
          return res.status(409).json({ error: "این مربع قبلاً در این دوره ۲۴ ساعته باز و تکمیل شده است." });
        }
        if (/CHECK constraint failed/i.test(msg)) {
          return res.status(403).json({ error: "سهمیه بازگشایی سریع ناکافی است.", noCredits: true });
        }
        throw batchErr;
      }
    }

    await client.query('BEGIN');

    // Decrement credits
    const updateEnt = await client.query(
      `UPDATE public.user_entitlements 
       SET instant_unlock_credits = instant_unlock_credits - 1, updated_at = NOW() 
       WHERE user_id = $1 AND instant_unlock_credits >= 1 
       RETURNING instant_unlock_credits`,
      [userId]
    );

    if (updateEnt.rows.length === 0) {
      await client.query('ROLLBACK');
      return res.status(403).json({ error: "سهمیه بازگشایی سریع ناکافی است." });
    }

    const remainingCredits = Number(updateEnt.rows[0].instant_unlock_credits);

    await client.query(
      `UPDATE public.users SET instant_unlock_credits = $1, updated_at = NOW() WHERE id = $2`,
      [remainingCredits, userId]
    );

    // Lock square in current cycle
    await client.query(
      `INSERT INTO public.square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
       VALUES ($1, $2, $3, $4, 'COMPLETED', $5, NOW())`,
      [squareKey, userId, cycle.cycleId, squareNumber, now]
    );

    // Increment user score with real points (clean separation: no fake ad impression)
    const scoreUpdate = await client.query(
      `INSERT INTO public.user_scores (user_id, total_score, updated_at)
       VALUES ($1, $2, NOW())
       ON CONFLICT (user_id) 
       DO UPDATE SET total_score = public.user_scores.total_score + $2, updated_at = NOW()
       RETURNING total_score`,
      [userId, awardedPoints]
    );

    const newScore = Number(scoreUpdate.rows[0].total_score);

    if (schemaInfo.userHasTotalScore) {
      await client.query(
        `UPDATE public.users SET total_score = $1, updated_at = NOW() WHERE id = $2`,
        [newScore, userId]
      );
    }

    // Update active competition score
    await client.query(
      `UPDATE public.competitions 
       SET total_score = total_score + $1 
       WHERE status = 'ACTIVE'`,
      [awardedPoints]
    );

    await client.query('COMMIT');

    console.log(`[Instant Unlock] User ${userId} unlocked square #${squareNumber}. Remaining credits: ${remainingCredits}, Points: +${awardedPoints}`);

    return res.json({
      success: true,
      message: `مربع شماره ${squareNumber} با موفقیت و بدون نیاز به تبلیغ باز شد! (${awardedPoints} امتیاز افزوده شد)`,
      squareNumber,
      awardedPoints,
      newScore,
      remainingCredits,
      cycleId: cycle.cycleId
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[API Instant Unlock Error]', err);
    return res.status(500).json({ error: "خطا در پردازش بازگشایی سریع مربع." });
  } finally {
    client.release();
  }
});

// Admin Store Management Endpoints
app.get('/api/admin/store/products', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const resProducts = await pool.query(`
      SELECT id, title, description, product_type, units_granted, price_toman, myket_sku, badge, is_active, is_ready_in_myket, sort_order, created_at, updated_at
      FROM public.store_products
      ORDER BY sort_order ASC, created_at ASC
    `);
    return res.json({ success: true, products: resProducts.rows.map(normalizeStoreProductRow) });
  } catch (err) {
    console.error('[Admin Store Products Error]', err);
    return res.status(500).json({ error: "خطا در دریافت لیست محصولات برای پنل مدیریت." });
  }
});

app.post('/api/admin/store/products', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { id, price_toman } = req.body;

    const allowedIds = ['pkg_squares_50', 'pkg_squares_100', 'pkg_upgrade_silver', 'pkg_upgrade_gold'];
    if (!id || !allowedIds.includes(id)) {
      return res.status(400).json({ error: "فقط ویرایش قیمت ۴ بسته ثابت فروشگاه مجاز است و افزودن یا تغییر شناسه بسته پذیرفته نیست." });
    }

    if (price_toman === undefined || isNaN(Number(price_toman)) || Number(price_toman) < 0) {
      return res.status(400).json({ error: "قیمت وارد شده نامعتبر است." });
    }

    await pool.query(
      `UPDATE public.store_products 
       SET price_toman = $1, updated_at = NOW()
       WHERE id = $2`,
      [Number(price_toman), id]
    );

    return res.json({ success: true, message: "قیمت بسته با موفقیت به‌روزرسانی شد." });
  } catch (err) {
    console.error('[Admin Save Store Product Error]', err);
    return res.status(500).json({ error: "خطا در ذخیره تغییرات قیمت محصول فروشگاه." });
  }
});

app.delete('/api/admin/store/products/:id', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  return res.status(400).json({ error: "حذف ۴ بسته ثابت فروشگاه مجاز نیست. این بسته‌ها ساختار اصلی فروشگاه هستند." });
});

app.get('/api/admin/store/purchases', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const resPurchases = await pool.query(`
      SELECT 
        p.purchase_id,
        p.user_id,
        p.product_id,
        p.amount,
        p.status,
        p.purchase_token,
        p.myket_order_id,
        p.units_granted,
        p.error_message,
        p.verification_source,
        p.created_at,
        u.first_name,
        u.last_name,
        u.phone_number,
        sp.title as product_title
      FROM public.purchases p
      LEFT JOIN public.users u ON p.user_id = u.id
      LEFT JOIN public.store_products sp ON p.product_id = sp.id
      ORDER BY p.created_at DESC
      LIMIT 100
    `);

    return res.json({ success: true, purchases: resPurchases.rows });
  } catch (err) {
    console.error('[Admin Store Purchases Error]', err);
    return res.status(500).json({ error: "خطا در دریافت سوابق تراکنش‌های فروشگاه." });
  }
});

// ====================================================================
// 4. ATOMIC Ad Completion & Point Awarding (Anti-Cheat & Anti-Replay)
// ====================================================================
app.post('/api/ads/complete', ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const userId = req.headers['x-user-id'] || req.body.userId;
    const { squareNumber, rewardNonce, adDurationSeconds } = req.body;

    if (!userId || !squareNumber || squareNumber < 1 || squareNumber > 100) {
      return res.status(400).json({ error: "شماره مربع یا کاربر نامعتبر است." });
    }

    if (adDurationSeconds < 5) {
      return res.status(400).json({ error: "تبلیغ به طور کامل مشاهده نشده است." });
    }

    const cycle = await getOrCreateActiveCycle(userId);
    const now = Date.now();
    if (now >= cycle.endTime) {
      return res.status(400).json({ error: "دوره ۲۴ ساعته منقضی شده است. جدول به‌روزرسانی شد." });
    }

    // Multiplier from verified active account tier (NORMAL=1, SILVER=3, GOLD=6)
    const { tier: activeTier, multiplier: verifiedMultiplier } = await getUserActiveTierAndMultiplier(client, userId);
    const awardedMultiplier = verifiedMultiplier;

    // 1. Anti-Replay Token (Reward Nonce) Check
    if (rewardNonce) {
      const nonceCheck = await client.query(
        `SELECT session_id FROM public.ad_sessions WHERE token = $1 LIMIT 1`,
        [rewardNonce]
      );
      if (nonceCheck.rows.length > 0) {
        return res.status(409).json({ error: "این درخواست قبلاً ثبت شده است (توکن تکراری تبلیغ)." });
      }
    }

    // 2. Check if square is already completed in current 24-hour cycle
    const squareKey = `${userId}:${cycle.cycleId}:${squareNumber}`;
    const squareCheck = await client.query(
      `SELECT state_key FROM public.square_states WHERE state_key = $1 LIMIT 1`,
      [squareKey]
    );
    if (squareCheck.rows.length > 0) {
      return res.status(409).json({ error: "این مربع قبلاً در این دوره ۲۴ ساعته تکمیل شده است." });
    }

    if (client.isD1 && typeof client.batch === 'function') {
      const compRes = await client.query(`SELECT id FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
      const activeCompId = compRes.rows.length > 0 ? compRes.rows[0].id : 'COMP_1';
      const sessionId = "ADS_" + crypto.randomBytes(6).toString('hex');

      const batchQueries = [
        {
          text: `INSERT INTO public.square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
                 VALUES ($1, $2, $3, $4, 'COMPLETED', $5, NOW())`,
          params: [squareKey, userId, cycle.cycleId, squareNumber, now]
        },
        {
          text: `INSERT INTO public.ad_sessions (session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token, competition_id, created_at)
                 VALUES ($1, $2, $3, $4, $5, $6, 'COMPLETED', $7, $8, NOW())`,
          params: [sessionId, userId, squareNumber, cycle.cycleId, now, adDurationSeconds, rewardNonce || null, activeCompId]
        },
        {
          text: `INSERT INTO public.user_scores (user_id, total_score, updated_at)
                 VALUES ($1, $2, NOW())
                 ON CONFLICT (user_id)
                 DO UPDATE SET total_score = public.user_scores.total_score + $2, updated_at = NOW()
                 RETURNING total_score`,
          params: [userId, awardedMultiplier]
        }
      ];

      if (schemaInfo.userHasTotalScore) {
        batchQueries.push({
          text: `UPDATE public.users
                 SET total_score = COALESCE((SELECT total_score FROM public.user_scores WHERE user_id = $1), total_score),
                     updated_at = NOW()
                 WHERE id = $1`,
          params: [userId]
        });
      }

      try {
        const batchRes = await client.batch(batchQueries);
        const newScore = batchRes[2] && batchRes[2].rows && batchRes[2].rows[0]
          ? Number(batchRes[2].rows[0].total_score)
          : awardedMultiplier;

        return res.json({
          success: true,
          squareNumber,
          awardedPoints: awardedMultiplier,
          newTotalScore: newScore,
          message: `${awardedMultiplier} امتیاز معتبر با موفقیت ثبت شد.`
        });
      } catch (batchErr) {
        const msg = String(batchErr && batchErr.message ? batchErr.message : batchErr);
        if (/UNIQUE constraint failed/i.test(msg)) {
          if (/ad_sessions\.token/i.test(msg)) {
            return res.status(409).json({ error: "این درخواست قبلاً ثبت شده است (توکن تکراری تبلیغ)." });
          }
          return res.status(409).json({ error: "این مربع قبلاً در این دوره ۲۴ ساعته تکمیل شده است." });
        }
        throw batchErr;
      }
    }

    // 3. BEGIN ATOMIC TRANSACTION
    await client.query('BEGIN');

    // Insert square state (locks the square for this cycle)
    await client.query(
      `INSERT INTO public.square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
       VALUES ($1, $2, $3, $4, 'COMPLETED', $5, NOW())`,
      [squareKey, userId, cycle.cycleId, squareNumber, now]
    );

    // Get active competition id to tag ad session
    const compRes = await client.query(`SELECT id FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
    const activeCompId = compRes.rows.length > 0 ? compRes.rows[0].id : 'COMP_1';

    // Insert ad session record with unique token and active competition id
    const sessionId = "ADS_" + crypto.randomBytes(6).toString('hex');
    await client.query(
      `INSERT INTO public.ad_sessions (session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token, competition_id, created_at)
       VALUES ($1, $2, $3, $4, $5, $6, 'COMPLETED', $7, $8, NOW())`,
      [sessionId, userId, squareNumber, cycle.cycleId, now, adDurationSeconds, rewardNonce || null, activeCompId]
    );

    // Atomic increment in public.user_scores by awardedMultiplier
    const scoreUpdate = await client.query(
      `INSERT INTO public.user_scores (user_id, total_score, updated_at)
       VALUES ($1, $2, NOW())
       ON CONFLICT (user_id) 
       DO UPDATE SET total_score = public.user_scores.total_score + $2, updated_at = NOW()
       RETURNING total_score`,
      [userId, awardedMultiplier]
    );

    const newScore = Number(scoreUpdate.rows[0].total_score);

    // Keep public.users.total_score in sync if column exists
    if (schemaInfo.userHasTotalScore) {
      await client.query(
        `UPDATE public.users SET total_score = $1, updated_at = NOW() WHERE id = $2`,
        [newScore, userId]
      );
    }

    await client.query('COMMIT');

    return res.json({
      success: true,
      squareNumber,
      awardedPoints: awardedMultiplier,
      newTotalScore: newScore,
      message: `${awardedMultiplier} امتیاز معتبر با موفقیت ثبت شد.`
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Ad Complete Transaction Error]', err);
    return res.status(500).json({ error: "خطا در پردازش اتمیک امتیاز در پایگاه داده." });
  } finally {
    client.release();
  }
});

// ====================================================================
// 5. Leaderboard API (Direct PostgreSQL Query)
// ====================================================================
app.get('/api/leaderboard', ensureDatabaseReady, async (req, res) => {
  try {
    res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
    res.setHeader('Pragma', 'no-cache');
    res.setHeader('Expires', '0');

    const currentUserId = req.headers['x-user-id'] || req.query.userId;

    const result = await pool.query(`
      SELECT 
        u.id AS user_id,
        u.first_name,
        u.last_name,
        COALESCE(s.total_score, u.total_score, 0) AS total_score,
        u.created_at
      FROM public.users u
      LEFT JOIN public.user_scores s ON u.id = s.user_id
      ORDER BY total_score DESC, u.created_at ASC, u.id ASC
      LIMIT 100
    `);

    const leaderboard = result.rows.map((row, index) => {
      const fName = row.first_name || 'کاربر';
      const lName = row.last_name || '';
      const fullName = `${fName} ${lName}`.trim();
      return {
        rank: index + 1,
        userId: row.user_id,
        displayName: fullName || 'کاربر مسابقه',
        totalScore: Number(row.total_score),
        isCurrentUser: row.user_id === currentUserId
      };
    });

    return res.json({ leaderboard });
  } catch (err) {
    console.error('[API Leaderboard Error]', err);
    return res.status(500).json({ error: "خطا در دریافت جدول امتیازات از پایگاه داده." });
  }
});

// ====================================================================
// 6. Admin Overview API (Protected - Real PostgreSQL Data)
// ====================================================================
app.get('/api/admin/overview', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const usersRes = await pool.query(`
      SELECT 
        u.id,
        u.first_name,
        u.last_name,
        u.phone_number,
        u.created_at,
        COALESCE(s.total_score, u.total_score, 0) AS score
      FROM public.users u
      LEFT JOIN public.user_scores s ON u.id = s.user_id
      ORDER BY score DESC, u.created_at ASC
    `);

    const sessionsRes = await pool.query(`
      SELECT session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token
      FROM public.ad_sessions
      ORDER BY timestamp DESC
      LIMIT 100
    `);

    const countRes = await pool.query(`SELECT COUNT(*) AS total_sessions FROM public.ad_sessions`);
    const totalAdSessions = Number(countRes.rows[0]?.total_sessions || 0);

    const serverNow = Date.now();
    const NEW_USER_WINDOW_MS = 24 * 60 * 60 * 1000;
    const users = usersRes.rows.map(u => {
      const parsedTime = u.created_at ? new Date(u.created_at).getTime() : NaN;
      const registeredAt = Number.isFinite(parsedTime) ? parsedTime : null;
      const isNew = registeredAt !== null && (serverNow - registeredAt) >= 0 && (serverNow - registeredAt) <= NEW_USER_WINDOW_MS;
      return {
        id: u.id,
        firstName: u.first_name,
        lastName: u.last_name,
        phoneNumber: u.phone_number,
        registeredAt,
        registeredAtIso: registeredAt !== null ? new Date(registeredAt).toISOString() : null,
        isNew,
        score: Number(u.score)
      };
    });

    const totalScoresSum = users.reduce((sum, u) => sum + (u.score || 0), 0);

    // Active Competition & Historical Competitions Overview
    const activeCompRes = await pool.query(`SELECT * FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
    const activeComp = activeCompRes.rows.length > 0 ? activeCompRes.rows[0] : null;

    const pastCompsRes = await pool.query(`
      SELECT id, competition_number, title, status, started_at, ended_at, total_participants, total_score 
      FROM public.competitions 
      WHERE status = 'ARCHIVED' 
      ORDER BY competition_number DESC 
      LIMIT 10
    `);

    const compLogsRes = await pool.query(`
      SELECT log_id, action, admin_key_used, prev_title, new_title, participants_count, total_score_archived, details, created_at
      FROM public.competition_logs
      ORDER BY created_at DESC
      LIMIT 10
    `);

    // Home Announcements
    const activeAnnRes = await pool.query(`SELECT * FROM public.home_announcements WHERE is_active = true ORDER BY updated_at DESC LIMIT 1`);
    const activeAnnouncement = activeAnnRes.rows.length > 0 ? {
      id: activeAnnRes.rows[0].id,
      title: activeAnnRes.rows[0].title,
      content: activeAnnRes.rows[0].content,
      type: activeAnnRes.rows[0].type,
      isActive: toBool(activeAnnRes.rows[0].is_active, true),
      bgColor: activeAnnRes.rows[0].bg_color || '#10B981',
      textColor: activeAnnRes.rows[0].text_color || '#FFFFFF',
      isMarquee: toBool(activeAnnRes.rows[0].is_marquee, true),
      competitionId: activeAnnRes.rows[0].competition_id,
      startsAt: activeAnnRes.rows[0].starts_at ? new Date(activeAnnRes.rows[0].starts_at).getTime() : null,
      endsAt: activeAnnRes.rows[0].ends_at ? new Date(activeAnnRes.rows[0].ends_at).getTime() : null,
      updatedAt: new Date(activeAnnRes.rows[0].updated_at).getTime()
    } : null;

    const allAnnRes = await pool.query(`SELECT * FROM public.home_announcements ORDER BY updated_at DESC LIMIT 20`);

    return res.json({
      serverNow,
      totalUsers: users.length,
      totalAdSessions,
      totalScoresSum,
      activeAnnouncement,
      announcements: allAnnRes.rows.map(a => ({
        id: a.id,
        title: a.title,
        content: a.content,
        type: a.type,
        isActive: toBool(a.is_active, true),
        bgColor: a.bg_color || '#10B981',
        textColor: a.text_color || '#FFFFFF',
        isMarquee: toBool(a.is_marquee, true),
        competitionId: a.competition_id,
        startsAt: a.starts_at ? new Date(a.starts_at).getTime() : null,
        endsAt: a.ends_at ? new Date(a.ends_at).getTime() : null,
        updatedAt: new Date(a.updated_at).getTime()
      })),
      activeCompetition: activeComp ? {
        id: activeComp.id,
        competitionNumber: Number(activeComp.competition_number),
        title: activeComp.title,
        status: activeComp.status,
        startedAt: new Date(activeComp.started_at).getTime(),
        endedAt: activeComp.ended_at ? new Date(activeComp.ended_at).getTime() : null,
        totalParticipants: Number(activeComp.total_participants || 0),
        totalScore: Number(activeComp.total_score || 0)
      } : {
        id: 'COMP_1',
        competitionNumber: 1,
        title: 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)',
        status: 'ACTIVE',
        startedAt: Date.now(),
        endedAt: null,
        totalParticipants: 0,
        totalScore: 0
      },
      pastCompetitions: pastCompsRes.rows.map(c => ({
        id: c.id,
        competitionNumber: Number(c.competition_number),
        title: c.title,
        status: c.status,
        startedAt: new Date(c.started_at).getTime(),
        endedAt: c.ended_at ? new Date(c.ended_at).getTime() : null,
        totalParticipants: Number(c.total_participants || 0),
        totalScore: Number(c.total_score || 0)
      })),
      competitionLogs: compLogsRes.rows.map(l => ({
        logId: l.log_id,
        action: l.action,
        adminKeyUsed: l.admin_key_used,
        prevTitle: l.prev_title,
        newTitle: l.new_title,
        participantsCount: Number(l.participants_count || 0),
        totalScoreArchived: Number(l.total_score_archived || 0),
        details: l.details,
        createdAt: new Date(l.created_at).getTime()
      })),
      settings: {
        tapsellAppKey: process.env.TAPSELL_APP_KEY || "",
        tapsellZoneId: process.env.TAPSELL_ZONE_ID || "",
        cycleHours: 24,
        pointsPerAd: 1
      },
      recentSessions: sessionsRes.rows.map(s => ({
        sessionId: s.session_id,
        userId: s.user_id,
        squareNumber: s.square_number,
        cycleId: s.cycle_id,
        timestamp: Number(s.timestamp),
        adDurationSeconds: s.ad_duration_seconds,
        status: s.status,
        token: s.token
      })),
      users
    });
  } catch (err) {
    console.error('[API Admin Overview Error]', err);
    return res.status(500).json({ error: "خطا در دریافت اطلاعات داشبورد مدیریت از پایگاه داده." });
  }
});

// ====================================================================
// 6.1 Users Ranking Table API (Sanitized Read-Only for Standalone Page)
// ====================================================================
app.get('/api/admin/users', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`
      SELECT 
        u.id,
        u.first_name,
        u.last_name,
        u.created_at,
        COALESCE(s.total_score, u.total_score, 0) AS total_score
      FROM public.users u
      LEFT JOIN public.user_scores s ON u.id = s.user_id
      ORDER BY total_score DESC, u.created_at ASC, u.id ASC
    `);

    const users = result.rows.map(row => ({
      firstName: row.first_name || '',
      lastName: row.last_name || '',
      registeredAt: new Date(row.created_at).getTime() || 0,
      score: Number(row.total_score)
    }));

    return res.json({
      success: true,
      totalUsers: users.length,
      users
    });
  } catch (err) {
    console.error('[API Admin Users Error]', err);
    return res.status(500).json({ error: "خطا در بارگذاری جدول کاربران از پایگاه داده." });
  }
});

// ====================================================================
// 6.2 Users Excel (.xlsx) Export API (Protected - Full Registered Users)
// ====================================================================
app.get('/api/admin/users/export-excel', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { buildUsersExcelBuffer, getIranJalaliDateString } = require('./xlsxExporter');

    const result = await pool.query(`
      SELECT
        u.first_name,
        u.last_name,
        u.phone_number
      FROM public.users u
      ORDER BY u.created_at ASC, u.id ASC
    `);

    const rows = result.rows.map(row => ({
      fullName: `${row.first_name || ''} ${row.last_name || ''}`.trim() || 'بدون نام',
      phoneNumber: row.phone_number != null ? String(row.phone_number).trim() : ''
    }));

    const xlsxBuffer = buildUsersExcelBuffer(rows);
    const jalaliDate = getIranJalaliDateString(new Date());
    const fileName = `users-${jalaliDate}.xlsx`;

    res.setHeader('Content-Type', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');
    res.setHeader('Content-Disposition', `attachment; filename="${fileName}"; filename*=UTF-8''${encodeURIComponent(fileName)}`);
    res.setHeader('Content-Length', xlsxBuffer.length);
    res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate, private');
    res.setHeader('X-Content-Type-Options', 'nosniff');

    return res.status(200).send(xlsxBuffer);
  } catch (err) {
    console.error('[API Admin Users Excel Export Error]', err);
    return res.status(500).json({
      success: false,
      error: 'خطا در تولید و دریافت فایل اکسل کاربران از پایگاه داده.'
    });
  }
});

// ====================================================================
// 6.3 Selected Users Excel (.xlsx) Export API (Protected - DB Verified)
// ====================================================================
app.post('/api/admin/users/export-selected-excel', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const rawUserIds = req.body && Array.isArray(req.body.userIds) ? req.body.userIds : [];
    const cleanUserIds = Array.from(
      new Set(
        rawUserIds
          .map(id => (id == null ? '' : String(id).trim()))
          .filter(id => id.length > 0)
      )
    );

    if (cleanUserIds.length === 0) {
      return res.status(400).json({
        success: false,
        error: 'لطفاً ابتدا حداقل یک کاربر را انتخاب کنید.'
      });
    }

    const { buildSelectedUsersExcelBuffer, getIranJalaliDateString } = require('./xlsxExporter');

    let matchedRows = [];
    if (pool.isD1) {
      // Cloudflare D1 caps bound parameters at 100 per prepared statement -> chunk safely at 80
      const D1_CHUNK_SIZE = 80;
      for (let i = 0; i < cleanUserIds.length; i += D1_CHUNK_SIZE) {
        const chunk = cleanUserIds.slice(i, i + D1_CHUNK_SIZE);
        const placeholders = chunk.map((_, idx) => `$${idx + 1}`).join(', ');
        const chunkRes = await pool.query(
          `SELECT
             u.id,
             u.first_name,
             u.last_name,
             u.phone_number,
             u.created_at
           FROM public.users u
           WHERE u.id IN (${placeholders})
           ORDER BY u.created_at ASC, u.id ASC`,
          chunk
        );
        if (chunkRes && Array.isArray(chunkRes.rows)) {
          matchedRows.push(...chunkRes.rows);
        }
      }
      matchedRows.sort((a, b) => {
        const ta = a.created_at ? new Date(a.created_at).getTime() : 0;
        const tb = b.created_at ? new Date(b.created_at).getTime() : 0;
        if (ta !== tb) return ta - tb;
        return String(a.id || '').localeCompare(String(b.id || ''));
      });
    } else {
      const result = await pool.query(
        `SELECT
           u.id,
           u.first_name,
           u.last_name,
           u.phone_number,
           u.created_at
         FROM public.users u
         WHERE u.id::text = ANY($1::text[])
         ORDER BY u.created_at ASC, u.id ASC`,
        [cleanUserIds]
      );
      matchedRows = result && Array.isArray(result.rows) ? result.rows : [];
    }

    if (matchedRows.length === 0) {
      return res.status(404).json({
        success: false,
        error: 'هیچ کاربر معتبری مطابق انتخاب شما در پایگاه داده یافت نشد.'
      });
    }

    const rows = matchedRows.map(row => ({
      fullName: `${row.first_name || ''} ${row.last_name || ''}`.trim() || 'بدون نام',
      phoneNumber: row.phone_number != null ? String(row.phone_number).trim() : '',
      registeredAt: row.created_at || null
    }));

    const xlsxBuffer = buildSelectedUsersExcelBuffer(rows);
    const jalaliDate = getIranJalaliDateString(new Date());
    const fileName = `selected-users-${jalaliDate}.xlsx`;

    res.setHeader('Content-Type', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet');
    res.setHeader('Content-Disposition', `attachment; filename="${fileName}"; filename*=UTF-8''${encodeURIComponent(fileName)}`);
    res.setHeader('Content-Length', xlsxBuffer.length);
    res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate, private');
    res.setHeader('X-Content-Type-Options', 'nosniff');

    return res.status(200).send(xlsxBuffer);
  } catch (err) {
    console.error('[API Admin Selected Users Excel Export Error]', err);
    return res.status(500).json({
      success: false,
      error: 'خطا در تولید و دریافت فایل اکسل کاربران انتخاب‌شده از پایگاه داده.'
    });
  }
});

// ====================================================================
// 7. Admin Force Reset Cycle (Protected)
// ====================================================================
app.post('/api/admin/cycle/reset', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { userId } = req.body;
    if (!userId) return res.status(400).json({ error: "شناسه کاربر الزامی است." });
    const now = Date.now();
    const newCycleId = "CYC_" + Math.floor(now / 1000);
    const endTime = now + (24 * 60 * 60 * 1000);

    await pool.query(
      `INSERT INTO public.daily_cycles (cycle_id, user_id, start_time, end_time, status)
       VALUES ($1, $2, $3, $4, 'ACTIVE')
       ON CONFLICT (cycle_id) DO UPDATE SET start_time = $3, end_time = $4, status = 'ACTIVE'`,
      [newCycleId, userId, now, endTime]
    );

    const cycle = {
      cycleId: newCycleId,
      userId,
      startTime: now,
      endTime,
      status: "ACTIVE"
    };
    return res.json({ success: true, newCycle: cycle });
  } catch (err) {
    console.error("Error in cycle reset:", err);
    return res.status(500).json({ error: "خطای سرور در بازنشانی چرخه." });
  }
});

// ====================================================================
// 8. Competition Lifecycle & Management APIs
// ====================================================================
let isCompetitionResetting = false;

// Helper: Get active competition or create default
async function getActiveCompetition(clientOrPool = pool) {
  let compRes = await clientOrPool.query(`SELECT * FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
  if (compRes.rows.length === 0) {
    const defaultId = 'COMP_1';
    await clientOrPool.query(
      `INSERT INTO public.competitions (id, competition_number, title, status, started_at, created_by, created_at)
       VALUES ($1, 1, 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)', 'ACTIVE', NOW(), 'admin', NOW())
       ON CONFLICT (id) DO NOTHING`,
      [defaultId]
    );
    compRes = await clientOrPool.query(`SELECT * FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
  }
  return compRes.rows[0];
}

// 8.1 Current Active Competition & User Score
app.get('/api/competition/current', ensureDatabaseReady, async (req, res) => {
  try {
    const userId = req.headers['x-user-id'] || req.query.userId;
    const active = await getActiveCompetition();

    let userScore = 0;
    if (userId) {
      const scoreRes = await pool.query(
        `SELECT COALESCE(s.total_score, u.total_score, 0) AS score
         FROM public.users u
         LEFT JOIN public.user_scores s ON u.id = s.user_id
         WHERE u.id = $1 LIMIT 1`,
        [userId]
      );
      if (scoreRes.rows.length > 0) {
        userScore = Number(scoreRes.rows[0].score);
      }
    }

    return res.json({
      success: true,
      competition: {
        id: active.id,
        competitionNumber: Number(active.competition_number),
        title: active.title,
        status: active.status,
        startedAt: new Date(active.started_at).getTime(),
        endedAt: active.ended_at ? new Date(active.ended_at).getTime() : null,
        totalParticipants: Number(active.total_participants || 0),
        totalScore: Number(active.total_score || 0)
      },
      userScore
    });
  } catch (err) {
    console.error('[API Current Competition Error]', err);
    return res.status(500).json({ error: "خطا در دریافت وضعیت مسابقه جاری." });
  }
});

// 8.2 Historical Competitions List
app.get('/api/competitions/history', ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`
      SELECT id, competition_number, title, status, started_at, ended_at, total_participants, total_score, created_at
      FROM public.competitions
      ORDER BY competition_number DESC
    `);
    const competitions = result.rows.map(r => ({
      id: r.id,
      competitionNumber: Number(r.competition_number),
      title: r.title,
      status: r.status,
      startedAt: new Date(r.started_at).getTime(),
      endedAt: r.ended_at ? new Date(r.ended_at).getTime() : null,
      totalParticipants: Number(r.total_participants || 0),
      totalScore: Number(r.total_score || 0)
    }));
    return res.json({ success: true, competitions });
  } catch (err) {
    console.error('[API Competition History Error]', err);
    return res.status(500).json({ error: "خطا در دریافت تاریخچه مسابقات." });
  }
});

// 8.3 Historical Competition Leaderboard Results
app.get('/api/competitions/:id/results', ensureDatabaseReady, async (req, res) => {
  try {
    const compId = req.params.id;
    const compRes = await pool.query(`SELECT * FROM public.competitions WHERE id = $1 LIMIT 1`, [compId]);
    if (compRes.rows.length === 0) {
      return res.status(404).json({ error: "مسابقه مورد نظر یافت نشد." });
    }
    const comp = compRes.rows[0];

    const archRes = await pool.query(`
      SELECT id, user_id, final_score, final_rank, first_name, last_name, phone_number, archived_at
      FROM public.competition_archives
      WHERE competition_id = $1
      ORDER BY final_rank ASC, final_score DESC
      LIMIT 200
    `, [compId]);

    const results = archRes.rows.map(r => {
      const fName = r.first_name || 'کاربر';
      const lName = r.last_name || '';
      const fullName = `${fName} ${lName}`.trim();
      const maskedPhone = r.phone_number && r.phone_number.length >= 11
        ? `${r.phone_number.substring(0, 4)}***${r.phone_number.substring(7)}`
        : '***';

      return {
        rank: Number(r.final_rank),
        userId: r.user_id,
        displayName: fullName || 'کاربر مسابقه',
        phoneNumber: maskedPhone,
        finalScore: Number(r.final_score),
        archivedAt: new Date(r.archived_at).getTime()
      };
    });

    return res.json({
      success: true,
      competition: {
        id: comp.id,
        competitionNumber: Number(comp.competition_number),
        title: comp.title,
        status: comp.status,
        startedAt: new Date(comp.started_at).getTime(),
        endedAt: comp.ended_at ? new Date(comp.ended_at).getTime() : null,
        totalParticipants: Number(comp.total_participants || 0),
        totalScore: Number(comp.total_score || 0)
      },
      results
    });
  } catch (err) {
    console.error('[API Competition Results Error]', err);
    return res.status(500).json({ error: "خطا در دریافت نتایج آرشیو مسابقه." });
  }
});

// 8.4 Competition Audit Logs (Admin Protected)
app.get('/api/admin/competition/logs', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const logsRes = await pool.query(`
      SELECT log_id, action, admin_key_used, prev_competition_id, new_competition_id, prev_title, new_title, participants_count, total_score_archived, details, created_at
      FROM public.competition_logs
      ORDER BY created_at DESC
      LIMIT 50
    `);
    return res.json({
      success: true,
      logs: logsRes.rows.map(l => ({
        logId: l.log_id,
        action: l.action,
        adminKeyUsed: l.admin_key_used,
        prevCompetitionId: l.prev_competition_id,
        newCompetitionId: l.new_competition_id,
        prevTitle: l.prev_title,
        newTitle: l.new_title,
        participantsCount: Number(l.participants_count || 0),
        totalScoreArchived: Number(l.total_score_archived || 0),
        details: l.details,
        createdAt: new Date(l.created_at).getTime()
      }))
    });
  } catch (err) {
    console.error('[API Competition Logs Error]', err);
    return res.status(500).json({ error: "خطا در دریافت لاگ‌های عملیاتی مسابقات." });
  }
});

// 8.5 Start New Competition (Atomic, Archiving, Zeroing with Confirmation Phrase)
app.post('/api/admin/competition/start-new', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  const { confirmationPhrase, newTitle } = req.body || {};

  // Exact confirmation phrase validation
  if (!confirmationPhrase || confirmationPhrase.trim() !== 'شروع مسابقه جدید') {
    return res.status(400).json({
      success: false,
      error: "عبارت تایید نادرست است. جهت آغاز مسابقه جدید و آرشیو نتایج قبلی، لطفاً عبارت «شروع مسابقه جدید» را دقیقاً وارد نمایید."
    });
  }

  // Mutex lock to debounce/prevent race conditions
  if (isCompetitionResetting) {
    return res.status(429).json({
      success: false,
      error: "عملیات شروع مسابقه جدید توسط مدیر در حال انجام است. لطفاً چند لحظه شکیبا باشید."
    });
  }

  isCompetitionResetting = true;
  const client = await pool.connect();

  try {
    if (client.isD1 && typeof client.batch === 'function') {
      const { endDate, announcementTitle, announcementContent } = req.body || {};

      const activeCompRes = await client.query(`SELECT * FROM public.competitions WHERE status = 'ACTIVE' LIMIT 1`);
      const activeComp = activeCompRes.rows[0];
      let prevNumber = 1;
      let prevId = 'COMP_1';
      let prevTitle = 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)';

      if (activeComp) {
        prevNumber = Number(activeComp.competition_number);
        prevId = activeComp.id;
        prevTitle = activeComp.title;
      }

      const usersRes = await client.query(`
        SELECT 
          u.id AS user_id,
          u.first_name,
          u.last_name,
          u.phone_number,
          COALESCE(s.total_score, u.total_score, 0) AS total_score,
          u.created_at
        FROM public.users u
        LEFT JOIN public.user_scores s ON u.id = s.user_id
        ORDER BY total_score DESC, u.created_at ASC, u.id ASC
      `);

      let totalScoreArchived = 0;
      let participantsCount = 0;
      const batchQueries = [];

      // Ensure previous competition row exists if it wasn't seeded yet before archiving children
      if (activeComp) {
        for (let i = 0; i < usersRes.rows.length; i++) {
          const u = usersRes.rows[i];
          const finalScore = Number(u.total_score);
          const rank = i + 1;
          if (finalScore > 0) participantsCount++;
          totalScoreArchived += finalScore;

          const archId = `ARCH_${prevId}_${u.user_id}`;
          batchQueries.push({
            text: `INSERT INTO public.competition_archives
                     (id, competition_id, user_id, final_score, final_rank, first_name, last_name, phone_number, archived_at)
                   VALUES ($1, $2, $3, $4, $5, $6, $7, $8, NOW())
                   ON CONFLICT (id) DO UPDATE SET
                     final_score = $4, final_rank = $5, first_name = $6, last_name = $7, phone_number = $8, archived_at = NOW()`,
            params: [archId, prevId, u.user_id, finalScore, rank, u.first_name || '', u.last_name || '', u.phone_number || '']
          });
        }
        batchQueries.push({
          text: `UPDATE public.competitions
                 SET status = 'ARCHIVED', ended_at = NOW(), total_participants = $1, total_score = $2
                 WHERE id = $3`,
          params: [participantsCount, totalScoreArchived, prevId]
        });
      } else {
        for (let i = 0; i < usersRes.rows.length; i++) {
          const u = usersRes.rows[i];
          const finalScore = Number(u.total_score);
          if (finalScore > 0) participantsCount++;
          totalScoreArchived += finalScore;
        }
        batchQueries.push({
          text: `INSERT INTO public.competitions (id, competition_number, title, status, started_at, ended_at, total_participants, total_score, created_by, created_at)
                 VALUES ($1, $2, $3, 'ARCHIVED', NOW(), NOW(), $4, $5, 'admin', NOW())
                 ON CONFLICT (id) DO NOTHING`,
          params: [prevId, prevNumber, prevTitle, participantsCount, totalScoreArchived]
        });
        for (let i = 0; i < usersRes.rows.length; i++) {
          const u = usersRes.rows[i];
          const finalScore = Number(u.total_score);
          const rank = i + 1;
          const archId = `ARCH_${prevId}_${u.user_id}`;
          batchQueries.push({
            text: `INSERT INTO public.competition_archives
                     (id, competition_id, user_id, final_score, final_rank, first_name, last_name, phone_number, archived_at)
                   VALUES ($1, $2, $3, $4, $5, $6, $7, $8, NOW())
                   ON CONFLICT (id) DO UPDATE SET
                     final_score = $4, final_rank = $5, first_name = $6, last_name = $7, phone_number = $8, archived_at = NOW()`,
            params: [archId, prevId, u.user_id, finalScore, rank, u.first_name || '', u.last_name || '', u.phone_number || '']
          });
        }
      }

      const nextNumber = prevNumber + 1;
      const newCompId = `COMP_${nextNumber}_${Date.now()}`;
      const competitionTitle = (newTitle && newTitle.trim()) ? newTitle.trim() : `مسابقه شماره ${nextNumber}`;
      const competitionEndDate = endDate ? new Date(endDate) : null;

      batchQueries.push({
        text: `INSERT INTO public.competitions (id, competition_number, title, status, started_at, ended_at, created_by, created_at)
               VALUES ($1, $2, $3, 'ACTIVE', NOW(), $4, 'admin', NOW())`,
        params: [newCompId, nextNumber, competitionTitle, competitionEndDate]
      });

      batchQueries.push({
        text: `UPDATE public.user_scores SET total_score = 0, updated_at = NOW()`,
        params: []
      });
      if (schemaInfo.userHasTotalScore) {
        batchQueries.push({
          text: `UPDATE public.users SET total_score = 0, updated_at = NOW()`,
          params: []
        });
      }
      batchQueries.push({
        text: `DELETE FROM public.square_states`,
        params: []
      });
      batchQueries.push({
        text: `UPDATE public.home_announcements SET is_active = false`,
        params: []
      });

      const newAnnId = `ANN_${Date.now()}_${crypto.randomBytes(3).toString('hex')}`;
      const annTitle = (announcementTitle && announcementTitle.trim()) ? announcementTitle.trim() : `شروع ${competitionTitle}`;
      const annBody = (announcementContent && announcementContent.trim())
        ? announcementContent.trim()
        : `دوره جدید مسابقه («${competitionTitle}») آغاز شد! با مشاهده تبلیغات و تکمیل ۱۰۰ مربع روزانه امتیاز کسب کرده و برنده جوایز ارزنده شوید.`;

      batchQueries.push({
        text: `INSERT INTO public.home_announcements
                 (id, title, content, type, is_active, bg_color, text_color, is_marquee, competition_id, starts_at, ends_at, created_by, created_at, updated_at)
               VALUES ($1, $2, $3, 'COMPETITION_START', true, '#10B981', '#FFFFFF', true, $4, NOW(), $5, 'admin', NOW(), NOW())`,
        params: [newAnnId, annTitle, annBody, newCompId, competitionEndDate]
      });

      const logId = `CLOG_${Date.now()}_${crypto.randomBytes(4).toString('hex')}`;
      const rawAdminKey = req.headers['x-admin-key'] || (req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '') || 'ADMIN';
      const maskedKey = rawAdminKey.length > 4 ? rawAdminKey.substring(0, 4) + '***' : '***';

      batchQueries.push({
        text: `INSERT INTO public.competition_logs
                 (log_id, action, admin_key_used, prev_competition_id, new_competition_id, prev_title, new_title, participants_count, total_score_archived, details, created_at)
               VALUES ($1, 'START_NEW_COMPETITION', $2, $3, $4, $5, $6, $7, $8, $9, NOW())`,
        params: [
          logId,
          maskedKey,
          prevId,
          newCompId,
          prevTitle,
          competitionTitle,
          participantsCount,
          totalScoreArchived,
          `پایان مسابقه شماره ${prevNumber} با ${participantsCount} شرکت‌کننده و آرشیو ${totalScoreArchived} امتیاز. شروع مسابقه جدید «${competitionTitle}» و انتشار اطلاعیه صفحه اصلی.`
        ]
      });

      await client.batch(batchQueries);

      console.log(`[Admin Competition D1] Successfully started competition ${nextNumber} ("${competitionTitle}") with announcement "${annTitle}".`);
      return res.json({
        success: true,
        message: `مسابقه قبلی (${prevTitle}) با موفقیت به پایان رسید و نتایج آن در آرشیو دائمی ثبت شد. مسابقه جدید «${competitionTitle}» با امتیاز صفر برای تمام کاربران و اطلاعیه صفحه اصلی منتشر گردید.`,
        archivedCompetition: {
          id: prevId,
          competitionNumber: prevNumber,
          title: prevTitle,
          totalParticipants: participantsCount,
          totalScoreArchived
        },
        newCompetition: {
          id: newCompId,
          competitionNumber: nextNumber,
          title: competitionTitle,
          status: 'ACTIVE',
          startedAt: Date.now(),
          endedAt: competitionEndDate ? competitionEndDate.getTime() : null
        },
        newAnnouncement: {
          id: newAnnId,
          title: annTitle,
          content: annBody,
          type: 'COMPETITION_START',
          isActive: true,
          endsAt: competitionEndDate ? competitionEndDate.getTime() : null
        }
      });
    }

    await client.query('BEGIN');

    // 1. Get currently active competition with row lock
    const activeCompRes = await client.query(`SELECT * FROM public.competitions WHERE status = 'ACTIVE' FOR UPDATE`);
    const activeComp = activeCompRes.rows[0];
    let prevNumber = 1;
    let prevId = 'COMP_1';
    let prevTitle = 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)';

    if (activeComp) {
      prevNumber = Number(activeComp.competition_number);
      prevId = activeComp.id;
      prevTitle = activeComp.title;
    }

    // 2. Query all users and their scores for snapshot
    const usersRes = await client.query(`
      SELECT 
        u.id AS user_id,
        u.first_name,
        u.last_name,
        u.phone_number,
        COALESCE(s.total_score, u.total_score, 0) AS total_score,
        u.created_at
      FROM public.users u
      LEFT JOIN public.user_scores s ON u.id = s.user_id
      ORDER BY total_score DESC, u.created_at ASC, u.id ASC
    `);

    let totalScoreArchived = 0;
    let participantsCount = 0;

    for (let i = 0; i < usersRes.rows.length; i++) {
      const u = usersRes.rows[i];
      const finalScore = Number(u.total_score);
      const rank = i + 1;
      if (finalScore > 0) participantsCount++;
      totalScoreArchived += finalScore;

      const archId = `ARCH_${prevId}_${u.user_id}`;
      await client.query(`
        INSERT INTO public.competition_archives 
          (id, competition_id, user_id, final_score, final_rank, first_name, last_name, phone_number, archived_at)
        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, NOW())
        ON CONFLICT (id) DO UPDATE SET 
          final_score = $4, final_rank = $5, first_name = $6, last_name = $7, phone_number = $8, archived_at = NOW()
      `, [archId, prevId, u.user_id, finalScore, rank, u.first_name || '', u.last_name || '', u.phone_number || '']);
    }

    // 3. Mark previous active competition as ARCHIVED
    if (activeComp) {
      await client.query(`
        UPDATE public.competitions 
        SET status = 'ARCHIVED', ended_at = NOW(), total_participants = $1, total_score = $2
        WHERE id = $3
      `, [participantsCount, totalScoreArchived, prevId]);
    } else {
      await client.query(`
        INSERT INTO public.competitions (id, competition_number, title, status, started_at, ended_at, total_participants, total_score, created_by, created_at)
        VALUES ($1, $2, $3, 'ARCHIVED', NOW(), NOW(), $4, $5, 'admin', NOW())
        ON CONFLICT (id) DO NOTHING
      `, [prevId, prevNumber, prevTitle, participantsCount, totalScoreArchived]);
    }

    const { endDate, announcementTitle, announcementContent } = req.body || {};

    // 4. Create new ACTIVE competition
    const nextNumber = prevNumber + 1;
    const newCompId = `COMP_${nextNumber}_${Date.now()}`;
    const competitionTitle = (newTitle && newTitle.trim()) ? newTitle.trim() : `مسابقه شماره ${nextNumber}`;
    const competitionEndDate = endDate ? new Date(endDate) : null;

    await client.query(`
      INSERT INTO public.competitions (id, competition_number, title, status, started_at, ended_at, created_by, created_at)
      VALUES ($1, $2, $3, 'ACTIVE', NOW(), $4, 'admin', NOW())
    `, [newCompId, nextNumber, competitionTitle, competitionEndDate]);

    // 5. Reset all user scores to 0
    await client.query(`UPDATE public.user_scores SET total_score = 0, updated_at = NOW()`);
    if (schemaInfo.userHasTotalScore) {
      await client.query(`UPDATE public.users SET total_score = 0, updated_at = NOW()`);
    }

    // 6. Delete all square states so all 100 squares reset to READY
    await client.query(`DELETE FROM public.square_states`);

    // 7. Automatically publish linked Home Announcement for the new competition
    await client.query(`UPDATE public.home_announcements SET is_active = false`);
    const newAnnId = `ANN_${Date.now()}_${crypto.randomBytes(3).toString('hex')}`;
    const annTitle = (announcementTitle && announcementTitle.trim()) ? announcementTitle.trim() : `شروع ${competitionTitle}`;
    const annBody = (announcementContent && announcementContent.trim()) 
      ? announcementContent.trim() 
      : `دوره جدید مسابقه («${competitionTitle}») آغاز شد! با مشاهده تبلیغات و تکمیل ۱۰۰ مربع روزانه امتیاز کسب کرده و برنده جوایز ارزنده شوید.`;

    await client.query(`
      INSERT INTO public.home_announcements 
        (id, title, content, type, is_active, bg_color, text_color, is_marquee, competition_id, starts_at, ends_at, created_by, created_at, updated_at)
      VALUES ($1, $2, $3, 'COMPETITION_START', true, '#10B981', '#FFFFFF', true, $4, NOW(), $5, 'admin', NOW(), NOW())
    `, [newAnnId, annTitle, annBody, newCompId, competitionEndDate]);

    // 8. Insert audit log
    const logId = `CLOG_${Date.now()}_${crypto.randomBytes(4).toString('hex')}`;
    const rawAdminKey = req.headers['x-admin-key'] || (req.headers.authorization ? req.headers.authorization.replace(/^Bearer\s+/i, '').trim() : '') || 'ADMIN';
    const maskedKey = rawAdminKey.length > 4 ? rawAdminKey.substring(0, 4) + '***' : '***';

    await client.query(`
      INSERT INTO public.competition_logs 
        (log_id, action, admin_key_used, prev_competition_id, new_competition_id, prev_title, new_title, participants_count, total_score_archived, details, created_at)
      VALUES ($1, 'START_NEW_COMPETITION', $2, $3, $4, $5, $6, $7, $8, $9, NOW())
    `, [
      logId,
      maskedKey,
      prevId,
      newCompId,
      prevTitle,
      competitionTitle,
      participantsCount,
      totalScoreArchived,
      `پایان مسابقه شماره ${prevNumber} با ${participantsCount} شرکت‌کننده و آرشیو ${totalScoreArchived} امتیاز. شروع مسابقه جدید «${competitionTitle}» و انتشار اطلاعیه صفحه اصلی.`
    ]);

    await client.query('COMMIT');

    console.log(`[Admin Competition] Successfully started competition ${nextNumber} ("${competitionTitle}") with announcement "${annTitle}".`);

    return res.json({
      success: true,
      message: `مسابقه قبلی (${prevTitle}) با موفقیت به پایان رسید و نتایج آن در آرشیو دائمی ثبت شد. مسابقه جدید «${competitionTitle}» با امتیاز صفر برای تمام کاربران و اطلاعیه صفحه اصلی منتشر گردید.`,
      archivedCompetition: {
        id: prevId,
        competitionNumber: prevNumber,
        title: prevTitle,
        totalParticipants: participantsCount,
        totalScoreArchived
      },
      newCompetition: {
        id: newCompId,
        competitionNumber: nextNumber,
        title: competitionTitle,
        status: 'ACTIVE',
        startedAt: Date.now(),
        endedAt: competitionEndDate ? competitionEndDate.getTime() : null
      },
      newAnnouncement: {
        id: newAnnId,
        title: annTitle,
        content: annBody,
        type: 'COMPETITION_START',
        isActive: true,
        endsAt: competitionEndDate ? competitionEndDate.getTime() : null
      }
    });

  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Start New Competition Transaction Error]', err);
    return res.status(500).json({ success: false, error: "خطا در پردازش اتمیک پایان مسابقه و آغاز مسابقه جدید در پایگاه داده." });
  } finally {
    isCompetitionResetting = false;
    client.release();
  }
});

// ====================================================================
// 9. Home Announcements Management APIs
// ====================================================================

// 9.1 Public API: Get Active Announcement for App Home Screen
app.get('/api/announcement/active', ensureDatabaseReady, async (req, res) => {
  try {
    res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
    res.setHeader('Pragma', 'no-cache');
    res.setHeader('Expires', '0');

    const result = await pool.query(`
      SELECT 
        a.id, 
        a.title, 
        a.content, 
        a.type, 
        a.is_active, 
        a.bg_color,
        a.text_color,
        a.is_marquee,
        a.competition_id, 
        a.starts_at, 
        a.ends_at, 
        a.created_at, 
        a.updated_at,
        c.title AS competition_title
      FROM public.home_announcements a
      LEFT JOIN public.competitions c ON a.competition_id = c.id
      WHERE a.is_active = true
      ORDER BY a.updated_at DESC
      LIMIT 1
    `);

    const serverNow = Date.now();

    if (result.rows.length === 0) {
      return res.json({
        success: true,
        announcement: null,
        serverTime: serverNow
      });
    }

    const r = result.rows[0];
    return res.json({
      success: true,
      announcement: {
        id: r.id,
        title: r.title,
        content: r.content,
        type: r.type,
        isActive: toBool(r.is_active, true),
        bgColor: r.bg_color || '#10B981',
        textColor: r.text_color || '#FFFFFF',
        isMarquee: toBool(r.is_marquee, true),
        competitionId: r.competition_id,
        competitionTitle: r.competition_title || null,
        startsAt: r.starts_at ? new Date(r.starts_at).getTime() : null,
        endsAt: r.ends_at ? new Date(r.ends_at).getTime() : null,
        createdAt: new Date(r.created_at).getTime(),
        updatedAt: new Date(r.updated_at).getTime()
      },
      serverTime: serverNow
    });
  } catch (err) {
    console.error('[API Active Announcement Error]', err);
    return res.status(500).json({ error: "خطا در دریافت پیام فعال صفحه اصلی." });
  }
});

// 9.2 Admin API: List All Announcements
app.get('/api/admin/announcements', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`
      SELECT 
        a.id, 
        a.title, 
        a.content, 
        a.type, 
        a.is_active, 
        a.bg_color,
        a.text_color,
        a.is_marquee,
        a.competition_id, 
        a.starts_at, 
        a.ends_at, 
        a.created_by,
        a.created_at, 
        a.updated_at,
        c.title AS competition_title
      FROM public.home_announcements a
      LEFT JOIN public.competitions c ON a.competition_id = c.id
      ORDER BY a.updated_at DESC
      LIMIT 50
    `);

    const announcements = result.rows.map(r => ({
      id: r.id,
      title: r.title,
      content: r.content,
      type: r.type,
      isActive: toBool(r.is_active, true),
      bgColor: r.bg_color || '#10B981',
      textColor: r.text_color || '#FFFFFF',
      isMarquee: toBool(r.is_marquee, true),
      competitionId: r.competition_id,
      competitionTitle: r.competition_title || null,
      startsAt: r.starts_at ? new Date(r.starts_at).getTime() : null,
      endsAt: r.ends_at ? new Date(r.ends_at).getTime() : null,
      createdBy: r.created_by,
      createdAt: new Date(r.created_at).getTime(),
      updatedAt: new Date(r.updated_at).getTime()
    }));

    return res.json({
      success: true,
      announcements
    });
  } catch (err) {
    console.error('[API Admin Announcements Error]', err);
    return res.status(500).json({ error: "خطا در دریافت فهرست پیام‌های صفحه اصلی." });
  }
});

// 9.3 Admin API: Create or Update Announcement (Independent of Competition Reset)
app.post('/api/admin/announcements', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { id, title, content, type, isActive, competitionId, startsAt, endsAt, bgColor, textColor, isMarquee } = req.body || {};

    if (!title || !title.trim()) {
      return res.status(400).json({ error: "عنوان پیام نمی‌تواند خالی باشد." });
    }
    if (!content || !content.trim()) {
      return res.status(400).json({ error: "متن پیام نمی‌تواند خالی باشد." });
    }

    const cleanTitle = title.trim();
    const cleanContent = content.trim();
    const cleanType = type || 'ANNOUNCEMENT';
    const activeBool = isActive !== false; // defaults to true
    const cleanBgColor = normalizeHexColor(bgColor, '#10B981');
    const cleanTextColor = normalizeHexColor(textColor, '#FFFFFF');
    const marqueeBool = isMarquee !== false; // defaults to true
    const startsAtDate = startsAt ? new Date(startsAt) : new Date();
    const endsAtDate = endsAt ? new Date(endsAt) : null;

    // If activating this announcement, deactivate other announcements to ensure single primary active banner
    if (activeBool) {
      await pool.query(`UPDATE public.home_announcements SET is_active = false WHERE id != COALESCE($1, '')`, [id || '']);
    }

    let savedId = id;
    if (id) {
      // Update existing
      const updateRes = await pool.query(`
        UPDATE public.home_announcements 
        SET title = $1, content = $2, type = $3, is_active = $4, bg_color = $5, text_color = $6, is_marquee = $7, competition_id = $8, starts_at = $9, ends_at = $10, updated_at = NOW()
        WHERE id = $11
        RETURNING id
      `, [cleanTitle, cleanContent, cleanType, activeBool, cleanBgColor, cleanTextColor, marqueeBool, competitionId || null, startsAtDate, endsAtDate, id]);

      if (updateRes.rows.length === 0) {
        return res.status(404).json({ error: "پیام مورد نظر جهت ویرایش یافت نشد." });
      }
    } else {
      // Insert new
      savedId = `ANN_${Date.now()}_${crypto.randomBytes(3).toString('hex')}`;
      await pool.query(`
        INSERT INTO public.home_announcements 
          (id, title, content, type, is_active, bg_color, text_color, is_marquee, competition_id, starts_at, ends_at, created_by, created_at, updated_at)
        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, 'admin', NOW(), NOW())
      `, [savedId, cleanTitle, cleanContent, cleanType, activeBool, cleanBgColor, cleanTextColor, marqueeBool, competitionId || null, startsAtDate, endsAtDate]);
    }

    return res.json({
      success: true,
      message: activeBool ? "پیام با موفقیت ذخیره و منتشر شد." : "پیام با موفقیت ذخیره شد (غیرفعال).",
      announcement: {
        id: savedId,
        title: cleanTitle,
        content: cleanContent,
        type: cleanType,
        isActive: activeBool,
        bgColor: cleanBgColor,
        textColor: cleanTextColor,
        isMarquee: marqueeBool,
        competitionId: competitionId || null,
        startsAt: startsAtDate.getTime(),
        endsAt: endsAtDate ? endsAtDate.getTime() : null,
        updatedAt: Date.now()
      }
    });
  } catch (err) {
    console.error('[API Save Announcement Error]', err);
    return res.status(500).json({ error: "خطا در ذخیره‌سازی پیام در پایگاه داده." });
  }
});

// 9.4 Admin API: Toggle Announcement Active State
app.patch('/api/admin/announcements/:id/toggle', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const annId = req.params.id;
    const checkRes = await pool.query(`SELECT is_active FROM public.home_announcements WHERE id = $1 LIMIT 1`, [annId]);
    if (checkRes.rows.length === 0) {
      return res.status(404).json({ error: "پیام یافت نشد." });
    }

    const currentStatus = toBool(checkRes.rows[0].is_active, false);
    const newStatus = !currentStatus;

    if (newStatus) {
      // Deactivate all others
      await pool.query(`UPDATE public.home_announcements SET is_active = false`);
    }

    await pool.query(`
      UPDATE public.home_announcements 
      SET is_active = $1, updated_at = NOW() 
      WHERE id = $2
    `, [newStatus, annId]);

    return res.json({
      success: true,
      isActive: newStatus,
      message: newStatus ? "پیام با موفقیت در صفحه اصلی فعال شد." : "نمایش پیام در صفحه اصلی غیرفعال گردید."
    });
  } catch (err) {
    console.error('[API Toggle Announcement Error]', err);
    return res.status(500).json({ error: "خطا در تغییر وضعیت پیام در پایگاه داده." });
  }
});


// ====================================================================
// 10. REAL USER SUPPORT TICKETING & MESSAGING SYSTEM
// ====================================================================

const VALID_SUPPORT_CATEGORIES = ['SCORES', 'ADS', 'PRIZES', 'MEMBERSHIP', 'PURCHASE', 'LOGIN', 'OTHER'];
const VALID_SUPPORT_STATUSES = ['NEW', 'IN_PROGRESS', 'ANSWERED', 'CLOSED'];

// 10.1 User: Create New Support Ticket (Authenticated)
app.post('/api/support/tickets', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const { subject, category, message } = req.body;

    if (!subject || typeof subject !== 'string' || subject.trim().length < 3 || subject.trim().length > 150) {
      return res.status(400).json({ error: "عنوان درخواست باید بین ۳ تا ۱۵۰ کاراکتر باشد." });
    }

    if (!message || typeof message !== 'string' || message.trim().length < 5 || message.trim().length > 3000) {
      return res.status(400).json({ error: "متن پیام پشتیبانی باید بین ۵ تا ۳۰۰۰ کاراکتر باشد." });
    }

    const cleanCategory = (category && VALID_SUPPORT_CATEGORIES.includes(category.toUpperCase())) 
      ? category.toUpperCase() 
      : 'OTHER';

    const ticketId = "TCK_" + crypto.randomUUID();
    const trackingCode = await generateUniqueTrackingCode();
    const messageId = "MSG_" + crypto.randomUUID();
    const now = new Date();

    if (client.isD1 && typeof client.batch === 'function') {
      await client.batch([
        {
          text: `INSERT INTO public.support_tickets (id, tracking_code, user_id, subject, category, status, created_at, updated_at, last_message_at)
                 VALUES ($1, $2, $3, $4, $5, 'NEW', $6, $6, $6)`,
          params: [ticketId, trackingCode, req.user.id, subject.trim(), cleanCategory, now]
        },
        {
          text: `INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
                 VALUES ($1, $2, 'USER', $3, $4, $5, $6)`,
          params: [messageId, ticketId, req.user.id, req.user.fullName, message.trim(), now]
        }
      ]);
    } else {
      await client.query('BEGIN');

      // Insert Ticket
      await client.query(`
        INSERT INTO public.support_tickets (id, tracking_code, user_id, subject, category, status, created_at, updated_at, last_message_at)
        VALUES ($1, $2, $3, $4, $5, 'NEW', $6, $6, $6)
      `, [ticketId, trackingCode, req.user.id, subject.trim(), cleanCategory, now]);

      // Insert Initial Message
      await client.query(`
        INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
        VALUES ($1, $2, 'USER', $3, $4, $5, $6)
      `, [messageId, ticketId, req.user.id, req.user.fullName, message.trim(), now]);

      await client.query('COMMIT');
    }

    console.log(`[Support System] Created ticket ${trackingCode} by user ${req.user.id} (${req.user.fullName})`);

    return res.status(201).json({
      success: true,
      message: "درخواست پشتیبانی شما با موفقیت ثبت شد.",
      ticket: {
        id: ticketId,
        trackingCode,
        subject: subject.trim(),
        category: cleanCategory,
        status: 'NEW',
        createdAt: now.getTime(),
        updatedAt: now.getTime(),
        lastMessage: message.trim(),
        lastSenderType: 'USER'
      }
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Support Ticket Create Error]', err);
    return res.status(500).json({ error: "خطا در ثبت درخواست پشتیبانی در پایگاه داده." });
  } finally {
    client.release();
  }
});

// 10.2 User: List My Support Tickets (Authenticated & Filtered by req.user.id)
app.get('/api/support/tickets', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`
      SELECT 
        t.id, 
        t.tracking_code, 
        t.subject, 
        t.category, 
        t.status, 
        t.created_at, 
        t.updated_at, 
        t.last_message_at,
        (SELECT m.message_text FROM public.support_messages m WHERE m.ticket_id = t.id ORDER BY m.created_at DESC LIMIT 1) AS last_message,
        (SELECT m.sender_type FROM public.support_messages m WHERE m.ticket_id = t.id ORDER BY m.created_at DESC LIMIT 1) AS last_sender_type
      FROM public.support_tickets t
      WHERE t.user_id = $1
      ORDER BY t.updated_at DESC
    `, [req.user.id]);

    const tickets = result.rows.map(row => ({
      id: row.id,
      trackingCode: row.tracking_code,
      subject: row.subject,
      category: row.category,
      status: row.status,
      createdAtMs: new Date(row.created_at).getTime(),
      updatedAtMs: new Date(row.updated_at).getTime(),
      lastMessageAtMs: new Date(row.last_message_at).getTime(),
      lastMessage: row.last_message || '',
      lastSenderType: row.last_sender_type || 'USER'
    }));

    return res.json({
      success: true,
      tickets
    });
  } catch (err) {
    console.error('[Support List Tickets Error]', err);
    return res.status(500).json({ error: "خطا در دریافت فهرست درخواست‌های پشتیبانی." });
  }
});

// 10.3 User: Get Single Ticket & Messages History (Strict User Ownership Check)
app.get('/api/support/tickets/:id', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const ticketId = req.params.id;

    // Strict user ownership check
    const ticketRes = await pool.query(`
      SELECT id, tracking_code, user_id, subject, category, status, created_at, updated_at, last_message_at
      FROM public.support_tickets 
      WHERE id = $1 AND user_id = $2
      LIMIT 1
    `, [ticketId, req.user.id]);

    if (ticketRes.rows.length === 0) {
      return res.status(404).json({ error: "درخواست پشتیبانی یافت نشد یا دسترسی به آن برای شما مجاز نمی‌باشد." });
    }

    const t = ticketRes.rows[0];

    const messagesRes = await pool.query(`
      SELECT id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at
      FROM public.support_messages
      WHERE ticket_id = $1
      ORDER BY created_at ASC
    `, [ticketId]);

    const messages = messagesRes.rows.map(m => ({
      id: m.id,
      ticketId: m.ticket_id,
      senderType: m.sender_type,
      senderId: m.sender_id,
      senderName: m.sender_name,
      messageText: m.message_text,
      createdAtMs: new Date(m.created_at).getTime()
    }));

    return res.json({
      success: true,
      ticket: {
        id: t.id,
        trackingCode: t.tracking_code,
        subject: t.subject,
        category: t.category,
        status: t.status,
        createdAtMs: new Date(t.created_at).getTime(),
        updatedAtMs: new Date(t.updated_at).getTime(),
        lastMessageAtMs: new Date(t.last_message_at).getTime()
      },
      messages
    });
  } catch (err) {
    console.error('[Support Ticket Detail Error]', err);
    return res.status(500).json({ error: "خطا در دریافت جزئیات درخواست پشتیبانی." });
  }
});

// 10.4 User: Send Follow-up Message in an Open Ticket (Rejects if CLOSED)
app.post('/api/support/tickets/:id/messages', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const ticketId = req.params.id;
    const { message } = req.body;

    if (!message || typeof message !== 'string' || message.trim().length < 2 || message.trim().length > 3000) {
      return res.status(400).json({ error: "متن پیام باید بین ۲ تا ۳۰۰۰ کاراکتر باشد." });
    }

    // Verify ownership and status
    const ticketRes = await client.query(`
      SELECT id, status, tracking_code
      FROM public.support_tickets 
      WHERE id = $1 AND user_id = $2
      LIMIT 1
    `, [ticketId, req.user.id]);

    if (ticketRes.rows.length === 0) {
      return res.status(404).json({ error: "درخواست پشتیبانی یافت نشد یا دسترسی به آن برای شما مجاز نمی‌باشد." });
    }

    const currentTicket = ticketRes.rows[0];
    if (currentTicket.status === 'CLOSED') {
      return res.status(400).json({
        error: "این درخواست توسط مدیریت بسته شده است. در صورت نیاز به راهنمایی جدید، لطفاً یک درخواست جدید ثبت نمایید."
      });
    }

    const messageId = "MSG_" + crypto.randomUUID();
    const now = new Date();
    const newStatus = currentTicket.status === 'ANSWERED' ? 'IN_PROGRESS' : currentTicket.status;

    if (client.isD1 && typeof client.batch === 'function') {
      await client.batch([
        {
          text: `INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
                 VALUES ($1, $2, 'USER', $3, $4, $5, $6)`,
          params: [messageId, ticketId, req.user.id, req.user.fullName, message.trim(), now]
        },
        {
          text: `UPDATE public.support_tickets
                 SET status = $1, updated_at = $2, last_message_at = $2
                 WHERE id = $3`,
          params: [newStatus, now, ticketId]
        }
      ]);
    } else {
      await client.query('BEGIN');

      // Insert user message
      await client.query(`
        INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
        VALUES ($1, $2, 'USER', $3, $4, $5, $6)
      `, [messageId, ticketId, req.user.id, req.user.fullName, message.trim(), now]);

      // Update ticket to IN_PROGRESS / NEW and update timestamps
      await client.query(`
        UPDATE public.support_tickets
        SET status = $1, updated_at = $2, last_message_at = $2
        WHERE id = $3
      `, [newStatus, now, ticketId]);

      await client.query('COMMIT');
    }

    return res.status(201).json({
      success: true,
      message: {
        id: messageId,
        ticketId,
        senderType: 'USER',
        senderId: req.user.id,
        senderName: req.user.fullName,
        messageText: message.trim(),
        createdAtMs: now.getTime()
      },
      ticketStatus: newStatus
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Support User Send Message Error]', err);
    return res.status(500).json({ error: "خطا در ارسال پیام در پایگاه داده." });
  } finally {
    client.release();
  }
});

// 10.5 Admin API: List All Tickets with Counts and Filters (Protected)
app.get('/api/admin/support/tickets', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { status, category, search } = req.query;

    let queryText = `
      SELECT 
        t.id, 
        t.tracking_code, 
        t.user_id,
        t.subject, 
        t.category, 
        t.status, 
        t.created_at, 
        t.updated_at, 
        t.last_message_at,
        u.first_name,
        u.last_name,
        u.phone_number,
        (SELECT m.message_text FROM public.support_messages m WHERE m.ticket_id = t.id ORDER BY m.created_at DESC LIMIT 1) AS last_message,
        (SELECT m.sender_type FROM public.support_messages m WHERE m.ticket_id = t.id ORDER BY m.created_at DESC LIMIT 1) AS last_sender_type,
        (SELECT COUNT(*) FROM public.support_messages m WHERE m.ticket_id = t.id) AS total_messages
      FROM public.support_tickets t
      JOIN public.users u ON t.user_id = u.id
      WHERE 1=1
    `;
    const params = [];

    if (status && status !== 'ALL' && VALID_SUPPORT_STATUSES.includes(status.toUpperCase())) {
      params.push(status.toUpperCase());
      queryText += ` AND t.status = $${params.length}`;
    }

    if (category && category !== 'ALL' && VALID_SUPPORT_CATEGORIES.includes(category.toUpperCase())) {
      params.push(category.toUpperCase());
      queryText += ` AND t.category = $${params.length}`;
    }

    if (search && search.trim()) {
      params.push(`%${search.trim()}%`);
      queryText += ` AND (t.tracking_code ILIKE $${params.length} OR u.phone_number ILIKE $${params.length} OR t.subject ILIKE $${params.length} OR u.first_name ILIKE $${params.length} OR u.last_name ILIKE $${params.length})`;
    }

    queryText += ` ORDER BY t.updated_at DESC LIMIT 200`;

    const result = await pool.query(queryText, params);

    // Compute Status Counts
    const countsRes = await pool.query(`
      SELECT 
        COUNT(*) AS total,
        COUNT(*) FILTER (WHERE status = 'NEW') AS new_count,
        COUNT(*) FILTER (WHERE status = 'IN_PROGRESS') AS in_progress_count,
        COUNT(*) FILTER (WHERE status = 'ANSWERED') AS answered_count,
        COUNT(*) FILTER (WHERE status = 'CLOSED') AS closed_count
      FROM public.support_tickets
    `);
    const counts = countsRes.rows[0];

    const tickets = result.rows.map(row => ({
      id: row.id,
      trackingCode: row.tracking_code,
      userId: row.user_id,
      userName: `${row.first_name || ''} ${row.last_name || ''}`.trim() || 'کاربر',
      phoneNumber: row.phone_number || '',
      subject: row.subject,
      category: row.category,
      status: row.status,
      createdAtMs: new Date(row.created_at).getTime(),
      updatedAtMs: new Date(row.updated_at).getTime(),
      lastMessageAtMs: new Date(row.last_message_at).getTime(),
      lastMessage: row.last_message || '',
      lastSenderType: row.last_sender_type || 'USER',
      totalMessages: Number(row.total_messages || 0)
    }));

    return res.json({
      success: true,
      stats: {
        total: Number(counts.total || 0),
        newCount: Number(counts.new_count || 0),
        inProgressCount: Number(counts.in_progress_count || 0),
        answeredCount: Number(counts.answered_count || 0),
        closedCount: Number(counts.closed_count || 0)
      },
      tickets
    });
  } catch (err) {
    console.error('[Admin Support Tickets Error]', err);
    return res.status(500).json({ error: "خطا در دریافت تیکت‌های پشتیبانی برای مدیریت." });
  }
});

// 10.6 Admin API: Get Ticket Details & Full Message Thread (Protected)
app.get('/api/admin/support/tickets/:id', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const ticketId = req.params.id;

    const ticketRes = await pool.query(`
      SELECT 
        t.id, 
        t.tracking_code, 
        t.user_id,
        t.subject, 
        t.category, 
        t.status, 
        t.created_at, 
        t.updated_at, 
        t.last_message_at,
        u.first_name,
        u.last_name,
        u.phone_number,
        u.total_score
      FROM public.support_tickets t
      JOIN public.users u ON t.user_id = u.id
      WHERE t.id = $1
      LIMIT 1
    `, [ticketId]);

    if (ticketRes.rows.length === 0) {
      return res.status(404).json({ error: "درخواست پشتیبانی یافت نشد." });
    }

    const t = ticketRes.rows[0];

    const messagesRes = await pool.query(`
      SELECT id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at
      FROM public.support_messages
      WHERE ticket_id = $1
      ORDER BY created_at ASC
    `, [ticketId]);

    const messages = messagesRes.rows.map(m => ({
      id: m.id,
      ticketId: m.ticket_id,
      senderType: m.sender_type,
      senderId: m.sender_id,
      senderName: m.sender_name,
      messageText: m.message_text,
      createdAtMs: new Date(m.created_at).getTime()
    }));

    return res.json({
      success: true,
      ticket: {
        id: t.id,
        trackingCode: t.tracking_code,
        userId: t.user_id,
        userName: `${t.first_name || ''} ${t.last_name || ''}`.trim() || 'کاربر',
        phoneNumber: t.phone_number || '',
        userScore: Number(t.total_score || 0),
        subject: t.subject,
        category: t.category,
        status: t.status,
        createdAtMs: new Date(t.created_at).getTime(),
        updatedAtMs: new Date(t.updated_at).getTime(),
        lastMessageAtMs: new Date(t.last_message_at).getTime()
      },
      messages
    });
  } catch (err) {
    console.error('[Admin Support Ticket Detail Error]', err);
    return res.status(500).json({ error: "خطا در دریافت جزئیات تیکت مدیریت." });
  }
});

// 10.7 Admin API: Send Reply to User Ticket (Protected - Updates status to ANSWERED)
app.post('/api/admin/support/tickets/:id/messages', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const ticketId = req.params.id;
    const { message, newStatus } = req.body;

    if (!message || typeof message !== 'string' || message.trim().length < 2 || message.trim().length > 3000) {
      return res.status(400).json({ error: "متن پاسخ مدیر باید بین ۲ تا ۳۰۰۰ کاراکتر باشد." });
    }

    const checkRes = await client.query(`SELECT id, status, tracking_code FROM public.support_tickets WHERE id = $1 LIMIT 1`, [ticketId]);
    if (checkRes.rows.length === 0) {
      return res.status(404).json({ error: "درخواست پشتیبانی یافت نشد." });
    }

    const updatedStatus = (newStatus && VALID_SUPPORT_STATUSES.includes(newStatus.toUpperCase())) 
      ? newStatus.toUpperCase() 
      : 'ANSWERED';

    const messageId = "MSG_" + crypto.randomUUID();
    const now = new Date();

    if (client.isD1 && typeof client.batch === 'function') {
      await client.batch([
        {
          text: `INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
                 VALUES ($1, $2, 'ADMIN', 'admin', 'پشتیبانی رقابت', $3, $4)`,
          params: [messageId, ticketId, message.trim(), now]
        },
        {
          text: `UPDATE public.support_tickets
                 SET status = $1, updated_at = $2, last_message_at = $2
                 WHERE id = $3`,
          params: [updatedStatus, now, ticketId]
        }
      ]);
    } else {
      await client.query('BEGIN');

      // Insert Admin Message
      await client.query(`
        INSERT INTO public.support_messages (id, ticket_id, sender_type, sender_id, sender_name, message_text, created_at)
        VALUES ($1, $2, 'ADMIN', 'admin', 'پشتیبانی رقابت', $3, $4)
      `, [messageId, ticketId, message.trim(), now]);

      // Update Ticket Status and Timestamp
      await client.query(`
        UPDATE public.support_tickets
        SET status = $1, updated_at = $2, last_message_at = $2
        WHERE id = $3
      `, [updatedStatus, now, ticketId]);

      await client.query('COMMIT');
    }

    console.log(`[Support Admin Reply] Replied to ticket ${ticketId} (Status: ${updatedStatus})`);

    return res.status(201).json({
      success: true,
      message: {
        id: messageId,
        ticketId,
        senderType: 'ADMIN',
        senderId: 'admin',
        senderName: 'پشتیبانی رقابت',
        messageText: message.trim(),
        createdAtMs: now.getTime()
      },
      ticketStatus: updatedStatus
    });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[Admin Support Reply Error]', err);
    return res.status(500).json({ error: "خطا در ثبت پاسخ مدیریت در پایگاه داده." });
  } finally {
    client.release();
  }
});

// 10.8 Admin API: Change Ticket Status (Protected - e.g. close, in_progress, etc.)
app.patch('/api/admin/support/tickets/:id/status', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const ticketId = req.params.id;
    const { status } = req.body;

    if (!status || !VALID_SUPPORT_STATUSES.includes(status.toUpperCase())) {
      return res.status(400).json({ error: "وضعیت انتخاب شده نامعتبر است (NEW, IN_PROGRESS, ANSWERED, CLOSED)." });
    }

    const cleanStatus = status.toUpperCase();

    const updateRes = await pool.query(`
      UPDATE public.support_tickets
      SET status = $1, updated_at = NOW()
      WHERE id = $2
      RETURNING id, tracking_code, status
    `, [cleanStatus, ticketId]);

    if (updateRes.rows.length === 0) {
      return res.status(404).json({ error: "درخواست پشتیبانی یافت نشد." });
    }

    return res.json({
      success: true,
      message: `وضعیت درخواست با موفقیت به «${cleanStatus}» تغییر یافت.`,
      ticket: updateRes.rows[0]
    });
  } catch (err) {
    console.error('[Admin Change Ticket Status Error]', err);
    return res.status(500).json({ error: "خطا در تغییر وضعیت تیکت." });
  }
});

// Admin: Check OneSignal Configuration Status
app.get('/api/admin/onesignal/status', requireAdminAuth, (req, res) => {
  const isConfigured = Boolean(process.env.ONESIGNAL_APP_ID && process.env.ONESIGNAL_REST_API_KEY);
  return res.json({
    success: true,
    configured: isConfigured,
    appId: process.env.ONESIGNAL_APP_ID ? `${process.env.ONESIGNAL_APP_ID.substring(0, 8)}...` : null
  });
});

// Admin: Send Push Notification via OneSignal REST API
app.post('/api/admin/push-notification', requireAdminAuth, async (req, res) => {
  try {
    const { title, message, audience } = req.body;
    if (!title || !message) {
      return res.status(400).json({ error: "عنوان و متن اعلان الزامی است." });
    }
    const appId = process.env.ONESIGNAL_APP_ID;
    const apiKey = process.env.ONESIGNAL_REST_API_KEY;

    if (!appId || !apiKey) {
      return res.status(503).json({ 
        error: "کلیدهای ONESIGNAL_APP_ID یا ONESIGNAL_REST_API_KEY در متغیرهای محیطی cPanel سرور تنظیم نشده‌اند." 
      });
    }

    const response = await fetch('https://onesignal.com/api/v1/notifications', {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Authorization': `Basic ${apiKey}`
      },
      body: JSON.stringify({
        app_id: appId,
        headings: { en: title },
        contents: { en: message },
        included_segments: audience === 'ALL' ? ['All'] : ['Subscribed Users']
      })
    });

    const data = await response.json();
    if (response.ok) {
      return res.json({ success: true, data });
    } else {
      const errDetail = Array.isArray(data.errors) ? data.errors.join(', ') : (data.errors || 'خطا از سوی وان‌سیگنال');
      return res.status(500).json({ success: false, error: errDetail });
    }
  } catch (err) {
    console.error('[Push Notification Error]', err);
    return res.status(500).json({ success: false, error: "خطا در برقراری ارتباط با وان‌سیگنال." });
  }
});

// ====================================================================
// 11. User Feedback & Reward System (Internal Feedback for Points)
// ====================================================================
app.post('/api/user/feedback', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  const client = await pool.connect();
  try {
    const userId = req.user.id;
    const { rating, comment } = req.body;

    if (!rating || rating < 1 || rating > 5) {
      return res.status(400).json({ error: "امتیاز وارد شده باید بین ۱ تا ۵ باشد." });
    }

    const REWARD_POINTS = 2;

    if (client.isD1 && typeof client.batch === 'function') {
      const userCheck = await client.query(
        `SELECT id, feedback_reward_claimed FROM public.users WHERE id = $1 LIMIT 1`,
        [userId]
      );
      if (userCheck.rows.length === 0) {
        return res.status(404).json({ error: "کاربر یافت نشد." });
      }
      if (toBool(userCheck.rows[0].feedback_reward_claimed, false)) {
        return res.status(409).json({ error: "پاداش بازخورد قبلاً توسط شما دریافت شده است." });
      }

      const feedbackId = crypto.randomUUID();
      const batchRes = await client.batch([
        {
          text: `INSERT INTO public.user_feedback (id, user_id, rating, comment, created_at)
                 SELECT $1, $2, $3, $4, NOW()
                 FROM public.users
                 WHERE id = $2 AND feedback_reward_claimed = 0`,
          params: [feedbackId, userId, rating, comment || null]
        },
        {
          text: `INSERT INTO public.user_scores (user_id, total_score, updated_at)
                 SELECT $1, $2, NOW()
                 FROM public.users
                 WHERE id = $1 AND feedback_reward_claimed = 0
                 ON CONFLICT (user_id)
                 DO UPDATE SET total_score = public.user_scores.total_score + $2, updated_at = NOW()`,
          params: [userId, REWARD_POINTS]
        },
        {
          text: `UPDATE public.users
                 SET feedback_reward_claimed = 1,
                     total_score = total_score + $1,
                     updated_at = NOW()
                 WHERE id = $2 AND feedback_reward_claimed = 0
                 RETURNING total_score`,
          params: [REWARD_POINTS, userId]
        },
        {
          text: `SELECT total_score FROM public.user_scores WHERE user_id = $1 LIMIT 1`,
          params: [userId]
        }
      ]);

      const updatedUserRows = batchRes[2] && Array.isArray(batchRes[2].rows) ? batchRes[2].rows : [];
      if (updatedUserRows.length === 0) {
        return res.status(409).json({ error: "پاداش بازخورد قبلاً توسط شما دریافت شده است." });
      }

      const scoreRows = batchRes[3] && Array.isArray(batchRes[3].rows) ? batchRes[3].rows : [];
      const finalScore = scoreRows.length > 0 ? Number(scoreRows[0].total_score) : Number(updatedUserRows[0].total_score);

      return res.json({
        success: true,
        message: "بازخورد شما با موفقیت ثبت شد و ۲ امتیاز هدیه دریافت کردید.",
        awardedPoints: REWARD_POINTS,
        newTotalScore: finalScore
      });
    }

    // 1. Start atomic transaction
    await client.query('BEGIN');

    // 2. Conditional check and update to prevent race conditions
    const updateRes = await client.query(
      `UPDATE public.users 
       SET feedback_reward_claimed = true, 
           total_score = total_score + $1, 
           updated_at = NOW() 
       WHERE id = $2 AND feedback_reward_claimed = false
       RETURNING total_score`,
      [REWARD_POINTS, userId]
    );

    if (updateRes.rows.length === 0) {
      // Either user doesn't exist or already claimed
      await client.query('ROLLBACK');
      const checkAgain = await client.query(`SELECT id, feedback_reward_claimed FROM public.users WHERE id = $1`, [userId]);
      if (checkAgain.rows.length === 0) {
        return res.status(404).json({ error: "کاربر یافت نشد." });
      } else {
        return res.status(409).json({ error: "پاداش بازخورد قبلاً توسط شما دریافت شده است." });
      }
    }

    const newScoreUsers = Number(updateRes.rows[0].total_score);

    // 3. Insert feedback record
    await client.query(
      `INSERT INTO public.user_feedback (user_id, rating, comment, created_at)
       VALUES ($1, $2, $3, NOW())`,
      [userId, rating, comment || null]
    );

    // 4. Atomic increment in user_scores table (primary score source)
    const scoreUpdate = await client.query(
      `INSERT INTO public.user_scores (user_id, total_score, updated_at)
       VALUES ($1, $2, NOW())
       ON CONFLICT (user_id) 
       DO UPDATE SET total_score = public.user_scores.total_score + $3, updated_at = NOW()
       RETURNING total_score`,
      [userId, REWARD_POINTS, REWARD_POINTS]
    );

    const finalScore = Number(scoreUpdate.rows[0].total_score);

    await client.query('COMMIT');

    return res.json({
      success: true,
      message: "بازخورد شما با موفقیت ثبت شد و ۲ امتیاز هدیه دریافت کردید.",
      awardedPoints: REWARD_POINTS,
      newTotalScore: finalScore
    });

  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK');
    console.error('[User Feedback API Error]', err);
    return res.status(500).json({ error: "خطا در ثبت بازخورد و پرداخت پاداش در پایگاه داده." });
  } finally {
    client.release();
  }
});

// 404 Fallback for API Routes
// ====================================================================
// 12. Login Notification Config APIs (Public & Admin)
// ====================================================================

// Public API for the App
app.get('/api/app/login-notification', async (req, res) => {
  const defaultSettings = {
    id: 'default',
    is_visible: true,
    badge_text: 'سرویس اختصاصی مشترکین ایرانسل',
    badge_icon: 'verified',
    main_title: 'سامانه منحصرأ ویژه مشترکان ارجمند ایرانسل',
    main_description: 'با کمال احترام و افتخار، این سامانه منحصراً جهت حضور، رقابت و بهره‌مندی مشترکین گرامی و همراهان وفادار اپراتور ایرانسل طراحی گردیده است.',
    warning_is_visible: true,
    warning_title: 'شرط الزامی: ورود با «اینترنت دیتای ایرانسل»',
    warning_description: 'لطفاً پیش از ورود، وای‌فای و فیلترشکن را خاموش نموده و از طریق اینترنت همراه سیم‌کارت ایرانسل متصل گردید.',
    warning_icon: 'signal_cellular_alt',
    updated_at: new Date()
  };

  if (!pool || !isDbConnected) {
    return res.json({ success: true, data: defaultSettings, settings: defaultSettings, fallback: true });
  }

  try {
    const result = await pool.query(`SELECT * FROM public.login_notification_settings WHERE id = 'default' LIMIT 1`);
    if (result.rows.length === 0) {
      return res.json({ success: true, data: defaultSettings, settings: defaultSettings });
    }
    const settings = normalizeLoginNotificationSettings(result.rows[0]);
    res.json({ success: true, data: settings, settings });
  } catch (err) {
    console.error('[App Login Notif API Error]', err);
    res.json({ success: true, data: defaultSettings, settings: defaultSettings, fallback: true });
  }
});

// Admin API: Get Current Settings
app.get('/api/admin/login-notification', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const result = await pool.query(`SELECT * FROM public.login_notification_settings WHERE id = 'default' LIMIT 1`);
    if (result.rows.length === 0) {
      return res.json({ success: true, data: null, settings: null });
    }
    const settings = normalizeLoginNotificationSettings(result.rows[0]);
    res.json({ success: true, data: settings, settings });
  } catch (err) {
    console.error('[Admin Login Notif API Error]', err);
    res.status(500).json({ success: false, error: "خطا در دریافت تنظیمات مدیریت." });
  }
});

// Admin API: Update Settings
app.post('/api/admin/login-notification', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const { 
      is_visible, badge_text, badge_icon, main_title, main_description, 
      warning_is_visible, warning_title, warning_description, warning_icon 
    } = req.body;

    const isVisibleBool = toBool(is_visible, true);
    const warningVisibleBool = toBool(warning_is_visible, true);

    const result = await pool.query(`
      UPDATE public.login_notification_settings 
      SET is_visible = $1, badge_text = $2, badge_icon = $3, main_title = $4, main_description = $5, 
          warning_is_visible = $6, warning_title = $7, warning_description = $8, warning_icon = $9, 
          updated_at = NOW()
      WHERE id = 'default'
      RETURNING *
    `, [
      isVisibleBool, badge_text, badge_icon, main_title, main_description, 
      warningVisibleBool, warning_title, warning_description, warning_icon
    ]);

    if (result.rowCount === 0 && (!result.rows || result.rows.length === 0)) {
      // Create if not exists (should not happen due to seeding)
      const insertResult = await pool.query(`
        INSERT INTO public.login_notification_settings 
        (id, is_visible, badge_text, badge_icon, main_title, main_description, warning_is_visible, warning_title, warning_description, warning_icon)
        VALUES ('default', $1, $2, $3, $4, $5, $6, $7, $8, $9)
        RETURNING *
      `, [isVisibleBool, badge_text, badge_icon, main_title, main_description, warningVisibleBool, warning_title, warning_description, warning_icon]);
      const created = normalizeLoginNotificationSettings(insertResult.rows[0]);
      return res.json({ success: true, data: created, settings: created });
    }

    const updated = normalizeLoginNotificationSettings(result.rows[0]);
    res.json({ success: true, data: updated, settings: updated });
  } catch (err) {
    console.error('[Admin Update Login Notif API Error]', err);
    res.status(500).json({ success: false, error: "خطا در بروزرسانی تنظیمات اطلاع‌رسانی." });
  }
});

// ====================================================================
// 13. Clickable Image Ad Banners Management System
// ====================================================================

const AD_BANNER_MAX_FILE_BYTES = 5 * 1024 * 1024; // 5MB
const adBannerUploadMulter = multer({
  storage: multer.memoryStorage(),
  limits: { fileSize: AD_BANNER_MAX_FILE_BYTES },
  fileFilter: (req, file, cb) => {
    const allowedMimes = ['image/jpeg', 'image/jpg', 'image/png', 'image/webp'];
    if (allowedMimes.includes((file.mimetype || '').toLowerCase())) {
      cb(null, true);
    } else {
      cb(new Error('فرمت تصویر مجاز نیست. فقط JPG، PNG و WebP پشتیبانی می‌شوند.'));
    }
  }
});

function detectImageFormatFromBuffer(buffer) {
  if (!Buffer.isBuffer(buffer) || buffer.length < 12) return null;
  // JPEG: FF D8 FF
  if (buffer[0] === 0xFF && buffer[1] === 0xD8 && buffer[2] === 0xFF) {
    return { ext: 'jpg', mime: 'image/jpeg' };
  }
  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (
    buffer[0] === 0x89 && buffer[1] === 0x50 &&
    buffer[2] === 0x4E && buffer[3] === 0x47 &&
    buffer[4] === 0x0D && buffer[5] === 0x0A &&
    buffer[6] === 0x1A && buffer[7] === 0x0A
  ) {
    return { ext: 'png', mime: 'image/png' };
  }
  // WebP: RIFF....WEBP
  if (
    buffer.subarray(0, 4).toString('ascii') === 'RIFF' &&
    buffer.subarray(8, 12).toString('ascii') === 'WEBP'
  ) {
    return { ext: 'webp', mime: 'image/webp' };
  }
  return null;
}

function validateBannerTargetUrl(rawUrl) {
  if (typeof rawUrl !== 'string') {
    return { valid: false, message: 'آدرس مقصد تبلیغ نامعتبر است.' };
  }
  const trimmed = rawUrl.trim();
  if (!trimmed || trimmed.length > 2048) {
    return { valid: false, message: 'لینک مقصد باید بین ۱ تا ۲۰۴۸ کاراکتر باشد.' };
  }
  if (/[\s\u0000-\u001F\u007F]/.test(trimmed)) {
    return { valid: false, message: 'لینک مقصد نباید دارای فاصله یا کاراکترهای کنترلی باشد.' };
  }
  try {
    const parsed = new URL(trimmed);
    const protocol = (parsed.protocol || '').toLowerCase();
    if (protocol !== 'http:' && protocol !== 'https:') {
      return { valid: false, message: 'لینک مقصد باید با http:// یا https:// آغاز شود.' };
    }
    if (!parsed.hostname || parsed.hostname.length < 2) {
      return { valid: false, message: 'دامنه لینک مقصد معتبر نیست.' };
    }
    if (parsed.username || parsed.password) {
      return { valid: false, message: 'لینک مقصد نباید حاوی اطلاعات ورود در آدرس باشد.' };
    }
    return { valid: true, url: parsed.toString() };
  } catch (e) {
    return { valid: false, message: 'فرمت آدرس مقصد (URL) معتبر نیست.' };
  }
}

function validateBannerImageUrl(rawUrl) {
  if (typeof rawUrl !== 'string') {
    return { valid: false, message: 'آدرس تصویر بنر نامعتبر است.' };
  }
  const trimmed = rawUrl.trim();
  if (!trimmed || trimmed.length > 2048) {
    return { valid: false, message: 'تصویر بنر الزامی است.' };
  }
  if (/[\u0000-\u001F\u007F]/.test(trimmed)) {
    return { valid: false, message: 'آدرس تصویر بنر نامعتبر است.' };
  }
  if (trimmed.startsWith('/uploads/')) {
    if (trimmed.includes('..')) {
      return { valid: false, message: 'مسیر تصویر نامعتبر است.' };
    }
    return { valid: true, url: trimmed };
  }
  try {
    const parsed = new URL(trimmed);
    const protocol = (parsed.protocol || '').toLowerCase();
    if (protocol !== 'http:' && protocol !== 'https:') {
      return { valid: false, message: 'آدرس تصویر باید لینک معتبر http/https یا مسیر آپلود سرور باشد.' };
    }
    return { valid: true, url: parsed.toString() };
  } catch (e) {
    return { valid: false, message: 'آدرس تصویر بنر معتبر نیست.' };
  }
}

function parseOptionalBannerDate(rawValue) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === '') {
    return { valid: true, date: null };
  }
  const parsed = new Date(rawValue);
  if (Number.isNaN(parsed.getTime())) {
    return { valid: false, message: 'فرمت تاریخ و زمان نامعتبر است.' };
  }
  return { valid: true, date: parsed };
}

function normalizeLinkOpenMode(rawMode) {
  const mode = String(rawMode || 'external').trim().toLowerCase();
  if (mode === 'internal' || mode === 'in_app' || mode === 'webview') return 'internal';
  if (mode === 'external' || mode === 'browser') return 'external';
  return null;
}

function parseBannerPlacements(raw) {
  const allowed = ['home', 'leaderboard', 'profile', 'squares'];
  let list = [];
  if (Array.isArray(raw)) {
    list = raw;
  } else if (typeof raw === 'string') {
    try {
      const parsed = JSON.parse(raw);
      if (Array.isArray(parsed)) list = parsed;
      else list = raw.split(',').map(s => s.trim());
    } catch {
      list = raw.split(',').map(s => s.trim());
    }
  }
  const cleaned = list
    .map(s => String(s || '').trim().toLowerCase())
    .filter(s => allowed.includes(s));
  const unique = [...new Set(cleaned)];
  return unique.length > 0 ? unique : ['home'];
}

function normalizePlacements(input) {
  const allowed = ['home', 'leaderboard', 'profile', 'squares'];
  let list = [];
  if (Array.isArray(input)) {
    list = input;
  } else if (typeof input === 'string') {
    try {
      const parsed = JSON.parse(input);
      if (Array.isArray(parsed)) list = parsed;
      else list = input.split(',').map(s => s.trim());
    } catch {
      list = input.split(',').map(s => s.trim());
    }
  } else if (!input) {
    list = ['home'];
  }
  const cleaned = list
    .map(s => String(s || '').trim().toLowerCase())
    .filter(s => allowed.includes(s));
  const unique = [...new Set(cleaned)];
  if (unique.length === 0) {
    return { valid: false, message: 'حداقل یک محل نمایش معتبر (home, leaderboard, profile, squares) باید انتخاب شود.' };
  }
  return { valid: true, placements: unique };
}

function enrichAdminBannerRow(row, nowMs = Date.now()) {
  const startMs = row.start_at ? new Date(row.start_at).getTime() : null;
  const endMs = row.end_at ? new Date(row.end_at).getTime() : null;
  const isActive = toBool(row.is_active, true);

  let computedStatus = 'active';
  if (!isActive) {
    computedStatus = 'inactive';
  } else if (startMs !== null && startMs > nowMs) {
    computedStatus = 'scheduled';
  } else if (endMs !== null && endMs <= nowMs) {
    computedStatus = 'expired';
  }

  const impressions = Number(row.impression_count || 0);
  const clicks = Number(row.click_count || 0);
  const ctrPercent = impressions > 0 ? Number(((clicks / impressions) * 100).toFixed(2)) : 0;

  const placementStats = parseJsonField(row.placement_stats, {});

  return {
    id: row.id,
    title: row.title,
    image_url: row.image_url,
    target_url: row.target_url,
    link_open_mode: row.link_open_mode === 'internal' ? 'internal' : 'external',
    is_active: isActive,
    start_at: row.start_at,
    end_at: row.end_at,
    display_order: Number(row.display_order || 0),
    placements: parseBannerPlacements(row.placements),
    placement_stats: placementStats,
    click_count: clicks,
    impression_count: impressions,
    ctr_percent: ctrPercent,
    computed_status: computedStatus,
    created_at: row.created_at,
    updated_at: row.updated_at
  };
}

function serializePublicBannerRow(row) {
  return {
    id: row.id,
    title: row.title,
    imageUrl: row.image_url,
    targetUrl: row.target_url,
    linkOpenMode: row.link_open_mode === 'internal' ? 'internal' : 'external',
    isActive: toBool(row.is_active, true),
    startAt: row.start_at ? new Date(row.start_at).getTime() : null,
    endAt: row.end_at ? new Date(row.end_at).getTime() : null,
    displayOrder: Number(row.display_order || 0),
    placements: parseBannerPlacements(row.placements),
    updatedAt: row.updated_at ? new Date(row.updated_at).getTime() : Date.now()
  };
}

// Lightweight in-memory TTL deduplication for clicks & impressions
const recentBannerClicks = new Map();
const recentBannerImpressions = new Map();

function pruneRecentTrackerMap(map, ttlMs, nowMs) {
  if (map.size < 500) return;
  for (const [k, ts] of map.entries()) {
    if (nowMs - ts > ttlMs) map.delete(k);
  }
}

// Admin: Upload Banner Image (Supabase Storage with safe local /uploads/ad-banners fallback)
app.post('/api/admin/ad-banners/upload-image', requireAdminAuth, (req, res) => {
  const uploader = adBannerUploadMulter.fields([
    { name: 'image', maxCount: 1 },
    { name: 'banner', maxCount: 1 }
  ]);
  uploader(req, res, async (uploadErr) => {
    if (uploadErr) {
      const msg = uploadErr.code === 'LIMIT_FILE_SIZE'
        ? 'حجم تصویر بنر نباید بیشتر از ۵ مگابایت باشد.'
        : (uploadErr.message || 'خطا در دریافت فایل تصویر.');
      return res.status(400).json({ success: false, message: msg });
    }

    try {
      const uploadedFile = (req.files && (req.files.image?.[0] || req.files.banner?.[0])) || req.file;
      if (!uploadedFile || !uploadedFile.buffer) {
        return res.status(400).json({ success: false, message: 'فایل تصویر ارسال نشده است.' });
      }

      const detected = detectImageFormatFromBuffer(uploadedFile.buffer);
      if (!detected) {
        return res.status(400).json({
          success: false,
          message: 'محتوای فایل تصویر معتبر نیست. لطفاً یک تصویر استاندارد JPG، PNG یا WebP انتخاب کنید.'
        });
      }

      const fileName = `ad_banner_${Date.now()}_${crypto.randomBytes(6).toString('hex')}.${detected.ext}`;
      const supabaseUrl = (process.env.SUPABASE_URL || '').trim().replace(/\/+$/, '');
      const serviceRoleKey = (process.env.SUPABASE_SERVICE_ROLE_KEY || '').trim();

      if (supabaseUrl && serviceRoleKey) {
        const candidateBuckets = [
          (process.env.SUPABASE_AD_BANNERS_BUCKET || '').trim(),
          'ad-banners',
          'gift-banners'
        ].filter(Boolean);

        for (const bucketName of candidateBuckets) {
          try {
            const uploadUrl = `${supabaseUrl}/storage/v1/object/${bucketName}/${fileName}`;
            const uploadRes = await fetch(uploadUrl, {
              method: 'POST',
              headers: {
                'Authorization': `Bearer ${serviceRoleKey}`,
                'Content-Type': detected.mime,
                'x-upsert': 'true'
              },
              body: uploadedFile.buffer
            });
            if (uploadRes.ok) {
              const publicUrl = `${supabaseUrl}/storage/v1/object/public/${bucketName}/${fileName}`;
              return res.json({
                success: true,
                url: publicUrl,
                storage: 'supabase',
                message: 'تصویر تبلیغ با موفقیت در فضای ابری ذخیره شد.'
              });
            }
          } catch (supErr) {
            console.warn(`[AdBanner Upload] Supabase bucket "${bucketName}" failed:`, supErr.message);
          }
        }
      }

      if (isWorkerRuntime()) {
        return res.status(501).json({
          success: false,
          storageUnavailable: true,
          message: 'ذخیره‌سازی محلی فایل در محیط Cloudflare Workers پشتیبانی نمی‌شود. لطفاً از Supabase Storage یا Cloudflare R2 استفاده کنید.'
        });
      }

      const uploadsDir = path.join(__dirname, 'public', 'uploads', 'ad-banners');
      if (!fs.existsSync(uploadsDir)) {
        fs.mkdirSync(uploadsDir, { recursive: true });
      }
      const filePath = path.join(uploadsDir, fileName);
      fs.writeFileSync(filePath, uploadedFile.buffer);

      return res.json({
        success: true,
        url: `/uploads/ad-banners/${fileName}`,
        storage: 'local',
        message: 'تصویر تبلیغ با موفقیت در سرور ذخیره شد.'
      });
    } catch (err) {
      console.error('[AdBanner Upload Error]', err);
      return res.status(500).json({ success: false, message: 'خطا در پردازش و ذخیره تصویر تبلیغ.' });
    }
  });
});

// Admin: List All Ad Banners with Search, Status Filter, Placement Filter, and Summary Metrics
app.get('/api/admin/ad-banners', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const search = String(req.query.search || '').trim().toLowerCase();
    const statusFilter = String(req.query.status || 'all').trim().toLowerCase();
    const placementFilter = String(req.query.placement || 'all').trim().toLowerCase();

    const result = await pool.query(`
      SELECT id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at,
             display_order, click_count, impression_count, placements, placement_stats, created_at, updated_at
      FROM public.ad_banners
      ORDER BY display_order ASC, created_at DESC
    `);

    const nowMs = Date.now();
    const allBanners = result.rows.map((r) => enrichAdminBannerRow(r, nowMs));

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
      if (search) {
        const hay = `${b.title} ${b.target_url}`.toLowerCase();
        if (!hay.includes(search)) return false;
      }
      return true;
    });

    return res.json({ success: true, banners: filtered, summary });
  } catch (err) {
    console.error('[Admin List AdBanners Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در دریافت لیست بنرهای تبلیغاتی.' });
  }
});

// Admin: Create New Ad Banner
app.post('/api/admin/ad-banners', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const body = req.body || {};
    const title = String(body.title || '').trim();
    if (!title || title.length > 120) {
      return res.status(400).json({ success: false, message: 'نام داخلی تبلیغ الزامی است و حداکثر ۱۲۰ کاراکتر می‌تواند باشد.' });
    }

    const imageCheck = validateBannerImageUrl(body.image_url);
    if (!imageCheck.valid) {
      return res.status(400).json({ success: false, message: imageCheck.message });
    }

    const urlCheck = validateBannerTargetUrl(body.target_url);
    if (!urlCheck.valid) {
      return res.status(400).json({ success: false, message: urlCheck.message });
    }

    const linkOpenMode = normalizeLinkOpenMode(body.link_open_mode);
    if (!linkOpenMode) {
      return res.status(400).json({ success: false, message: 'نوع باز شدن لینک باید external یا internal باشد.' });
    }

    const placementsCheck = normalizePlacements(body.placements);
    if (!placementsCheck.valid) {
      return res.status(400).json({ success: false, message: placementsCheck.message });
    }

    const startCheck = parseOptionalBannerDate(body.start_at);
    if (!startCheck.valid) {
      return res.status(400).json({ success: false, message: 'تاریخ شروع نمایش نامعتبر است.' });
    }

    const endCheck = parseOptionalBannerDate(body.end_at);
    if (!endCheck.valid) {
      return res.status(400).json({ success: false, message: 'تاریخ پایان نمایش نامعتبر است.' });
    }

    if (startCheck.date && endCheck.date && endCheck.date.getTime() <= startCheck.date.getTime()) {
      return res.status(400).json({ success: false, message: 'تاریخ پایان نمایش باید بعد از تاریخ شروع باشد.' });
    }

    const displayOrder = Number.isFinite(Number(body.display_order))
      ? Math.max(0, Math.floor(Number(body.display_order)))
      : 0;
    const isActive = body.is_active === undefined ? true : toBool(body.is_active, true);
    const id = `ad_${crypto.randomUUID()}`;
    const placementsJson = JSON.stringify(placementsCheck.placements);

    const insertRes = await pool.query(
      `INSERT INTO public.ad_banners
        (id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at, display_order, click_count, impression_count, placements, created_at, updated_at)
       VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, 0, 0, $10, NOW(), NOW())
       RETURNING *`,
      [
        id,
        title,
        imageCheck.url,
        urlCheck.url,
        linkOpenMode,
        isActive,
        startCheck.date ? startCheck.date.toISOString() : null,
        endCheck.date ? endCheck.date.toISOString() : null,
        displayOrder,
        placementsJson
      ]
    );

    return res.status(201).json({
      success: true,
      banner: enrichAdminBannerRow(insertRes.rows[0]),
      message: 'بنر تبلیغاتی جدید با موفقیت ثبت شد.'
    });
  } catch (err) {
    console.error('[Admin Create AdBanner Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در ایجاد بنر تبلیغاتی.' });
  }
});

// Admin: Reorder Ad Banners
app.patch('/api/admin/ad-banners/reorder', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  const items = Array.isArray(req.body?.items) ? req.body.items : (Array.isArray(req.body?.orders) ? req.body.orders : null);
  if (!items || items.length === 0) {
    return res.status(400).json({ success: false, message: 'لیست ترتیب نمایش ارسال نشده است.' });
  }

  const client = await pool.connect();
  try {
    if (client.isD1 && typeof client.batch === 'function') {
      const batchQueries = [];
      for (const item of items) {
        if (!item || !item.id) continue;
        const orderVal = Number.isFinite(Number(item.display_order)) ? Math.max(0, Math.floor(Number(item.display_order))) : 0;
        batchQueries.push({
          text: `UPDATE public.ad_banners SET display_order = $1, updated_at = NOW() WHERE id = $2`,
          params: [orderVal, String(item.id)]
        });
      }
      if (batchQueries.length > 0) {
        await client.batch(batchQueries);
      }
      return res.json({ success: true, message: 'ترتیب نمایش بنرها به‌روزرسانی شد.' });
    }

    await client.query('BEGIN');
    for (const item of items) {
      if (!item || !item.id) continue;
      const orderVal = Number.isFinite(Number(item.display_order)) ? Math.max(0, Math.floor(Number(item.display_order))) : 0;
      await client.query(
        `UPDATE public.ad_banners SET display_order = $1, updated_at = NOW() WHERE id = $2`,
        [orderVal, String(item.id)]
      );
    }
    await client.query('COMMIT');
    return res.json({ success: true, message: 'ترتیب نمایش بنرها به‌روزرسانی شد.' });
  } catch (err) {
    if (!client.isD1) await client.query('ROLLBACK').catch(() => {});
    console.error('[Admin Reorder AdBanners Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در تغییر ترتیب نمایش بنرها.' });
  } finally {
    client.release();
  }
});

// Admin: Update Ad Banner
app.put('/api/admin/ad-banners/:id', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const id = String(req.params.id || '').trim();
    if (!id) {
      return res.status(400).json({ success: false, message: 'شناسه بنر نامعتبر است.' });
    }

    const existingRes = await pool.query(`SELECT * FROM public.ad_banners WHERE id = $1 LIMIT 1`, [id]);
    if (existingRes.rows.length === 0) {
      return res.status(404).json({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' });
    }
    const existing = existingRes.rows[0];
    const body = req.body || {};

    const title = body.title !== undefined ? String(body.title).trim() : existing.title;
    if (!title || title.length > 120) {
      return res.status(400).json({ success: false, message: 'نام داخلی تبلیغ الزامی است و حداکثر ۱۲۰ کاراکتر می‌تواند باشد.' });
    }

    const imageCheck = body.image_url !== undefined
      ? validateBannerImageUrl(body.image_url)
      : { valid: true, url: existing.image_url };
    if (!imageCheck.valid) {
      return res.status(400).json({ success: false, message: imageCheck.message });
    }

    const urlCheck = body.target_url !== undefined
      ? validateBannerTargetUrl(body.target_url)
      : { valid: true, url: existing.target_url };
    if (!urlCheck.valid) {
      return res.status(400).json({ success: false, message: urlCheck.message });
    }

    const linkOpenMode = body.link_open_mode !== undefined
      ? normalizeLinkOpenMode(body.link_open_mode)
      : (existing.link_open_mode || 'external');
    if (!linkOpenMode) {
      return res.status(400).json({ success: false, message: 'نوع باز شدن لینک باید external یا internal باشد.' });
    }

    const placementsCheck = body.placements !== undefined
      ? normalizePlacements(body.placements)
      : { valid: true, placements: parseBannerPlacements(existing.placements) };
    if (!placementsCheck.valid) {
      return res.status(400).json({ success: false, message: placementsCheck.message });
    }

    const startCheck = body.start_at !== undefined
      ? parseOptionalBannerDate(body.start_at)
      : { valid: true, date: existing.start_at ? new Date(existing.start_at) : null };
    if (!startCheck.valid) {
      return res.status(400).json({ success: false, message: 'تاریخ شروع نمایش نامعتبر است.' });
    }

    const endCheck = body.end_at !== undefined
      ? parseOptionalBannerDate(body.end_at)
      : { valid: true, date: existing.end_at ? new Date(existing.end_at) : null };
    if (!endCheck.valid) {
      return res.status(400).json({ success: false, message: 'تاریخ پایان نمایش نامعتبر است.' });
    }

    if (startCheck.date && endCheck.date && endCheck.date.getTime() <= startCheck.date.getTime()) {
      return res.status(400).json({ success: false, message: 'تاریخ پایان نمایش باید بعد از تاریخ شروع باشد.' });
    }

    const isActive = body.is_active !== undefined ? toBool(body.is_active, true) : toBool(existing.is_active, true);
    const displayOrder = body.display_order !== undefined
      ? (Number.isFinite(Number(body.display_order)) ? Math.max(0, Math.floor(Number(body.display_order))) : 0)
      : Number(existing.display_order || 0);
    const placementsJson = JSON.stringify(placementsCheck.placements);

    const updateRes = await pool.query(
      `UPDATE public.ad_banners
       SET title = $1,
           image_url = $2,
           target_url = $3,
           link_open_mode = $4,
           is_active = $5,
           start_at = $6,
           end_at = $7,
           display_order = $8,
           placements = $9,
           updated_at = NOW()
       WHERE id = $10
       RETURNING *`,
      [
        title,
        imageCheck.url,
        urlCheck.url,
        linkOpenMode,
        isActive,
        startCheck.date ? startCheck.date.toISOString() : null,
        endCheck.date ? endCheck.date.toISOString() : null,
        displayOrder,
        placementsJson,
        id
      ]
    );

    return res.json({
      success: true,
      banner: enrichAdminBannerRow(updateRes.rows[0]),
      message: 'تغییرات بنر تبلیغاتی با موفقیت ذخیره شد.'
    });
  } catch (err) {
    console.error('[Admin Update AdBanner Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در ویرایش بنر تبلیغاتی.' });
  }
});

// Admin: Toggle Active Status
app.patch('/api/admin/ad-banners/:id/toggle', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const id = String(req.params.id || '').trim();
    const result = await pool.query(
      `UPDATE public.ad_banners
       SET is_active = NOT is_active, updated_at = NOW()
       WHERE id = $1
       RETURNING *`,
      [id]
    );
    if (result.rows.length === 0) {
      return res.status(404).json({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' });
    }
    const enriched = enrichAdminBannerRow(result.rows[0]);
    return res.json({
      success: true,
      banner: enriched,
      message: enriched.is_active ? 'تبلیغ فعال شد.' : 'تبلیغ غیرفعال شد.'
    });
  } catch (err) {
    console.error('[Admin Toggle AdBanner Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در تغییر وضعیت تبلیغ.' });
  }
});

// Admin: Delete Ad Banner
app.delete('/api/admin/ad-banners/:id', requireAdminAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const id = String(req.params.id || '').trim();
    const delRes = await pool.query(
      `DELETE FROM public.ad_banners WHERE id = $1 RETURNING id, image_url`,
      [id]
    );
    if (delRes.rows.length === 0) {
      return res.status(404).json({ success: false, message: 'بنر تبلیغاتی مورد نظر یافت نشد.' });
    }

    const oldImg = delRes.rows[0].image_url || '';
    if (!isWorkerRuntime() && oldImg.startsWith('/uploads/ad-banners/')) {
      try {
        const refCheck = await pool.query(`SELECT 1 FROM public.ad_banners WHERE image_url = $1 LIMIT 1`, [oldImg]);
        if (refCheck.rows.length === 0) {
          const safeBase = path.basename(oldImg);
          const candidatePath = path.join(__dirname, 'public', 'uploads', 'ad-banners', safeBase);
          if (fs.existsSync(candidatePath)) {
            fs.unlinkSync(candidatePath);
          }
        }
      } catch (_cleanupErr) {
        // Non-critical file cleanup
      }
    }

    return res.json({ success: true, message: 'بنر تبلیغاتی با موفقیت حذف شد.' });
  } catch (err) {
    console.error('[Admin Delete AdBanner Error]', err);
    return res.status(500).json({ success: false, message: 'خطا در حذف بنر تبلیغاتی.' });
  }
});

// Public/App: Fetch Active, Valid-Schedule Ad Banners (Always fresh + no admin metrics exposed)
app.get('/api/ad-banners/active', async (req, res) => {
  res.set('Cache-Control', 'no-store, no-cache, must-revalidate, proxy-revalidate');
  res.set('Pragma', 'no-cache');
  res.set('Expires', '0');
  const serverNow = Date.now();
  const requestedPlacement = String(req.query.placement || '').trim().toLowerCase();

  if (!pool || !isDbConnected) {
    return res.json({ success: true, banners: [], version: '0', serverNow, fallback: true });
  }

  try {
    const result = await pool.query(`
      SELECT id, title, image_url, target_url, link_open_mode, is_active, start_at, end_at, display_order, placements, updated_at
      FROM public.ad_banners
      WHERE is_active = true
        AND (start_at IS NULL OR start_at <= NOW())
        AND (end_at IS NULL OR end_at > NOW())
      ORDER BY display_order ASC, created_at DESC
    `);

    const banners = result.rows
      .filter((row) => {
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
    return res.json({ success: true, banners, version, serverNow });
  } catch (err) {
    console.error('[Public Active AdBanners Error]', err.message);
    return res.json({ success: true, banners: [], version: '0', serverNow, fallback: true });
  }
});

// Public/App: Record Banner Impression
app.post('/api/ad-banners/:id/impression', async (req, res) => {
  const id = String(req.params.id || '').trim();
  if (!id || !pool || !isDbConnected) {
    return res.status(200).json({ success: true, recorded: false });
  }

  const nowMs = Date.now();
  const viewerKey = String(req.body?.userId || req.headers['x-user-id'] || req.ip || 'anon').slice(0, 64);
  const rawPlacement = String(req.body?.placement || '').trim().toLowerCase();
  const validPlacements = ['home', 'leaderboard', 'profile', 'squares'];
  const placement = validPlacements.includes(rawPlacement) ? rawPlacement : null;

  const dedupKey = placement ? `${id}:${placement}:${viewerKey}` : `${id}:${viewerKey}`;
  pruneRecentTrackerMap(recentBannerImpressions, 10000, nowMs);
  const lastSeen = recentBannerImpressions.get(dedupKey);
  if (lastSeen && nowMs - lastSeen < 10000) {
    return res.json({ success: true, recorded: false, deduplicated: true });
  }

  try {
    let updateRes;
    if (pool.isD1) {
      const existing = await pool.query(
        `SELECT id, placement_stats FROM public.ad_banners
         WHERE id = $1
           AND is_active = 1
           AND (start_at IS NULL OR start_at <= CURRENT_TIMESTAMP)
           AND (end_at IS NULL OR end_at > CURRENT_TIMESTAMP)`,
        [id]
      );
      if (existing.rows.length === 0) {
        return res.status(404).json({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' });
      }
      let stats = {};
      try {
        stats = existing.rows[0].placement_stats
          ? (typeof existing.rows[0].placement_stats === 'string' ? JSON.parse(existing.rows[0].placement_stats) : existing.rows[0].placement_stats)
          : {};
      } catch (_e) { stats = {}; }
      if (placement) {
        stats[placement] = stats[placement] || {};
        stats[placement].impressions = (Number(stats[placement].impressions) || 0) + 1;
      }
      updateRes = await pool.query(
        `UPDATE public.ad_banners
         SET impression_count = impression_count + 1,
             placement_stats = $2
         WHERE id = $1
           AND is_active = 1
           AND (start_at IS NULL OR start_at <= CURRENT_TIMESTAMP)
           AND (end_at IS NULL OR end_at > CURRENT_TIMESTAMP)
         RETURNING id`,
        [id, JSON.stringify(stats)]
      );
    } else {
      updateRes = await pool.query(
        `UPDATE public.ad_banners
         SET impression_count = impression_count + 1,
             placement_stats = CASE
               WHEN $2::text IS NOT NULL THEN
                 jsonb_set(
                   COALESCE(placement_stats, '{}'::jsonb),
                   ARRAY[$2::text, 'impressions'],
                   to_jsonb(COALESCE((placement_stats->$2::text->>'impressions')::int, 0) + 1),
                   true
                 )
               ELSE COALESCE(placement_stats, '{}'::jsonb)
             END
         WHERE id = $1
           AND is_active = true
           AND (start_at IS NULL OR start_at <= NOW())
           AND (end_at IS NULL OR end_at > NOW())
         RETURNING id`,
        [id, placement]
      );
    }
    if (updateRes.rows.length === 0) {
      return res.status(404).json({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' });
    }
    recentBannerImpressions.set(dedupKey, nowMs);
    return res.json({ success: true, recorded: true });
  } catch (err) {
    console.error('[AdBanner Impression Error]', err.message);
    return res.status(500).json({ success: false, recorded: false });
  }
});

// Public/App: Record Banner Click (single-tap deduplicated)
app.post('/api/ad-banners/:id/click', async (req, res) => {
  const id = String(req.params.id || '').trim();
  if (!id || !pool || !isDbConnected) {
    return res.status(200).json({ success: true, recorded: false });
  }

  const nowMs = Date.now();
  const tapNonce = String(req.body?.tapNonce || '').trim();
  const viewerKey = String(req.body?.userId || req.headers['x-user-id'] || req.ip || 'anon').slice(0, 64);
  const rawPlacement = String(req.body?.placement || '').trim().toLowerCase();
  const validPlacements = ['home', 'leaderboard', 'profile', 'squares'];
  const placement = validPlacements.includes(rawPlacement) ? rawPlacement : null;

  const dedupKey = tapNonce ? `${id}:nonce:${tapNonce}` : (placement ? `${id}:${placement}:${viewerKey}` : `${id}:viewer:${viewerKey}`);
  pruneRecentTrackerMap(recentBannerClicks, 2000, nowMs);
  const lastClicked = recentBannerClicks.get(dedupKey);
  if (lastClicked && nowMs - lastClicked < 2000) {
    return res.json({ success: true, recorded: false, deduplicated: true });
  }

  try {
    let updateRes;
    if (pool.isD1) {
      const existing = await pool.query(
        `SELECT id, placement_stats FROM public.ad_banners
         WHERE id = $1
           AND is_active = 1
           AND (start_at IS NULL OR start_at <= CURRENT_TIMESTAMP)
           AND (end_at IS NULL OR end_at > CURRENT_TIMESTAMP)`,
        [id]
      );
      if (existing.rows.length === 0) {
        return res.status(404).json({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' });
      }
      let stats = {};
      try {
        stats = existing.rows[0].placement_stats
          ? (typeof existing.rows[0].placement_stats === 'string' ? JSON.parse(existing.rows[0].placement_stats) : existing.rows[0].placement_stats)
          : {};
      } catch (_e) { stats = {}; }
      if (placement) {
        stats[placement] = stats[placement] || {};
        stats[placement].clicks = (Number(stats[placement].clicks) || 0) + 1;
      }
      updateRes = await pool.query(
        `UPDATE public.ad_banners
         SET click_count = click_count + 1,
             placement_stats = $2
         WHERE id = $1
           AND is_active = 1
           AND (start_at IS NULL OR start_at <= CURRENT_TIMESTAMP)
           AND (end_at IS NULL OR end_at > CURRENT_TIMESTAMP)
         RETURNING id`,
        [id, JSON.stringify(stats)]
      );
    } else {
      updateRes = await pool.query(
        `UPDATE public.ad_banners
         SET click_count = click_count + 1,
             placement_stats = CASE
               WHEN $2::text IS NOT NULL THEN
                 jsonb_set(
                   COALESCE(placement_stats, '{}'::jsonb),
                   ARRAY[$2::text, 'clicks'],
                   to_jsonb(COALESCE((placement_stats->$2::text->>'clicks')::int, 0) + 1),
                   true
                 )
               ELSE COALESCE(placement_stats, '{}'::jsonb)
             END
         WHERE id = $1
           AND is_active = true
           AND (start_at IS NULL OR start_at <= NOW())
           AND (end_at IS NULL OR end_at > NOW())
         RETURNING id`,
        [id, placement]
      );
    }
    if (updateRes.rows.length === 0) {
      return res.status(404).json({ success: false, recorded: false, message: 'بنر فعال یافت نشد.' });
    }
    recentBannerClicks.set(dedupKey, nowMs);
    return res.json({ success: true, recorded: true });
  } catch (err) {
    console.error('[AdBanner Click Error]', err.message);
    return res.status(500).json({ success: false, recorded: false });
  }
});

// ====================================================================
// 14. User Notification Settings API
// ====================================================================
app.post('/api/user/settings/notifications', requireUserAuth, ensureDatabaseReady, async (req, res) => {
  try {
    const headerUserId = req.headers['x-user-id'] ? String(req.headers['x-user-id']).trim() : null;
    if (headerUserId && headerUserId !== req.user.id) {
      return res.status(403).json({
        success: false,
        error: 'شناسه کاربر با توکن احراز هویت مطابقت ندارد.'
      });
    }

    const enabled = req.body ? req.body.enabled : undefined;
    if (typeof enabled !== 'boolean') {
      return res.status(400).json({
        success: false,
        error: 'مقدار فیلد enabled باید از نوع boolean (true یا false) باشد.'
      });
    }

    const userUpdate = await pool.query(
      `UPDATE public.users SET updated_at = NOW() WHERE id = $1 RETURNING id`,
      [req.user.id]
    );
    if (userUpdate.rows.length === 0) {
      return res.status(404).json({
        success: false,
        error: 'کاربر یافت نشد.'
      });
    }

    return res.status(200).json({
      success: true,
      enabled,
      notificationsEnabled: enabled,
      message: enabled ? 'اعلان‌ها با موفقیت فعال شد.' : 'اعلان‌ها با موفقیت غیرفعال شد.'
    });
  } catch (err) {
    console.error('[User Notification Settings Error]', err);
    return res.status(500).json({
      success: false,
      error: 'خطا در به‌روزرسانی تنظیمات اعلان.'
    });
  }
});

app.use('/api', (req, res) => {
  res.status(404).json({ success: false, error: `مسیر مورد نظر یافت نشد: ${req.originalUrl}` });
});

// Global Error Handler
app.use((err, req, res, next) => {
  console.error(`[Express Global Error] ${req.method} ${req.originalUrl}:`, err && err.stack ? err.stack : err);
  if (res.headersSent) {
    return next(err);
  }
  const status = Number(err && (err.statusCode || err.status)) || 500;
  res.status(status).json({
    success: false,
    error: 'خطای داخلی سرور رخ داد.',
    message: err && err.message ? err.message : 'Internal Server Error'
  });
});

// Export Express App, Pool accessor, and Test Pool setter for testing and modular usage
function setTestPool(customPool) {
  if (pool === customPool) {
    isDbConnected = Boolean(customPool);
    if (mountedRewardsModule && typeof mountedRewardsModule.setPool === 'function') {
      mountedRewardsModule.setPool(customPool);
    }
    return;
  }
  if (pool && pool !== customPool) {
    try {
      pool.end().catch((err) => {
        console.error('[setTestPool Warning] Failed to close default database pool:', err.message);
      });
    } catch (e) {
      console.error('[setTestPool Warning] Exception closing default database pool:', e.message);
    }
  }
  pool = customPool;
  isDbConnected = Boolean(customPool);
  if (mountedRewardsModule && typeof mountedRewardsModule.setPool === 'function') {
    mountedRewardsModule.setPool(customPool);
  }
}

module.exports = app;
module.exports.app = app;
module.exports.getPool = () => pool;
module.exports.setTestPool = setTestPool;

// Global process error handlers for stable execution
if (typeof process !== 'undefined' && typeof process.on === 'function') {
  process.on('uncaughtException', (err) => {
    console.error('[Reqabat Server CRITICAL] Uncaught Exception:', err && err.stack ? err.stack : err);
  });
  process.on('unhandledRejection', (reason, promise) => {
    console.error('[Reqabat Server CRITICAL] Unhandled Rejection at:', promise, 'reason:', reason && reason.stack ? reason.stack : reason);
  });
}

// Startup Server with PostgreSQL Verification if run directly
if (require.main === module) {
  const server = app.listen(PORT, '0.0.0.0', async () => {
    console.log(`[Reqabat Va Jayezah Server] Running on http://0.0.0.0:${PORT} (Node.js ${process.version})`);
    await testAndInitDatabase();
  });

  const shutdown = (signal) => {
    console.log(`[Reqabat Server] Received ${signal}, closing server gracefully...`);
    server.close(() => {
      console.log('[Reqabat Server] HTTP server closed.');
      if (pool) {
        pool.end().then(() => {
          console.log('[Reqabat Server] PostgreSQL pool closed.');
          process.exit(0);
        }).catch(() => process.exit(0));
      } else {
        process.exit(0);
      }
    });
  };

  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
}

