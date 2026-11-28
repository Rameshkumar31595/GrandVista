import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { authApi } from '../../api/endpoints';
import { renderRoute } from '../../test/helpers';
import AdminUsersPage from './AdminUsersPage';

vi.mock('../../api/endpoints', () => ({ authApi: { listUsers: vi.fn(), changeRole: vi.fn(), deleteUser: vi.fn() } }));
vi.mock('../../context/AuthContext', () => ({ useAuth: () => ({ user: { email: 'admin@x.com' } }) }));

const users = [
  { id: 1, name: 'Admin', email: 'admin@x.com', role: 'ROLE_ADMIN', createdAt: '2026-01-01T00:00:00Z', deletedAt: null },
  { id: 2, name: 'Other Admin', email: 'boss@x.com', role: 'ROLE_ADMIN', createdAt: '2026-01-01T00:00:00Z', deletedAt: null },
  { id: 3, name: 'Guest', email: 'guest@x.com', role: 'ROLE_USER', createdAt: '2026-01-01T00:00:00Z', deletedAt: null },
  { id: 4, name: 'Stuck', email: 'stuck@x.com', role: 'ROLE_USER', createdAt: '2026-01-01T00:00:00Z', deletedAt: '2026-02-01T00:00:00Z' },
];
const open = () => renderRoute(<AdminUsersPage />, { path: '/admin/users' });
const row = (id) => screen.getAllByRole('row').find((r) => r.querySelector('td')?.textContent === String(id));

describe('AdminUsersPage delete', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    authApi.listUsers.mockResolvedValue(users);
  });

  it('offers Delete only for regular users, never for admins or yourself', async () => {
    open();
    await screen.findByText('guest@x.com');
    expect(within(row(3)).getByRole('button', { name: 'Delete' })).toBeInTheDocument();
    expect(within(row(1)).queryByRole('button', { name: /delete/i })).toBeNull();
    expect(within(row(2)).queryByRole('button', { name: /delete/i })).toBeNull();
  });

  it('keeps the permanent delete disabled until the exact email is typed', async () => {
    open();
    await screen.findByText('guest@x.com');
    await userEvent.click(within(row(3)).getByRole('button', { name: 'Delete' }));
    const confirm = screen.getByRole('button', { name: 'Delete permanently' });
    expect(confirm).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'wrong@x.com');
    expect(confirm).toBeDisabled();
    await userEvent.clear(screen.getByLabelText(/Type the user's email/));
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'guest@x.com');
    expect(confirm).toBeEnabled();
    expect(authApi.deleteUser).not.toHaveBeenCalled();
  });

  it('scrolls the confirmation panel into view and focuses its input when Delete is clicked', async () => {
    const scroll = vi.fn();
    window.HTMLElement.prototype.scrollIntoView = scroll;
    open();
    await screen.findByText('guest@x.com');
    await userEvent.click(within(row(3)).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(scroll).toHaveBeenCalled());
    expect(screen.getByLabelText(/Type the user's email/)).toHaveFocus();
    delete window.HTMLElement.prototype.scrollIntoView;
  });

  it('deletes after confirmation and reloads the list', async () => {
    authApi.deleteUser.mockResolvedValue({ deleted: true, emailNotified: true });
    open();
    await screen.findByText('guest@x.com');
    await userEvent.click(within(row(3)).getByRole('button', { name: 'Delete' }));
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'guest@x.com');
    await userEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
    await waitFor(() => expect(authApi.deleteUser).toHaveBeenCalledWith(3));
    expect(await screen.findByText('guest@x.com was permanently deleted. An account-deleted email was sent.')).toBeInTheDocument();
    expect(authApi.listUsers).toHaveBeenCalledTimes(2);
  });

  it('says so when the notice email could not be sent', async () => {
    authApi.deleteUser.mockResolvedValue({ deleted: true, emailNotified: false });
    open();
    await screen.findByText('guest@x.com');
    await userEvent.click(within(row(3)).getByRole('button', { name: 'Delete' }));
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'guest@x.com');
    await userEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
    expect(await screen.findByText(/email could not be sent/)).toBeInTheDocument();
  });

  it('shows the server reason when deletion is refused', async () => {
    authApi.deleteUser.mockRejectedValue(new Error('This user has 1 active or upcoming booking(s).'));
    open();
    await screen.findByText('guest@x.com');
    await userEvent.click(within(row(3)).getByRole('button', { name: 'Delete' }));
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'guest@x.com');
    await userEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('active or upcoming booking');
  });

  it('shows a pending deletion and lets the admin finish it', async () => {
    authApi.deleteUser.mockResolvedValue(null);
    open();
    await screen.findByText('stuck@x.com');
    expect(within(row(4)).getByText('Deletion pending')).toBeInTheDocument();
    expect(within(row(4)).queryByRole('button', { name: 'Make admin' })).toBeNull();
    await userEvent.click(within(row(4)).getByRole('button', { name: 'Finish deleting' }));
    await userEvent.type(screen.getByLabelText(/Type the user's email/), 'stuck@x.com');
    await userEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
    await waitFor(() => expect(authApi.deleteUser).toHaveBeenCalledWith(4));
  });
});
