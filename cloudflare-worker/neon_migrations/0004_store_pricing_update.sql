-- Update canonical store product pricing, titles, and Myket readiness
INSERT INTO public.store_products (
    id, title, description, product_type, units_granted, price_toman, myket_sku, badge, is_active, is_ready_in_myket, sort_order, updated_at
)
VALUES
  ('pkg_upgrade_silver', 'پنل نقره‌ای', 'ارتقای دائمی سطح حساب به نقره‌ای: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۳ برابری محاسبه می‌شود (۳ امتیاز به ازای هر مربع).', 'ACCOUNT_UPGRADE', 3, 70000, 'reqabat_upgrade_silver', 'ضریب ۳X', true, true, 1, NOW()),
  ('pkg_upgrade_gold', 'پنل طلایی', 'بالاترین سطح عضویت ویژه طلایی: هر مربع تبلیغ و هر مربع خریداری‌شده با ضریب ۶ برابری محاسبه می‌شود (۶ امتیاز به ازای هر مربع).', 'ACCOUNT_UPGRADE', 6, 120000, 'reqabat_upgrade_gold', 'ضریب ۶X', true, true, 2, NOW()),
  ('pkg_squares_100', 'بازگشایی ۱۰۰ مربع و افزایش امتیاز', 'بازگشایی آنی ۱۰۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما (عادی: ۱۰۰، نقره‌ای: ۳۰۰، طلایی: ۶۰۰ امتیاز).', 'SQUARE_UNLOCK', 100, 80000, 'reqabat_unlock_100', 'پرفروش', true, true, 3, NOW()),
  ('pkg_squares_50', 'بازگشایی ۵۰ مربع', 'بازگشایی آنی ۵۰ مربع و افزایش مستقیم امتیاز طبق ضریب عضویت فعلی شما (عادی: ۵۰، نقره‌ای: ۱۵۰، طلایی: ۳۰۰ امتیاز).', 'SQUARE_UNLOCK', 50, 45000, 'reqabat_unlock_50', 'به‌صرفه', true, true, 4, NOW())
ON CONFLICT (id) DO UPDATE SET
  title = EXCLUDED.title,
  description = EXCLUDED.description,
  product_type = EXCLUDED.product_type,
  units_granted = EXCLUDED.units_granted,
  price_toman = EXCLUDED.price_toman,
  myket_sku = EXCLUDED.myket_sku,
  badge = EXCLUDED.badge,
  is_active = EXCLUDED.is_active,
  is_ready_in_myket = EXCLUDED.is_ready_in_myket,
  sort_order = EXCLUDED.sort_order,
  updated_at = NOW();
