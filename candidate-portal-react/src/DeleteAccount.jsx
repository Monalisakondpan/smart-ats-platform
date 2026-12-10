import { useId, useRef, useState } from 'react';
import { api } from './api';

/**
 * "Delete my data": the candidate erases their account and everything made from it.
 * Two deliberate steps (open, then confirm with the password) so it never happens by a stray click,
 * and the password so nobody can do it from a laptop someone left logged in.
 */
export default function DeleteAccount({ onDeleted }) {
  const [open, setOpen] = useState(false);
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const warningId = useId();
  const passwordRef = useRef(null);

  const start = () => {
    setOpen(true);
    setError('');
    // Keyboard and screen-reader users land in the field they need next.
    setTimeout(() => passwordRef.current?.focus(), 0);
  };

  const cancel = () => {
    setOpen(false);
    setPassword('');
    setError('');
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      await api('/auth/delete-account', { method: 'POST', json: { password } });
      setPassword('');
      onDeleted();
    } catch (err) {
      setError(err.message);
      setBusy(false);
    }
  };

  return (
    <section className="card danger-zone" aria-labelledby={`${warningId}-title`}>
      <h2 id={`${warningId}-title`}>Delete my account</h2>
      <p id={warningId} className="muted">
        This permanently deletes your account, all your applications and the resumes you uploaded,
        including any analysis made from them. It cannot be undone.
      </p>

      {!open ? (
        <button type="button" className="danger-btn" onClick={start}>
          Delete my account…
        </button>
      ) : (
        <form onSubmit={handleSubmit} className="apply-form">
          {error && (
            <div className="banner error" role="alert">
              {error}
            </div>
          )}
          <label>
            Enter your password to confirm
            <input
              ref={passwordRef}
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              aria-describedby={warningId}
              required
            />
          </label>
          <div className="danger-actions">
            <button type="submit" className="danger-btn" disabled={busy || !password}>
              {busy ? 'Deleting…' : 'Permanently delete my account'}
            </button>
            <button type="button" className="logout-btn" onClick={cancel} disabled={busy}>
              Cancel
            </button>
          </div>
        </form>
      )}
    </section>
  );
}
