import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import axe from 'axe-core';
import App from './App';

/**
 * Candidate portal tests, against a fake server (fetch is replaced).
 * Accessibility: axe-core checks WCAG 2.1 A/AA + best practices on the rendered page. jsdom cannot
 * compute colours, so contrast is checked in a real browser instead (docs/accessibility.md).
 */
const CANDIDATE = { id: 2, fullName: 'Anika Rao', email: 'anika@example.com', role: 'CANDIDATE' };
const page = (items) => ({ items, page: 0, size: 10, totalItems: items.length, totalPages: items.length ? 1 : 0 });
const job = (id, title) => ({ id, title, description: `${title} role`, requiredSkills: ['Java', 'Docker'], status: 'OPEN' });
const JOBS = page([job(1, 'Backend Engineer'), job(2, 'Frontend Engineer')]);

/** A fake server: path -> [status, body]. Records every request. */
function fakeServer(routes) {
  const calls = [];
  vi.stubGlobal('fetch', vi.fn(async (url, options = {}) => {
    const path = url.replace(/^.*\/api/, '');
    calls.push({ path, method: options.method || 'GET', headers: options.headers || {}, body: options.body });
    const [status, body] = routes[path] ?? [404, { error: 'not found' }];
    return { ok: status < 400, status, json: async () => body };
  }));
  return calls;
}

async function axeViolations() {
  const result = await axe.run(document, {
    runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice'] },
    rules: { 'color-contrast': { enabled: false } }, // needs a real browser
  });
  return result.violations.map((v) => `${v.id}: ${v.help} (${v.nodes.map((n) => n.target.join(' ')).join(', ')})`);
}

// The same document setup as index.html (the real page has both; jsdom starts without them).
beforeEach(() => {
  document.documentElement.lang = 'en';
  document.title = 'Smart ATS — Candidate Career Portal';
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const loggedOut = { '/auth/me': [401, { error: 'Please log in.' }], '/jobs?page=0&size=10': [200, JOBS] };
const loggedIn = {
  '/auth/me': [200, CANDIDATE],
  '/jobs?page=0&size=10': [200, JOBS],
  '/applications/mine?page=0&size=10': [200, page([])],
};

describe('Candidate portal', () => {
  it('says it is loading, never "no open positions", until the jobs arrive', async () => {
    fakeServer(loggedOut);
    render(<App />);
    expect(screen.getByRole('status').textContent).toContain('Loading open positions');
    expect(screen.queryByText(/No open positions/)).toBeNull();
    expect(await screen.findByRole('heading', { name: 'Open Positions (2)' })).toBeTruthy();
    expect(screen.queryByText(/Loading open positions/)).toBeNull();
  });

  it('shows the open jobs and the login form to a visitor', async () => {
    fakeServer(loggedOut);
    render(<App />);
    expect(await screen.findByRole('button', { name: 'Backend Engineer' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Log in to apply' })).toBeTruthy();
  });

  it('the logged-out page breaks no axe rule, and has one main landmark', async () => {
    fakeServer(loggedOut);
    render(<App />);
    await screen.findByRole('button', { name: 'Backend Engineer' });
    expect(document.querySelectorAll('main')).toHaveLength(1);
    expect(await axeViolations()).toEqual([]);
  });

  it('the header links to the recruiter dashboard in a new tab', async () => {
    fakeServer(loggedOut);
    render(<App />);
    const link = await screen.findByRole('link', { name: /Recruiter login/ });
    expect(link.getAttribute('href')).toBe('http://localhost:4200');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
  });

  it('the sign-up form breaks no axe rule, and every field has a label', async () => {
    fakeServer(loggedOut);
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: 'Create an account' }));
    expect(screen.getByLabelText('Full name')).toBeTruthy();
    expect(screen.getByLabelText('Email')).toBeTruthy();
    const password = screen.getByLabelText('Password'); // the name is just "Password"...
    expect(document.getElementById(password.getAttribute('aria-describedby')).textContent)
      .toBe('At least 10 characters.'); // ...and the rule is its description
    expect(await axeViolations()).toEqual([]);
  });

  it('a job can be chosen with the keyboard alone (Tab, then Enter)', async () => {
    fakeServer(loggedIn);
    render(<App />);
    // The first job is pre-selected after login; choose the second one by keyboard.
    const frontend = await screen.findByRole('button', { name: 'Frontend Engineer' });
    expect(frontend.getAttribute('aria-pressed')).toBe('false');

    const user = userEvent.setup();
    let tabs = 0;
    while (document.activeElement !== frontend && tabs < 10) {
      await user.tab();
      tabs++;
    }
    expect(document.activeElement).toBe(frontend);
    await user.keyboard('{Enter}');

    expect(frontend.getAttribute('aria-pressed')).toBe('true');
    expect(screen.getByRole('button', { name: 'Backend Engineer' }).getAttribute('aria-pressed')).toBe('false');
    expect(await axeViolations()).toEqual([]); // the apply form that appears is accessible too
  });

  it('a failed login is announced to screen readers', async () => {
    fakeServer({ ...loggedOut, '/auth/login': [401, { error: 'Wrong email or password.' }] });
    render(<App />);
    const form = (await screen.findByRole('heading', { name: 'Log in to apply' })).closest('section');
    await userEvent.type(within(form).getByLabelText('Email'), 'a@example.com');
    await userEvent.type(within(form).getByLabelText('Password'), 'wrong-password');
    await userEvent.click(within(form).getByRole('button', { name: 'Log in' }));
    expect((await screen.findByRole('alert')).textContent).toContain('Wrong email or password.');
  });

  it('sends the CSRF header on changes, not on reads', async () => {
    const calls = fakeServer({ ...loggedOut, '/auth/login': [401, { error: 'x' }] });
    render(<App />);
    const form = (await screen.findByRole('heading', { name: 'Log in to apply' })).closest('section');
    await userEvent.type(within(form).getByLabelText('Email'), 'a@example.com');
    await userEvent.type(within(form).getByLabelText('Password'), 'pw');
    await userEvent.click(within(form).getByRole('button', { name: 'Log in' }));
    await screen.findByRole('alert');
    const login = calls.find((c) => c.path === '/auth/login');
    expect(login.method).toBe('POST');
    expect(login.headers['X-Requested-With']).toBe('XMLHttpRequest');
    expect(calls.filter((c) => c.method === 'GET').every((c) => !c.headers['X-Requested-With'])).toBe(true);
    // Every call names the portal, so the server uses the candidate login, never a recruiter's.
    expect(calls.every((c) => c.headers['X-ATS-App'] === 'candidate')).toBe(true);
  });
  it('a wrong password deletes nothing, and the error is announced', async () => {
    fakeServer({ ...loggedIn, '/auth/delete-account': [401, { error: 'Invalid email or password.' }] });
    render(<App />);
    const zone = (await screen.findByRole('heading', { name: 'Delete my account' })).closest('section');
    await userEvent.click(within(zone).getByRole('button', { name: 'Delete my account…' }));
    // The password field gets the focus, and it is described by the warning.
    const field = within(zone).getByLabelText('Enter your password to confirm');
    expect(document.activeElement).toBe(field);
    expect(field.getAttribute('aria-describedby')).toBeTruthy();
    expect(await axeViolations()).toEqual([]);

    await userEvent.type(field, 'not-my-password');
    await userEvent.click(within(zone).getByRole('button', { name: 'Permanently delete my account' }));
    expect((await within(zone).findByRole('alert')).textContent).toContain('Invalid email or password.');
    expect(screen.getByRole('button', { name: 'Log out' })).toBeTruthy(); // still logged in
  });

  it('deleting the account sends the password and returns to the logged-out page', async () => {
    const calls = fakeServer({ ...loggedIn, '/auth/delete-account': [204, null] });
    render(<App />);
    const zone = (await screen.findByRole('heading', { name: 'Delete my account' })).closest('section');
    await userEvent.click(within(zone).getByRole('button', { name: 'Delete my account…' }));
    await userEvent.type(within(zone).getByLabelText('Enter your password to confirm'), 'test-only-password');
    await userEvent.click(within(zone).getByRole('button', { name: 'Permanently delete my account' }));

    expect((await screen.findByRole('status')).textContent).toContain('Your account and all your data have been deleted.');
    expect(screen.getByRole('heading', { name: 'Log in to apply' })).toBeTruthy();
    const call = calls.find((c) => c.path === '/auth/delete-account');
    expect(call.method).toBe('POST');
    expect(call.headers['X-Requested-With']).toBe('XMLHttpRequest');
    expect(JSON.parse(call.body)).toEqual({ password: 'test-only-password' });
  });
  it('sign-up refuses two different passwords and sends nothing', async () => {
    const calls = fakeServer(loggedOut);
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: 'Create an account' }));
    await userEvent.type(screen.getByLabelText('Full name'), 'Anika Rao');
    await userEvent.type(screen.getByLabelText('Email'), 'anika@example.com');
    await userEvent.type(screen.getByLabelText('Password'), 'first-password-1');
    await userEvent.type(screen.getByLabelText('Confirm password'), 'first-pasword-1'); // a typo
    await userEvent.click(screen.getByRole('button', { name: 'Create account' }));

    expect((await screen.findByRole('alert')).textContent).toContain('The two passwords do not match');
    expect(calls.some((c) => c.path === '/auth/register')).toBe(false);
  });

  it('sign-up with matching passwords creates the account', async () => {
    const calls = fakeServer({ ...loggedOut, '/auth/register': [201, CANDIDATE],
      '/applications/mine?page=0&size=10': [200, page([])] });
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: 'Create an account' }));
    await userEvent.type(screen.getByLabelText('Full name'), 'Anika Rao');
    await userEvent.type(screen.getByLabelText('Email'), 'anika@example.com');
    await userEvent.type(screen.getByLabelText('Password'), 'same-password-1');
    await userEvent.type(screen.getByLabelText('Confirm password'), 'same-password-1');
    await userEvent.click(screen.getByRole('button', { name: 'Create account' }));

    await screen.findByRole('button', { name: 'Log out' });
    const register = calls.find((c) => c.path === '/auth/register');
    expect(JSON.parse(register.body)).toEqual({ fullName: 'Anika Rao', email: 'anika@example.com', password: 'same-password-1' });
  });

  it('"Forgot your password?" asks for the email and shows the server\'s neutral answer', async () => {
    const answer = 'If an account exists for that email, we have sent a link to reset the password. It works once, for 30 minutes.';
    const calls = fakeServer({ ...loggedOut, '/auth/forgot-password': [202, { message: answer }] });
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: 'Forgot your password?' }));
    expect(screen.getByRole('heading', { name: 'Reset your password' })).toBeTruthy();
    expect(screen.queryByLabelText('Password')).toBeNull();
    await userEvent.type(screen.getByLabelText('Email'), 'anika@example.com');
    await userEvent.click(screen.getByRole('button', { name: 'Send reset link' }));
    expect(await screen.findByText(answer)).toBeTruthy();
    expect(JSON.parse(calls.find((c) => c.path === '/auth/forgot-password').body)).toEqual({ email: 'anika@example.com' });
    expect(await axeViolations()).toEqual([]);
  });

  it('a reset link opens "Choose a new password", hides the secret from the address bar, then goes to login', async () => {
    window.history.replaceState(null, '', '/#reset=abc_DEF-123');
    const calls = fakeServer({ ...loggedOut, '/auth/reset-password': [204, null] });
    render(<App />);
    expect(await screen.findByRole('heading', { name: 'Choose a new password' })).toBeTruthy();
    expect(window.location.hash).toBe('');
    await userEvent.type(screen.getByLabelText('New password'), 'new-password-1');
    await userEvent.type(screen.getByLabelText('Confirm password'), 'new-password-1');
    await userEvent.click(screen.getByRole('button', { name: 'Set new password' }));
    expect(await screen.findByText('Your password has been changed. Log in with the new one.')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Log in to apply' })).toBeTruthy();
    expect(JSON.parse(calls.find((c) => c.path === '/auth/reset-password').body))
      .toEqual({ token: 'abc_DEF-123', password: 'new-password-1' });
  });

  it('a reset link pasted into the already open portal switches to "Choose a new password"', async () => {
    fakeServer(loggedOut);
    render(<App />);
    await screen.findByRole('heading', { name: 'Log in to apply' });
    window.history.replaceState(null, '', '/#reset=pasted123');
    window.dispatchEvent(new HashChangeEvent('hashchange'));
    expect(await screen.findByRole('heading', { name: 'Choose a new password' })).toBeTruthy();
    expect(window.location.hash).toBe('');
  });

  it('a reset link shows "Choose a new password" even to a candidate who is logged in', async () => {
    window.history.replaceState(null, '', '/#reset=mine123');
    const calls = fakeServer(loggedIn);
    render(<App />);
    expect(await screen.findByRole('heading', { name: 'Choose a new password' })).toBeTruthy();
    expect(calls.some((c) => c.path === '/auth/me')).toBe(false);
  });

  it('a used or expired reset link shows the server\'s message', async () => {
    window.history.replaceState(null, '', '/#reset=old');
    fakeServer({ ...loggedOut, '/auth/reset-password': [400, { error: 'This reset link is invalid, already used or expired. Please ask for a new one.' }] });
    render(<App />);
    await userEvent.type(await screen.findByLabelText('New password'), 'new-password-1');
    await userEvent.type(screen.getByLabelText('Confirm password'), 'new-password-1');
    await userEvent.click(screen.getByRole('button', { name: 'Set new password' }));
    expect((await screen.findByRole('alert')).textContent).toContain('already used or expired');
  });

  it('"Show password" reveals what was typed, in both password fields, and hides it again', async () => {
    fakeServer(loggedOut);
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: 'Create an account' }));
    const password = screen.getByLabelText('Password');
    const confirm = screen.getByLabelText('Confirm password');
    expect(password.getAttribute('type')).toBe('password');

    const show = screen.getByRole('checkbox', { name: 'Show password' });
    await userEvent.click(show);
    expect(password.getAttribute('type')).toBe('text');
    expect(confirm.getAttribute('type')).toBe('text');
    expect(await axeViolations()).toEqual([]);

    await userEvent.click(show);
    expect(password.getAttribute('type')).toBe('password');
  });
});
