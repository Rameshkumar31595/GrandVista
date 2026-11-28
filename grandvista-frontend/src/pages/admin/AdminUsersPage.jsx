import { useCallback, useEffect, useRef, useState } from 'react';
import { authApi } from '../../api/endpoints';
import { Alert, Loading, formatDateTime } from '../../components/common';
import { useAuth } from '../../context/AuthContext';

/** The only way to create additional administrators: an existing admin promotes a registered user. */
export default function AdminUsersPage() {
  const { user: currentUser } = useAuth();
  const [users, setUsers] = useState(null);
  const [error, setError] = useState(null);
  const [message, setMessage] = useState(null);
  const [deleting, setDeleting] = useState(null); // the account whose delete panel is open
  const [typedEmail, setTypedEmail] = useState('');
  const [busy, setBusy] = useState(false);
  const panelRef = useRef(null);

  const load = useCallback(() => authApi.listUsers().then(setUsers).catch((err) => setError(err.message)), []);
  useEffect(() => { load(); }, [load]);

  // The panel renders above the table; bring it into view (and focus the input) when a Delete is clicked on a lower row.
  useEffect(() => {
    if (!deleting || !panelRef.current) return;
    panelRef.current.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
    panelRef.current.querySelector('input')?.focus({ preventScroll: true });
  }, [deleting]);

  const changeRole = async (target, role) => {
    if (!window.confirm(`Change ${target.email} to ${role}?`)) return;
    setError(null);
    try {
      await authApi.changeRole(target.id, role);
      setMessage(`${target.email} is now ${role}.`);
      load();
    } catch (err) {
      setError(err.message);
    }
  };

  const openDelete = (account) => {
    setError(null);
    setMessage(null);
    setTypedEmail('');
    setDeleting(account);
  };

  const confirmDelete = async () => {
    setBusy(true);
    setError(null);
    try {
      const result = await authApi.deleteUser(deleting.id);
      setMessage(`${deleting.email} was permanently deleted.${result?.emailNotified ? ' An account-deleted email was sent.' : ' The account-deleted email could not be sent.'}`);
      setDeleting(null);
    } catch (err) {
      // 409 (open bookings) and 503 (deletion pending, try again) carry a clear server message.
      setError(err.message);
      setDeleting(null);
    } finally {
      setBusy(false);
    }
    load();
  };

  if (!users) return <div className="container section">{error ? <Alert>{error}</Alert> : <Loading />}</div>;

  return (
    <div className="container section">
      <h1>Users</h1>
      <p className="muted">Public registration always creates ROLE_USER. Administrators can promote or demote accounts here.</p>
      <Alert type="success" onClose={() => setMessage(null)}>{message}</Alert>
      <Alert>{error}</Alert>
      {deleting && (
        <div ref={panelRef} className="card" role="group" aria-label="Delete user" style={{ padding: '1rem', marginBottom: '1rem' }}>
          <p>
            Permanently delete <strong>{deleting.email}</strong>? This removes the sign-in account and frees the email.
            It cannot be undone. Deletion is refused while the user has an active or upcoming booking.
          </p>
          <label htmlFor="confirm-email">Type the user's email to confirm</label>
          <input id="confirm-email" value={typedEmail} autoComplete="off" onChange={(e) => setTypedEmail(e.target.value)} />
          <div style={{ marginTop: '0.75rem', display: 'flex', gap: '0.5rem' }}>
            <button className="btn btn-danger btn-sm" type="button" disabled={busy || typedEmail.trim().toLowerCase() !== deleting.email.toLowerCase()} onClick={confirmDelete}>
              Delete permanently
            </button>
            <button className="btn btn-outline btn-sm" type="button" disabled={busy} onClick={() => setDeleting(null)}>Cancel</button>
          </div>
        </div>
      )}
      <div className="table-wrap card">
        <table className="table">
          <thead><tr><th>#</th><th>Name</th><th>Email</th><th>Role</th><th>Registered</th><th /></tr></thead>
          <tbody>
            {users.map((account) => (
              <tr key={account.id}>
                <td>{account.id}</td><td>{account.name}</td><td>{account.email}</td>
                <td><span className={`role-chip ${account.role === 'ROLE_ADMIN' ? 'admin' : ''}`}>{account.role}</span></td>
                <td>{formatDateTime(account.createdAt)}</td>
                <td>
                  {account.deletedAt && <span className="role-chip" title="Locked out, deletion not finished">Deletion pending</span>}
                  {account.email !== currentUser.email && account.role === 'ROLE_USER' && !account.deletedAt && (
                    <button className="btn btn-outline btn-sm" type="button" onClick={() => changeRole(account, 'ROLE_ADMIN')}>Make admin</button>
                  )}
                  {account.email !== currentUser.email && account.role === 'ROLE_ADMIN' && (
                    <button className="btn btn-outline btn-sm" type="button" onClick={() => changeRole(account, 'ROLE_USER')}>Make user</button>
                  )}
                  {account.email !== currentUser.email && account.role === 'ROLE_USER' && (
                    <button className="btn btn-outline btn-sm" type="button" onClick={() => openDelete(account)}>
                      {account.deletedAt ? 'Finish deleting' : 'Delete'}
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
