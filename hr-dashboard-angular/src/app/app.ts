import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';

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

// TODO (next batch): replace with the logged-in recruiter.
const RECRUITER_ID = 1;
const POLL_EVERY_MS = 3000;
const MAX_POLLS = 10;

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [FormsModule],
  templateUrl: './app.html',
  styleUrl: './app.css'
})
export class App implements OnInit, OnDestroy {
  private http = inject(HttpClient);
  private apiBase = 'http://localhost:8080/api';
  private pollTimer: ReturnType<typeof setTimeout> | null = null;
  private pollCount = 0;

  // Signals update the screen by themselves. No manual change detection needed.
  jobs = signal<Job[]>([]);
  selectedJobId = signal<number | null>(null);
  candidates = signal<Candidate[]>([]);
  errorMessage = signal('');

  newTitle = '';
  newDescription = '';
  newSkills = '';

  ngOnInit() {
    this.loadJobs();
  }

  ngOnDestroy() {
    this.stopPolling();
  }

  resumeUrl(applicationId: number): string {
    return `${this.apiBase}/applications/${applicationId}/resume`;
  }

  loadJobs() {
    this.http.get<Job[]>(`${this.apiBase}/jobs`).subscribe({
      next: (data) => {
        this.jobs.set(data);
        if (data.length > 0 && this.selectedJobId() === null) {
          this.selectJob(data[0].id);
        }
      },
      error: () => this.errorMessage.set('Could not load jobs from the Java service.')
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
    this.http.get<Candidate[]>(`${this.apiBase}/applications/job/${jobId}`).subscribe({
      next: (data) => {
        if (this.selectedJobId() !== jobId) return; // user already clicked another job
        this.candidates.set(data);
        this.pollWhileScoring(jobId, data);
      },
      error: () => this.errorMessage.set('Could not load candidates.')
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
    const payload = {
      recruiterId: RECRUITER_ID,
      title: this.newTitle,
      description: this.newDescription || 'Open position',
      requiredSkills: this.newSkills.split(',').map((s) => s.trim()).filter(Boolean)
    };

    this.http.post<Job>(`${this.apiBase}/jobs`, payload).subscribe({
      next: (created) => {
        this.jobs.update((list) => [...list, created]);
        this.newTitle = '';
        this.newDescription = '';
        this.newSkills = '';
        this.selectJob(created.id);
      },
      error: (err) => this.errorMessage.set(err.error?.error || 'Failed to create job.')
    });
  }

  closeJob(jobId: number) {
    this.http.patch<Job>(`${this.apiBase}/jobs/${jobId}/status`, { status: 'CLOSED' }).subscribe({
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
      error: (err) => this.errorMessage.set(err.error?.error || 'Could not close the job.')
    });
  }

  moveStage(applicationId: number, nextStage: string) {
    this.errorMessage.set('');
    this.http.patch<Candidate>(`${this.apiBase}/applications/${applicationId}/stage`, { stage: nextStage }).subscribe({
      next: () => {
        const jobId = this.selectedJobId();
        if (jobId !== null) this.selectJob(jobId);
      },
      error: (err) => this.errorMessage.set(err.error?.error || 'Invalid stage transition')
    });
  }
}