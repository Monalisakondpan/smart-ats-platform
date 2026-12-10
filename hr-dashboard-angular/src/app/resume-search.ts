import { Component, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient, HttpParams } from '@angular/common/http';
import { API_BASE, errorMessage } from './api';

export interface SearchHit {
  applicationId: number;
  jobId: number;
  jobTitle: string;
  candidateName: string;
  stage: string;
  passage: string;
  matchedBy: 'MEANING' | 'WORDS' | 'BOTH';
}

export interface SearchResult {
  query: string;
  byMeaning: boolean;
  results: SearchHit[];
}

/**
 * Search the resumes sent to my jobs, by meaning and by words. The server only ever searches
 * this recruiter's own jobs; "only this job" narrows it to the job selected on the left.
 */
@Component({
  selector: 'app-resume-search',
  standalone: true,
  imports: [FormsModule],
  styleUrl: './app.css',
  template: `
    <section class="panel search-panel" aria-labelledby="search-title">
      <h2 id="search-title">Search resumes</h2>
      <form class="search-form" role="search" (ngSubmit)="search()">
        <label class="visually-hidden" for="resume-query">Search the resumes sent to your jobs</label>
        <input id="resume-query" type="search" name="q" [(ngModel)]="query" maxlength="200"
               placeholder="e.g. who has run Kubernetes in production?" />
        @if (jobId() !== null) {
          <label class="inline-check">
            <input type="checkbox" name="onlyThisJob" [(ngModel)]="onlyThisJob" /> Only the selected job
          </label>
        }
        <button type="submit" class="btn-primary" [disabled]="searching()">{{ searching() ? 'Searching…' : 'Search' }}</button>
      </form>

      <div aria-live="polite">
        @if (error()) {
          <p class="alert" role="alert">{{ error() }}</p>
        } @else if (result(); as r) {
          @if (!r.byMeaning) {
            <p class="notice">Search by meaning is unavailable right now; showing exact word matches only.</p>
          }
          @if (r.results.length === 0) {
            <p class="empty">No resume matches “{{ r.query }}”.</p>
          } @else {
            <p class="search-count">{{ r.results.length }} {{ r.results.length === 1 ? 'resume' : 'resumes' }} for “{{ r.query }}”</p>
            <ol class="search-results">
              @for (hit of r.results; track hit.applicationId) {
                <li>
                  <div>
                    <strong>{{ hit.candidateName }}</strong>
                    <span class="file-name"> · {{ hit.jobTitle }} · {{ hit.stage }}</span>
                    <span class="match-by">{{ matchLabel(hit.matchedBy) }}</span>
                  </div>
                  <blockquote>{{ hit.passage }}</blockquote>
                  <a [href]="resumeUrl(hit.applicationId)" target="_blank" rel="noopener">Open resume (PDF)</a>
                </li>
              }
            </ol>
          }
        }
      </div>
    </section>
  `,
})
export class ResumeSearch {
  private http = inject(HttpClient);

  /** The job selected on the left, if any. */
  jobId = input<number | null>(null);

  query = '';
  onlyThisJob = false;
  searching = signal(false);
  error = signal('');
  result = signal<SearchResult | null>(null);

  search() {
    const q = this.query.trim();
    if (q.length < 2) {
      this.error.set('Type at least 2 characters.');
      this.result.set(null);
      return;
    }
    let params = new HttpParams().set('q', q);
    const jobId = this.jobId();
    if (this.onlyThisJob && jobId !== null) {
      params = params.set('jobId', jobId);
    }
    this.searching.set(true);
    this.error.set('');
    this.http.get<SearchResult>(`${API_BASE}/search/resumes`, { params }).subscribe({
      next: (result) => {
        this.result.set(result);
        this.searching.set(false);
      },
      error: (err) => {
        this.error.set(errorMessage(err, 'Search failed.'));
        this.result.set(null);
        this.searching.set(false);
      },
    });
  }

  matchLabel(by: SearchHit['matchedBy']): string {
    return { MEANING: 'similar meaning', WORDS: 'same words', BOTH: 'meaning + words' }[by];
  }

  resumeUrl(applicationId: number): string {
    return `${API_BASE}/applications/${applicationId}/resume`;
  }
}
