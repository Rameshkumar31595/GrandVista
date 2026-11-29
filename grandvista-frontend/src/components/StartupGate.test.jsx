import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import StartupGate from './StartupGate';
import * as readiness from '../startup/readiness';

vi.mock('../startup/readiness', async (importOriginal) => {
  const actual = await importOriginal();
  return { ...actual, checkReadiness: vi.fn() };
});

const UP = { auth: 'up', rooms: 'up', bookings: 'up', payments: 'up' };
const renderGate = (props = {}) => render(<StartupGate pollMs={5} maxWaitMs={60} {...props}><p>the app</p></StartupGate>);

describe('StartupGate', () => {
  beforeEach(() => {
    sessionStorage.clear();
    vi.mocked(readiness.checkReadiness).mockReset();
  });

  it('holds the app back, shows each service, and enters once ALL are ready', async () => {
    vi.mocked(readiness.checkReadiness)
      .mockResolvedValueOnce({ state: 'unavailable', services: {} })
      .mockResolvedValueOnce({ state: 'starting', services: { auth: 'up', rooms: 'starting', bookings: 'starting', payments: 'starting' } })
      .mockResolvedValue({ state: 'ready', services: UP });
    renderGate();
    expect(screen.getByText('Starting GrandVista')).toBeInTheDocument();
    expect(screen.queryByText('the app')).not.toBeInTheDocument();
    expect(screen.getByText('Bookings')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
    expect(readiness.recentlyReady()).toBe(true);
  });

  it('does not enter on a partial answer', async () => {
    vi.mocked(readiness.checkReadiness).mockResolvedValue({
      state: 'starting', services: { auth: 'up', rooms: 'up', bookings: 'up', payments: 'starting' },
    });
    renderGate({ maxWaitMs: 40 });
    await waitFor(() => expect(screen.getByText('The server is not ready yet')).toBeInTheDocument());
    expect(screen.queryByText('the app')).not.toBeInTheDocument();
  });

  it('gives up honestly after the bounded wait and lets the person try again', async () => {
    vi.mocked(readiness.checkReadiness).mockResolvedValue({ state: 'unavailable', services: {} });
    renderGate({ maxWaitMs: 30 });
    await waitFor(() => expect(screen.getByText('The server is not ready yet')).toBeInTheDocument());
    expect(screen.getByText(/Nothing is sent automatically/)).toBeInTheDocument();
    vi.mocked(readiness.checkReadiness).mockResolvedValue({ state: 'ready', services: UP });
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
  });

  it('does not block when the gateway has no readiness endpoint', async () => {
    vi.mocked(readiness.checkReadiness).mockResolvedValue({ state: 'unsupported', services: {} });
    renderGate();
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
  });

  it('skips the check on normal navigation after a recent ready result', () => {
    readiness.markReady();
    renderGate();
    expect(screen.getByText('the app')).toBeInTheDocument();
    expect(readiness.checkReadiness).not.toHaveBeenCalled();
  });

  it('after a failed request it only shows a banner, keeps the page, and re-checks without replaying anything', async () => {
    readiness.markReady();
    vi.mocked(readiness.checkReadiness)
      .mockResolvedValueOnce({ state: 'unavailable', services: {} })
      .mockResolvedValue({ state: 'ready', services: UP });
    renderGate();
    act(() => { readiness.reportBackendUnavailable(); });
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent(/Connection or server readiness/));
    expect(screen.getByText('the app')).toBeInTheDocument(); // page and any form in it stay mounted
    await waitFor(() => expect(screen.getByRole('status')).toHaveTextContent(/ready again/));
    expect(screen.getByRole('status')).toHaveTextContent(/nothing was sent again automatically/);
    expect(screen.getByText('the app')).toBeInTheDocument();
    act(() => { screen.getByRole('button', { name: 'Dismiss' }).click(); });
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(screen.getByText('the app')).toBeInTheDocument();
  });
  it('sends a bounded browser wake only while services are not ready, and never when already ready', async () => {
    const wakeFn = vi.fn();
    vi.mocked(readiness.checkReadiness).mockResolvedValue({ state: 'ready', services: UP });
    renderGate({ wakeFn });
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
    expect(wakeFn).not.toHaveBeenCalled();
  });

  it('wakes services once at the start while waiting, and still enters only on the gateway ready answer', async () => {
    const wakeFn = vi.fn();
    vi.mocked(readiness.checkReadiness)
      .mockResolvedValueOnce({ state: 'unavailable', services: {} })
      .mockResolvedValueOnce({ state: 'starting', services: { auth: 'up' } })
      .mockResolvedValue({ state: 'ready', services: UP });
    renderGate({ wakeFn, maxWaitMs: 5000 });
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
    expect(wakeFn).toHaveBeenCalledTimes(1);
  });

  it('never sends more than three wake rounds in one check', async () => {
    const wakeFn = vi.fn();
    vi.mocked(readiness.checkReadiness).mockResolvedValue({ state: 'starting', services: {} });
    renderGate({ wakeFn, maxWaitMs: 300 });
    await waitFor(() => expect(screen.getByText('The server is not ready yet')).toBeInTheDocument());
    expect(wakeFn.mock.calls.length).toBeLessThanOrEqual(3);
    expect(screen.queryByText('the app')).not.toBeInTheDocument();
  });
  it('cancels open wake requests when ready and when the gate is removed', async () => {
    const abort = vi.fn();
    const wakeFn = vi.fn(() => ({ sent: 5, abort }));
    vi.mocked(readiness.checkReadiness)
      .mockResolvedValueOnce({ state: 'starting', services: {} })
      .mockResolvedValue({ state: 'ready', services: UP });
    const { unmount } = renderGate({ wakeFn, maxWaitMs: 5000 });
    await waitFor(() => expect(screen.getByText('the app')).toBeInTheDocument());
    expect(abort).toHaveBeenCalled();
    unmount();
  });
});
