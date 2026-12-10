import { useId, useState } from 'react';
import { api } from './api';

// Same limits as the server (RegistrationRules.java). The server checks again: this is only
// so the user sees the problem before sending.
const MIN_PASSWORD = 10;

/** Log in, or create a candidate account. Calls onLoggedIn(user) on success. */
export default function AuthPanel({ onLoggedIn }) {
  const [mode, setMode] = useState('login'); // 'login' | 'register'
  const [fullName, setFullName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirm, setConfirm] = useState(''); // sign-up only: catches a typo before it becomes the password
  const [showPassword, setShowPassword] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const isRegister = mode === 'register';
  const passwordHintId = useId();

  const switchMode = () => {
    setMode(isRegister ? 'login' : 'register');
    setError('');
    setPassword('');
    setConfirm('');
    setShowPassword(false);
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (isRegister && password !== confirm) {
      // Checked here only: the server never sees the second copy. Nothing is sent.
      setError('The two passwords do not match. Please type them again.');
      return;
    }
    setBusy(true);
    setError('');
    try {
      const user = isRegister
        ? await api('/auth/register', { method: 'POST', json: { fullName, email, password } })
        : await api('/auth/login', { method: 'POST', json: { email, password } });
      setPassword('');
      setConfirm('');
      onLoggedIn(user);
    } catch (err) {
      setError(err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="card">
      <h2>{isRegister ? 'Create a candidate account' : 'Log in to apply'}</h2>

      {error && (
        <div className="banner error" role="alert">
          {error}
        </div>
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

        <label>
          Password
          <input
            type={showPassword ? 'text' : 'password'}
            autoComplete={isRegister ? 'new-password' : 'current-password'}
            minLength={isRegister ? MIN_PASSWORD : undefined}
            aria-describedby={isRegister ? passwordHintId : undefined}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            required
          />
        </label>
        {/* Outside the label, so the field's name stays "Password"; screen readers read the hint
            as its description. */}
        {isRegister && (
          <span id={passwordHintId} className="hint">
            At least {MIN_PASSWORD} characters.
          </span>
        )}

        {isRegister && (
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

        <button type="submit" className="submit-btn" disabled={busy}>
          {busy ? 'Please wait…' : isRegister ? 'Create account' : 'Log in'}
        </button>
      </form>

      <p className="switch-mode">
        {isRegister ? 'Already have an account?' : 'New here?'}{' '}
        <button type="button" className="link-btn" onClick={switchMode}>
          {isRegister ? 'Log in' : 'Create an account'}
        </button>
      </p>
    </section>
  );
}
