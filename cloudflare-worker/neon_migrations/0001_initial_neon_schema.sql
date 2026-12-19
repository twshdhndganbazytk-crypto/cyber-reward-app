-- ==============================================================================
-- Neon PostgreSQL Schema for «رقابت کن، جایزه ببر»
-- Safe, non-destructive, idempotent DDL (IF NOT EXISTS / ADD COLUMN IF NOT EXISTS / ON CONFLICT DO NOTHING)
-- Compatible with Cloudflare Workers (@neondatabase/serverless) & Neon Serverless PostgreSQL
-- ==============================================================================

-- 1. Users
CREATE TABLE IF NOT EXISTS public.users (
    id TEXT PRIMARY KEY,
    first_name TEXT NOT NULL DEFAULT '',
    last_name TEXT NOT NULL DEFAULT '',
    phone_number TEXT NOT NULL UNIQUE,
    total_score INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'active',
    auth_method TEXT DEFAULT 'DIRECT_CREDENTIALS',
    password_hash TEXT,
    auth_token TEXT,
    instant_unlock_credits INTEGER NOT NULL DEFAULT 0,
    is_vip BOOLEAN NOT NULL DEFAULT false,
    account_tier TEXT NOT NULL DEFAULT 'NORMAL',
    panel_type TEXT NOT NULL DEFAULT 'free',
    multiplier INTEGER NOT NULL DEFAULT 1,
    feedback_reward_claimed BOOLEAN NOT NULL DEFAULT false,
    notifications_enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.users ADD COLUMN IF NOT EXISTS total_score INTEGER NOT NULL DEFAULT 0;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS status TEXT NOT NULL DEFAULT 'active';
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_method TEXT DEFAULT 'DIRECT_CREDENTIALS';
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS password_hash TEXT;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS auth_token TEXT;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS instant_unlock_credits INTEGER NOT NULL DEFAULT 0;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS is_vip BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS account_tier TEXT NOT NULL DEFAULT 'NORMAL';
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS panel_type TEXT NOT NULL DEFAULT 'free';
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS multiplier INTEGER NOT NULL DEFAULT 1;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS feedback_reward_claimed BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS notifications_enabled BOOLEAN NOT NULL DEFAULT true;
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ NOT NULL DEFAULT NOW();
ALTER TABLE public.users ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

CREATE UNIQUE INDEX IF NOT EXISTS idx_users_phone_unique ON public.users(phone_number);
CREATE INDEX IF NOT EXISTS idx_users_score ON public.users(total_score DESC);
CREATE INDEX IF NOT EXISTS idx_users_auth_token ON public.users(auth_token);

-- 2. User Scores
CREATE TABLE IF NOT EXISTS public.user_scores (
    user_id TEXT PRIMARY KEY,
    total_score INTEGER NOT NULL DEFAULT 0 CHECK (total_score >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_user_scores_total ON public.user_scores(total_score DESC);

-- 3. Daily Cycles (24-hour cycles resetting at Tehran midnight)
CREATE TABLE IF NOT EXISTS public.daily_cycles (
    cycle_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    start_time BIGINT NOT NULL,
    end_time BIGINT NOT NULL,
    status TEXT NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_daily_cycles_user ON public.daily_cycles(user_id, start_time, end_time);

-- 4. Square States (1..100 squares per user per cycle)
CREATE TABLE IF NOT EXISTS public.square_states (
    state_key TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    cycle_id TEXT NOT NULL,
    square_number INTEGER NOT NULL CHECK (square_number BETWEEN 1 AND 100),
    status TEXT NOT NULL DEFAULT 'COMPLETED',
    completed_at BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_square_states_lookup ON public.square_states(user_id, cycle_id, square_number);

-- 5. Ad Sessions (Anti-replay & audit log)
CREATE TABLE IF NOT EXISTS public.ad_sessions (
    session_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    square_number INTEGER NOT NULL CHECK (square_number BETWEEN 1 AND 100),
    cycle_id TEXT NOT NULL,
    timestamp BIGINT NOT NULL,
    ad_duration_seconds INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'COMPLETED',
    token TEXT UNIQUE,
    competition_id TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_ad_sessions_user ON public.ad_sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_ad_sessions_token ON public.ad_sessions(token);
CREATE INDEX IF NOT EXISTS idx_ad_sessions_competition ON public.ad_sessions(competition_id);

-- 6. User Memberships
CREATE TABLE IF NOT EXISTS public.user_memberships (
    user_id TEXT NOT NULL,
    cycle_id TEXT NOT NULL,
    panel_type TEXT NOT NULL DEFAULT 'free',
    multiplier INTEGER NOT NULL DEFAULT 1,
    purchased_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, cycle_id)
);

-- 7. Purchases (Myket In-App Billing)
CREATE TABLE IF NOT EXISTS public.purchases (
    purchase_id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    product_id TEXT NOT NULL,
    amount BIGINT NOT NULL,
    status TEXT NOT NULL DEFAULT 'SUCCESS',
    purchase_token TEXT,
    myket_order_id TEXT,
    units_granted INTEGER DEFAULT 0,
    error_message TEXT,
    verification_source TEXT DEFAULT 'MYKET_IAB',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_purchases_token ON public.purchases(purchase_token) WHERE purchase_token IS NOT NULL;

CREATE OR REPLACE VIEW public.store_purchases AS SELECT * FROM public.purchases;

-- 8. Competitions
CREATE TABLE IF NOT EXISTS public.competitions (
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
);
CREATE INDEX IF NOT EXISTS idx_competitions_status ON public.competitions(status);
CREATE INDEX IF NOT EXISTS idx_competitions_number ON public.competitions(competition_number);

INSERT INTO public.competitions (id, competition_number, title, status)
SELECT 'COMP_1', 1, 'مسابقه شماره ۱ (جایزه آیفون و پلی‌استیشن)', 'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM public.competitions WHERE status = 'ACTIVE');

-- 9. Competition Archives
CREATE TABLE IF NOT EXISTS public.competition_archives (
    id TEXT PRIMARY KEY,
    competition_id TEXT NOT NULL REFERENCES public.competitions(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL,
    final_score INTEGER NOT NULL DEFAULT 0,
    final_rank INTEGER NOT NULL DEFAULT 0,
    first_name TEXT DEFAULT '',
    last_name TEXT DEFAULT '',
    phone_number TEXT DEFAULT '',
    archived_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_comp_archives_lookup ON public.competition_archives(competition_id, final_rank);
CREATE INDEX IF NOT EXISTS idx_comp_archives_user ON public.competition_archives(competition_id, user_id);

CREATE OR REPLACE VIEW public.competition_archive AS SELECT * FROM public.competition_archives;

-- 10. Competition Logs
CREATE TABLE IF NOT EXISTS public.competition_logs (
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
);
CREATE INDEX IF NOT EXISTS idx_comp_logs_created ON public.competition_logs(created_at DESC);

-- 11. Home Announcements
CREATE TABLE IF NOT EXISTS public.home_announcements (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    type TEXT NOT NULL DEFAULT 'ANNOUNCEMENT',
    is_active BOOLEAN NOT NULL DEFAULT true,
    competition_id TEXT REFERENCES public.competitions(id) ON DELETE SET NULL,
    starts_at TIMESTAMPTZ,
    ends_at TIMESTAMPTZ,
    created_by TEXT NOT NULL DEFAULT 'admin',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_announcements_active ON public.home_announcements(is_active, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_announcements_comp ON public.home_announcements(competition_id);

CREATE OR REPLACE VIEW public.announcements AS SELECT * FROM public.home_announcements;

INSERT INTO public.home_announcements (id, title, content, type, is_active, competition_id, created_by)
SELECT
    'ANN_DEFAULT_1',
    'آغاز مسابقه بزرگ دوره‌ای!',
    'به مسابقه «رقابت کن، جایزه ببر» خوش آمدید! با تکمیل روزانه ۱۰۰ مربع تبلیغاتی تپسل امتیاز کسب کنید و شانس برنده شدن آیفون ۱۶ و کنسول پلی‌استیشن را افزایش دهید.',
    'COMPETITION_START',
    true,
    (SELECT id FROM public.competitions WHERE status = 'ACTIVE' ORDER BY competition_number DESC LIMIT 1),
    'admin'
WHERE NOT EXISTS (SELECT 1 FROM public.home_announcements WHERE id = 'ANN_DEFAULT_1');

-- 12. Support Tickets
CREATE TABLE IF NOT EXISTS public.support_tickets (
    id TEXT PRIMARY KEY,
    tracking_code TEXT NOT NULL UNIQUE,
    user_id TEXT NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    subject TEXT NOT NULL,
    category TEXT NOT NULL DEFAULT 'OTHER',
    status TEXT NOT NULL DEFAULT 'NEW',
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_message_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_support_tickets_user ON public.support_tickets(user_id, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_support_tickets_status ON public.support_tickets(status, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_support_tickets_tracking ON public.support_tickets(tracking_code);

-- 13. Support Messages
CREATE TABLE IF NOT EXISTS public.support_messages (
    id TEXT PRIMARY KEY,
    ticket_id TEXT NOT NULL REFERENCES public.support_tickets(id) ON DELETE CASCADE,
    sender_type TEXT NOT NULL CHECK (sender_type IN ('USER', 'ADMIN')),
    sender_id TEXT NOT NULL,
    sender_name TEXT NOT NULL,
    message_text TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_support_messages_ticket ON public.support_messages(ticket_id, created_at ASC);

-- 14. Store Products (4 Canonical Packages)
CREATE TABLE IF NOT EXISTS public.store_products (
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
);
CREATE INDEX IF NOT EXISTS idx_store_products_active ON public.store_products(is_active, sort_order ASC);

INSERT INTO public.store_products (id, title, description, product_type, units_granted, price_toman, myket_sku, badge, is_active, is_ready_in_myket, sort_order)
VALUES
  ('pkg_upgrade_silver', 'پنل نقره‌ای', 'ارتقای دائمی سطح حساب به نقره‌ای: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۳ برابری محاسبه می‌شود (۳ امتیاز به ازای هر مربع).', 'ACCOUNT_UPGRADE', 3, 70000, 'reqabat_upgrade_silver', 'ضریب ۳X', true, true, 1),
  ('pkg_upgrade_gold', 'پنل طلایی', 'بالاترین سطح عضویت ویژه طلایی: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۶ برابری محاسبه می‌شود (۶ امتیاز به ازای هر مربع).', 'ACCOUNT_UPGRADE', 6, 120000, 'reqabat_upgrade_gold', 'ضریب ۶X', true, true, 2),
  ('pkg_squares_100', 'بازگشایی ۱۰۰ مربع و افزایش امتیاز', 'بازگشایی آنی ۱۰۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما (عادی: ۱۰۰، نقره‌ای: ۳۰۰، طلایی: ۶۰۰ امتیاز).', 'SQUARE_UNLOCK', 100, 80000, 'reqabat_unlock_100', 'پرفروش', true, true, 3),
  ('pkg_squares_50', 'بازگشایی ۵۰ مربع', 'بازگشایی آنی ۵۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما (عادی: ۵۰، نقره‌ای: ۱۵۰، طلایی: ۳۰۰ امتیاز).', 'SQUARE_UNLOCK', 50, 45000, 'reqabat_unlock_50', 'به‌صرفه', true, true, 4)
ON CONFLICT (id) DO NOTHING;

-- 15. User Entitlements
CREATE TABLE IF NOT EXISTS public.user_entitlements (
    user_id TEXT PRIMARY KEY,
    instant_unlock_credits INTEGER NOT NULL DEFAULT 0,
    is_vip BOOLEAN NOT NULL DEFAULT false,
    total_purchased_toman BIGINT NOT NULL DEFAULT 0,
    account_tier TEXT NOT NULL DEFAULT 'NORMAL',
    multiplier INTEGER NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 16. Reward Categories
CREATE TABLE IF NOT EXISTS public.reward_categories (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    slug TEXT NOT NULL UNIQUE,
    icon TEXT DEFAULT 'gift',
    sort_order INTEGER NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_reward_categories_active ON public.reward_categories(is_active, sort_order ASC);

INSERT INTO public.reward_categories (id, name, slug, icon, sort_order, is_active)
VALUES
  ('cat_recharge', 'کارت شارژ', 'recharge-cards', 'smartphone', 1, true),
  ('cat_internet', 'بسته‌های اینترنت', 'internet-packages', 'wifi', 2, true),
  ('cat_cash', 'جوایز نقدی و هدیه', 'cash-gifts', 'credit-card', 3, true),
  ('cat_digital', 'گیفت کارت دیجیتال', 'digital-giftcards', 'gift', 4, true)
ON CONFLICT (id) DO NOTHING;

-- 17. Rewards
CREATE TABLE IF NOT EXISTS public.rewards (
    id TEXT PRIMARY KEY,
    title TEXT NOT NULL,
    description TEXT DEFAULT '',
    category_id TEXT REFERENCES public.reward_categories(id) ON DELETE SET NULL,
    cost_points INTEGER NOT NULL CHECK (cost_points >= 0),
    stock_quantity INTEGER NOT NULL DEFAULT 0 CHECK (stock_quantity >= 0),
    image_url TEXT DEFAULT '',
    additional_images JSONB DEFAULT '[]'::jsonb,
    is_featured BOOLEAN NOT NULL DEFAULT false,
    is_active BOOLEAN NOT NULL DEFAULT true,
    sort_order INTEGER NOT NULL DEFAULT 0,
    deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_rewards_active ON public.rewards(is_active, sort_order ASC);
CREATE INDEX IF NOT EXISTS idx_rewards_category ON public.rewards(category_id);

-- 18. Reward Appearance
CREATE TABLE IF NOT EXISTS public.reward_appearance (
    id TEXT PRIMARY KEY DEFAULT 'default',
    hero_title TEXT NOT NULL DEFAULT 'ویترین جوایز و پاداش‌های ارزشمند',
    hero_subtitle TEXT DEFAULT 'امتیازهای کسب‌شده خود در مسابقات را به کارت شارژ، بسته‌های اینترنت و جوایز نقدی تبدیل کنید',
    hero_banner_url TEXT DEFAULT '',
    primary_color TEXT DEFAULT '#10B981',
    active_sections JSONB DEFAULT '{"featured": true, "categories": true, "history": true, "banners": true}'::jsonb,
    terms_text TEXT DEFAULT 'درخواست‌های دریافت جایزه پس از بررسی توسط تیم پشتیبانی ظرف ۲۴ الی ۷۲ ساعت کاری پردازش و ارسال خواهند شد.',
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO public.reward_appearance (id, hero_title, hero_subtitle, hero_banner_url, primary_color)
VALUES ('default', 'اینترنت ۲۰ گیگ برنده شو!', 'هدیه ویژه دوره جاری مسابقه رقابت کن، جایزه ببر', '', '#10B981')
ON CONFLICT (id) DO NOTHING;

-- 19. Reward Claims
CREATE TABLE IF NOT EXISTS public.reward_claims (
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
    idempotency_key TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
ALTER TABLE public.reward_claims ADD COLUMN IF NOT EXISTS idempotency_key TEXT;
CREATE INDEX IF NOT EXISTS idx_reward_claims_user ON public.reward_claims(user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reward_claims_status ON public.reward_claims(status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reward_claims_tracking ON public.reward_claims(tracking_code);
CREATE UNIQUE INDEX IF NOT EXISTS idx_reward_claims_idempotency ON public.reward_claims(idempotency_key) WHERE idempotency_key IS NOT NULL;

-- 20. Login Notification Settings
CREATE TABLE IF NOT EXISTS public.login_notification_settings (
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
);

INSERT INTO public.login_notification_settings (id)
VALUES ('default')
ON CONFLICT (id) DO NOTHING;

-- 21. Leaderboard View
CREATE OR REPLACE VIEW public.leaderboard AS
SELECT
    u.id AS user_id,
    u.first_name,
    u.last_name,
    COALESCE(s.total_score, u.total_score, 0) AS total_score,
    u.created_at,
    ROW_NUMBER() OVER (ORDER BY COALESCE(s.total_score, u.total_score, 0) DESC, u.created_at ASC) AS rank
FROM public.users u
LEFT JOIN public.user_scores s ON u.id = s.user_id;

-- 22. Ad Banners
CREATE TABLE IF NOT EXISTS public.ad_banners (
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
    placements JSONB DEFAULT '["home"]'::jsonb,
    placement_stats JSONB DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_ad_banners_active_order ON public.ad_banners(is_active, display_order ASC, created_at DESC);

-- 23. User Feedback
CREATE TABLE IF NOT EXISTS public.user_feedback (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES public.users(id) ON DELETE CASCADE,
    rating INTEGER NOT NULL CHECK (rating BETWEEN 1 AND 5),
    comment TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_feedback_user ON public.user_feedback(user_id);

-- 24. Worker-Persistent OTP Codes
CREATE TABLE IF NOT EXISTS public.otp_codes (
    phone_number TEXT PRIMARY KEY,
    otp_code TEXT NOT NULL,
    expires_at BIGINT NOT NULL,
    requests_count INTEGER NOT NULL DEFAULT 1,
    last_requested_at BIGINT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0
);

-- 25. Worker-Persistent Rate Limits
CREATE TABLE IF NOT EXISTS public.rate_limits (
    rate_key TEXT PRIMARY KEY,
    window_start BIGINT NOT NULL,
    count INTEGER NOT NULL DEFAULT 1,
    updated_at BIGINT NOT NULL
);

-- 26. Worker-Persistent Competition Reset Lock
CREATE TABLE IF NOT EXISTS public.competition_locks (
    id TEXT PRIMARY KEY DEFAULT 'active',
    is_locked BOOLEAN NOT NULL DEFAULT false,
    locked_at BIGINT
);
INSERT INTO public.competition_locks (id, is_locked, locked_at)
VALUES ('active', false, NULL)
ON CONFLICT (id) DO NOTHING;

-- 27. Worker-Persistent Ad Banner Event Deduplication
CREATE TABLE IF NOT EXISTS public.banner_event_dedup (
    dedup_key TEXT PRIMARY KEY,
    expires_at BIGINT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_banner_event_dedup_exp ON public.banner_event_dedup(expires_at);
