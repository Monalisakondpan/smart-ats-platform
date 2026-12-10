import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Suggestion, Suggestions } from './suggestions';
import { API_BASE, apiInterceptor } from './api';

const PENDING: Suggestion = {
  id: 5, applicationId: 41898, candidateName: 'Farhan Ali', jobId: 1, jobTitle: 'Backend Software Engineer',
  fromStage: 'SCREENING', toStage: 'INTERVIEW', reason: 'Has every required skill, with evidence.',
  model: 'openai/gpt-oss-20b', status: 'PENDING', createdAt: '2026-12-10T09:00:00', decidedAt: null,
};

describe('Suggestions', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [Suggestions],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function render(items: Suggestion[]) {
    const fixture = TestBed.createComponent(Suggestions);
    fixture.detectChanges();
    http.expectOne(`${API_BASE}/suggestions`).flush(items);
    fixture.detectChanges();
    await fixture.whenStable();
    return fixture;
  }

  it('shows nothing when there is nothing to approve', async () => {
    const fixture = await render([]);
    expect(fixture.nativeElement.querySelector('section')).toBeNull();
  });

  it('lists each suggestion with the proposed move, the reason and who proposed it', async () => {
    const fixture = await render([PENDING]);
    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('awaiting your approval (1)');
    expect(text).toContain('Farhan Ali');
    expect(text).toContain('SCREENING → INTERVIEW');
    expect(text).toContain('Has every required skill, with evidence.');
    expect(text).toContain('nothing changes until you approve');
  });

  it('approving sends the decision, tells the dashboard, and reloads the list', async () => {
    const fixture = await render([PENDING]);
    const decided: Suggestion[] = [];
    fixture.componentInstance.decided.subscribe((s) => decided.push(s));

    (fixture.nativeElement.querySelector('button.btn-primary') as HTMLButtonElement).click();
    const req = http.expectOne(`${API_BASE}/suggestions/5/approve`);
    expect(req.request.method).toBe('POST');
    expect(req.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
    req.flush({ ...PENDING, status: 'APPROVED' });
    http.expectOne(`${API_BASE}/suggestions`).flush([]);
    fixture.detectChanges();

    expect(decided.map((s) => s.status)).toEqual(['APPROVED']);
    expect(fixture.nativeElement.textContent).toContain('Farhan Ali moved to INTERVIEW.');
  });

  it('declining sends a decline and moves nobody', async () => {
    const fixture = await render([PENDING]);
    (fixture.nativeElement.querySelector('button.btn-secondary') as HTMLButtonElement).click();
    http.expectOne(`${API_BASE}/suggestions/5/decline`).flush({ ...PENDING, status: 'DECLINED' });
    http.expectOne(`${API_BASE}/suggestions`).flush([]);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('stays in SCREENING');
  });

  it('explains an outdated suggestion and a decision someone else already made', async () => {
    const fixture = await render([PENDING]);
    fixture.componentInstance.decide(PENDING, 'approve');
    http.expectOne(`${API_BASE}/suggestions/5/approve`).flush({ ...PENDING, status: 'OUTDATED' });
    http.expectOne(`${API_BASE}/suggestions`).flush([PENDING]);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('no longer fits');

    fixture.componentInstance.decide(PENDING, 'approve');
    http.expectOne(`${API_BASE}/suggestions/5/approve`).flush(
      { error: 'This suggestion was already approved.' }, { status: 409, statusText: 'Conflict' });
    http.expectOne(`${API_BASE}/suggestions`).flush([]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('already approved');
  });
});
