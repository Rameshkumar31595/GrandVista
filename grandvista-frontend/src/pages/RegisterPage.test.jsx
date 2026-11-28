import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { authApi } from '../api/endpoints';
import { renderRoute } from '../test/helpers';
import RegisterPage from './RegisterPage';

vi.mock('../api/endpoints', () => ({
  authApi: { register: vi.fn(), registrationConfig: vi.fn(), sendSignupCode: vi.fn(), verifySignupCode: vi.fn() },
}));

let submitName = 'Register';

async function fill({ name = 'Asha Rao', email = 'asha@example.com', password = 'Secret#123', confirm = 'Secret#123' } = {}) {
  await userEvent.type(screen.getByLabelText('Full name'), name);
  await userEvent.type(screen.getByLabelText('Email'), email);
  await userEvent.type(screen.getByLabelText('Password'), password);
  await userEvent.type(screen.getByLabelText('Confirm password'), confirm);
  await userEvent.click(await screen.findByRole('button', { name: submitName }));
}

describe('RegisterPage', () => {
  beforeEach(() => {
    submitName = 'Register';
    [authApi.register, authApi.registrationConfig, authApi.sendSignupCode, authApi.verifySignupCode].forEach((m) => m.mockReset());
    authApi.registrationConfig.mockResolvedValue({ emailVerificationRequired: false, emailVerificationAvailable: false });
  });

  it('registers without ever sending a role and moves on to the login page', async () => {
    authApi.register.mockResolvedValue({});
    renderRoute(<RegisterPage />, { path: '/register' });

    await fill();

    expect(authApi.register).toHaveBeenCalledWith({ name: 'Asha Rao', email: 'asha@example.com', password: 'Secret#123' });
    await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/login'));
    expect(screen.getByTestId('state')).toHaveTextContent('"registered":true');
  });

  it('catches a password mismatch before calling the server', async () => {
    renderRoute(<RegisterPage />, { path: '/register' });

    await fill({ confirm: 'Different#1' });

    expect(screen.getByText('Passwords do not match')).toBeInTheDocument();
    expect(authApi.register).not.toHaveBeenCalled();
  });

  it('shows per-field validation errors from the server', async () => {
    authApi.register.mockImplementation(() => Promise.reject(new ApiError(400, 'Request validation failed',
      { password: 'Password is too common', email: 'Email is not valid' })));
    renderRoute(<RegisterPage />, { path: '/register' });

    await fill();

    expect(await screen.findByText('Password is too common')).toBeInTheDocument();
    expect(screen.getByText('Email is not valid')).toBeInTheDocument();
  });

  it('shows the password rule beside the field while typing and blocks submit until it is valid', async () => {
    renderRoute(<RegisterPage />, { path: '/register' });

    await userEvent.type(screen.getByLabelText('Password'), 'abcdefgh');
    expect(screen.getByText('Password must contain at least one letter and one digit')).toBeInTheDocument();

    await userEvent.clear(screen.getByLabelText('Password'));
    await userEvent.type(screen.getByLabelText('Password'), 'abc1');
    expect(screen.getByText('Password must be between 8 and 72 characters')).toBeInTheDocument();

    await userEvent.type(screen.getByLabelText('Password'), 'defgh');
    expect(screen.queryByText(/Password must/)).not.toBeInTheDocument();

    await fill({ password: 'letters-only', confirm: 'letters-only' });
    expect(authApi.register).not.toHaveBeenCalled();
  });

  it('checks the name length before registering', async () => {
    renderRoute(<RegisterPage />, { path: '/register' });

    await userEvent.type(screen.getByLabelText('Full name'), 'A');
    expect(screen.getByText('Name must be between 2 and 100 characters')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Register' }));
    expect(authApi.register).not.toHaveBeenCalled();
  });

  it('reports a duplicate email', async () => {
    authApi.register.mockImplementation(() => Promise.reject(new ApiError(409, 'An account with this email already exists', {})));
    renderRoute(<RegisterPage />, { path: '/register' });

    await fill();

    expect(await screen.findByRole('alert')).toHaveTextContent('already exists');
  });

  describe('with e-mail verification switched on', () => {
    beforeEach(() => {
      submitName = 'Send verification code';
      authApi.registrationConfig.mockResolvedValue({ emailVerificationRequired: true, emailVerificationAvailable: true });
    });

    it('sends a code, verifies it, then registers with the token', async () => {
      authApi.sendSignupCode.mockResolvedValue({ resendAfterSeconds: 60, expiresInSeconds: 600 });
      authApi.verifySignupCode.mockResolvedValue({ verificationToken: 'tok-1', expiresInSeconds: 1800 });
      authApi.register.mockResolvedValue({});
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill();
      expect(authApi.sendSignupCode).toHaveBeenCalledWith('asha@example.com');
      expect(authApi.register).not.toHaveBeenCalled();
      expect(await screen.findByText(/We sent a 6-digit code to asha@example.com/)).toBeInTheDocument();

      await userEvent.type(screen.getByLabelText('Verification code'), '123456');
      await userEvent.click(screen.getByRole('button', { name: 'Verify and create account' }));

      expect(authApi.verifySignupCode).toHaveBeenCalledWith('asha@example.com', '123456');
      expect(authApi.register).toHaveBeenCalledWith(
        { name: 'Asha Rao', email: 'asha@example.com', password: 'Secret#123', verificationToken: 'tok-1' });
      await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/login'));
    });

    it('does not e-mail a code while the password or name is invalid', async () => {
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill({ password: 'nodigitshere', confirm: 'nodigitshere' });

      expect(screen.getByText('Password must contain at least one letter and one digit')).toBeInTheDocument();
      expect(authApi.sendSignupCode).not.toHaveBeenCalled();
    });

    it('returns to the details screen with the real field error if registering fails after the code, and reuses the verified token', async () => {
      authApi.sendSignupCode.mockResolvedValue({ resendAfterSeconds: 60, expiresInSeconds: 600 });
      authApi.verifySignupCode.mockResolvedValue({ verificationToken: 'tok-1', expiresInSeconds: 1800 });
      authApi.register
        .mockImplementationOnce(() => Promise.reject(new ApiError(400, 'Request validation failed', { password: 'Password is too common' })))
        .mockResolvedValueOnce({});
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill();
      await userEvent.type(await screen.findByLabelText('Verification code'), '123456');
      await userEvent.click(screen.getByRole('button', { name: 'Verify and create account' }));

      expect(await screen.findByText('Password is too common')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Send verification code' })).toBeInTheDocument();

      await userEvent.click(screen.getByRole('button', { name: 'Send verification code' }));
      await waitFor(() => expect(authApi.register).toHaveBeenCalledTimes(2));
      expect(authApi.sendSignupCode).toHaveBeenCalledTimes(1);
      expect(authApi.verifySignupCode).toHaveBeenCalledTimes(1);
      expect(authApi.register).toHaveBeenLastCalledWith(
        { name: 'Asha Rao', email: 'asha@example.com', password: 'Secret#123', verificationToken: 'tok-1' });
    });

    it('shows a wrong-code error and never registers', async () => {
      authApi.sendSignupCode.mockResolvedValue({ resendAfterSeconds: 60, expiresInSeconds: 600 });
      authApi.verifySignupCode.mockImplementation(() => Promise.reject(new ApiError(400, 'The code is wrong or has expired. Please request a new code.', {})));
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill();
      await userEvent.type(await screen.findByLabelText('Verification code'), '000000');
      await userEvent.click(screen.getByRole('button', { name: 'Verify and create account' }));

      expect(await screen.findByRole('alert')).toHaveTextContent('wrong or has expired');
      expect(authApi.register).not.toHaveBeenCalled();
    });

    it('offers resend only after the wait, and the code needs 6 digits', async () => {
      authApi.sendSignupCode.mockResolvedValue({ resendAfterSeconds: 60, expiresInSeconds: 600 });
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill();
      expect(await screen.findByRole('button', { name: /Resend code in/ })).toBeDisabled();
      expect(screen.getByRole('button', { name: 'Verify and create account' })).toBeDisabled();
    });

    it('does not offer registration while verification is required but cannot send mail', async () => {
      authApi.registrationConfig.mockResolvedValue({ emailVerificationRequired: true, emailVerificationAvailable: false });
      renderRoute(<RegisterPage />, { path: '/register' });

      expect(await screen.findByText(/Sign-up is temporarily unavailable/)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Send verification code' })).toBeDisabled();
      expect(screen.queryByRole('button', { name: 'Register' })).not.toBeInTheDocument();
      expect(authApi.register).not.toHaveBeenCalled();
    });

    it('shows the server message when the code request is rate limited', async () => {
      authApi.sendSignupCode.mockImplementation(() => Promise.reject(new ApiError(429, 'Please wait before asking for another code', {})));
      renderRoute(<RegisterPage />, { path: '/register' });

      await fill();
      expect(await screen.findByRole('alert')).toHaveTextContent('Please wait');
    });
  });
});
