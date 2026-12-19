import {
  checkRateLimit,
  generateSecureAuthToken,
  generateSecureHex,
  hashPasswordPBKDF2,
  jsonResponse,
  requireUserAuth,
  timingSafeEqualStr,
  verifyPassword
} from './security.js';
import { isUniqueViolation } from './db.js';
import {
  getActiveCompetition,
  getOrCreateActiveCycle,
  getUserActiveTierAndMultiplier,
  readJsonBody,
  toMs
} from './helpers.js';

async function sendSmsViaKavenegar(env, phoneNumber, otp) {
  const apiKey = String(env.KAVENEGAR_API_KEY || env.SMS_API_KEY || '').trim();
  if (!apiKey) {
    throw new Error('سرویس پیامکی روی سرور تنظیم نشده است.');
  }
  const receptor = phoneNumber.trim();
  const message = `کد تایید مسابقه رقابت و جایزه: ${otp}\nاعتبار ۲ دقیقه`;
  const url = `https://api.kavenegar.com/v1/${apiKey}/sms/send.json`;
  const params = new URLSearchParams();
  params.append('receptor', receptor);
  params.append('message', message);
  if (env.SMS_SENDER) {
    params.append('sender', String(env.SMS_SENDER).trim());
  }

  const response = await fetch(url, {
    method: 'POST',
    body: params,
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' }
  });

  const data = await response.json();
  if (data && data.return && data.return.status === 200) {
    return true;
  }
  throw new Error(data?.return?.message || 'خطا در ارسال پیامک از طریق درگاه کاوه‌نگار');
}

export async function handleAuthAndGameRoutes(request, env, url, pathname, db) {
  const method = request.method.toUpperCase();

  // 1. POST /api/auth/login
  if (method === 'POST' && pathname === '/api/auth/login') {
    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ error: 'فرمت JSON نامعتبر است.' }, 400);

    const { phoneNumber, password, firstName, lastName } = body;
    if (!phoneNumber || !/^09\d{9}$/.test(String(phoneNumber).trim())) {
      return jsonResponse({ error: 'شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود.' }, 400);
    }

    const cleanPhone = String(phoneNumber).trim();
    const inputPass = String(password || '').trim();

    const rate = await checkRateLimit(db, `login:${cleanPhone}`, 20, 5 * 60 * 1000);
    if (!rate.allowed) {
      return jsonResponse({ error: 'تعداد تلاش‌های ورود بیش از حد مجاز است. لطفاً چند دقیقه دیگر تلاش کنید.' }, 429);
    }

    const existing = await db.queryOne(
      `SELECT id, first_name, last_name, phone_number, password_hash, created_at, status
       FROM users WHERE phone_number = $1 LIMIT 1`,
      [cleanPhone]
    );

    const nowIso = new Date().toISOString();
    let user;

    if (existing) {
      if (existing.status && existing.status !== 'active') {
        return jsonResponse({ error: 'حساب کاربری شما مسدود یا غیرفعال است.' }, 403);
      }

      if (inputPass) {
        if (existing.password_hash) {
          const envPinMatch = env.AUTH_PIN && inputPass === String(env.AUTH_PIN).trim();
          if (!envPinMatch) {
            const check = await verifyPassword(inputPass, existing.password_hash);
            if (!check.valid) {
              return jsonResponse({ error: 'شماره موبایل یا رمز عبور وارد شده نامعتبر است.' }, 401);
            }
            if (check.needsUpgrade) {
              const upgradedHash = await hashPasswordPBKDF2(inputPass);
              await db.exec(
                `UPDATE users SET password_hash = $1, updated_at = $2 WHERE id = $3`,
                [upgradedHash, nowIso, existing.id]
              );
            }
          }
        } else {
          if (env.AUTH_PIN && inputPass !== String(env.AUTH_PIN).trim()) {
            return jsonResponse({ error: 'شماره موبایل یا رمز عبور نامعتبر است.' }, 401);
          }
          const newHash = await hashPasswordPBKDF2(inputPass);
          await db.exec(
            `UPDATE users SET password_hash = $1, updated_at = $2 WHERE id = $3`,
            [newHash, nowIso, existing.id]
          );
        }
      }

      const newFName = firstName && String(firstName).trim() ? String(firstName).trim() : existing.first_name;
      const newLName = lastName && String(lastName).trim() ? String(lastName).trim() : existing.last_name;
      if (newFName !== existing.first_name || newLName !== existing.last_name) {
        await db.exec(
          `UPDATE users SET first_name = $1, last_name = $2, updated_at = $3 WHERE id = $4`,
          [newFName, newLName, nowIso, existing.id]
        );
      }

      user = {
        id: existing.id,
        firstName: newFName,
        lastName: newLName,
        phoneNumber: existing.phone_number,
        registeredAt: toMs(existing.created_at, Date.now()),
        authMethod: 'DIRECT_CREDENTIALS'
      };
    } else {
      if (inputPass && env.AUTH_PIN && inputPass !== String(env.AUTH_PIN).trim()) {
        return jsonResponse({ error: 'پین احراز هویت سرور نامعتبر است.' }, 401);
      }

      const userId = crypto.randomUUID();
      const fName = String(firstName || 'کاربر').trim();
      const lName = String(lastName || 'مسابقه').trim();
      const passHash = await hashPasswordPBKDF2(inputPass || ('auto_' + cleanPhone));

      await db.transaction([
        {
          sql: `INSERT INTO users (id, first_name, last_name, phone_number, password_hash, total_score, status, created_at, updated_at)
                VALUES ($1, $2, $3, $4, $5, 0, 'active', $6, $6)`,
          params: [userId, fName, lName, cleanPhone, passHash, nowIso]
        },
        {
          sql: `INSERT INTO user_scores (user_id, total_score, updated_at)
                VALUES ($1, 0, $2)
                ON CONFLICT (user_id) DO NOTHING`,
          params: [userId, nowIso]
        }
      ]);

      user = {
        id: userId,
        firstName: fName,
        lastName: lName,
        phoneNumber: cleanPhone,
        registeredAt: Date.now(),
        authMethod: 'DIRECT_CREDENTIALS'
      };
    }

    const scoreRow = await db.queryOne(
      `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
      [user.id]
    );
    const score = scoreRow ? Number(scoreRow.total_score || 0) : 0;

    if (!scoreRow) {
      await db.exec(
        `INSERT INTO user_scores (user_id, total_score, updated_at)
         VALUES ($1, $2, $3)
         ON CONFLICT (user_id) DO NOTHING`,
        [user.id, score, nowIso]
      );
    }

    const token = generateSecureAuthToken();
    await db.exec(
      `UPDATE users SET auth_token = $1, updated_at = $2 WHERE id = $3`,
      [token, nowIso, user.id]
    );

    const cycle = await getOrCreateActiveCycle(db, user.id);
    return jsonResponse({
      success: true,
      user: { ...user, totalScore: score, token },
      cycle
    });
  }

  // 2. POST /api/auth/otp/request
  if (method === 'POST' && pathname === '/api/auth/otp/request') {
    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ error: 'فرمت JSON نامعتبر است.' }, 400);

    const cleanPhone = String(body.phoneNumber || '').trim();
    if (!cleanPhone || !/^09\d{9}$/.test(cleanPhone)) {
      return jsonResponse({ error: 'شماره موبایل وارد شده باید ۱۱ رقمی و با 09 شروع شود.' }, 400);
    }

    const apiKey = String(env.KAVENEGAR_API_KEY || env.SMS_API_KEY || '').trim();
    if (!apiKey) {
      return jsonResponse({
        success: false,
        error: 'سرویس پیامکی روی سرور فعال نیست. لطفاً با رمز عبور (ورود مستقیم) وارد شوید.'
      }, 503);
    }

    const now = Date.now();
    const existing = await db.queryOne(
      `SELECT phone_number, requests_count, last_requested_at FROM otp_codes WHERE phone_number = $1 LIMIT 1`,
      [cleanPhone]
    );

    if (existing && (now - Number(existing.last_requested_at)) < 5 * 60 * 1000) {
      if (Number(existing.requests_count) >= 5) {
        return jsonResponse({ error: 'تعداد درخواست‌های کد تایید بیش از حد مجاز است. لطفاً ۵ دقیقه دیگر تلاش کنید.' }, 429);
      }
    }

    const randArr = new Uint32Array(1);
    crypto.getRandomValues(randArr);
    const otp = String(10000 + (randArr[0] % 90000));
    const expiresAt = now + 5 * 60 * 1000;

    try {
      await sendSmsViaKavenegar(env, cleanPhone, otp);
    } catch (err) {
      return jsonResponse({ error: err?.message || 'خطا در ارسال پیامک.' }, 500);
    }

    const requestsCount = (existing && (now - Number(existing.last_requested_at)) < 5 * 60 * 1000)
      ? Number(existing.requests_count) + 1
      : 1;

    await db.exec(
      `INSERT INTO otp_codes (phone_number, otp_code, expires_at, requests_count, last_requested_at, attempts)
       VALUES ($1, $2, $3, $4, $5, 0)
       ON CONFLICT (phone_number) DO UPDATE SET
         otp_code = $2, expires_at = $3, requests_count = $4, last_requested_at = $5, attempts = 0`,
      [cleanPhone, otp, expiresAt, requestsCount, now]
    );

    return jsonResponse({ success: true, message: 'کد تایید با موفقیت به شماره همراه شما ارسال شد.' });
  }

  // 3. POST /api/auth/otp/verify
  if (method === 'POST' && pathname === '/api/auth/otp/verify') {
    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ error: 'فرمت JSON نامعتبر است.' }, 400);

    const { firstName, lastName, phoneNumber, otpCode } = body;
    const cleanPhone = String(phoneNumber || '').trim();
    const cleanOtp = String(otpCode || '').trim();
    if (!cleanPhone || !cleanOtp) {
      return jsonResponse({ error: 'اطلاعات ورودی ناقص است.' }, 400);
    }

    const record = await db.queryOne(
      `SELECT phone_number, otp_code, expires_at, attempts FROM otp_codes WHERE phone_number = $1 LIMIT 1`,
      [cleanPhone]
    );

    if (!record) {
      return jsonResponse({ error: 'کد تاییدی برای این شماره درخواست نشده یا منقضی شده است.' }, 400);
    }

    if (Date.now() > Number(record.expires_at)) {
      await db.exec(`DELETE FROM otp_codes WHERE phone_number = $1`, [cleanPhone]);
      return jsonResponse({ error: 'کد تایید منقضی شده است. لطفاً مجدداً درخواست کد کنید.' }, 400);
    }

    if (Number(record.attempts || 0) >= 5) {
      await db.exec(`DELETE FROM otp_codes WHERE phone_number = $1`, [cleanPhone]);
      return jsonResponse({ error: 'تعداد تلاش‌های اشتباه بیش از حد مجاز است. لطفاً کد جدید درخواست کنید.' }, 429);
    }

    if (!timingSafeEqualStr(record.otp_code, cleanOtp)) {
      await db.exec(`UPDATE otp_codes SET attempts = attempts + 1 WHERE phone_number = $1`, [cleanPhone]);
      return jsonResponse({ error: 'کد تایید وارد شده اشتباه است.' }, 400);
    }

    await db.exec(`DELETE FROM otp_codes WHERE phone_number = $1`, [cleanPhone]);

    const nowIso = new Date().toISOString();
    const existing = await db.queryOne(
      `SELECT id, first_name, last_name, phone_number, created_at, status FROM users WHERE phone_number = $1 LIMIT 1`,
      [cleanPhone]
    );

    let user;
    if (existing) {
      if (existing.status && existing.status !== 'active') {
        return jsonResponse({ error: 'حساب کاربری شما مسدود یا غیرفعال است.' }, 403);
      }
      user = {
        id: existing.id,
        firstName: existing.first_name,
        lastName: existing.last_name,
        phoneNumber: existing.phone_number,
        registeredAt: toMs(existing.created_at, Date.now()),
        authMethod: 'SMS_OTP'
      };
    } else {
      const userId = crypto.randomUUID();
      const fName = String(firstName || 'کاربر').trim();
      const lName = String(lastName || 'مسابقه').trim();
      await db.transaction([
        {
          sql: `INSERT INTO users (id, first_name, last_name, phone_number, total_score, status, auth_method, created_at, updated_at)
                VALUES ($1, $2, $3, $4, 0, 'active', 'SMS_OTP', $5, $5)`,
          params: [userId, fName, lName, cleanPhone, nowIso]
        },
        {
          sql: `INSERT INTO user_scores (user_id, total_score, updated_at)
                VALUES ($1, 0, $2)
                ON CONFLICT (user_id) DO NOTHING`,
          params: [userId, nowIso]
        }
      ]);
      user = {
        id: userId,
        firstName: fName,
        lastName: lName,
        phoneNumber: cleanPhone,
        registeredAt: Date.now(),
        authMethod: 'SMS_OTP'
      };
    }

    const scoreRow = await db.queryOne(
      `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
      [user.id]
    );
    const score = scoreRow ? Number(scoreRow.total_score || 0) : 0;

    const token = generateSecureAuthToken();
    await db.exec(
      `UPDATE users SET auth_token = $1, updated_at = $2 WHERE id = $3`,
      [token, nowIso, user.id]
    );

    const cycle = await getOrCreateActiveCycle(db, user.id);
    return jsonResponse({
      success: true,
      user: { ...user, totalScore: score, token },
      cycle
    });
  }

  // 4. GET /api/squares (Strict Token Auth Required)
  if (method === 'GET' && pathname === '/api/squares') {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    const queryUserId = String(url.searchParams.get('userId') || '').trim();
    if (queryUserId && queryUserId !== auth.user.id) {
      return jsonResponse({ success: false, error: 'توکن امنیتی با شناسه کاربر مطابقت ندارد.' }, 403);
    }

    const userId = auth.user.id;
    const cycle = await getOrCreateActiveCycle(db, userId);
    const results = await db.queryAll(
      `SELECT square_number, status, completed_at
       FROM square_states
       WHERE user_id = $1 AND cycle_id = $2`,
      [userId, cycle.cycleId]
    );

    const completedMap = new Map();
    for (const row of results || []) {
      completedMap.set(Number(row.square_number), {
        status: row.status,
        completedAt: Number(row.completed_at)
      });
    }

    const squares = [];
    for (let i = 1; i <= 100; i++) {
      const st = completedMap.get(i);
      squares.push({
        squareNumber: i,
        status: st ? st.status : 'READY',
        completedAt: st ? st.completedAt : null,
        cycleId: cycle.cycleId,
        pointsAwarded: st && st.status === 'COMPLETED' ? 1 : 0
      });
    }
    return jsonResponse({ cycle, squares });
  }

  // 5. GET /api/panels (Synced dynamically with store_products)
  if (method === 'GET' && pathname === '/api/panels') {
    const results = await db.queryAll(
      `SELECT id, title, description, price_toman, units_granted
       FROM store_products
       WHERE id IN ('pkg_upgrade_silver', 'pkg_upgrade_gold') AND is_active = true`
    );

    const silverRow = (results || []).find((r) => r.id === 'pkg_upgrade_silver');
    const goldRow = (results || []).find((r) => r.id === 'pkg_upgrade_gold');

    const silverPrice = silverRow ? Number(silverRow.price_toman) : 70000;
    const silverMult = silverRow ? Number(silverRow.units_granted || 3) : 3;
    const goldPrice = goldRow ? Number(goldRow.price_toman) : 120000;
    const goldMult = goldRow ? Number(goldRow.units_granted || 6) : 6;

    return jsonResponse({
      success: true,
      panels: [
        { id: 'free', name: 'پنل عادی', priceToman: 0, multiplier: 1, description: 'رایگان - ضریب ۱ برابری امتیاز هر مربع' },
        {
          id: 'silver',
          name: silverRow?.title || 'پنل نقره‌ای',
          priceToman: silverPrice,
          multiplier: silverMult,
          description: silverRow?.description || `ضریب ${silverMult} برابری امتیاز هر مربع`
        },
        {
          id: 'gold',
          name: goldRow?.title || 'پنل طلایی',
          priceToman: goldPrice,
          multiplier: goldMult,
          description: goldRow?.description || `ضریب ${goldMult} برابری امتیاز هر مربع`
        },
        {
          id: 'gold_upgrade',
          name: 'ارتقا از نقره‌ای به طلایی',
          priceToman: goldPrice,
          multiplier: goldMult,
          description: `ارتقا به پنل طلایی (ضریب ${goldMult}X) با حفظ امتیازات قبلی`
        }
      ]
    });
  }

  // 6. GET /api/panels/me
  if (method === 'GET' && pathname === '/api/panels/me') {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    const queryUserId = String(url.searchParams.get('userId') || '').trim();
    if (queryUserId && queryUserId !== auth.user.id) {
      return jsonResponse({ success: false, error: 'توکن امنیتی با شناسه کاربر مطابقت ندارد.' }, 403);
    }

    const cycle = await getOrCreateActiveCycle(db, auth.user.id);
    const { tier, multiplier } = await getUserActiveTierAndMultiplier(db, auth.user.id);
    return jsonResponse({
      success: true,
      cycle,
      membership: {
        panelType: tier.toLowerCase(),
        multiplier,
        accountTier: tier,
        purchasedAt: null
      }
    });
  }

  // 12. POST /api/ads/complete
  if (method === 'POST' && pathname === '/api/ads/complete') {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ error: 'فرمت JSON نامعتبر است.' }, 400);

    const userId = auth.user.id;
    const squareNumber = Number(body.squareNumber);
    const rewardNonce = body.rewardNonce ? String(body.rewardNonce).trim() : null;
    const adDurationSeconds = Number(body.adDurationSeconds || 0);

    if (!Number.isInteger(squareNumber) || squareNumber < 1 || squareNumber > 100) {
      return jsonResponse({ error: 'شماره مربع یا کاربر نامعتبر است.' }, 400);
    }
    if (adDurationSeconds < 5) {
      return jsonResponse({ error: 'تبلیغ به طور کامل مشاهده نشده است.' }, 400);
    }

    const cycle = await getOrCreateActiveCycle(db, userId);
    const now = Date.now();
    if (now >= cycle.endTime) {
      return jsonResponse({ error: 'دوره ۲۴ ساعته منقضی شده است. جدول به‌روزرسانی شد.' }, 400);
    }

    if (rewardNonce) {
      const nonceCheck = await db.queryOne(
        `SELECT session_id FROM ad_sessions WHERE token = $1 LIMIT 1`,
        [rewardNonce]
      );
      if (nonceCheck) {
        return jsonResponse({ error: 'این درخواست قبلاً ثبت شده است (توکن تکراری تبلیغ).' }, 409);
      }
    }

    const squareKey = `${userId}:${cycle.cycleId}:${squareNumber}`;
    const squareCheck = await db.queryOne(
      `SELECT state_key FROM square_states WHERE state_key = $1 LIMIT 1`,
      [squareKey]
    );
    if (squareCheck) {
      return jsonResponse({ error: 'این مربع قبلاً در این دوره ۲۴ ساعته تکمیل شده است.' }, 409);
    }

    const { multiplier: awardedMultiplier } = await getUserActiveTierAndMultiplier(db, userId);
    const activeComp = await getActiveCompetition(db);
    const activeCompId = activeComp?.id || 'COMP_1';
    const sessionId = 'ADS_' + generateSecureHex(6);
    const nowIso = new Date(now).toISOString();

    try {
      await db.transaction([
        {
          sql: `INSERT INTO square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
                VALUES ($1, $2, $3, $4, 'COMPLETED', $5, $6)`,
          params: [squareKey, userId, cycle.cycleId, squareNumber, now, nowIso]
        },
        {
          sql: `INSERT INTO ad_sessions (session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token, competition_id, created_at)
                VALUES ($1, $2, $3, $4, $5, $6, 'COMPLETED', $7, $8, $9)`,
          params: [sessionId, userId, squareNumber, cycle.cycleId, now, adDurationSeconds, rewardNonce, activeCompId, nowIso]
        },
        {
          sql: `INSERT INTO user_scores (user_id, total_score, updated_at)
                VALUES ($1, $2, $3)
                ON CONFLICT (user_id) DO UPDATE SET total_score = user_scores.total_score + $2, updated_at = $3`,
          params: [userId, awardedMultiplier, nowIso]
        },
        {
          sql: `UPDATE users SET total_score = total_score + $1, updated_at = $2 WHERE id = $3`,
          params: [awardedMultiplier, nowIso, userId]
        },
        {
          sql: `UPDATE competitions SET total_score = total_score + $1 WHERE id = $2`,
          params: [awardedMultiplier, activeCompId]
        }
      ]);
    } catch (err) {
      if (isUniqueViolation(err)) {
        return jsonResponse({ error: 'این درخواست یا مربع قبلاً ثبت شده است.' }, 409);
      }
      throw err;
    }

    const scoreRow = await db.queryOne(
      `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
      [userId]
    );
    const newScore = Number(scoreRow?.total_score || awardedMultiplier);

    return jsonResponse({
      success: true,
      squareNumber,
      awardedPoints: awardedMultiplier,
      newTotalScore: newScore,
      message: `${awardedMultiplier} امتیاز معتبر با موفقیت ثبت شد.`
    });
  }

  // 12b. POST /api/ads/complete-batch
  if (method === 'POST' && pathname === '/api/ads/complete-batch') {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    const body = await readJsonBody(request);
    if (!body || !Array.isArray(body.items) || body.items.length === 0) {
      return jsonResponse({ error: 'فهرست مربع‌ها نامعتبر است.' }, 400);
    }
    if (body.items.length > 100) {
      return jsonResponse({ error: 'حداکثر ۱۰۰ مربع در هر ارسال مجاز است.' }, 400);
    }

    const userId = auth.user.id;
    const cycle = await getOrCreateActiveCycle(db, userId);
    const now = Date.now();
    if (now >= cycle.endTime) {
      return jsonResponse({ error: 'دوره ۲۴ ساعته منقضی شده است. جدول به‌روزرسانی شد.' }, 400);
    }

    const seenSquares = new Set();
    const seenNonces = new Set();
    const validItems = [];
    for (const raw of body.items) {
      const sq = Number(raw?.squareNumber);
      const dur = Number(raw?.adDurationSeconds || 0);
      const nonce = raw?.rewardNonce ? String(raw.rewardNonce).trim() : null;
      if (!Number.isInteger(sq) || sq < 1 || sq > 100 || dur < 5) continue;
      if (seenSquares.has(sq)) continue;
      if (nonce && seenNonces.has(nonce)) continue;
      seenSquares.add(sq);
      if (nonce) seenNonces.add(nonce);
      validItems.push({ squareNumber: sq, adDurationSeconds: dur, rewardNonce: nonce });
    }
    if (validItems.length === 0) {
      return jsonResponse({ error: 'هیچ مربع معتبر با مشاهده کامل تبلیغ ارسال نشده است.' }, 400);
    }

    const existingRows = await db.queryAll(
      `SELECT square_number FROM square_states WHERE user_id = $1 AND cycle_id = $2`,
      [userId, cycle.cycleId]
    );
    const completedSet = new Set(existingRows.map((r) => Number(r.square_number)));

    const candidateNonces = validItems.map((it) => it.rewardNonce).filter(Boolean);
    const usedNoncesSet = new Set();
    if (candidateNonces.length > 0) {
      const placeholders = candidateNonces.map((_, idx) => `$${idx + 1}`).join(', ');
      const nonceRows = await db.queryAll(
        `SELECT token FROM ad_sessions WHERE token IN (${placeholders})`,
        candidateNonces
      );
      for (const row of nonceRows) {
        if (row.token) usedNoncesSet.add(String(row.token));
      }
    }

    const acceptedItems = [];
    const skippedSquares = [];
    for (const item of validItems) {
      if (completedSet.has(item.squareNumber) || (item.rewardNonce && usedNoncesSet.has(item.rewardNonce))) {
        skippedSquares.push(item.squareNumber);
      } else {
        acceptedItems.push(item);
      }
    }

    if (acceptedItems.length === 0) {
      const scoreRow = await db.queryOne(
        `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
        [userId]
      );
      return jsonResponse({
        success: true,
        acceptedSquares: [],
        skippedSquares,
        acceptedCount: 0,
        awardedPoints: 0,
        newTotalScore: Number(scoreRow?.total_score || 0),
        message: 'همه مربع‌های ارسالی قبلاً ثبت شده‌اند.'
      });
    }

    const { multiplier: awardedMultiplier } = await getUserActiveTierAndMultiplier(db, userId);
    const totalAwarded = acceptedItems.length * awardedMultiplier;
    const activeComp = await getActiveCompetition(db);
    const activeCompId = activeComp?.id || 'COMP_1';
    const nowIso = new Date(now).toISOString();

    const txStatements = [];
    for (const item of acceptedItems) {
      const squareKey = `${userId}:${cycle.cycleId}:${item.squareNumber}`;
      const sessionId = 'ADS_' + generateSecureHex(6);
      txStatements.push({
        sql: `INSERT INTO square_states (state_key, user_id, cycle_id, square_number, status, completed_at, created_at)
              VALUES ($1, $2, $3, $4, 'COMPLETED', $5, $6)`,
        params: [squareKey, userId, cycle.cycleId, item.squareNumber, now, nowIso]
      });
      txStatements.push({
        sql: `INSERT INTO ad_sessions (session_id, user_id, square_number, cycle_id, timestamp, ad_duration_seconds, status, token, competition_id, created_at)
              VALUES ($1, $2, $3, $4, $5, $6, 'COMPLETED', $7, $8, $9)`,
        params: [sessionId, userId, item.squareNumber, cycle.cycleId, now, item.adDurationSeconds, item.rewardNonce, activeCompId, nowIso]
      });
    }
    txStatements.push({
      sql: `INSERT INTO user_scores (user_id, total_score, updated_at)
            VALUES ($1, $2, $3)
            ON CONFLICT (user_id) DO UPDATE SET total_score = user_scores.total_score + $2, updated_at = $3`,
      params: [userId, totalAwarded, nowIso]
    });
    txStatements.push({
      sql: `UPDATE users SET total_score = total_score + $1, updated_at = $2 WHERE id = $3`,
      params: [totalAwarded, nowIso, userId]
    });
    txStatements.push({
      sql: `UPDATE competitions SET total_score = total_score + $1 WHERE id = $2`,
      params: [totalAwarded, activeCompId]
    });

    try {
      await db.transaction(txStatements);
    } catch (err) {
      if (isUniqueViolation(err)) {
        return jsonResponse({ error: 'برخی از مربع‌ها یا توکن‌های ارسالی قبلاً ثبت شده‌اند.' }, 409);
      }
      throw err;
    }

    const scoreRow = await db.queryOne(
      `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
      [userId]
    );
    const newScore = Number(scoreRow?.total_score || totalAwarded);

    return jsonResponse({
      success: true,
      acceptedSquares: acceptedItems.map((i) => i.squareNumber),
      skippedSquares,
      acceptedCount: acceptedItems.length,
      awardedPoints: totalAwarded,
      newTotalScore: newScore,
      message: `${acceptedItems.length} مربع با موفقیت ثبت شد و ${totalAwarded} امتیاز به حساب شما افزوده گردید.`
    });
  }

  // 13. GET /api/leaderboard (Public display without exposing raw userId UUIDs)
  if (method === 'GET' && pathname === '/api/leaderboard') {
    let authenticatedUserId = '';
    try {
      const hasAuthAttempt = Boolean(
        request.headers.get('authorization') ||
        request.headers.get('x-auth-token') ||
        request.headers.get('x-token') ||
        request.headers.get('x-user-id')
      );
      if (hasAuthAttempt) {
        const auth = await requireUserAuth(request, env, url, db);
        if (auth.ok) authenticatedUserId = auth.user.id;
      }
    } catch {
      // Non-blocking auth check
    }

    let results = [];
    try {
      results = await db.queryAll(
        `SELECT u.id AS user_id, u.first_name, u.last_name,
                COALESCE(s.total_score, u.total_score, 0) AS ts, u.created_at
         FROM users u
         LEFT JOIN user_scores s ON u.id = s.user_id
         ORDER BY ts DESC, u.created_at ASC, u.id ASC
         LIMIT 100`
      );
    } catch (err) {
      console.error('[Leaderboard Query Error]', err);
      return jsonResponse({ error: 'خطا در دریافت جدول امتیازات از پایگاه داده.' }, 500, {
        'Cache-Control': 'no-cache, no-store, must-revalidate',
        Pragma: 'no-cache'
      });
    }

    const leaderboard = (results || []).map((row, index) => {
      const fullName = `${row.first_name || 'کاربر'} ${row.last_name || ''}`.trim() || 'کاربر مسابقه';
      return {
        rank: index + 1,
        displayName: fullName,
        totalScore: Number(row.ts || row.total_score || 0),
        isCurrentUser: Boolean(authenticatedUserId && row.user_id === authenticatedUserId)
      };
    });

    return jsonResponse({ leaderboard }, 200, {
      'Cache-Control': 'no-cache, no-store, must-revalidate',
      Pragma: 'no-cache'
    });
  }

  // 14. POST /api/user/feedback (Single Atomic Transaction)
  if (method === 'POST' && pathname === '/api/user/feedback') {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    const body = await readJsonBody(request);
    if (!body) return jsonResponse({ error: 'فرمت JSON نامعتبر است.' }, 400);

    const userId = auth.user.id;
    const rating = Number(body.rating);
    const comment = body.comment ? String(body.comment).slice(0, 2000) : null;

    if (!Number.isInteger(rating) || rating < 1 || rating > 5) {
      return jsonResponse({ error: 'امتیاز وارد شده باید بین ۱ تا ۵ باشد.' }, 400);
    }

    const REWARD_POINTS = 2;
    const nowIso = new Date().toISOString();
    const feedbackId = 'FB_' + generateSecureHex(8);

    const batchRes = await db.transaction([
      {
        sql: `INSERT INTO user_feedback (id, user_id, rating, comment, created_at)
              SELECT $1::text, $2::text, $3::integer, $4::text, $5::timestamptz
              FROM users
              WHERE id = $2 AND feedback_reward_claimed = false`,
        params: [feedbackId, userId, rating, comment, nowIso]
      },
      {
        sql: `INSERT INTO user_scores (user_id, total_score, updated_at)
              VALUES ($1, 0, $2)
              ON CONFLICT (user_id) DO NOTHING`,
        params: [userId, nowIso]
      },
      {
        sql: `UPDATE user_scores
              SET total_score = total_score + $1, updated_at = $2
              WHERE user_id = $3
                AND EXISTS (SELECT 1 FROM users WHERE id = $3 AND feedback_reward_claimed = false)`,
        params: [REWARD_POINTS, nowIso, userId]
      },
      {
        sql: `UPDATE users
              SET feedback_reward_claimed = true,
                  total_score = total_score + $1,
                  updated_at = $2
              WHERE id = $3 AND feedback_reward_claimed = false`,
        params: [REWARD_POINTS, nowIso, userId]
      }
    ]);

    const userUpdateChanges = Number(batchRes?.[3]?.rowCount ?? 0);
    if (userUpdateChanges === 0) {
      const existingUser = await db.queryOne(`SELECT id FROM users WHERE id = $1 LIMIT 1`, [userId]);
      if (!existingUser) {
        return jsonResponse({ error: 'کاربر یافت نشد.' }, 404);
      }
      return jsonResponse({ error: 'پاداش بازخورد قبلاً توسط شما دریافت شده است.' }, 409);
    }

    const scoreRow = await db.queryOne(
      `SELECT total_score FROM user_scores WHERE user_id = $1 LIMIT 1`,
      [userId]
    );
    const finalScore = Number(scoreRow?.total_score || REWARD_POINTS);

    return jsonResponse({
      success: true,
      message: 'بازخورد شما با موفقیت ثبت شد و ۲ امتیاز هدیه دریافت کردید.',
      awardedPoints: REWARD_POINTS,
      newTotalScore: finalScore
    });
  }

  // 15. GET / POST /api/user/settings/notifications
  if (pathname === '/api/user/settings/notifications' && (method === 'GET' || method === 'POST')) {
    const auth = await requireUserAuth(request, env, url, db);
    if (!auth.ok) return jsonResponse({ success: false, error: auth.error }, auth.status);

    if (method === 'GET') {
      return jsonResponse({
        success: true,
        enabled: auth.user.notificationsEnabled
      });
    }

    const body = await readJsonBody(request);
    if (!body || typeof body.enabled !== 'boolean') {
      return jsonResponse({ error: 'مقدار enabled (boolean) الزامی است.' }, 400);
    }

    const enabledBool = Boolean(body.enabled);
    const nowIso = new Date().toISOString();
    await db.exec(
      `UPDATE users SET notifications_enabled = $1, updated_at = $2 WHERE id = $3`,
      [enabledBool, nowIso, auth.user.id]
    );

    return jsonResponse({
      success: true,
      enabled: enabledBool,
      message: 'تنظیمات اعلان با موفقیت ذخیره شد.'
    });
  }

  return null;
}
