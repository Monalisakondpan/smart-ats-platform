import { Component, inject, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { API_BASE, errorMessage } from './api';

export interface AssistantStep {
  tool: string;
  arguments: string;
  ok: boolean;
  note: string;
}

export interface AssistantAnswer {
  answer: string;
  steps: AssistantStep[];
  model: string;
}

/**
 * Ask the AI assistant about my jobs and candidates. It can only read (the server gives it
 * read-only tools); every decision stays with the recruiter, in the dashboard.
 */
/**
 * The model is told to answer in plain text, but sometimes still writes Markdown ("**Farhan Ali**",
 * "*Missing:*", "# Heading"). The answer is shown as text (never as HTML), so the marks would show
 * up as raw asterisks: they are removed here, and list stars become bullets.
 */
export function plainText(answer: string): string {
  return answer
    .replace(/^#{1,6}\s+/gm, '')                 // headings
    .replace(/^(\s*)[*-]\s+/gm, '$1• ')          // "* item" / "- item" -> "• item"
    .replace(/\*\*([^*\n]+)\*\*/g, '$1')          // **bold**
    .replace(/__([^_\n]+)__/g, '$1')              // __bold__
    .replace(/(^|[\s(])\*([^*\s][^*\n]*?)\*(?=[\s.,;:)!?]|$)/gm, '$1$2') // *italic*
    .replace(/`([^`\n]+)`/g, '$1');               // `code`
}

@Component({
  selector: 'app-assistant',
  standalone: true,
  imports: [FormsModule],
  styleUrl: './app.css',
  template: `
    <section class="panel assistant-panel" aria-labelledby="assistant-title">
      <h2 id="assistant-title">Ask the assistant</h2>
      <p class="ai-label">AI assistant · it can look things up and propose moves; only you can approve them</p>
      <form class="search-form" (ngSubmit)="ask()">
        <label class="visually-hidden" for="assistant-question">Your question about your jobs and candidates</label>
        <input id="assistant-question" type="text" name="question" [(ngModel)]="question" maxlength="500"
               placeholder="e.g. Who are my strongest candidates for Backend Engineer, and what are they missing?" />
        <button type="submit" class="btn-primary" [disabled]="asking()">{{ asking() ? 'Thinking…' : 'Ask' }}</button>
      </form>

      <div aria-live="polite">
        @if (error()) {
          <p class="alert" role="alert">{{ error() }}</p>
        } @else if (reply(); as r) {
          <p class="assistant-answer">{{ plain(r.answer) }}</p>
          @if (r.steps.length > 0) {
            <details class="assistant-steps">
              <summary>How it found this ({{ r.steps.length }} {{ r.steps.length === 1 ? 'lookup' : 'lookups' }})</summary>
              <ol>
                @for (step of r.steps; track $index) {
                  <li [class.step-failed]="!step.ok">
                    <code>{{ toolLabel(step.tool) }}</code> {{ step.arguments }} → {{ step.note }}
                  </li>
                }
              </ol>
            </details>
          }
          <p class="ai-footnote">Answer by {{ r.model }}. AI can be wrong: check before you decide.</p>
        }
      </div>
    </section>
  `,
})
export class Assistant {
  private http = inject(HttpClient);
  readonly plain = plainText;

  /** Emitted when the answer created a suggestion, so the approval list can show it. */
  suggested = output<void>();

  question = '';
  asking = signal(false);
  error = signal('');
  reply = signal<AssistantAnswer | null>(null);

  ask() {
    const question = this.question.trim();
    if (question.length < 3) {
      this.error.set('Type a question (at least 3 characters).');
      this.reply.set(null);
      return;
    }
    this.asking.set(true);
    this.error.set('');
    this.http.post<AssistantAnswer>(`${API_BASE}/assistant/ask`, { question }).subscribe({
      next: (reply) => {
        this.reply.set(reply);
        this.asking.set(false);
        if (reply.steps.some((step) => step.tool === 'suggest_stage_change' && step.ok)) {
          this.suggested.emit();
        }
      },
      error: (err) => {
        this.error.set(errorMessage(err, 'The assistant could not answer.'));
        this.reply.set(null);
        this.asking.set(false);
      },
    });
  }

  toolLabel(tool: string): string {
    const labels: Record<string, string> = {
      list_my_jobs: 'listed your jobs',
      get_ranked_candidates: 'read the ranked candidates',
      get_ai_analysis: 'read an AI analysis',
      search_resumes: 'searched the resumes',
      suggest_stage_change: 'proposed a move (needs your approval)',
    };
    return labels[tool] ?? tool;
  }
}
