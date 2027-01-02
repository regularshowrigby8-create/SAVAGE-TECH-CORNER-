-- Mirrors live Supabase migration mr_nova_v2_smart_routes_dec2026 on project wqofotkiajukweuxbamq

UPDATE free_routes SET
  rpm_limit = 10,
  rpd_limit = 100,
  priority = 22,
  terms_note = 'Dec 2026 free tier: 10 RPM, 100 RPD, 200K TPD per model; no training on prompts; app-friendly terms.'
WHERE route_id = 'groq_gpt_oss_120b';

UPDATE free_routes SET
  model_id = 'qwen/qwen3.8-27b',
  rpm_limit = 10,
  rpd_limit = 100,
  priority = 28,
  terms_note = 'Dec 2026 free tier: 10 RPM, 100 RPD, 200K TPD; no training on prompts.'
WHERE route_id = 'groq_qwen3';

UPDATE free_routes SET
  model_id = 'nvidia/nemotron-3-super-120b-a12b:free',
  model_family = 'nemotron',
  endpoint_url = 'https://api.kilo.ai/api/gateway/chat/completions',
  rpm_limit = 30,
  rpd_limit = 200,
  priority = 38,
  terms_note = 'Kilo Gateway free route (~200 req/hr/IP). Do NOT send placeholder Authorization header.'
WHERE route_id = 'kilo_free';

INSERT INTO free_routes (
  route_id, provider, model_id, model_family, tier, roles, endpoint_url,
  secret_env_name, secondary_env_name, price_usd, requires_purchase,
  requires_card_for_quota, trial_credit, rpm_limit, rpd_limit, enabled, priority, terms_note
) VALUES
  ('kilo_nemotron_ultra', 'kilo', 'nvidia/nemotron-3-ultra-550b-a55b:free', 'nemotron', 'high_volume',
   ARRAY['oracle','mechanic','specialist','evidence_critic','coordinator'],
   'https://api.kilo.ai/api/gateway/chat/completions', 'KILO_API_KEY', NULL, 0, false, false, false, 30, 200, true, 18,
   'Kilo Gateway 550B 1M-ctx free route; omit placeholder Authorization header.'),
  ('requesty_nemotron_ultra', 'requesty', 'nvidia/nemotron-3-ultra-550b-a55b', 'nemotron', 'balanced',
   ARRAY['oracle','mechanic','specialist','evidence_critic'],
   'https://router.requesty.ai/v1/chat/completions', 'REQUESTY_API_KEY', NULL, 0, false, false, false, 20, 200, true, 24,
   'Requesty free tier: 20 RPM, 200 RPD shared across free models; no card.'),
  ('requesty_gemma4_31b', 'requesty', 'google/gemma-4-31b-it', 'gemma', 'balanced',
   ARRAY['sentinel','evidence_critic','structural_guardian','coordinator'],
   'https://router.requesty.ai/v1/chat/completions', 'REQUESTY_API_KEY', NULL, 0, false, false, false, 20, 200, true, 32,
   'Requesty free tier Gemma 4 31B for independent verification.'),
  ('orcarouter_deepseek_v41', 'orcarouter', 'deepseek/deepseek-v4.1-flash-free', 'deepseek', 'balanced',
   ARRAY['oracle','mechanic','specialist','structural_guardian'],
   'https://api.orcarouter.ai/v1/chat/completions', 'ORCAROUTER_API_KEY', NULL, 0, false, false, false, 10, 50, true, 26,
   'OrcaRouter free tier: 10 RPM, 50 RPD without top-up; resets 00:00 UTC.'),
  ('orcarouter_glm53_flash', 'orcarouter', 'z-ai/glm-5.3-flash-free', 'glm', 'balanced',
   ARRAY['evidence_critic','structural_guardian','coordinator'],
   'https://api.orcarouter.ai/v1/chat/completions', 'ORCAROUTER_API_KEY', NULL, 0, false, false, false, 10, 50, true, 34,
   'OrcaRouter free tier GLM 5.3 Flash.')
ON CONFLICT (route_id) DO UPDATE SET
  model_id = EXCLUDED.model_id,
  model_family = EXCLUDED.model_family,
  tier = EXCLUDED.tier,
  roles = EXCLUDED.roles,
  endpoint_url = EXCLUDED.endpoint_url,
  secret_env_name = EXCLUDED.secret_env_name,
  rpm_limit = EXCLUDED.rpm_limit,
  rpd_limit = EXCLUDED.rpd_limit,
  enabled = EXCLUDED.enabled,
  priority = EXCLUDED.priority,
  terms_note = EXCLUDED.terms_note,
  last_verified_at = now();

INSERT INTO free_route_health (route_id, circuit_state, consecutive_failures)
SELECT route_id, 'closed', 0 FROM free_routes
ON CONFLICT (route_id) DO NOTHING;

ALTER TABLE free_route_health ADD COLUMN IF NOT EXISTS last_actual_model text;
ALTER TABLE nova_device_quota ADD COLUMN IF NOT EXISTS minute_limit integer NOT NULL DEFAULT 6;
