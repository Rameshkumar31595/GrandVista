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

/**
 * One wake round: one GET per allow-listed URL, no credentials, opaque answer ignored, each bounded by a timeout.
 * Never throws and never reports anything as ready. Returns how many requests were sent.
 */
export function wakeServices({ urls = wakeUrls(), fetchFn = fetch, timeoutMs = WAKE_TIMEOUT_MS } = {}) {
  urls.forEach((url) => {
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), timeoutMs);
      Promise.resolve(fetchFn(url, {
        method: 'GET', mode: 'no-cors', cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer',
        signal: controller.signal,
      })).catch(() => {}).finally(() => clearTimeout(timer));
    } catch { /* a wake request failing must never affect the page */ }
  });
  return urls.length;
}
