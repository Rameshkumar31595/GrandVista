import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/client';
import { authApi } from '../api/endpoints';
import { renderRoute } from '../test/helpers';
import ForgotPasswordPage, { passwordProblem } from './ForgotPasswordPage';

vi.mock('../api/endpoints', () => ({ authApi: { forgotPassword: vi.fn(), resetPassword: vi.fn() } }));

const sent = { message: 'If an account exists for this email, a reset code has been sent', expiresInSeconds: 600, resendAfterSeconds: 60 };

async function requestCode(email = 'asha@example.com') {
  await userEvent.type(screen.getByLabelText('Email'), email);
  await userEvent.click(screen.getByRole('button', { name: 'Send reset code' }));
}

async function fillReset({ code = '123456', password = 'NewPass456', confirm = password } = {}) {
  if (code) await userEvent.type(screen.getByLabelText('6-digit code'), code);
  await userEvent.type(screen.getByLabelText('New password'), password);
  await userEvent.type(screen.getByLabelText('Confirm new password'), confirm);
}

describe('ForgotPasswordPage', () => {
  beforeEach(() => {
    authApi.forgotPassword.mockReset();
    authApi.resetPassword.mockReset();
  });

  it('asks for the email first and never says whether the account exists', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    expect(screen.queryByLabelText('New password')).not.toBeInTheDocument();

    await requestCode();

    expect(authApi.forgotPassword).toHaveBeenCalledWith('asha@example.com');
    expect(await screen.findByText(/If an account exists for asha@example.com/)).toBeInTheDocument();
    expect(screen.getByLabelText('New password')).toBeInTheDocument();
  });

  it('shows the server error when the reset email is unavailable and stays on step 1', async () => {
    authApi.forgotPassword.mockRejectedValue(new ApiError(503, 'Password reset is temporarily unavailable'));
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    expect(await screen.findByRole('alert')).toHaveTextContent('temporarily unavailable');
    expect(screen.queryByLabelText('New password')).not.toBeInTheDocument();
  });

  it('checks code and password locally before calling the server', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    await screen.findByLabelText('New password');

    await fillReset({ code: '12', password: 'short', confirm: 'different' });
    await userEvent.click(screen.getByRole('button', { name: 'Set new password' }));

    expect(screen.getByText('Enter the 6-digit code from the email')).toBeInTheDocument();
    expect(screen.getByText('Password must be between 8 and 72 characters')).toBeInTheDocument();
    expect(screen.getByText('Passwords do not match')).toBeInTheDocument();
    expect(authApi.resetPassword).not.toHaveBeenCalled();
  });

  it('sets the new password and sends the person to login with a success message', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    authApi.resetPassword.mockResolvedValue({ message: 'ok' });
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    await screen.findByLabelText('New password');

    await fillReset();
    await userEvent.click(screen.getByRole('button', { name: 'Set new password' }));

    expect(authApi.resetPassword).toHaveBeenCalledWith('asha@example.com', '123456', 'NewPass456');
    await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/login'));
    expect(screen.getByTestId('state')).toHaveTextContent('"passwordReset":true');
  });

  it('shows a wrong or expired code and stays on the page', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    authApi.resetPassword.mockRejectedValue(new ApiError(400, 'The code is wrong or has expired. Please request a new code.'));
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    await screen.findByLabelText('New password');
    await fillReset();
    await userEvent.click(screen.getByRole('button', { name: 'Set new password' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('wrong or has expired');
    expect(screen.getByLabelText('New password')).toBeInTheDocument();
  });

  it('the new password boxes have a show/hide button and the resend button waits for the cooldown', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    await screen.findByLabelText('New password');
    expect(screen.getAllByRole('button', { name: 'Show password' })).toHaveLength(2);
    expect(screen.getByRole('button', { name: /Send a new code in \d+s/ })).toBeDisabled();
  });

  it('only digits are accepted in the code box', async () => {
    authApi.forgotPassword.mockResolvedValue(sent);
    renderRoute(<ForgotPasswordPage />, { path: '/forgot-password' });
    await requestCode();
    await screen.findByLabelText('New password');
    await userEvent.type(screen.getByLabelText('6-digit code'), '1a2b3');
    expect(screen.getByLabelText('6-digit code')).toHaveValue('123');
  });
});

describe('passwordProblem', () => {
  it('mirrors the server rules', () => {
    expect(passwordProblem('')).toBe('Password is required');
    expect(passwordProblem('abc1')).toMatch(/between 8 and 72/);
    expect(passwordProblem('a'.repeat(73))).toMatch(/between 8 and 72/);
    expect(passwordProblem('abcdefgh')).toMatch(/letter and one digit/);
    expect(passwordProblem('12345678')).toMatch(/letter and one digit/);
    expect(passwordProblem('abcd1234')).toBeNull();
  });
});
