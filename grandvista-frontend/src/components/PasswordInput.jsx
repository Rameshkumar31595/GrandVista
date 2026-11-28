import { useState } from 'react';

/**
 * Password box with a Show / Hide button. Goes inside a <label>, exactly like the plain input it replaces.
 * The button carries only an aria-label (no text), so the label's accessible name stays e.g. "Password".
 */
export default function PasswordInput({ autoComplete = 'current-password', ...inputProps }) {
  const [visible, setVisible] = useState(false);
  return (
    <span className="password-field">
      <input {...inputProps} type={visible ? 'text' : 'password'} autoComplete={autoComplete} />
      <button type="button" className="password-toggle" aria-pressed={visible}
        aria-label={visible ? 'Hide password' : 'Show password'} onClick={() => setVisible((v) => !v)}>
        <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true" focusable="false" fill="none"
          stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
          <path d="M1 12s4-7 11-7 11 7 11 7-4 7-11 7S1 12 1 12z" />
          <circle cx="12" cy="12" r="3" />
          {visible && <path d="M3 3l18 18" />}
        </svg>
      </button>
    </span>
  );
}
