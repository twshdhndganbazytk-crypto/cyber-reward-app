/**
 * Idempotent Neon PostgreSQL Migration Runner
 * Executes all SQL files in cloudflare-worker/neon_migrations/ sequentially using DATABASE_URL.
 * Usage: DATABASE_URL="postgresql://..." npm run migrate:neon
 */
require('dotenv').config();
const fs = require('node:fs');
const path = require('node:path');
const { Pool } = require('pg');

const REQUIRED_TABLES = [
  'users',
  'user_scores',
  'daily_cycles',
  'square_states',
  'ad_sessions',
  'user_memberships',
  'purchases',
  'competitions',
  'competition_archives',
  'competition_logs',
  'home_announcements',
  'support_tickets',
  'support_messages',
  'store_products',
  'user_entitlements',
  'reward_categories',
  'rewards',
  'reward_appearance',
  'reward_claims',
  'login_notification_settings',
  'ad_banners',
  'user_feedback',
  'otp_codes',
  'rate_limits',
  'competition_locks',
  'banner_event_dedup'
];

async function runMigrations() {
  const connectionString = String(process.env.DATABASE_URL || '').trim();
  if (
    !connectionString ||
    connectionString === 'placeholder' ||
    /\[YOUR_PASSWORD\]|\[PROJECT_ID\]|ep-your-endpoint|USER:PASSWORD@/i.test(connectionString)
  ) {
    console.error('❌ DATABASE_URL is missing or set to a placeholder. Export a valid Neon PostgreSQL connection string first.');
    process.exit(1);
  }

  const isLocal = /localhost|127\.0\.0\.1/i.test(connectionString);
  const pool = new Pool({
    connectionString,
    ssl: isLocal ? false : { rejectUnauthorized: false }
  });

  const migrationsDir = path.resolve(process.cwd(), 'cloudflare-worker/neon_migrations');
  const files = fs.readdirSync(migrationsDir)
    .filter((f) => f.endsWith('.sql'))
    .sort();

  if (files.length === 0) {
    console.error('❌ No .sql migration files found in cloudflare-worker/neon_migrations');
    await pool.end();
    process.exit(1);
  }

  const client = await pool.connect();
  try {
    await client.query(`
      CREATE TABLE IF NOT EXISTS public._neon_migrations (
        filename TEXT PRIMARY KEY,
        applied_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
      )
    `);

    for (const file of files) {
      const sql = fs.readFileSync(path.join(migrationsDir, file), 'utf8');
      console.log(`▸ Applying Neon migration: ${file}...`);
      await client.query('BEGIN');
      try {
        await client.query(sql);
        await client.query(
          `INSERT INTO public._neon_migrations (filename) VALUES ($1) ON CONFLICT (filename) DO NOTHING`,
          [file]
        );
        await client.query('COMMIT');
        console.log(`  ✓ ${file} applied cleanly.`);
      } catch (err) {
        await client.query('ROLLBACK');
        throw err;
      }
    }

    const res = await client.query(
      `SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE'`
    );
    const existing = new Set(res.rows.map((r) => r.table_name));
    const missing = REQUIRED_TABLES.filter((t) => !existing.has(t));
    if (missing.length > 0) {
      throw new Error(`Missing required tables after migration: ${missing.join(', ')}`);
    }

    console.log(`✅ Neon PostgreSQL schema verified: all ${REQUIRED_TABLES.length} required tables are present.`);
  } finally {
    client.release();
    await pool.end();
  }
}

runMigrations().catch((err) => {
  console.error('❌ Neon migration failed:', err?.message || err);
  process.exit(1);
});
