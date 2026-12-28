import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { API_BASE, PORTAL_URL, Page, User, emptyPage, errorMessage } from './api';
import { Login } from './login';
import { AiAnalysisPanel } from './ai-analysis';
import { ResumeSearch } from './resume-search';
import { Assistant } from './assistant';
import { Suggestions } from './suggestions';

export interface Job {
  id: number;
  recruiterId: number;
  title: string;
  description: string;
  requiredSkills: string[];
  status: string;
  /** The ATS pass mark (0-100): a resume matching at least this % moves on by itself. */
  passMark: number;
}

/** What the ATS decided once the resume was scored (null = not scored yet). */
export type AtsDecision = 'ADVANCED' | 'NEEDS_REVIEW' | 'REJECTED' | 'OVERRIDDEN';

const ATS_LABELS: Record<AtsDecision, string> = {
  ADVANCED: 'ATS: auto-advanced',
  NEEDS_REVIEW: 'ATS: needs your review',
  REJECTED: 'ATS: auto-rejected',
  OVERRIDDEN: 'ATS: rejection overruled'
};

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
  /** Only for REJECTED: when the candidate starts to see it (an ISO time in UTC). */
  rejectionShownToCandidateAt: string | null;
  atsDecision: AtsDecision | null;
  /** Why it scored so (null when scored before breakdowns existed). */
  scoreBreakdown: ScoreBreakdown | null;
}

export interface BreakdownPart {
  matched: string[];
  missing: string[];
  /** Required skills only: the AI's checked verdict per skill, once it ran. */
  ai?: Record<string, 'FOUND' | 'UNVERIFIED' | 'NOT_FOUND'> | null;
}

/** One keyword pill: its text and whether it counted (hit), half counted, or not (miss). */
export interface KeywordPill {
  text: string;
  kind: 'hit' | 'half' | 'miss';
}

export interface ScoreBreakdown {
  weights: Record<string, number>;
  required: BreakdownPart | null;
  description: BreakdownPart | null;
  title: BreakdownPart | null;
  /** The keyword-only score, set once the AI's evidence changed it. */
  keywordScore?: number | null;
}

/** One line of "Why this score?": a part of the job, its weight and its keywords. */
export interface ReasonLine extends BreakdownPart {
  label: string;
  weightPercent: number;
  pills: KeywordPill[];
}

const REASON_PARTS = [
  ['required', 'Required skills'],
  ['description', 'Job description'],
  ['title', 'Job title']
] as const;

const POLL_EVERY_MS = 3000;
const MAX_POLLS = 10;

// Lists come from the server one page at a time.
const JOBS_PER_PAGE = 10;
const CANDIDATES_PER_PAGE = 20;

/** A password reset link: http://.../#reset=SECRET (the login screen reads the secret). */
const RESET_LINK = /^#reset=/;

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [FormsModule, Login, AiAnalysisPanel, ResumeSearch, Assistant, Suggestions],
  templateUrl: './app.html',
  styleUrl: './app.css'
})
export class App implements OnInit, OnDestroy {
  private http = inject(HttpClient);
  /** The candidate portal, linked from the header when logged out. */
  readonly portalUrl = PORTAL_URL;
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private pollCount = 0;

  // undefined = still checking the login cookie | null = logged out | User = logged in
  user = signal<User | null | undefined>(undefined);

  // Signals update the screen by themselves. No manual change detection needed.
  jobPage = signal<Page<Job>>(emptyPage());
  selectedJobId = signal<number | null>(null);
  candidatePage = signal<Page<Candidate>>(emptyPage());
  errorMessage = signal('');
  // Until the first answer arrives, say "Loading…", never "no jobs" / "no applications".
  jobsLoaded = signal(false);
  candidatesLoading = signal(false);

  newTitle = '';
  newDescription = '';
  newSkills = '';
  newPassMark = 60;

  ngOnInit() {
    // A password reset link always shows "Choose a new password", even to someone logged in here:
    // the reset ends every session anyway. Also for a link pasted into this open tab.
    window.addEventListener('hashchange', this.onHashChange);
    if (RESET_LINK.test(window.location.hash)) {
      this.user.set(null);
      return;
    }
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
    window.removeEventListener('hashchange', this.onHashChange);
  }

  private onHashChange = () => {
    if (RESET_LINK.test(window.location.hash) && this.user()) this.clearSession('');
  };

  onLoggedIn(user: User) {
    this.user.set(user);
    this.errorMessage.set('');
    this.loadJobs(0);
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
    this.jobPage.set(emptyPage());
    this.candidatePage.set(emptyPage());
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

  /** All candidates of this job as a CSV file (spreadsheets, other HR systems). */
  exportUrl(jobId: number): string {
    return `${API_BASE}/applications/job/${jobId}/export`;
  }

  resumeUrl(applicationId: number): string {
    return `${API_BASE}/applications/${applicationId}/resume`;
  }

  /** One page of MY jobs, newest first. The server decides who "my" is from the login cookie. */
  loadJobs(page: number) {
    this.http.get<Page<Job>>(`${API_BASE}/jobs/mine`, { params: { page, size: JOBS_PER_PAGE } }).subscribe({
      next: (data) => {
        // The last job on the last page was just closed: show the page before it instead.
        if (data.items.length === 0 && page > 0) {
          this.loadJobs(page - 1);
          return;
        }
        this.jobPage.set(data);
        this.jobsLoaded.set(true);
        if (data.items.length > 0 && this.selectedJobId() === null) {
          this.selectJob(data.items[0].id);
        }
      },
      error: (err) => {
        this.jobsLoaded.set(true);
        this.handleError(err, 'Could not load your jobs.');
      }
    });
  }

  selectJob(jobId: number) {
    this.selectedJobId.set(jobId);
    this.errorMessage.set('');
    this.pollCount = 0;
    // Another job's candidates must not stay on screen while this job's load.
    this.candidatePage.set(emptyPage());
    this.candidatesLoading.set(true);
    this.loadCandidates(jobId, 0);
  }

  /** Another page of the selected job's candidates (Previous / Next, Refresh). */
  showCandidatePage(page: number) {
    const jobId = this.selectedJobId();
    if (jobId === null) return;
    this.pollCount = 0;
    this.loadCandidates(jobId, page);
  }

  /**
   * Rejections reach the candidate after a delay (the server decides how long), so the recruiter
   * is told when. `now` is a parameter so tests can pass a fixed time.
   */
  rejectionNotice(shownAt: string, now: Date = new Date()): string {
    const when = new Date(shownAt);
    if (when <= now) return 'The candidate has been told.';
    const text = when.toLocaleString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
    return `The candidate sees this from ${text}.`;
  }

  /** The rank across all pages: page 2 (size 20) starts at #21. */
  rank(index: number): number {
    const page = this.candidatePage();
    return page.page * page.size + index + 1;
  }

  private loadCandidates(jobId: number, page: number) {
    this.stopPolling();
    const params = { page, size: CANDIDATES_PER_PAGE };
    this.http.get<Page<Candidate>>(`${API_BASE}/applications/job/${jobId}`, { params }).subscribe({
      next: (data) => {
        if (this.selectedJobId() !== jobId) return; // user already clicked another job
        this.candidatePage.set(data);
        this.candidatesLoading.set(false);
        this.pollWhileScoring(jobId, data);
      },
      error: (err) => {
        this.candidatesLoading.set(false);
        this.handleError(err, 'Could not load candidates.');
      }
    });
  }

  // Scores arrive a few seconds after upload. Refresh by itself until nothing is PENDING.
  // Only the page on screen is checked and reloaded; other pages load fresh when opened.
  private pollWhileScoring(jobId: number, data: Page<Candidate>) {
    const stillScoring = data.items.some((c) => c.parseStatus === 'PENDING');
    if (!stillScoring || this.pollCount >= MAX_POLLS) return;
    this.pollCount++;
    this.pollTimer = setTimeout(() => this.loadCandidates(jobId, data.page), POLL_EVERY_MS);
  }

  private stopPolling() {
    if (this.pollTimer !== null) {
      clearTimeout(this.pollTimer);
      this.pollTimer = null;
    }
  }

  /** The parts of the job that had keywords, in order; parts with none are left out. */
  reasonLines(b: ScoreBreakdown): ReasonLine[] {
    const lines: ReasonLine[] = [];
    for (const [key, label] of REASON_PARTS) {
      const part = b[key];
      const matched = part?.matched ?? [];
      const missing = part?.missing ?? [];
      if (matched.length + missing.length === 0) continue;
      const ai = part?.ai ?? {};
      const pills: KeywordPill[] = [
        ...matched.map((k): KeywordPill => {
          if (ai[k] === 'FOUND') return { text: `✓ ${k} · AI-verified`, kind: 'hit' };
          if (ai[k] === 'UNVERIFIED') return { text: `½ ${k} · proof not in resume`, kind: 'half' };
          if (ai[k] === 'NOT_FOUND') return { text: `✗ ${k} · named, but AI found no experience`, kind: 'miss' };
          return { text: `✓ ${k}`, kind: 'hit' };
        }),
        ...missing.map((k): KeywordPill =>
          ai[k] === 'FOUND' ? { text: `✓ ${k} · found by AI`, kind: 'hit' } : { text: `✗ ${k}`, kind: 'miss' })
      ];
      lines.push({ label, weightPercent: Math.round((b.weights?.[key] ?? 0) * 100), matched, missing, ai, pills });
    }
    return lines;
  }

  atsLabel(decision: AtsDecision): string {
    return ATS_LABELS[decision];
  }

  createJob() {
    if (!this.newTitle.trim() || !this.newSkills.trim()) return;
    // No recruiterId: the server makes the logged-in recruiter the owner.
    const payload = {
      title: this.newTitle,
      description: this.newDescription || 'Open position',
      requiredSkills: this.newSkills.split(',').map((s) => s.trim()).filter(Boolean),
      passMark: this.newPassMark
    };

    this.http.post<Job>(`${API_BASE}/jobs`, payload).subscribe({
      next: (created) => {
        this.loadJobs(0); // newest first: the new job is at the top of page 0
        this.newTitle = '';
        this.newDescription = '';
        this.newSkills = '';
        this.newPassMark = 60;
        this.selectJob(created.id);
      },
      error: (err) => this.handleError(err, 'Failed to create job.')
    });
  }

  closeJob(jobId: number) {
    this.http.patch<Job>(`${API_BASE}/jobs/${jobId}/status`, { status: 'CLOSED' }).subscribe({
      next: () => {
        // Reload this page of jobs; it pre-selects the first one again.
        this.stopPolling();
        this.selectedJobId.set(null);
        this.candidatePage.set(emptyPage());
        this.loadJobs(this.jobPage().page);
      },
      error: (err) => this.handleError(err, 'Could not close the job.')
    });
  }

  moveStage(applicationId: number, nextStage: string) {
    this.errorMessage.set('');
    this.http.patch<Candidate>(`${API_BASE}/applications/${applicationId}/stage`, { stage: nextStage }).subscribe({
      next: () => {
        this.showCandidatePage(this.candidatePage().page); // stay on the same page
      },
      error: (err) => this.handleError(err, 'Invalid stage transition')
    });
  }
}
