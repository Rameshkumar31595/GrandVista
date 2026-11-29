import { describe, expect, it, vi } from 'vitest';
import { beforeEach } from 'vitest';
import { MIN_GAP_MS, WAKE_SERVICES, resetWakeGuard, wakeServices, wakeUrls } from './wake';

describe('wakeUrls', () => {
  it('is a fixed allow-list for the hosted gateway only', () => {
    const urls = wakeUrls('https://grandvista-gateway.onrender.com/api');
    expect(urls).toEqual(WAKE_SERVICES.map((n) => `https://grandvista-${n}.onrender.com/actuator/health`));
    expect(urls).toHaveLength(5);
  });
  it('sends nothing for local, plain-http, look-alike or invalid gateway addresses', () => {
    expect(wakeUrls('http://localhost:8080/api')).toEqual([]);
    expect(wakeUrls('http://grandvista-gateway.onrender.com/api')).toEqual([]);
    expect(wakeUrls('https://grandvista-gateway.onrender.com.evil.example/api')).toEqual([]);
    expect(wakeUrls('https://evil.example/grandvista-gateway.onrender.com')).toEqual([]);
    expect(wakeUrls('not a url')).toEqual([]);
  });
});

describe('wakeServices', () => {
  beforeEach(() => resetWakeGuard());
  it('sends one plain no-credentials GET per URL and ignores the answers', async () => {
    const fetchFn = vi.fn().mockResolvedValue({ type: 'opaque' });
    const urls = ['https://a.test/x', 'https://b.test/y'];
    expect(wakeServices({ urls, fetchFn }).sent).toBe(2);
    expect(fetchFn).toHaveBeenCalledTimes(2);
    const [url, options] = fetchFn.mock.calls[0];
    expect(url).toBe('https://a.test/x');
    expect(options).toMatchObject({ method: 'GET', mode: 'no-cors', credentials: 'omit', cache: 'no-store' });
    expect(options.headers).toBeUndefined();
    expect(options.body).toBeUndefined();
  });
  it('never throws, even when requests fail or fetch throws', () => {
    expect(() => wakeServices({ urls: ['https://a.test'], fetchFn: () => Promise.reject(new Error('x')) })).not.toThrow();
    expect(() => wakeServices({ urls: ['https://a.test'], fetchFn: () => { throw new Error('x'); } })).not.toThrow();
  });
  it('aborts a request that takes longer than its timeout', async () => {
    vi.useFakeTimers();
    let signal;
    wakeServices({ urls: ['https://a.test'], timeoutMs: 1000, fetchFn: (u, o) => { signal = o.signal; return new Promise(() => {}); } });
    expect(signal.aborted).toBe(false);
    vi.advanceTimersByTime(1001);
    expect(signal.aborted).toBe(true);
    vi.useRealTimers();
  });
  it('sends nothing when there are no URLs', () => {
    const fetchFn = vi.fn();
    expect(wakeServices({ urls: [], fetchFn }).sent).toBe(0);
    expect(fetchFn).not.toHaveBeenCalled();
  });
  it('sends nothing if the previous round was less than the minimum gap ago, then allows the next', () => {
    const fetchFn = vi.fn().mockResolvedValue({});
    const urls = ['https://a.test/x'];
    expect(wakeServices({ urls, fetchFn, now: 1000 }).sent).toBe(1);
    expect(wakeServices({ urls, fetchFn, now: 1000 + MIN_GAP_MS - 1 }).sent).toBe(0);
    expect(wakeServices({ urls, fetchFn, now: 1000 + MIN_GAP_MS }).sent).toBe(1);
    expect(fetchFn).toHaveBeenCalledTimes(2);
  });
  it('abort() cancels the requests still open', () => {
    const signals = [];
    const handle = wakeServices({ urls: ['https://a.test', 'https://b.test'], fetchFn: (u, o) => { signals.push(o.signal); return new Promise(() => {}); } });
    handle.abort();
    expect(signals.every((s) => s.aborted)).toBe(true);
  });
});
