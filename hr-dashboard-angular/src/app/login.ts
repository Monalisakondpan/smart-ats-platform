import { Component, OnDestroy, OnInit, inject, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { API_BASE, PORTAL_URL, User, errorMessage } from './api';

/** Same limit as the server (RegistrationRules.java); the server checks again. */
const MIN_PASSWORD = 10;

type Mode = 'login' | 'forgot' | 'reset';

/**
 * The secret from a password reset link (http://.../#reset=SECRET), or ''. It sits in the #fragment
 * because browsers never send that part to any server, so it does not end up in web server logs.
 */
export function readResetToken(hash: string): string {
  const match = /^#reset=([A-Za-z0-9_-]+)$/.exec(hash);
  return match ? match[1] : '';
}

/**
 * Recruiter login, and forgot password. There is no sign-up here on purpose: public sign-up only
 * creates candidates (least privilege). Recruiter accounts are created by an admin.
 */
@Component({
  selector: 'app-login',
  standalone: true,
  imports: [FormsModule],
  styleUrl: './app.css', // reuse the dashboard's panel / alert / button styles
  template: `
    <div class="login-wrap">
      <form class="panel login-card" (ngSubmit)="submit()">
        <h2>{{ title() }}</h2>

        @if (error()) {
          <div class="alert" role="alert">{{ error() }}</div>
        }
        @if (notice()) {
          <div class="alert-ok" role="status">{{ notice() }}</div>
        }

        @if (mode() === 'forgot') {
          <p class="hint">Enter your account's email. If it has an account, we will email a link to choose a new password.</p>
        }

        @if (mode() !== 'reset') {
          <label>
            Email
            <input type="email" name="email" autocomplete="email" [(ngModel)]="email" required />
          </label>
        }
        @if (mode() !== 'forgot') {
          <label>
            {{ mode() === 'reset' ? 'New password' : 'Password' }}
            <input [type]="showPassword ? 'text' : 'password'" name="password"
                   [attr.autocomplete]="mode() === 'reset' ? 'new-password' : 'current-password'"
                   [attr.minlength]="mode() === 'reset' ? minPassword : null"
                   [(ngModel)]="password" required />
          </label>
          @if (mode() === 'reset') {
            <p class="hint">At least {{ minPassword }} characters.</p>
            <label>
              Confirm password
              <input [type]="showPassword ? 'text' : 'password'" name="confirm" autocomplete="new-password"
                     [(ngModel)]="confirm" required />
            </label>
          }
          <label class="show-password">
            <input type="checkbox" name="showPassword" [(ngModel)]="showPassword" />
            Show password
          </label>
        }

        <button type="submit" class="btn-primary" [disabled]="busy()">
          {{ busy() ? 'Please wait…' : submitLabel() }}
        </button>

        @if (mode() === 'login') {
          <p class="login-note"><button type="button" class="link-btn" (click)="goTo('forgot')">Forgot your password?</button></p>
          <p class="login-note">Applying for a job? Use the <a [href]="portalUrl">Candidate Career Portal</a>.</p>
        } @else {
          <p class="login-note">Remembered it? <button type="button" class="link-btn" (click)="goTo('login')">Log in</button></p>
        }
      </form>
    </div>
  `,
})
export class Login implements OnInit, OnDestroy {
  readonly portalUrl = PORTAL_URL;
  readonly minPassword = MIN_PASSWORD;
  private http = inject(HttpClient);

  /** Fires with the recruiter once the login worked. */
  loggedIn = output<User>();

  mode = signal<Mode>('login');
  email = '';
  password = '';
  confirm = '';
  showPassword = false;
  error = signal('');
  notice = signal('');
  busy = signal(false);
  private resetToken = '';

  ngOnInit() {
    this.pickUpResetLink();
    // A reset link pasted into a tab where the dashboard is already open changes only the #fragment,
    // which does not reload the page.
    window.addEventListener('hashchange', this.onHashChange);
  }

  ngOnDestroy() {
    window.removeEventListener('hashchange', this.onHashChange);
  }

  private onHashChange = () => this.pickUpResetLink();

  private pickUpResetLink() {
    const token = readResetToken(window.location.hash);
    if (token) {
      this.resetToken = token;
      this.goTo('reset');
      // Take the secret out of the address bar (and the history) as soon as it has been read.
      window.history.replaceState(null, '', window.location.pathname + window.location.search);
    }
  }

  title() {
    return { login: 'Recruiter login', forgot: 'Reset your password', reset: 'Choose a new password' }[this.mode()];
  }

  submitLabel() {
    return { login: 'Log in', forgot: 'Send reset link', reset: 'Set new password' }[this.mode()];
  }

  goTo(mode: Mode, message = '') {
    this.mode.set(mode);
    this.error.set('');
    this.notice.set(message);
    this.password = '';
    this.confirm = '';
    this.showPassword = false;
  }

  submit() {
    if (this.mode() === 'forgot') this.forgot();
    else if (this.mode() === 'reset') this.reset();
    else this.login();
  }

  private forgot() {
    if (!this.email.trim()) {
      this.error.set('Please enter your email address.');
      return;
    }
    this.start();
    this.http.post<{ message: string }>(`${API_BASE}/auth/forgot-password`, { email: this.email }).subscribe({
      next: (res) => {
        this.notice.set(res?.message || 'If an account exists for that email, we have sent a reset link.');
        this.busy.set(false);
      },
      error: (err) => this.fail(err, 'Could not send the reset link.'),
    });
  }

  private reset() {
    if (this.password !== this.confirm) {
      // Checked here only: the server never sees the second copy. Nothing is sent.
      this.error.set('The two passwords do not match. Please type them again.');
      return;
    }
    this.start();
    this.http.post(`${API_BASE}/auth/reset-password`, { token: this.resetToken, password: this.password }).subscribe({
      next: () => {
        this.busy.set(false);
        this.goTo('login', 'Your password has been changed. Log in with the new one.');
      },
      error: (err) => this.fail(err, 'Could not change the password.'),
    });
  }

  login() {
    if (!this.email.trim() || !this.password) {
      this.error.set('Please enter your email and password.');
      return;
    }
    this.start();

    this.http.post<User>(`${API_BASE}/auth/login`, { email: this.email, password: this.password }).subscribe({
      next: (user) => {
        this.password = '';
        if (user.role !== 'RECRUITER') {
          // The server already refuses candidates here (403); this is a second line of defence.
          this.http.post(`${API_BASE}/auth/logout`, {}).subscribe({ error: () => {} });
          this.error.set('This dashboard is for recruiters only. Candidates, please use the Career Portal.');
          this.busy.set(false);
          return;
        }
        this.busy.set(false);
        this.loggedIn.emit(user);
      },
      error: (err) => this.fail(err, 'Login failed.'),
    });
  }

  private start() {
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
  }

  private fail(err: unknown, fallback: string) {
    this.error.set(errorMessage(err, fallback));
    this.busy.set(false);
  }
}
