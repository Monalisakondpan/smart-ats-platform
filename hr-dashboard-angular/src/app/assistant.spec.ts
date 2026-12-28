import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Assistant, plainText } from './assistant';
import { API_BASE, apiInterceptor } from './api';

describe('Assistant', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Assistant],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function render() {
    const fixture = TestBed.createComponent(Assistant);
    fixture.detectChanges();
    await fixture.whenStable();
    return fixture;
  }

  it('sends the question and shows the answer with the lookups it made', async () => {
    const fixture = await render();
    fixture.componentInstance.question = '  Who is strongest?  ';
    fixture.componentInstance.ask();

    const req = http.expectOne(`${API_BASE}/assistant/ask`);
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ question: 'Who is strongest?' });
    expect(req.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
    req.flush({
      answer: 'Farhan Ali (#41898) matches all required skills.',
      steps: [
        { tool: 'list_my_jobs', arguments: '{}', ok: true, note: '1 job' },
        { tool: 'get_ranked_candidates', arguments: '{"job_id":1}', ok: true, note: '6 of 6 candidates' },
      ],
      model: 'openai/gpt-oss-20b',
    });
    fixture.detectChanges();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('Farhan Ali (#41898) matches all required skills.');
    expect(text).toContain('2 lookups');
    expect(text).toContain('read the ranked candidates');
    expect(text).toContain('AI can be wrong');
  });

  it('shows the answer as text, never as HTML', async () => {
    const fixture = await render();
    fixture.componentInstance.question = 'Anything?';
    fixture.componentInstance.ask();
    http.expectOne(`${API_BASE}/assistant/ask`).flush({ answer: '<img src=x onerror=alert(1)>', steps: [], model: 'm' });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('img')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('<img src=x onerror=alert(1)>');
  });

  it('shows the server message when the assistant is busy or rate limited', async () => {
    const fixture = await render();
    fixture.componentInstance.question = 'Who applied?';
    fixture.componentInstance.ask();
    http.expectOne(`${API_BASE}/assistant/ask`).flush(
      { error: 'You have asked the assistant 10 questions in a short time. Try again in a few minutes.' },
      { status: 429, statusText: 'Too Many Requests' });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('10 questions');
    expect(fixture.componentInstance.asking()).toBe(false);
  });

  it('does not send an empty question', async () => {
    const fixture = await render();
    fixture.componentInstance.question = '  ';
    fixture.componentInstance.ask();
    fixture.detectChanges();
    http.expectNone(`${API_BASE}/assistant/ask`);
    expect(fixture.nativeElement.textContent).toContain('Type a question');
  });
});

describe('plainText', () => {
  it('removes the Markdown the model sometimes writes, keeping the words', () => {
    const answer = '# Top picks\n1. **Farhan Ali (#12)** – match 81.7%.\n   *Found skills:* Java, Docker.\n* Gita Rao\n- `Kafka` missing';
    expect(plainText(answer)).toBe('Top picks\n1. Farhan Ali (#12) – match 81.7%.\n   Found skills: Java, Docker.\n• Gita Rao\n• Kafka missing');
  });

  it('leaves plain answers and lone stars alone', () => {
    expect(plainText('Farhan scored 81.7% (5 * 2 = 10 points).')).toBe('Farhan scored 81.7% (5 * 2 = 10 points).');
  });
});
