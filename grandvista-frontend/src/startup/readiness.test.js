import { beforeEach, describe, expect, it, vi } from 'vitest';
import { checkReadiness, clearReady, markReady, recentlyReady, IDLE_RECHECK_MS } from './readiness';

const answer = (status, body) => vi.fn().mockResolvedValue({
  status, ok: status >= 200 && status < 300, json: async () => { if (body === undefined) throw new Error('no json'); return body; },
});
const ALL_UP = { auth: 'up', rooms: 'up', bookings: 'up', payments: 'up' };

describe('checkReadiness', () => {
  it('is ready only when the gateway says ready AND all four services are up', async () => {
    expect((await checkReadiness({ fetchFn: answer(200, { ready: true, services: ALL_UP }) })).state).toBe('ready');
  });

  it('is starting when any service is not up, even if ready:true is claimed', async () => {
    const r = await checkReadiness({ fetchFn: answer(200, { ready: true, services: { ...ALL_UP, bookings: 'starting' } }) });
    expect(r.state).toBe('starting');
    expect(r.services.bookings).toBe('starting');
  });

  it('never counts opaque, 401, 5xx, empty or non-JSON answers as up', async () => {
    for (const fetchFn of [answer(401, { message: 'x' }), answer(503, {}), answer(200), answer(200, {}), answer(200, { ready: true })]) {
      expect((await checkReadiness({ fetchFn })).state).toBe('unavailable');
    }
    expect((await checkReadiness({ fetchFn: vi.fn().mockRejectedValue(new TypeError('Failed to fetch')) })).state).toBe('unavailable');
  });

  it('treats a gateway without /readiness as unsupported so nobody is locked out', async () => {
    expect((await checkReadiness({ fetchFn: answer(404, {}) })).state).toBe('unsupported');
  });

  it('gives up on a hanging answer after the timeout', async () => {
    const hang = vi.fn((url, { signal }) => new Promise((_, reject) => signal.addEventListener('abort', () => reject(new Error('aborted')))));
    expect((await checkReadiness({ fetchFn: hang, timeoutMs: 20 })).state).toBe('unavailable');
  });

  it('sends a plain GET with no credentials or user data', async () => {
    const fetchFn = answer(200, { ready: true, services: ALL_UP });
    await checkReadiness({ fetchFn });
    const [url, options] = fetchFn.mock.calls[0];
    expect(String(url)).toMatch(/\/readiness$/);
    expect(options.method).toBeUndefined();
    expect(options.headers.Authorization).toBeUndefined();
    expect(options.body).toBeUndefined();
  });
});

describe('remembered readiness', () => {
  beforeEach(() => sessionStorage.clear());

  it('is remembered for this tab and expires after the idle gap', () => {
    expect(recentlyReady()).toBe(false);
    markReady(1000);
    expect(recentlyReady(1000 + IDLE_RECHECK_MS - 1)).toBe(true);
    expect(recentlyReady(1000 + IDLE_RECHECK_MS + 1)).toBe(false);
  });

  it('can be cleared', () => {
    markReady();
    clearReady();
    expect(recentlyReady()).toBe(false);
  });
});
