import { Component, inject, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { API_BASE, PORTAL_URL, User, errorMessage } from './api';

/**
 * Recruiter login. There is no sign-up here on purpose: public sign-up only creates
 * candidates (least privilege). Recruiter accounts are created by an admin.
 */
@Component({
  selector: 'app-login',
  standalone: true,
  imports: [FormsModule],
  styleUrl: './app.css', // reuse the dashboard's panel / alert / button styles
  template: `
    <div class="login-wrap">
      <form class="panel login-card" (ngSubmit)="login()">
        <h2>Recruiter login</h2>

        @if (error()) {
          <div class="alert" role="alert">{{ error() }}</div>
        }

        <label>
          Email
          <input type="email" name="email" autocomplete="email" [(ngModel)]="email" required />
        </label>
        <label>
          Password
          <input [type]="showPassword ? 'text' : 'password'" name="password" autocomplete="current-password" [(ngModel)]="password" required />
        </label>
        <label class="show-password">
          <input type="checkbox" name="showPassword" [(ngModel)]="showPassword" />
          Show password
        </label>

        <button type="submit" class="btn-primary" [disabled]="busy()">
          {{ busy() ? 'Logging in…' : 'Log in' }}
        </button>
        <p class="login-note">Applying for a job? Use the <a [href]="portalUrl">Candidate Career Portal</a>.</p>
      </form>
    </div>
  `,
})
export class Login {
  readonly portalUrl = PORTAL_URL;
  private http = inject(HttpClient);

  /** Fires with the recruiter once the login worked. */
  loggedIn = output<User>();

  email = '';
  password = '';
  showPassword = false;
  error = signal('');
  busy = signal(false);

  login() {
    if (!this.email.trim() || !this.password) {
      this.error.set('Please enter your email and password.');
      return;
    }
    this.busy.set(true);
    this.error.set('');

    this.http.post<User>(`${API_BASE}/auth/login`, { email: this.email, password: this.password }).subscribe({
      next: (user) => {
        this.password = '';
        if (user.role !== 'RECRUITER') {
          // A candidate's password is correct, but this screen is not for them.
          // Log them straight out again so no candidate cookie stays in this browser tab.
          this.http.post(`${API_BASE}/auth/logout`, {}).subscribe({ error: () => {} });
          this.error.set('This dashboard is for recruiters only. Candidates, please use the Career Portal.');
          this.busy.set(false);
          return;
        }
        this.busy.set(false);
        this.loggedIn.emit(user);
      },
      error: (err) => {
        this.error.set(errorMessage(err, 'Login failed.'));
        this.busy.set(false);
      },
    });
  }
}
