-- Migration 0003 (Offline SQLite shadow mirror for Neon 0003_squares_marquee_and_polish.sql)
ALTER TABLE home_announcements ADD COLUMN bg_color TEXT NOT NULL DEFAULT '#10B981';
ALTER TABLE home_announcements ADD COLUMN text_color TEXT NOT NULL DEFAULT '#FFFFFF';
ALTER TABLE home_announcements ADD COLUMN is_marquee INTEGER NOT NULL DEFAULT 1;
