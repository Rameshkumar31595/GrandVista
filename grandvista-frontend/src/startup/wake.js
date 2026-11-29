import { API_BASE_URL } from '../api/client';

// Sleeping free-tier services only start when a request reaches them from outside, and the gateway's own
// server-side pings can be refused by the hosting platform. So the startup screen also sends plain GET requests
// from the visitor's browser to this FIXED list. The answers are never read: "ready" still comes only from the
// gateway's readiness answer. Nothing here carries cookies, tokens, headers or user data.
export const WAKE_SERVICES = ['eureka', 'auth', 'room', 'booking', 'payment'];
export const WAKE_TIMEOUT_MS = 90000;

/** Fixed allow-list of health URLs, only for the hosted setup (gateway on grandvista-gateway.onrender.com). */
export function wakeUrls(apiBaseUrl = API_BASE_URL) {
  let host;
  try { host = new URL(apiBaseUrl); } catch { return []; }
  if (host.protocol !== 'https:' || host.hostname !== 'grandvista-gateway.onrender.com') return [];
  return WAKE_SERVICES.map((name) => `https://grandvista-${name}.onrender.com/actuator/health`);
}

// A tab never sends two wake rounds closer together than this, however often checks restart (focus, Try again).
export const MIN_GAP_MS = 30000;
let lastRoundAt = -Infinity;
export function resetWakeGuard() { lastRoundAt = -Infinity; }

/**
 * One wake round: one GET per allow-listed URL, no credentials, opaque answer ignored, each bounded by a timeout.
 * Never throws and never reports anything as ready. Returns { sent, abort }: abort() cancels the requests still open
 * (the gate calls it when it unmounts or the app is ready). A round closer than MIN_GAP_MS to the last one sends nothing.
 */
export function wakeServices({ urls = wakeUrls(), fetchFn = fetch, timeoutMs = WAKE_TIMEOUT_MS, now = Date.now() } = {}) {
  const controllers = [];
  const abort = () => controllers.forEach((c) => { try { c.abort(); } catch { /* ignore */ } });
  if (!urls.length || now - lastRoundAt < MIN_GAP_MS) return { sent: 0, abort };
  lastRoundAt = now;
  urls.forEach((url) => {
    try {
      const controller = new AbortController();
      controllers.push(controller);
      const timer = setTimeout(() => controller.abort(), timeoutMs);
      Promise.resolve(fetchFn(url, {
        method: 'GET', mode: 'no-cors', cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer',
        signal: controller.signal,
      })).catch(() => {}).finally(() => clearTimeout(timer));
    } catch { /* a wake request failing must never affect the page */ }
  });
  return { sent: urls.length, abort };
}
