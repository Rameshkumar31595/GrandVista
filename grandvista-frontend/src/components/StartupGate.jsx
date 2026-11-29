import { useCallback, useEffect, useRef, useState } from 'react';
import {
  BACKEND_UNAVAILABLE_EVENT, IDLE_RECHECK_MS, SERVICE_LABELS, checkReadiness, clearReady, markReady, recentlyReady,
} from '../startup/readiness';
import { wakeServices } from '../startup/wake';

const POLL_MS = 3000;
const MAX_WAIT_MS = 300000;
// Browser wake rounds while waiting: at most three per check (immediately, about 1 minute, about 2.5 minutes).
const WAKE_AT_SECONDS = [0, 60, 150];

function StatusRows({ services, serverReached }) {
  return (
    <ul className="startup-list" aria-label="Service status">
      <li className="startup-row done"><span className="startup-dot" aria-hidden="true" />Website<span className="startup-state">ready</span></li>
      <li className={`startup-row ${serverReached ? 'done' : 'wait'}`}>
        <span className="startup-dot" aria-hidden="true" />Server entrance
        <span className="startup-state">{serverReached ? 'ready' : 'starting'}</span>
      </li>
      {SERVICE_LABELS.map(([key, label]) => {
        const up = services[key] === 'up';
        return (
          <li key={key} className={`startup-row ${up ? 'done' : 'wait'}`}>
            <span className="startup-dot" aria-hidden="true" />{label}
            <span className="startup-state">{up ? 'ready' : 'starting'}</span>
          </li>
        );
      })}
    </ul>
  );
}

/**
 * One check, before anyone enters, that all four services are reachable through the gateway.
 * - Blocks the first load of a tab until ready (bounded: gives up with an honest message after five minutes).
 * - The result is remembered for this tab, so normal navigation never shows it again.
 * - After a long idle gap, or after a request failed because the server could not be reached, a small banner checks
 *   again WITHOUT replacing the page (a half-filled form is never lost, and no request is ever replayed).
 * - An older gateway without /readiness is treated as "no gate": nobody is locked out.
 */
export default function StartupGate({ children, pollMs = POLL_MS, maxWaitMs = MAX_WAIT_MS, wakeFn = wakeServices }) {
  const [phase, setPhase] = useState(() => (recentlyReady() ? 'ready' : 'checking')); // checking | ready | failed
  const [services, setServices] = useState({});
  const [serverReached, setServerReached] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const [banner, setBanner] = useState(false);
  const [recovered, setRecovered] = useState(false);
  const run = useRef(0);
  const wakes = useRef([]);
  const stopWakes = () => { wakes.current.forEach((w) => w && w.abort && w.abort()); wakes.current = []; };

  const start = useCallback((blocking) => {
    const id = ++run.current;
    const startedAt = Date.now();
    let wakesSent = 0;
    if (blocking) setPhase('checking'); else { setBanner(true); setRecovered(false); }
    const tick = async () => {
      if (run.current !== id) return;
      const result = await checkReadiness();
      if (run.current !== id) return;
      setElapsed(Math.floor((Date.now() - startedAt) / 1000));
      setServices(result.services);
      setServerReached(result.state === 'ready' || result.state === 'starting');
      if (result.state === 'starting' || result.state === 'unavailable') {
        const seconds = (Date.now() - startedAt) / 1000;
        if (wakesSent < WAKE_AT_SECONDS.length && seconds >= WAKE_AT_SECONDS[wakesSent]) {
          wakesSent += 1;
          wakes.current.push(wakeFn());
        }
      }
      if (result.state === 'ready' || result.state === 'unsupported') {
        stopWakes();
        markReady();
        setPhase('ready');
        if (!blocking) setRecovered(true);
        setBanner(false);
        return;
      }
      if (Date.now() - startedAt >= maxWaitMs) {
        stopWakes();
        if (blocking) setPhase('failed'); else setBanner(false);
        return;
      }
      setTimeout(tick, pollMs);
    };
    tick();
  }, [pollMs, maxWaitMs, wakeFn]);

  useEffect(() => {
    if (phase === 'checking') start(true);
    return () => { run.current += 1; stopWakes(); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Later checks never replace the page.
  useEffect(() => {
    const recheck = () => { if (phase === 'ready' && !banner) start(false); };
    const onFocus = () => { if (phase === 'ready' && !recentlyReady(Date.now())) recheck(); };
    window.addEventListener(BACKEND_UNAVAILABLE_EVENT, recheck);
    window.addEventListener('focus', onFocus);
    const idle = setInterval(onFocus, IDLE_RECHECK_MS);
    return () => {
      window.removeEventListener(BACKEND_UNAVAILABLE_EVENT, recheck);
      window.removeEventListener('focus', onFocus);
      clearInterval(idle);
    };
  }, [phase, banner, start]);

  if (phase === 'ready') {
    return (
      <>
        {banner && (
          <div className="startup-banner" role="status">
            Connection or server readiness problem. Your page and form stay as they are and nothing is sent again automatically. Checking now.
          </div>
        )}
        {recovered && !banner && (
          <div className="startup-banner startup-banner-ok" role="status">
            The server is ready again. Your page and form were kept and nothing was sent again automatically. If you were saving or paying when it failed, check My bookings first, because it may have gone through.
            <button type="button" onClick={() => setRecovered(false)}>Dismiss</button>
          </div>
        )}
        {children}
      </>
    );
  }

  const failed = phase === 'failed';
  return (
    <div className="startup-screen">
      <div className="startup-card" role="status" aria-live="polite">
        <div className="brand-mark startup-mark">GV</div>
        <h1>{failed ? 'The server is not ready yet' : 'Starting GrandVista'}</h1>
        <p className="muted">
          {failed
            ? 'Some services did not report ready within five minutes. Nothing is sent automatically. Please try again.'
            : "GrandVista runs on Render's free hosting. To conserve the monthly free server hours, services sleep when inactive. We're starting them together now. This may take a few minutes."}
        </p>
        <StatusRows services={services} serverReached={serverReached} />
        {!failed && <p className="startup-time muted">Waiting {elapsed}s</p>}
        {failed && (
          <button type="button" className="btn btn-primary" onClick={() => { clearReady(); setElapsed(0); start(true); }}>
            Try again
          </button>
        )}
      </div>
    </div>
  );
}
