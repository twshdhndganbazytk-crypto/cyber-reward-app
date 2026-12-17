-- ==============================================================================
-- Migration 0003: Scrolling Marquee Color Options for Squares Header Banner
-- Safe, non-destructive, idempotent DDL for Neon PostgreSQL
-- ==============================================================================

ALTER TABLE public.home_announcements
    ADD COLUMN IF NOT EXISTS bg_color TEXT NOT NULL DEFAULT '#10B981',
    ADD COLUMN IF NOT EXISTS text_color TEXT NOT NULL DEFAULT '#FFFFFF',
    ADD COLUMN IF NOT EXISTS is_marquee BOOLEAN NOT NULL DEFAULT true;

CREATE OR REPLACE VIEW public.announcements AS SELECT * FROM public.home_announcements;
