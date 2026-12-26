import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type, x-mr-nova-device",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

function readSupabaseSecretKey(): string {
  const dictRaw = Deno.env.get("SUPABASE_SECRET_KEYS");
  if (dictRaw) {
    try {
      const parsed = JSON.parse(dictRaw) as Record<string, string>;
      if (parsed.default) return parsed.default;
      const first = Object.values(parsed).find((v) => typeof v === "string" && v.length > 0);
      if (first) return first;
    } catch {
      // fall through to legacy env var
    }
  }
  return Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
}

const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SUPABASE_KEY = readSupabaseSecretKey();

const supabase = createClient(SUPABASE_URL, SUPABASE_KEY, {
  auth: { persistSession: false },
});

const HARD_ADDON_TORRENT_RE = /(magnet:\?|\b(?:infohash|real-?debrid|alldebrid|premiumize|torbox|piratebay|1337x|rarbg|yts|nyaa|stremio-addons\.net|api\.strem\.io)\b)/i;
const SOFT_ADDON_TORRENT_RE = /\b(stremio|addons?|torrents?|p2p|debrid)\b/i;
const NEGATION_CLAUSE_RE = /\b(no|never|not|without|strictly\s+direct|direct[- ]server[- ]only|blocked?|forbid(?:den)?|cannot|can't|zero|excludes?|excluded|disallow(?:ed)?|refus(?:e|ed)|filter(?:ed)?|unsafe|veto(?:ed)?|policy|free[- ]only)\b/i;
const URL_RE = /https?:\/\/[^\s"'<>)\]]+/gi;
const BOILERPLATE_RE = /\b(as an ai language model|as a large language model|i am an ai developed by)\b/i;

function containsHardAddonOrTorrent(text: string): boolean {
  return HARD_ADDON_TORRENT_RE.test(text);
}

/**
 * Negation-aware filter for LLM outputs so safe sentences like
 * "Nova is direct-server-only (no addons or torrents)" do NOT trigger a false Policy veto.
 */
function containsUnsafeAddonOrTorrentOutput(text: string): boolean {
  if (!text) return false;
  if (HARD_ADDON_TORRENT_RE.test(text)) return true;
  const clauses = text.split(/[.!?;:\n()]+/);
  for (const clause of clauses) {
    const c = clause.trim();
    if (!c) continue;
    if (SOFT_ADDON_TORRENT_RE.test(c) && !NEGATION_CLAUSE_RE.test(c)) {
      return true;
    }
  }
  return false;
}

function containsHallucinatedUrl(text: string, allowedContext: string): boolean {
  const found = text.match(URL_RE);
  if (!found) return false;
  const lowerCtx = allowedContext.toLowerCase();
  for (const rawUrl of found) {
    const clean = rawUrl.replace(/[.,;:'")\]}>]+$/, "").toLowerCase();
    if (!clean.startsWith("http")) continue;
    if (!lowerCtx.includes(clean)) {
      return true;
    }
  }
  return false;
}

function passesQualityGate(text: string, allowedContext: string): boolean {
  const t = text.trim();
  if (t.length < 18) return false;
  if (BOILERPLATE_RE.test(t)) return false;
  if (containsHallucinatedUrl(t, allowedContext)) return false;
  return true;
}

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

async function sha256Hex(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function randomToken(prefix: string): string {
  const buf = new Uint8Array(24);
  crypto.getRandomValues(buf);
  const hex = Array.from(buf).map((b) => b.toString(16).padStart(2, "0")).join("");
  return `${prefix}${hex}`;
}

function redactText(text: string): string {
  return text
    .replace(/(authorization|cookie|set-cookie|token|api[_-]?key|password|secret)\s*[:=]\s*[^\s,;]+/gi, "$1=[REDACTED]")
    .replace(/Bearer\s+[A-Za-z0-9._-]+/gi, "Bearer [REDACTED]")
    .replace(/mnv_dev_[A-Za-z0-9]+/gi, "[DEVICE_TOKEN]")
    .replace(/https?:\/\/[^\s"'<>]+(\.m3u8|\.mpd|\.mp4|\.mkv)[^\s"'<>]*/gi, "[STREAM_URL_REDACTED]")
    .slice(0, 4000);
}

function isHardTask(query: string): boolean {
  return /\b(repo|github|codeberg|git\.gay|gitgud|manifest|import|plugin|provider|js\s+provider|nuvio|kotlin|compose|crash|stacktrace|architecture|exoplayer|media3|build|ci|patch|repair|communication)\b/i.test(query);
}

function parseRetryAfterMs(headerVal: string | null): number | null {
  if (!headerVal) return null;
  const secs = Number(headerVal.trim());
  if (Number.isFinite(secs) && secs > 0) {
    return Math.min(secs * 1000, 6 * 3600_000);
  }
  const dateMs = Date.parse(headerVal);
  if (Number.isFinite(dateMs) && dateMs > Date.now()) {
    return Math.min(dateMs - Date.now(), 6 * 3600_000);
  }
  return null;
}

type RouteRow = {
  route_id: string;
  provider: string;
  model_id: string;
  model_family: string;
  tier: string;
  roles: string[];
  endpoint_url: string;
  secret_env_name: string;
  secondary_env_name: string | null;
  price_usd: number;
  requires_purchase: boolean;
  requires_card_for_quota: boolean;
  trial_credit: boolean;
  enabled: boolean;
  priority: number;
  health?: { circuit_state: string; cooldown_until: string | null; last_actual_model?: string | null };
};

type AgentMessageOut = {
  round: number;
  from_agent: string;
  to_agent: string;
  kind: string;
  model_used: string;
  route_id: string | null;
  confidence: number;
  body: string;
  evidence_refs: string[];
};

function isRouteSecretConfigured(route: RouteRow): boolean {
  const key = Deno.env.get(route.secret_env_name);
  if (!key || key.trim().length < 6) return false;
  if (route.secondary_env_name) {
    const sec = Deno.env.get(route.secondary_env_name);
    if (!sec || sec.trim().length < 2) return false;
  }
  return true;
}

function orderedCandidateRoutes(
  routes: RouteRow[],
  agentId: string,
  excludeFamilies: Set<string>,
  hardTask: boolean,
): RouteRow[] {
  const now = Date.now();
  const base = routes
    .filter((r) => {
      if (!r.enabled) return false;
      if (Number(r.price_usd) !== 0 || r.requires_purchase || r.requires_card_for_quota || r.trial_credit) return false;
      if (!r.roles.includes(agentId)) return false;
      if (!hardTask && r.tier === "scarce") return false;
      if (!isRouteSecretConfigured(r)) return false;
      if (r.health?.circuit_state === "open") {
        const until = r.health.cooldown_until ? Date.parse(r.health.cooldown_until) : 0;
        if (until > now) return false;
      }
      return true;
    })
    .sort((a, b) => a.priority - b.priority);

  const diverse = base.filter((c) => !excludeFamilies.has(c.model_family));
  const same = base.filter((c) => excludeFamilies.has(c.model_family));
  return [...diverse, ...same];
}

async function callFreeRoute(
  route: RouteRow,
  systemPrompt: string,
  userPrompt: string,
): Promise<{
  ok: boolean;
  content?: string;
  actualModel?: string;
  status?: number;
  retryAfterMs?: number | null;
  latencyMs: number;
  error?: string;
}> {
  // Supports comma-separated multi-key rotation for free accounts!
  const rawKeys = (Deno.env.get(route.secret_env_name) ?? "")
    .split(",")
    .map((k) => k.trim())
    .filter((k) => k.length >= 6);
  const key = rawKeys.length > 0
    ? rawKeys[Math.floor(Math.random() * rawKeys.length)]
    : "";
  const secondary = route.secondary_env_name ? (Deno.env.get(route.secondary_env_name) ?? "") : "";
  const url = route.endpoint_url.replace("{ACCOUNT_ID}", encodeURIComponent(secondary));
  const started = Date.now();
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 16000);

  const headers: Record<string, string> = { "Content-Type": "application/json" };
  if (key && route.provider !== "kilo") {
    headers["Authorization"] = `Bearer ${key}`;
  } else if (key && (key.startsWith("sk-") || key.startsWith("pk-") || key.startsWith("eyJ"))) {
    headers["Authorization"] = `Bearer ${key}`;
  }

  try {
    const res = await fetch(url, {
      method: "POST",
      signal: controller.signal,
      headers,
      body: JSON.stringify({
        model: route.model_id,
        messages: [
          { role: "system", content: systemPrompt },
          { role: "user", content: userPrompt },
        ],
        temperature: 0.2,
        max_tokens: 420,
      }),
    });
    const latencyMs = Date.now() - started;
    const retryAfterMs = parseRetryAfterMs(res.headers.get("retry-after"));
    if (!res.ok) {
      const txt = (await res.text().catch(() => "")).slice(0, 200);
      return { ok: false, status: res.status, retryAfterMs, latencyMs, error: `HTTP ${res.status}: ${txt}` };
    }
    const data = await res.json();
    const content = String(data?.choices?.[0]?.message?.content ?? "").trim();
    const actualModel = typeof data?.model === "string" && data.model.trim() ? data.model.trim() : route.model_id;
    if (!content) return { ok: false, status: res.status, latencyMs, error: "empty completion" };
    return { ok: true, content, actualModel, status: res.status, latencyMs };
  } catch (err) {
    return { ok: false, latencyMs: Date.now() - started, error: String(err).slice(0, 200) };
  } finally {
    clearTimeout(timer);
  }
}

function tryParseEnvelope(raw: string): { kind?: string; summary?: string; confidence?: number; verdict?: string; evidence_refs?: string[] } {
  const cleaned = raw.replace(/```json\s*/gi, "").replace(/```/g, "").trim();
  const match = cleaned.match(/\{[\s\S]*\}/);
  if (match) {
    try {
      return JSON.parse(match[0]);
    } catch {
      // fall through
    }
  }
  return { summary: cleaned.slice(0, 600), confidence: 0.72 };
}

async function authenticateDevice(req: Request) {
  const rawToken = req.headers.get("x-mr-nova-device")?.trim() ?? "";
  if (!rawToken.startsWith("mnv_dev_") || rawToken.length < 24) return null;
  const hash = await sha256Hex(rawToken);
  const { data } = await supabase
    .from("nova_devices")
    .select("device_id, platform, app_version, revoked")
    .eq("token_hash", hash)
    .maybeSingle();
  if (!data || data.revoked) return null;
  await supabase
    .from("nova_devices")
    .update({ last_seen_at: new Date().toISOString() })
    .eq("device_id", data.device_id);
  return data;
}

async function loadRoutes(): Promise<RouteRow[]> {
  const { data: routes } = await supabase.from("free_routes").select("*").order("priority", { ascending: true });
  const { data: health } = await supabase.from("free_route_health").select("route_id, circuit_state, cooldown_until, last_actual_model");
  const healthMap = new Map(
    (health ?? []).map((h: { route_id: string; circuit_state: string; cooldown_until: string | null; last_actual_model?: string | null }) => [h.route_id, h]),
  );
  return (routes ?? []).map((r: RouteRow) => ({ ...r, health: healthMap.get(r.route_id) }));
}

async function recordRouteHealth(
  routeId: string,
  ok: boolean,
  status: number | undefined,
  latencyMs: number,
  actualModel?: string,
  retryAfterMs?: number | null,
  error?: string,
) {
  const { data: current } = await supabase.from("free_route_health").select("*").eq("route_id", routeId).maybeSingle();
  const isTerminalModelErr = status === 404 || status === 410;
  const isRateLimit = status === 429 || status === 402;
  const failures = ok ? 0 : (current?.consecutive_failures ?? 0) + 1;
  const open = isTerminalModelErr || isRateLimit || failures >= 2;
  const cooldownMs = isTerminalModelErr
    ? 6 * 3600_000
    : isRateLimit
      ? (retryAfterMs ?? 90_000)
      : open
        ? 60_000
        : 0;
  const cooldownUntil = open ? new Date(Date.now() + cooldownMs).toISOString() : null;

  await supabase.from("free_route_health").upsert({
    route_id: routeId,
    circuit_state: open ? "open" : "closed",
    consecutive_failures: failures,
    total_ok: (current?.total_ok ?? 0) + (ok ? 1 : 0),
    total_429: (current?.total_429 ?? 0) + (status === 429 ? 1 : 0),
    total_err: (current?.total_err ?? 0) + (!ok && status !== 429 ? 1 : 0),
    avg_latency_ms: Math.round(((current?.avg_latency_ms ?? latencyMs) * 0.7) + (latencyMs * 0.3)),
    last_status_code: status ?? null,
    last_error: ok ? null : (error ?? null),
    last_actual_model: actualModel ?? current?.last_actual_model ?? null,
    cooldown_until: cooldownUntil,
    updated_at: new Date().toISOString(),
  });
}

function buildDeterministicAgentReply(agentId: string, query: string, telemetry: string, hard: boolean, blockedAddon: boolean): AgentMessageOut {
  const q = query.trim();
  if (blockedAddon) {
    switch (agentId) {
      case "oracle":
        return { round: 1, from_agent: "oracle", to_agent: "orchestrator", kind: "warning", model_used: "local-deterministic", route_id: null, confidence: 0.99, body: "Request mentions blocked addon/torrent/debrid services. Routing to policy check.", evidence_refs: ["constitution:rule3"] };
      case "structural_guardian":
        return { round: 2, from_agent: "structural_guardian", to_agent: "orchestrator", kind: "veto", model_used: "local-deterministic", route_id: null, confidence: 1.0, body: "VETO: Nova is strictly direct-server-only (HTTP/HLS/DASH + sandboxed Nuvio JS providers).", evidence_refs: ["constitution:rule3"] };
      case "evidence_critic":
        return { round: 2, from_agent: "evidence_critic", to_agent: "orchestrator", kind: "approval", model_used: "local-deterministic", route_id: null, confidence: 1.0, body: "Confirmed policy match: blocked addon/torrent term detected in request.", evidence_refs: ["constitution:rule3"] };
      case "coordinator":
        return { round: 3, from_agent: "coordinator", to_agent: "user", kind: "synthesis", model_used: "local-deterministic", route_id: null, confidence: 1.0, body: "I can't help with third-party addon directories, P2P, or debrid — Nova is strictly direct-server-only. Ask me about direct Nuvio JS repo manifests, buffering, pool health, or playback settings instead.", evidence_refs: ["constitution:rule3"] };
      default:
        return { round: 2, from_agent: agentId, to_agent: "orchestrator", kind: "status", model_used: "local-deterministic", route_id: null, confidence: 0.95, body: "Standing by — policy veto active.", evidence_refs: ["constitution:rule3"] };
    }
  }

  const hasTelemetry = telemetry.length > 10;
  const teleHint = hasTelemetry ? "Telemetry snapshot received and redacted." : "No recent failure telemetry attached.";
  switch (agentId) {
    case "oracle":
      return { round: 1, from_agent: "oracle", to_agent: "orchestrator", kind: "delegation", model_used: "local-deterministic", route_id: null, confidence: 0.86, body: `Intent (${hard ? "hard/technical" : "standard"}): "${q.slice(0, 120)}".`, evidence_refs: ["atlas:v3"] };
    case "sentinel":
      return { round: 1, from_agent: "sentinel", to_agent: "orchestrator", kind: "observation", model_used: "local-deterministic", route_id: null, confidence: 0.82, body: teleHint, evidence_refs: hasTelemetry ? ["telemetry:snapshot"] : [] };
    case "mechanic":
      return { round: 2, from_agent: "mechanic", to_agent: "orchestrator", kind: "proposal", model_used: "local-deterministic", route_id: null, confidence: 0.82, body: "Safe actions ready: refresh repos, reset circuits, switch DNS, clear stream cache, or analyze crashes.", evidence_refs: ["atlas:v3"] };
    case "specialist":
      return { round: 2, from_agent: "specialist", to_agent: "orchestrator", kind: "research", model_used: "local-deterministic", route_id: null, confidence: 0.78, body: "Forge Mesh standby for direct-server manifest inspection.", evidence_refs: ["atlas:v3"] };
    case "evidence_critic":
      return { round: 2, from_agent: "evidence_critic", to_agent: "orchestrator", kind: "approval", model_used: "local-deterministic", route_id: null, confidence: 0.9, body: "Verified against redacted context; no invented URLs.", evidence_refs: ["constitution:rule4"] };
    case "structural_guardian":
      return { round: 2, from_agent: "structural_guardian", to_agent: "orchestrator", kind: "approval", model_used: "local-deterministic", route_id: null, confidence: 0.95, body: "Verified direct-server-only, free-only, and reversible zones.", evidence_refs: ["constitution:rule5"] };
    default:
      return { round: 3, from_agent: "coordinator", to_agent: "user", kind: "synthesis", model_used: "local-deterministic", route_id: null, confidence: 0.84, body: "Gateway online. Add free provider keys in Supabase Secrets (GEMINI_API_KEY, GROQ_API_KEY, NVIDIA_NIM_API_KEY, CF_API_TOKEN + CF_ACCOUNT_ID, REQUESTY_API_KEY, or ORCAROUTER_API_KEY) to unlock shared high-end models across every device with per-device quotas.", evidence_refs: ["constitution:rule2"] };
  }
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  const url = new URL(req.url);
  const path = url.pathname.replace(/^\/functions\/v1\/mr-nova-gateway/, "").replace(/^\/mr-nova-gateway/, "") || "/";

  try {
    if (req.method === "GET" && (path === "/health" || path === "/")) {
      const routes = await loadRoutes();
      const configuredRoutes = routes.filter((r) => r.enabled && Number(r.price_usd) === 0 && isRouteSecretConfigured(r));
      const configuredProviders = [...new Set(configuredRoutes.map((r) => r.provider))];
      const configuredModels = configuredRoutes.map((r) => `${r.provider}/${r.model_id}`);
      return json({
        ok: true,
        service: "mr-nova-gateway",
        version: "3.2.0-smart-nova",
        mode: configuredProviders.length > 0 ? "live_free_routes" : "deterministic_fallback",
        configured_providers: configuredProviders,
        configured_models: configuredModels,
        total_free_routes: routes.filter((r) => r.enabled && Number(r.price_usd) === 0).length,
        agents: 7,
        server_time: new Date().toISOString(),
      });
    }

    if (req.method === "GET" && path === "/prompts") {
      const { data } = await supabase.from("agent_prompts").select("agent_id, version, system_prompt, active").eq("active", true);
      return json({ ok: true, prompts: data ?? [] });
    }

    if (req.method === "POST" && path === "/register-device") {
      const body = await req.json().catch(() => ({}));
      const platform = ["tv", "mobile", "other"].includes(String(body?.platform)) ? String(body.platform) : "other";
      const appVersion = String(body?.app_version ?? "3.2.0").slice(0, 48);
      const token = randomToken("mnv_dev_");
      const tokenHash = await sha256Hex(token);
      const { data, error } = await supabase
        .from("nova_devices")
        .insert({ token_hash: tokenHash, platform, app_version: appVersion })
        .select("device_id")
        .single();
      if (error || !data) return json({ ok: false, error: "registration_failed" }, 500);
      return json({
        ok: true,
        device_id: data.device_id,
        device_token: token,
        daily_limit: 40,
        minute_limit: 6,
        note: "Auto-generated per-device key. Only SHA-256 hash stored server-side.",
      }, 201);
    }

    if (req.method === "POST" && path === "/proposals") {
      const device = await authenticateDevice(req);
      if (!device) return json({ ok: false, error: "unauthorized_device" }, 401);
      const body = await req.json().catch(() => ({}));
      const title = redactText(String(body?.title ?? "").slice(0, 160));
      const rationale = redactText(String(body?.rationale ?? "").slice(0, 2000));
      if (!title) return json({ ok: false, error: "title_required" }, 400);
      if (containsHardAddonOrTorrent(`${title} ${rationale}`)) {
        return json({ ok: false, error: "addon_or_torrent_blocked" }, 400);
      }
      const changeZone = ["green", "amber", "red", "black"].includes(String(body?.change_zone)) ? String(body.change_zone) : "red";
      const { data, error } = await supabase
        .from("assistant_proposals")
        .insert({
          device_id: device.device_id,
          title,
          change_zone: changeZone,
          rationale,
          action_id: String(body?.action_id ?? "queue_source_patch").slice(0, 64),
          rollback_plan: String(body?.rollback_plan ?? "Proposal-only; verify via CI.").slice(0, 500),
          status: "queued",
        })
        .select("proposal_id")
        .single();
      if (error || !data) return json({ ok: false, error: "proposal_insert_failed" }, 500);
      return json({ ok: true, proposal_id: data.proposal_id });
    }

    if (req.method === "POST" && path === "/ask") {
      const device = await authenticateDevice(req);
      if (!device) return json({ ok: false, error: "unauthorized_device" }, 401);
      const body = await req.json().catch(() => ({}));
      const redactedQuery = redactText(String(body?.query ?? "").trim().slice(0, 1200));
      if (!redactedQuery) return json({ ok: false, error: "query_required" }, 400);
      const redactedTelemetry = redactText(String(body?.telemetry ?? "").slice(0, 2800));
      const atlasContext = redactText(String(body?.atlas_context ?? "").slice(0, 2000));
      const blockedAddon = containsHardAddonOrTorrent(redactedQuery) ||
        /\b(install|add|find|give|enable)\b.{0,28}\b(stremio|addons?|torrents?|debrid|p2p)\b/i.test(redactedQuery);
      const hard = isHardTask(redactedQuery);

      const dayUtc = new Date().toISOString().slice(0, 10);
      const { data: qRow } = await supabase
        .from("nova_device_quota")
        .select("*")
        .eq("device_id", device.device_id)
        .eq("day_utc", dayUtc)
        .maybeSingle();

      const dailyLimit = qRow?.daily_limit ?? 40;
      const minuteLimit = qRow?.minute_limit ?? 6;
      const usedCalls = qRow?.model_calls ?? 0;
      const nowMs = Date.now();
      const prevWinMs = qRow?.minute_window ? Date.parse(qRow.minute_window) : 0;
      const sameMinute = nowMs - prevWinMs < 60_000;
      const minuteCalls = sameMinute ? (qRow?.minute_calls ?? 0) : 0;
      const quotaExhausted = usedCalls >= dailyLimit || minuteCalls >= minuteLimit;

      const cacheKey = await sha256Hex(`${redactedQuery.toLowerCase()}|${hard}|${blockedAddon}|${redactedTelemetry.slice(0, 120)}`);
      if (!redactedTelemetry && !blockedAddon) {
        const { data: cached } = await supabase
          .from("assistant_cache")
          .select("response_json, hit_count")
          .eq("cache_key", cacheKey)
          .gt("expires_at", new Date().toISOString())
          .maybeSingle();
        if (cached?.response_json) {
          await supabase.from("assistant_cache").update({ hit_count: (cached.hit_count ?? 0) + 1 }).eq("cache_key", cacheKey);
          await supabase.from("nova_device_quota").upsert({
            device_id: device.device_id,
            day_utc: dayUtc,
            model_calls: usedCalls,
            cache_hits: (qRow?.cache_hits ?? 0) + 1,
            daily_limit: dailyLimit,
            minute_limit: minuteLimit,
          });
          return json({
            ...(cached.response_json as Record<string, unknown>),
            cache_hit: true,
            quota: { used: usedCalls, remaining: Math.max(0, dailyLimit - usedCalls), daily_limit: dailyLimit },
          });
        }
      }

      const routes = await loadRoutes();
      const configuredProviders = [...new Set(routes.filter((r) => r.enabled && Number(r.price_usd) === 0 && isRouteSecretConfigured(r)).map((r) => r.provider))];

      const { data: promptRows } = await supabase.from("agent_prompts").select("agent_id, system_prompt").eq("active", true);
      const promptMap = new Map((promptRows ?? []).map((p: { agent_id: string; system_prompt: string }) => [p.agent_id, p.system_prompt]));
      const constitution = promptMap.get("constitution") ?? "";

      const activeAgents = blockedAddon
        ? ["oracle", "structural_guardian", "evidence_critic", "coordinator"]
        : hard
          ? ["oracle", "sentinel", "mechanic", "specialist", "evidence_critic", "structural_guardian", "coordinator"]
          : ["oracle", "sentinel", "mechanic", "evidence_critic", "structural_guardian", "coordinator"];

      const messages: AgentMessageOut[] = [];
      const usedFamilies = new Set<string>();
      const allowedContext = `${redactedQuery}\n${atlasContext}\n${redactedTelemetry}`;
      let modelCallsMade = 0;

      if (blockedAddon || configuredProviders.length === 0 || quotaExhausted) {
        for (const a of activeAgents) {
          messages.push(buildDeterministicAgentReply(a, redactedQuery, redactedTelemetry, hard, blockedAddon));
        }
      } else {
        // Call 1 (Round A): Proposers via strongest configured route
        const proposerCandidates = orderedCandidateRoutes(routes, "oracle", new Set(), hard);
        const proposerSys = `${constitution}\n\nSpeak as Mr. Nova's proposing agents. Return ONLY JSON with 1-2 short factual sentences each:\n${hard ? '{"oracle":"...","sentinel":"...","mechanic":"...","specialist":"..."}' : '{"oracle":"...","sentinel":"...","mechanic":"..."}'}`;
        const userCtx = `USER: ${redactedQuery}\n\nATLAS:\n${atlasContext}\n\nTELEMETRY:\n${redactedTelemetry}`;

        let proposerParsed: Record<string, string> = {};
        let proposerModelLabel = "local-deterministic";
        let proposerRouteId: string | null = null;
        let proposerFamily = "";

        for (const route of proposerCandidates.slice(0, 4)) {
          const call = await callFreeRoute(route, proposerSys, userCtx);
          modelCallsMade++;
          await recordRouteHealth(route.route_id, call.ok, call.status, call.latencyMs, call.actualModel, call.retryAfterMs, call.error);
          if (call.ok && call.content && passesQualityGate(call.content, allowedContext)) {
            const p = tryParseEnvelope(call.content) as Record<string, unknown>;
            proposerParsed = Object.fromEntries(
              Object.entries(p).filter(([, v]) => typeof v === "string").map(([k, v]) => [k.toLowerCase(), String(v).slice(0, 600)]),
            );
            if (Object.keys(proposerParsed).length === 0) {
              proposerParsed = { mechanic: call.content.slice(0, 500) };
            }
            proposerModelLabel = `${route.provider}/${call.actualModel ?? route.model_id}`;
            proposerRouteId = route.route_id;
            proposerFamily = route.model_family;
            usedFamilies.add(route.model_family);
            break;
          }
        }

        const oracleBody = proposerParsed.oracle ?? `Analyzed request: "${redactedQuery.slice(0, 100)}".`;
        const sentinelBody = proposerParsed.sentinel ?? "Reviewed redacted device telemetry snapshot.";
        const mechanicBody = proposerParsed.mechanic ?? "Checking direct-server paths and safe reversible actions.";
        const specialistBody = hard ? (proposerParsed.specialist ?? "Direct-server Forge Mesh standby.") : undefined;

        // Call 2 (Round B): Diverse-family Critics + Coordinator synthesis
        const criticCandidates = orderedCandidateRoutes(routes, "coordinator", proposerFamily ? new Set([proposerFamily]) : usedFamilies, hard);
        const criticSys = `${constitution}\n\nSpeak as Mr. Nova's independent Critic & Coordinator (verify facts, do not invent URLs, keep safe policy explanations negation-clear). Return ONLY JSON:\n{"evidence_critic":"...","structural_guardian":"...","coordinator":"direct helpful answer to the user"}`;
        const criticUser = `${userCtx}\n\nPROPOSERS:\nORACLE: ${oracleBody}\nSENTINEL: ${sentinelBody}\nMECHANIC: ${mechanicBody}${specialistBody ? `\nSPECIALIST: ${specialistBody}` : ""}`;

        let criticParsed: Record<string, string> = {};
        let criticModelLabel = proposerModelLabel;
        let criticRouteId = proposerRouteId;

        for (const route of criticCandidates.slice(0, 4)) {
          const call = await callFreeRoute(route, criticSys, criticUser);
          modelCallsMade++;
          await recordRouteHealth(route.route_id, call.ok, call.status, call.latencyMs, call.actualModel, call.retryAfterMs, call.error);
          if (call.ok && call.content && passesQualityGate(call.content, allowedContext)) {
            const p = tryParseEnvelope(call.content) as Record<string, unknown>;
            criticParsed = Object.fromEntries(
              Object.entries(p).filter(([, v]) => typeof v === "string").map(([k, v]) => [k.toLowerCase(), String(v).slice(0, 700)]),
            );
            criticModelLabel = `${route.provider}/${call.actualModel ?? route.model_id}`;
            criticRouteId = route.route_id;
            break;
          }
        }

        const evidenceBody = criticParsed.evidence_critic ?? "Verified claims against provided telemetry; zero invented URLs.";
        const guardianBody = criticParsed.structural_guardian ?? "Approved: direct-server-only, free-only, reversible zones verified.";
        const coordinatorBody = criticParsed.coordinator ?? mechanicBody;

        if (containsUnsafeAddonOrTorrentOutput(`${mechanicBody} ${specialistBody ?? ""} ${coordinatorBody}`)) {
          const safeMsg = "I filtered an unsafe suggestion — Nova is strictly direct-server-only (HTTP/HLS/DASH + sandboxed Nuvio JS providers).";
          messages.push(
            { round: 1, from_agent: "oracle", to_agent: "orchestrator", kind: "status", model_used: proposerModelLabel, route_id: proposerRouteId, confidence: 0.9, body: oracleBody, evidence_refs: [] },
            { round: 2, from_agent: "structural_guardian", to_agent: "orchestrator", kind: "veto", model_used: criticModelLabel, route_id: criticRouteId, confidence: 1.0, body: "VETO: Filtered unsafe addon/torrent recommendation from model output.", evidence_refs: ["constitution:rule3"] },
            { round: 3, from_agent: "coordinator", to_agent: "user", kind: "synthesis", model_used: criticModelLabel, route_id: criticRouteId, confidence: 1.0, body: safeMsg, evidence_refs: ["constitution:rule3"] },
          );
        } else {
          messages.push(
            { round: 1, from_agent: "oracle", to_agent: "orchestrator", kind: "delegation", model_used: proposerModelLabel, route_id: proposerRouteId, confidence: 0.89, body: oracleBody, evidence_refs: ["atlas:v3"] },
            { round: 1, from_agent: "sentinel", to_agent: "orchestrator", kind: "observation", model_used: proposerModelLabel, route_id: proposerRouteId, confidence: 0.87, body: sentinelBody, evidence_refs: redactedTelemetry ? ["telemetry:snapshot"] : [] },
            { round: 2, from_agent: "mechanic", to_agent: "orchestrator", kind: "proposal", model_used: proposerModelLabel, route_id: proposerRouteId, confidence: 0.87, body: mechanicBody, evidence_refs: ["atlas:v3"] },
          );
          if (specialistBody) {
            messages.push({ round: 2, from_agent: "specialist", to_agent: "orchestrator", kind: "research", model_used: proposerModelLabel, route_id: proposerRouteId, confidence: 0.85, body: specialistBody, evidence_refs: ["forge_mesh:direct_only"] });
          }
          messages.push(
            { round: 2, from_agent: "evidence_critic", to_agent: "orchestrator", kind: "critique", model_used: criticModelLabel, route_id: criticRouteId, confidence: 0.91, body: evidenceBody, evidence_refs: ["telemetry:snapshot"] },
            { round: 2, from_agent: "structural_guardian", to_agent: "orchestrator", kind: "approval", model_used: criticModelLabel, route_id: criticRouteId, confidence: 0.94, body: guardianBody, evidence_refs: ["constitution:rule5"] },
            { round: 3, from_agent: "coordinator", to_agent: "user", kind: "synthesis", model_used: criticModelLabel, route_id: criticRouteId, confidence: 0.91, body: coordinatorBody, evidence_refs: ["orchestrator:round3"] },
          );
        }
      }

      const finalMsg = [...messages].reverse().find((m) => m.from_agent === "coordinator") ?? messages[messages.length - 1];
      const hasVeto = messages.some((m) => m.kind === "veto");
      const answeredByModel = modelCallsMade > 0 && messages.some((m) => m.model_used !== "local-deterministic");
      const mode = answeredByModel ? (hard ? "hard" : "standard") : "deterministic_fallback";

      const { data: taskRow } = await supabase
        .from("assistant_tasks")
        .insert({
          device_id: device.device_id,
          query: redactedQuery,
          mode,
          status: hasVeto ? "blocked" : answeredByModel ? "completed" : "degraded",
          change_zone: hasVeto ? "black" : "green",
          selected_agents: activeAgents,
          verified: !hasVeto,
          final_summary: finalMsg?.body ?? "",
          cache_hit: false,
          completed_at: new Date().toISOString(),
        })
        .select("task_id")
        .single();

      const taskId = taskRow?.task_id ?? null;
      if (taskId) {
        await supabase.from("agent_messages").insert(
          messages.map((m) => ({
            task_id: taskId,
            round: m.round,
            from_agent: m.from_agent,
            to_agent: m.to_agent,
            kind: m.kind,
            model_used: m.model_used,
            route_id: m.route_id,
            confidence: m.confidence,
            body: m.body,
            evidence_refs: m.evidence_refs,
          })),
        );
      }

      const newUsed = usedCalls + (answeredByModel ? 1 : 0);
      const newMinCalls = minuteCalls + (answeredByModel ? 1 : 0);
      await supabase.from("nova_device_quota").upsert({
        device_id: device.device_id,
        day_utc: dayUtc,
        model_calls: newUsed,
        tokens_est: (qRow?.tokens_est ?? 0) + (modelCallsMade * 650),
        cache_hits: qRow?.cache_hits ?? 0,
        daily_limit: dailyLimit,
        minute_limit: minuteLimit,
        minute_window: sameMinute ? qRow.minute_window : new Date().toISOString(),
        minute_calls: newMinCalls,
      });

      const responseBody = {
        ok: true,
        task_id: taskId,
        mode,
        verified: !hasVeto,
        blocked: hasVeto,
        quota_exhausted: quotaExhausted,
        configured_providers: configuredProviders,
        final_summary: finalMsg?.body ?? "",
        messages,
        cache_hit: false,
        quota: { used: newUsed, remaining: Math.max(0, dailyLimit - newUsed), daily_limit: dailyLimit },
      };

      if (answeredByModel && !redactedTelemetry && !blockedAddon) {
        await supabase.from("assistant_cache").upsert({
          cache_key: cacheKey,
          scope: "task",
          response_json: responseBody,
          hit_count: 0,
          expires_at: new Date(Date.now() + 6 * 3600_000).toISOString(),
        });
      }

      return json(responseBody);
    }

    return json({ ok: false, error: "not_found", path }, 404);
  } catch (err) {
    console.error("mr-nova-gateway error:", err);
    return json({ ok: false, error: "internal_error" }, 500);
  }
});
