import { Component, OnInit, inject, output, signal } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { API_BASE, errorMessage } from './api';

export interface Suggestion {
  id: number;
  applicationId: number;
  candidateName: string;
  jobId: number;
  jobTitle: string;
  fromStage: string;
  toStage: string;
  reason: string;
  model: string;
  status: 'PENDING' | 'APPROVED' | 'DECLINED' | 'OUTDATED';
  createdAt: string;
  decidedAt: string | null;
}

/**
 * Human in the loop: the AI's proposals wait here. Nothing changes until the recruiter clicks
 * Approve; Decline (or a stage that changed meanwhile) changes nothing. Every decision is recorded.
 */
@Component({
  selector: 'app-suggestions',
  standalone: true,
  styleUrl: './app.css',
  template: `
    @if (items().length > 0 || message()) {
      <section class="panel suggestions-panel" aria-labelledby="suggestions-title">
        <h2 id="suggestions-title">AI suggestions awaiting your approval ({{ items().length }})</h2>
        <p class="ai-label">Proposed by AI · nothing changes until you approve</p>
        <div aria-live="polite">
          @if (message()) {
            <p [class]="messageIsError() ? 'alert' : 'notice'" [attr.role]="messageIsError() ? 'alert' : null">{{ message() }}</p>
          }
        </div>
        <ul class="suggestion-list">
          @for (s of items(); track s.id) {
            <li>
              <div>
                <strong>{{ s.candidateName }}</strong> (#{{ s.applicationId }})
                <span class="file-name"> · {{ s.jobTitle }}</span>
              </div>
              <div class="suggestion-move">{{ s.fromStage }} → <strong>{{ s.toStage }}</strong></div>
              <p class="suggestion-reason">“{{ s.reason }}”</p>
              <div class="suggestion-actions">
                <button type="button" class="btn-primary" [disabled]="busy() === s.id"
                        (click)="decide(s, 'approve')" [attr.aria-label]="'Approve moving ' + s.candidateName + ' to ' + s.toStage">Approve</button>
                <button type="button" class="btn-secondary" [disabled]="busy() === s.id"
                        (click)="decide(s, 'decline')" [attr.aria-label]="'Decline the suggestion for ' + s.candidateName">Decline</button>
                <span class="ai-footnote">by {{ s.model }}</span>
              </div>
            </li>
          }
        </ul>
      </section>
    }
  `,
})
export class Suggestions implements OnInit {
  private http = inject(HttpClient);

  /** Emitted after a decision, so the dashboard can refresh the candidate list. */
  decided = output<Suggestion>();

  items = signal<Suggestion[]>([]);
  busy = signal<number | null>(null);
  message = signal('');
  messageIsError = signal(false);

  ngOnInit() {
    this.reload();
  }

  reload() {
    this.http.get<Suggestion[]>(`${API_BASE}/suggestions`).subscribe({
      next: (items) => this.items.set(items),
      error: (err) => this.show(errorMessage(err, 'Could not load AI suggestions.'), true),
    });
  }

  decide(s: Suggestion, action: 'approve' | 'decline') {
    this.busy.set(s.id);
    this.message.set('');
    this.http.post<Suggestion>(`${API_BASE}/suggestions/${s.id}/${action}`, {}).subscribe({
      next: (result) => {
        this.busy.set(null);
        this.show(this.describe(result), false);
        this.decided.emit(result);
        this.reload();
      },
      error: (err) => {
        this.busy.set(null);
        this.show(errorMessage(err, 'Could not save your decision.'), true);
        this.reload();
      },
    });
  }

  private describe(result: Suggestion): string {
    switch (result.status) {
      case 'APPROVED': return `${result.candidateName} moved to ${result.toStage}.`;
      case 'DECLINED': return `Declined. ${result.candidateName} stays in ${result.fromStage}.`;
      case 'OUTDATED': return `Not applied: ${result.candidateName} is no longer in ${result.fromStage}, so the suggestion no longer fits.`;
      default: return '';
    }
  }

  private show(text: string, isError: boolean) {
    this.message.set(text);
    this.messageIsError.set(isError);
  }
}
