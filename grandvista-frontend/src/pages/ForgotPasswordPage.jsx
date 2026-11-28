import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { authApi } from '../api/endpoints';
import { Alert, FieldError } from '../components/common';
import PasswordInput from '../components/PasswordInput';

// Same rules as sign-up and as the server (so the server never has to be the first to say no).
export function passwordProblem(value) {
  if (!value) return 'Password is required';
  if (value.length < 8 || value.length > 72) return 'Password must be between 8 and 72 characters';
  if (!/[A-Za-z]/.test(value) || !/\d/.test(value)) return 'Password must contain at least one letter and one digit';
  return null;
}

/**
 * Forgot password in two steps: 1) enter the email, a 6-digit code is e-mailed; 2) enter the code and a new password.
 * The server answers step 1 the same way whether or not the address has an account, so this page says
 * "if an account exists" and never confirms it.
 */
export default function ForgotPasswordPage() {
  const navigate = useNavigate();
  const [step, setStep] = useState('email');
  const [email, setEmail] = useState('');
  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState(null);
  const [notice, setNotice] = useState(null);
  const [fieldErrors, setFieldErrors] = useState({});
  const [submitting, setSubmitting] = useState(false);
  const [resendIn, setResendIn] = useState(0);

  useEffect(() => {
    if (resendIn <= 0) return undefined;
    const timer = setTimeout(() => setResendIn((s) => s - 1), 1000);
    return () => clearTimeout(timer);
  }, [resendIn]);

  const sendCode = async () => {
    const result = await authApi.forgotPassword(email.trim());
    setStep('reset');
    setCode('');
    setResendIn(result?.resendAfterSeconds ?? 60);
    setNotice(`If an account exists for ${email.trim()}, we sent a 6-digit code to it. `
      + `It expires in ${Math.round((result?.expiresInSeconds ?? 600) / 60)} minutes.`);
  };

  const run = async (action) => {
    setError(null);
    setFieldErrors({});
    setSubmitting(true);
    try {
      await action();
    } catch (err) {
      setError(err.message);
      setFieldErrors(err.validationErrors || {});
    } finally {
      setSubmitting(false);
    }
  };

  const submitEmail = (event) => {
    event.preventDefault();
    setNotice(null);
    run(sendCode);
  };

  const resend = () => {
    setNotice(null);
    run(sendCode);
  };

  const submitReset = (event) => {
    event.preventDefault();
    setNotice(null);
    const problems = {};
    if (!/^\d{6}$/.test(code.trim())) problems.code = 'Enter the 6-digit code from the email';
    const passwordError = passwordProblem(password);
    if (passwordError) problems.newPassword = passwordError;
    if (password !== confirm) problems.confirmPassword = 'Passwords do not match';
    if (Object.keys(problems).length > 0) {
      setError(null);
      setFieldErrors(problems);
      return;
    }
    run(async () => {
      await authApi.resetPassword(email.trim(), code.trim(), password);
      navigate('/login', { replace: true, state: { passwordReset: true } });
    });
  };

  return (
    <div className="auth-page">
      <div className="card auth-card">
        <h1>Reset your password</h1>
        {step === 'email' ? (
          <p className="muted">Enter the email you signed up with. We will send you a 6-digit code.</p>
        ) : (
          <p className="muted">Enter the code from the email and choose a new password.</p>
        )}
        <Alert type="info">{notice}</Alert>
        <Alert>{error}</Alert>

        {step === 'email' ? (
          <form className="auth-form" onSubmit={submitEmail}>
            <label>
              Email
              <input type="email" autoComplete="username" value={email}
                onChange={(e) => setEmail(e.target.value)} required />
            </label>
            <FieldError errors={fieldErrors} name="email" />
            <button className="btn btn-primary btn-block" type="submit" disabled={submitting || !email.trim()}>
              {submitting ? 'Sending…' : 'Send reset code'}
            </button>
            <p className="small center"><Link to="/login">Back to sign in</Link></p>
          </form>
        ) : (
          <form className="auth-form" onSubmit={submitReset}>
            <label>
              Email
              <input type="email" value={email} readOnly />
            </label>
            <label>
              6-digit code
              <input type="text" inputMode="numeric" autoComplete="one-time-code" maxLength={6} value={code}
                onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))} required />
            </label>
            <FieldError errors={fieldErrors} name="code" />
            <label>
              New password
              <PasswordInput autoComplete="new-password" value={password}
                onChange={(e) => setPassword(e.target.value)} required />
            </label>
            <small className="hint">At least 8 characters, including a letter and a digit.</small>
            <FieldError errors={fieldErrors} name="newPassword" />
            <label>
              Confirm new password
              <PasswordInput autoComplete="new-password" value={confirm}
                onChange={(e) => setConfirm(e.target.value)} required />
            </label>
            <FieldError errors={fieldErrors} name="confirmPassword" />
            <button className="btn btn-primary btn-block" type="submit" disabled={submitting}>
              {submitting ? 'Saving…' : 'Set new password'}
            </button>
            <button className="btn btn-outline btn-block" type="button" onClick={resend}
              disabled={submitting || resendIn > 0}>
              {resendIn > 0 ? `Send a new code in ${resendIn}s` : 'Send a new code'}
            </button>
            <p className="small center">
              <button type="button" className="link-button" onClick={() => { setStep('email'); setNotice(null); setError(null); }}>
                Use a different email
              </button>
              {' · '}<Link to="/login">Back to sign in</Link>
            </p>
          </form>
        )}
      </div>
    </div>
  );
}
