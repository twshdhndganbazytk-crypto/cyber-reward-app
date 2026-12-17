-- ==============================================================================
-- Migration 0002: Security, Concurrency, and Integrity Hardening for Neon PostgreSQL
-- Safe, non-destructive, idempotent DDL:
--   - Does NOT drop or recreate existing tables
--   - Does NOT modify pre-existing user rows (including any legacy negative credits)
-- ==============================================================================

-- 1. Trigger function enforcing instant_unlock_credits >= 0 on user_entitlements & users
--    Preserves legacy pre-existing negative rows while blocking any new negative writes
--    with SQLSTATE '23514' (check_violation).
CREATE OR REPLACE FUNCTION public.fn_enforce_nonneg_credits()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.instant_unlock_credits < 0 THEN
            RAISE EXCEPTION 'CHECK constraint failed: %.instant_unlock_credits >= 0', TG_TABLE_NAME
                USING ERRCODE = '23514';
        END IF;
    ELSIF TG_OP = 'UPDATE' THEN
        IF NEW.instant_unlock_credits < 0
           AND (OLD.instant_unlock_credits >= 0 OR NEW.instant_unlock_credits < OLD.instant_unlock_credits) THEN
            RAISE EXCEPTION 'CHECK constraint failed: %.instant_unlock_credits >= 0', TG_TABLE_NAME
                USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname = 'trg_user_entitlements_credits_nonneg') THEN
        CREATE TRIGGER trg_user_entitlements_credits_nonneg
        BEFORE INSERT OR UPDATE OF instant_unlock_credits ON public.user_entitlements
        FOR EACH ROW
        EXECUTE FUNCTION public.fn_enforce_nonneg_credits();
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname = 'trg_users_credits_nonneg') THEN
        CREATE TRIGGER trg_users_credits_nonneg
        BEFORE INSERT OR UPDATE OF instant_unlock_credits ON public.users
        FOR EACH ROW
        EXECUTE FUNCTION public.fn_enforce_nonneg_credits();
    END IF;
END;
$$;

-- 2. Read-only diagnostic view to audit any pre-existing negative credit records without auto-modifying them
CREATE OR REPLACE VIEW public.v_negative_credit_users AS
SELECT
    u.id AS user_id,
    u.phone_number,
    u.instant_unlock_credits AS users_credits,
    COALESCE(e.instant_unlock_credits, 0) AS entitlement_credits,
    u.updated_at
FROM public.users u
LEFT JOIN public.user_entitlements e ON u.id = e.user_id
WHERE u.instant_unlock_credits < 0
   OR COALESCE(e.instant_unlock_credits, 0) < 0;

-- 3. Optimize active daily_cycles lookup per user and prevent unnecessary full-table scans
CREATE INDEX IF NOT EXISTS idx_daily_cycles_user_active
    ON public.daily_cycles(user_id, end_time DESC, start_time DESC);

-- 4. Optimize square_states lookups per cycle/user/square
CREATE INDEX IF NOT EXISTS idx_square_states_cycle_user
    ON public.square_states(cycle_id, user_id, square_number);

-- 5. Speed up per-user purchase history lookups (sorted newest-first)
CREATE INDEX IF NOT EXISTS idx_purchases_user_created
    ON public.purchases(user_id, created_at DESC);
