import { useEffect, useId, useState } from 'react';
import { api } from './api';

// Same limits as the server (RegistrationRules.java). The server checks again: this is only
// so the user sees the problem before sending.
const MIN_PASSWORD = 10;

/**
 * The secret from a password reset link (http://.../#reset=SECRET), or ''.
 * It sits in the #fragment because browsers never send that part to any server, so it does not
 * end up in web server logs.
 */
function readResetToken() {
  const match = /^#reset=([A-Za-z0-9_-]+)$/.exec(window.location.hash);
  return match ? match[1] : '';
}

const TITLES = {
  login: 'Log in to apply',
  register: 'Create a candidate account',
  forgot: 'Reset your password',
  reset: 'Choose a new password',
};

/** Log in, create a candidate account, or reset a forgotten password. Calls onLoggedIn(user) on login. */
export default function AuthPanel({ onLoggedIn }) {
  const [resetToken, setResetToken] = useState(readResetToken);
  const [mode, setMode] = useState(resetToken ? 'reset' : 'login'); // login | register | forgot | reset
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState(''); // catches a typo before it becomes the password
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);

  const isRegister = mode === 'register';
  const isReset = mode === 'reset';
  const choosesPassword = isRegister || isReset; // a new password: confirm it, show the rules
  const passwordHintId = useId();

  // Take the secret out of the address bar (and the history) as soon as it has been read.
  useEffect(() => {
    if (resetToken) window.history.replaceState(null, '', window.location.pathname + window.location.search);
  }, [resetToken]);

  const goTo = (next, message = '') => {
    setMode(next);
    setError('');
    setNotice(message);
    setPassword('');
    setConfirm('');
    setShowPassword(false);
  };

  // A reset link pasted into a tab where the portal is already open changes only the #fragment,
  // which does not reload the page: pick it up here.
  useEffect(() => {
    const onHashChange = () => {
      const token = readResetToken();
      if (token) {
        setResetToken(token);
        goTo('reset');
      }
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (choosesPassword && password !== confirm) {
      // Checked here only: the server never sees the second copy. Nothing is sent.
      setError('The two passwords do not match. Please type them again.');
      return;
    }
    setBusy(true);
    setError('');
    setNotice('');
    try {
      if (mode === 'forgot') {
        const res = await api('/auth/forgot-password', { method: 'POST', json: { email } });
        setNotice(res?.message || 'If an account exists for that email, we have sent a reset link.');
      } else if (isReset) {
        await api('/auth/reset-password', { method: 'POST', json: { token: resetToken, password } });
        goTo('login', 'Your password has been changed. Log in with the new one.');
      } else {
        const user = isRegister
          ? await api('/auth/register', { method: 'POST', json: { fullName, email, password } })
          : await api('/auth/login', { method: 'POST', json: { email, password } });
        setPassword('');
        setConfirm('');
        onLoggedIn(user);
      }
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  const submitLabel = { login: 'Log in', register: 'Create account', forgot: 'Send reset link', reset: 'Set new password' }[mode];

  return (
    <section className="card">
      <h2>{TITLES[mode]}</h2>

      {error && (
        <div className="banner error" role="alert">
          {error}
        </div>
      )}
      {notice && (
        <div className="banner success" role="status">
          {notice}
        </div>
      )}

      {mode === 'forgot' && (
        <p className="muted">Enter your account's email. If it has an account, we will email a link to choose a new password.</p>
      )}

      <form onSubmit={handleSubmit} className="apply-form">
        {isRegister && (
          <label>
            Full name
            <input
              type="text"
              autoComplete="name"
              maxLength={100}
              value={fullName}
              onChange={(e) => setFullName(e.target.value)}
              required
            />
          </label>
        )}

        {!isReset && (
          <label>
            Email
            <input
              type="email"
              autoComplete="email"
              maxLength={150}
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              required
            />
          </label>
        )}

        {mode !== 'forgot' && (
          <>
            <label>
              {isReset ? 'New password' : 'Password'}
              <input
                type={showPassword ? 'text' : 'password'}
                autoComplete={choosesPassword ? 'new-password' : 'current-password'}
                minLength={choosesPassword ? MIN_PASSWORD : undefined}
                aria-describedby={choosesPassword ? passwordHintId : undefined}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
              />
            </label>
            {/* Outside the label, so the field's name stays "Password"; screen readers read the hint
                as its description. */}
            {choosesPassword && (
              <span id={passwordHintId} className="hint">
                At least {MIN_PASSWORD} characters.
              </span>
            )}

            {choosesPassword && (
              <label>
                Confirm password
                <input
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="new-password"
                  value={confirm}
                  onChange={(e) => setConfirm(e.target.value)}
                  required
                />
              </label>
            )}

            {/* A plain checkbox: keyboards and screen readers handle it with no extra work. It shows
                what was really typed (or what the browser filled in), which is the usual cause of
                "my password is right but it says wrong". */}
            <label className="show-password">
              <input
                type="checkbox"
                checked={showPassword}
                onChange={(e) => setShowPassword(e.target.checked)}
              />
              Show password
            </label>
          </>
        )}

        <button type="submit" className="submit-btn" disabled={busy}>
          {busy ? 'Please wait…' : submitLabel}
        </button>
      </form>

      {mode === 'login' && (
        <p className="switch-mode">
          <button type="button" className="link-btn" onClick={() => goTo('forgot')}>
            Forgot your password?
          </button>
        </p>
      )}
      <p className="switch-mode">
        {mode === 'login' ? (
          <>
            New here?{' '}
            <button type="button" className="link-btn" onClick={() => goTo('register')}>
              Create an account
            </button>
          </>
        ) : (
          <>
            {isRegister ? 'Already have an account?' : 'Remembered it?'}{' '}
            <button type="button" className="link-btn" onClick={() => goTo('login')}>
              Log in
            </button>
          </>
        )}
      </p>
    </section>
  );
}
