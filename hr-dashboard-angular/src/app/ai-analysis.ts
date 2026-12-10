import { Component, inject, input, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { API_BASE, errorMessage } from './api';

export type Verdict = 'FOUND' | 'NOT_FOUND' | 'UNVERIFIED';

export interface AiAnalysis {
  status: 'NOT_AVAILABLE' | 'PENDING' | 'DONE' | 'FAILED';
  model: string | null;
  promptVersion: string | null;
  summary: string | null;
  skills: { skill: string; verdict: Verdict; evidence: string | null }[];
  analysedAt: string | null;
}

/**
 * The AI's reading of one resume, behind a button: nothing is fetched until the recruiter asks.
 * It is shown as a suggestion with its evidence, next to (never instead of) the keyword score
 * and the resume itself. Every text is interpolated by Angular, so resume content cannot inject HTML.
 */
@Component({
  selector: 'app-ai-analysis',
  standalone: true,
  imports: [DatePipe],
  styleUrl: './app.css',
  template: `
    <button type="button" class="btn-ai" (click)="toggle()"
            [attr.aria-expanded]="open()" [attr.aria-controls]="panelId()">
      {{ open() ? 'Hide AI analysis' : 'AI analysis' }}
    </button>

    @if (open()) {
      <section class="ai-panel" [id]="panelId()" aria-live="polite">
        @if (loading()) {
          <p>Loading…</p>
        } @else if (error()) {
          <p class="alert" role="alert">{{ error() }}</p>
        } @else if (analysis(); as a) {
          @switch (a.status) {
            @case ('NOT_AVAILABLE') {
              <p>No AI analysis for this application: AI analysis is off, or the resume has no readable text.</p>
            }
            @case ('PENDING') {
              <p>The AI has not read this resume yet. <button type="button" class="btn-link" (click)="load()">Check again</button></p>
            }
            @case ('FAILED') {
              <p>The AI could not analyse this resume. Use the keyword match and the resume itself.</p>
            }
            @case ('DONE') {
              <p class="ai-label">AI suggestion. Check the evidence before you decide.</p>
              @if (a.summary) {
                <p class="ai-summary">{{ a.summary }}</p>
              }
              <ul class="ai-skills">
                @for (s of a.skills; track s.skill) {
                  <li>
                    <span [class]="'verdict verdict-' + s.verdict">{{ verdictLabel(s.verdict) }}</span>
                    <strong>{{ s.skill }}</strong>
                    @if (s.evidence) {
                      <blockquote>“{{ s.evidence }}”</blockquote>
                    }
                    @if (s.verdict === 'UNVERIFIED') {
                      <span class="hint">The AI said yes, but its quote is not in the resume, so it is not trusted.</span>
                    }
                  </li>
                }
              </ul>
              <p class="ai-meta">{{ a.model }} · prompt {{ a.promptVersion }} · {{ a.analysedAt | date: 'medium' }}</p>
            }
          }
        }
      </section>
    }
  `,
})
export class AiAnalysisPanel {
  private http = inject(HttpClient);

  applicationId = input.required<number>();

  open = signal(false);
  loading = signal(false);
  error = signal('');
  analysis = signal<AiAnalysis | null>(null);

  panelId() {
    return `ai-analysis-${this.applicationId()}`;
  }

  toggle() {
    this.open.update((isOpen) => !isOpen);
    if (this.open() && !this.analysis()) {
      this.load();
    }
  }

  load() {
    this.loading.set(true);
    this.error.set('');
    this.http.get<AiAnalysis>(`${API_BASE}/applications/${this.applicationId()}/ai-analysis`).subscribe({
      next: (result) => {
        this.analysis.set(result);
        this.loading.set(false);
      },
      error: (err) => {
        this.error.set(errorMessage(err, 'Could not load the AI analysis.'));
        this.loading.set(false);
      },
    });
  }

  verdictLabel(verdict: Verdict): string {
    return { FOUND: '✓ Found', NOT_FOUND: '✗ Not found', UNVERIFIED: '⚠ Unverified' }[verdict] ?? verdict;
  }
}
