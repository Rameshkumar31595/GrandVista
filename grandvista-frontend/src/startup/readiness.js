import { API_BASE_URL } from '../api/client';

// Services the startup screen reports, in the order shown. Names match the gateway's /readiness answer.
export const SERVICE_LABELS = [
  ['auth', 'Accounts and sign-in'],
  ['rooms', 'Hotels and rooms'],
  ['bookings', 'Bookings'],
  ['payments', 'Payments'],
];

export const READY_KEY = 'gv.ready-at';
// After this long without any use, the free hosting may have put services back to sleep: check again.
export const IDLE_RECHECK_MS = 10 * 60 * 1000;
export const BACKEND_UNAVAILABLE_EVENT = 'gv:backend-unavailable';

/**
 * Asks the gateway whether it can route to all four services right now.
 * Returns { state: 'ready' | 'starting' | 'unavailable' | 'unsupported', services }.
 *  - ready: the gateway said ready:true AND all four names are "up" (anything else never counts as up).
 *  - starting: the gateway answered but something is not up yet.
 *  - unavailable: no usable answer (network error, timeout, 5xx, not JSON): the gateway itself may be asleep.
 *  - unsupported: the gateway has no /readiness (older version): the gate must not block anyone then.
 */
export async function checkReadiness({ timeoutMs = 10000, fetchFn = fetch } = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetchFn(`${API_BASE_URL}/readiness`, {
      headers: { Accept: 'application/json' }, cache: 'no-store', signal: controller.signal,
    });
    if (response.status === 404) return { state: 'unsupported', services: {} };
    if (!response.ok) return { state: 'unavailable', services: {} };
    const body = await response.json().catch(() => null);
    const services = body && typeof body.services === 'object' && body.services ? body.services : null;
    if (!services) return { state: 'unavailable', services: {} };
    const allUp = SERVICE_LABELS.every(([key]) => services[key] === 'up');
    return { state: body.ready === true && allUp ? 'ready' : 'starting', services };
  } catch {
    return { state: 'unavailable', services: {} };
  } finally {
    clearTimeout(timer);
  }
}

export function markReady(now = Date.now()) {
  try { sessionStorage.setItem(READY_KEY, String(now)); } catch { /* storage blocked: the gate just checks again */ }
}

export function clearReady() {
  try { sessionStorage.removeItem(READY_KEY); } catch { /* ignore */ }
}

/** True when this tab already saw "ready" recently enough that no new check is needed. */
export function recentlyReady(now = Date.now()) {
  try {
    const at = Number(sessionStorage.getItem(READY_KEY));
    return Number.isFinite(at) && at > 0 && now - at < IDLE_RECHECK_MS;
  } catch { return false; }
}

/** Called by the API client when a request fails because the server could not be reached (never retries it). */
export function reportBackendUnavailable() {
  clearReady();
  window.dispatchEvent(new Event(BACKEND_UNAVAILABLE_EVENT));
}
