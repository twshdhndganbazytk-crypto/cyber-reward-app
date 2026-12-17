import { neon } from '@neondatabase/serverless';

export const REQUIRED_POSTGRES_TABLES = [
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

function isPlaceholderConnectionString(connStr) {
  if (!connStr) return true;
  return (
    connStr === 'placeholder' ||
    /\[YOUR_PASSWORD\]|\[PROJECT_ID\]|ep-your-endpoint|your_secure_|USER:PASSWORD@/i.test(connStr)
  );
}

export function isDatabaseConfigured(env) {
  if (!env) return false;
  if (env.__PG_CLIENT) return true;
  const connStr = String(env.DATABASE_URL || '').trim();
  return !isPlaceholderConnectionString(connStr);
}

export function isUniqueViolation(err) {
  const code = String(err?.code || err?.sourceError?.code || '');
  if (code === '23505') return true;
  const msg = String(err?.message || '');
  return /duplicate key|unique constraint|UNIQUE/i.test(msg);
}

export function isCheckViolation(err) {
  const code = String(err?.code || err?.sourceError?.code || '');
  if (code === '23514' || code === 'P0001') return true;
  const msg = String(err?.message || '');
  return /check constraint|violates check/i.test(msg);
}

/**
 * Creates a Cloudflare Worker-compatible Neon PostgreSQL database client.
 * Uses HTTP fetch transport via `@neondatabase/serverless` (`neon(DATABASE_URL, { fullResults: true })`),
 * which requires no TCP sockets and supports atomic non-interactive multi-statement transactions.
 */
export function createDatabaseClient(env) {
  if (env && env.__PG_CLIENT) {
    return env.__PG_CLIENT;
  }

  const connStr = String(env?.DATABASE_URL || '').trim();
  if (isPlaceholderConnectionString(connStr)) {
    throw new Error('رشته اتصال Neon PostgreSQL (DATABASE_URL) روی سرور تنظیم نشده است.');
  }

  const sql = neon(connStr, { fullResults: true });

  return {
    isConfigured: true,
    async query(text, params = []) {
      const cleanParams = params.map((v) => (v === undefined ? null : v));
      const res = await sql.query(text, cleanParams);
      return {
        rows: res?.rows || [],
        rowCount: Number(res?.rowCount || 0)
      };
    },
    async queryOne(text, params = []) {
      const cleanParams = params.map((v) => (v === undefined ? null : v));
      const res = await sql.query(text, cleanParams);
      return (res?.rows && res.rows[0]) || null;
    },
    async queryAll(text, params = []) {
      const cleanParams = params.map((v) => (v === undefined ? null : v));
      const res = await sql.query(text, cleanParams);
      return res?.rows || [];
    },
    async exec(text, params = []) {
      const cleanParams = params.map((v) => (v === undefined ? null : v));
      const res = await sql.query(text, cleanParams);
      return {
        rows: res?.rows || [],
        rowCount: Number(res?.rowCount || 0)
      };
    },
    async transaction(statements) {
      const list = (statements || []).filter(Boolean);
      if (list.length === 0) return [];
      const results = await sql.transaction((tx) =>
        list.map((s) => tx.query(s.sql, (s.params || []).map((v) => (v === undefined ? null : v))))
      );
      return (results || []).map((r) => ({
        rows: r?.rows || [],
        rowCount: Number(r?.rowCount || 0)
      }));
    }
  };
}
