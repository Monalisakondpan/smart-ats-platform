import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { API_BASE, User, errorMessage } from './api';
import { Login } from './login';

export interface Job {
  id: number;
  recruiterId: number;
  title: string;
  description: string;
  requiredSkills: string[];
  status: string;
}

export type ParseStatus = 'PENDING' | 'DONE' | 'NO_TEXT' | 'FAILED';

export interface Candidate {
  id: number;
  jobId: number;
  candidateId: number;
  candidateName: string | null;
  candidateEmail: string | null;
  stage: string;
  parseStatus: ParseStatus;
  matchScore: number;
  extractedSkills: string[];
  appliedAt: string;
}

const POLL_EVERY_MS = 3000;
const MAX_POLLS = 10;

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [FormsModule, Login],
  templateUrl: './app.html',
  styleUrl: './app.css'
})
export class App implements OnInit, OnDestroy {
  private http = inject(HttpClient);
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private pollCount = 0;

  // undefined = still checking the login cookie | null = logged out | User = logged in
  user = signal<User | null | undefined>(undefined);

  // Signals update the screen by themselves. No manual change detection needed.
  jobs = signal<Job[]>([]);
  selectedJobId = signal<number | null>(null);
  candidates = signal<Candidate[]>([]);
  errorMessage = signal('');

  newTitle = '';
  newDescription = '';
  newSkills = '';

  ngOnInit() {
    // Still logged in from before (valid cookie)? Then go straight to the dashboard.
    this.http.get<User>(`${API_BASE}/auth/me`).subscribe({
      next: (user) => {
        if (user.role === 'RECRUITER') this.onLoggedIn(user);
        else this.user.set(null); // a candidate's cookie: show the recruiter login instead
      },
      error: () => this.user.set(null) // 401 = not logged in, that is fine
    });
  }

  ngOnDestroy() {
    this.stopPolling();
  }

  onLoggedIn(user: User) {
    this.user.set(user);
    this.errorMessage.set('');
    this.loadJobs();
  }

  logout() {
    this.http.post(`${API_BASE}/auth/logout`, {}).subscribe({
      // Even if the server is unreachable, forget everything on this screen.
      next: () => this.clearSession(''),
      error: () => this.clearSession('')
    });
  }

  /** Forget the recruiter and their data. Never leave one recruiter's candidates on screen. */
  private clearSession(message: string) {
    this.stopPolling();
    this.user.set(null);
    this.jobs.set([]);
    this.candidates.set([]);
    this.selectedJobId.set(null);
    this.errorMessage.set(message);
  }

  /** 401 = the login expired or the server restarted: back to the login screen. */
  private handleError(err: unknown, fallback: string) {
    if (err instanceof HttpErrorResponse && err.status === 401) {
      this.clearSession('Your session has ended. Please log in again.');
    } else {
      this.errorMessage.set(errorMessage(err, fallback));
    }
  }

  resumeUrl(applicationId: number): string {
    return `${API_BASE}/applications/${applicationId}/resume`;
  }

  loadJobs() {
    // Only MY jobs. The server decides who "my" is from the login cookie.
    this.http.get<Job[]>(`${API_BASE}/jobs/mine`).subscribe({
      next: (data) => {
        this.jobs.set(data);
        if (data.length > 0 && this.selectedJobId() === null) {
          this.selectJob(data[0].id);
        }
      },
      error: (err) => this.handleError(err, 'Could not load your jobs.')
    });
  }

  selectJob(jobId: number) {
    this.selectedJobId.set(jobId);
    this.errorMessage.set('');
    this.pollCount = 0;
    this.loadCandidates(jobId);
  }

  private loadCandidates(jobId: number) {
    this.stopPolling();
    this.http.get<Candidate[]>(`${API_BASE}/applications/job/${jobId}`).subscribe({
      next: (data) => {
        if (this.selectedJobId() !== jobId) return; // user already clicked another job
        this.candidates.set(data);
        this.pollWhileScoring(jobId, data);
      },
      error: (err) => this.handleError(err, 'Could not load candidates.')
    });
  }

  // Scores arrive a few seconds after upload. Refresh by itself until nothing is PENDING.
  private pollWhileScoring(jobId: number, data: Candidate[]) {
    const stillScoring = data.some((c) => c.parseStatus === 'PENDING');
    if (!stillScoring || this.pollCount >= MAX_POLLS) return;
    this.pollCount++;
    this.pollTimer = setTimeout(() => this.loadCandidates(jobId), POLL_EVERY_MS);
  }

  private stopPolling() {
    if (this.pollTimer !== null) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }

  createJob() {
    if (!this.newTitle.trim() || !this.newSkills.trim()) return;
    // No recruiterId: the server makes the logged-in recruiter the owner.
    const payload = {
      title: this.newTitle,
      description: this.newDescription || 'Open position',
      requiredSkills: this.newSkills.split(',').map((s) => s.trim()).filter(Boolean)
    };

    this.http.post<Job>(`${API_BASE}/jobs`, payload).subscribe({
      next: (created) => {
        this.jobs.update((list) => [...list, created]);
        this.newTitle = '';
        this.newDescription = '';
        this.newSkills = '';
        this.selectJob(created.id);
      },
      error: (err) => this.handleError(err, 'Failed to create job.')
    });
  }

  closeJob(jobId: number) {
    this.http.patch<Job>(`${API_BASE}/jobs/${jobId}/status`, { status: 'CLOSED' }).subscribe({
      next: () => {
        const remaining = this.jobs().filter((j) => j.id !== jobId);
        this.jobs.set(remaining);
        if (remaining.length > 0) {
          this.selectJob(remaining[0].id);
        } else {
          this.selectedJobId.set(null);
          this.candidates.set([]);
        }
      },
      error: (err) => this.handleError(err, 'Could not close the job.')
    });
  }

  moveStage(applicationId: number, nextStage: string) {
    this.errorMessage.set('');
    this.http.patch<Candidate>(`${API_BASE}/applications/${applicationId}/stage`, { stage: nextStage }).subscribe({
      next: () => {
        const jobId = this.selectedJobId();
        if (jobId !== null) this.selectJob(jobId);
      },
      error: (err) => this.handleError(err, 'Invalid stage transition')
    });
  }
}
