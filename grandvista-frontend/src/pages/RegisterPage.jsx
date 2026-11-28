import { useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { authApi } from '../api/endpoints';
import { Alert, FieldError } from '../components/common';

// Mirrors the Auth Service rules so a bad value is caught on the first screen, before any code is e-mailed.
export const FIELD_RULES = {
  name: (v) => {
    const n = v.trim();
    return n.length < 2 || n.length > 100 ? 'Name must be between 2 and 100 characters' : null;
  },
  email: (v) => (/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(v.trim()) && v.trim().length <= 150
    ? null : 'Email must be a valid email address'),
  password: (v) => {
    if (v.length < 8 || v.length > 72) return 'Password must be between 8 and 72 characters';
    if (!/[A-Za-z]/.test(v) || !/\d/.test(v)) return 'Password must contain at least one letter and one digit';
    return null;
  },
};
const SERVER_FIELDS = ['name', 'email', 'password'];

export default function RegisterPage() {
  const navigate = useNavigate();
  const [form, setForm] = useState({ name: '', email: '', password: '', confirmPassword: '' });
  const [error, setError] = useState(null);
  const [notice, setNotice] = useState(null);
  const [fieldErrors, setFieldErrors] = useState({});
  const [submitting, setSubmitting] = useState(false);
  // What the server says about e-mail verification. Until it answers, nothing is assumed: the server enforces it anyway.
  const [config, setConfig] = useState({ loaded: false, required: false, available: false });
  const [step, setStep] = useState('details'); // 'details' | 'code'
  const [code, setCode] = useState('');
  const [verificationToken, setVerificationToken] = useState(null);
  const [verifiedEmail, setVerifiedEmail] = useState(null);
  const [resendIn, setResendIn] = useState(0);

  useEffect(() => {
    let active = true;
    authApi.registrationConfig()
      .then((c) => active && setConfig({
        loaded: true, required: !!c.emailVerificationRequired, available: !!c.emailVerificationAvailable,
      }))
      .catch(() => active && setConfig({ loaded: true, required: false, available: false }));
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (resendIn <= 0) return undefined;
    const timer = setTimeout(() => setResendIn((n) => n - 1), 1000);
    return () => clearTimeout(timer);
  }, [resendIn]);

  const verification = config.required; // the server decides; the page never offers a way around it
  const unavailable = verification && !config.available;

  const update = (field) => (e) => {
    const value = e.target.value;
    setForm({ ...form, [field]: value });
    // Show the rule message right beside the field while the user types.
    if (FIELD_RULES[field] && (value.length > 0 || fieldErrors[field])) {
      setFieldErrors((prev) => ({ ...prev, [field]: FIELD_RULES[field](value) || undefined }));
    } else if (fieldErrors[field]) {
      setFieldErrors((prev) => ({ ...prev, [field]: undefined }));
    }
  };

  const createAccount = async (token) => {
    // No role is sent: the Auth Service always creates ROLE_USER accounts.
    const body = { name: form.name, email: form.email, password: form.password };
    if (token) body.verificationToken = token;
    await authApi.register(body);
    navigate('/login', { state: { registered: true } });
  };

  const sendCode = async () => {
    const result = await authApi.sendSignupCode(form.email);
    setStep('code');
    setCode('');
    setResendIn(result?.resendAfterSeconds ?? 60);
    setNotice(`We sent a 6-digit code to ${form.email}. It expires in ${Math.round((result?.expiresInSeconds ?? 600) / 60)} minutes.`);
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

  const submitDetails = (event) => {
    event.preventDefault();
    setNotice(null);
    const problems = {};
    SERVER_FIELDS.forEach((f) => {
      const msg = FIELD_RULES[f](form[f]);
      if (msg) problems[f] = msg;
    });
    if (form.password !== form.confirmPassword) problems.confirmPassword = 'Passwords do not match';
    if (Object.keys(problems).length > 0) {
      setError(null);
      setFieldErrors(problems);
      return;
    }
    // Already verified this address and only had to fix a detail: no new code needed.
    if (verification && verificationToken && verifiedEmail === form.email) {
      run(() => createAccount(verificationToken));
      return;
    }
    run(verification ? sendCode : () => createAccount(null));
  };

  const submitCode = (event) => {
    event.preventDefault();
    setNotice(null);
    run(async () => {
      let token = verificationToken;
      if (!token) {
        const result = await authApi.verifySignupCode(form.email, code.trim());
        token = result.verificationToken;
        setVerificationToken(token);
        setVerifiedEmail(form.email);
      }
      try {
        await createAccount(token);
      } catch (err) {
        // A name, email or password problem lives on the first screen: go back there and show it, keep the verified token.
        const errs = err.validationErrors || {};
        if (SERVER_FIELDS.some((f) => errs[f])) setStep('details');
        throw err;
      }
    });
  };

  const resend = () => {
    setNotice(null);
    setVerificationToken(null);
    setVerifiedEmail(null);
    run(sendCode);
  };

  const changeEmail = () => {
    setStep('details');
    setCode('');
    setVerificationToken(null);
    setVerifiedEmail(null);
    setNotice(null);
    setError(null);
  };

  if (verification && step === 'code') {
    return (
      <div className="auth-page">
        <form className="card auth-card" onSubmit={submitCode} noValidate>
          <h1>Verify your email</h1>
          <Alert type="info">{notice}</Alert>
          <Alert>{error}</Alert>
          <label>Verification code
            <input inputMode="numeric" autoComplete="one-time-code" maxLength={6} value={code}
                   onChange={(e) => setCode(e.target.value.replace(/\D/g, ''))} required />
          </label>
          <FieldError errors={fieldErrors} name="code" />
          <button className="btn btn-primary btn-block" type="submit" disabled={submitting || code.length !== 6}>
            {submitting ? 'Verifying…' : 'Verify and create account'}
          </button>
          <p className="small center">
            <button type="button" className="link-button" onClick={resend} disabled={submitting || resendIn > 0}>
              {resendIn > 0 ? `Resend code in ${resendIn}s` : 'Resend code'}
            </button>
            {' · '}
            <button type="button" className="link-button" onClick={changeEmail}>Change email</button>
          </p>
        </form>
      </div>
    );
  }

  return (
    <div className="auth-page">
      <form className="card auth-card" onSubmit={submitDetails} noValidate>
        <h1>Create your account</h1>
        <p className="muted">Book rooms at any GrandVista property.</p>
        {unavailable && (
          <Alert>Sign-up is temporarily unavailable because we cannot send verification emails right now. Please try again later.</Alert>
        )}
        <Alert>{error}</Alert>

        <label>Full name<input value={form.name} onChange={update('name')} required /></label>
        <FieldError errors={fieldErrors} name="name" />
        <label>Email<input type="email" autoComplete="username" value={form.email} onChange={update('email')} required /></label>
        <FieldError errors={fieldErrors} name="email" />
        <label>Password<input type="password" autoComplete="new-password" value={form.password} onChange={update('password')} required /></label>
        <small className="hint">At least 8 characters, including a letter and a digit.</small>
        <FieldError errors={fieldErrors} name="password" />
        <label>Confirm password<input type="password" autoComplete="new-password" value={form.confirmPassword} onChange={update('confirmPassword')} required /></label>
        <FieldError errors={fieldErrors} name="confirmPassword" />

        <button className="btn btn-primary btn-block" type="submit" disabled={submitting || !config.loaded || unavailable}>
          {verification
            ? (submitting ? 'Sending code…' : 'Send verification code')
            : (submitting ? 'Creating account…' : 'Register')}
        </button>
        {verification && <p className="small center muted">We will email you a code to confirm your address.</p>}
        <p className="small center">Already registered? <Link to="/login">Sign in</Link></p>
      </form>
    </div>
  );
}
