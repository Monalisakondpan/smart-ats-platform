import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { App } from './app';
import { API_BASE, apiInterceptor } from './api';

const RECRUITER = { id: 1, fullName: 'Priya Sharma', email: 'recruiter@smartats.com', role: 'RECRUITER' };
const CANDIDATE = { id: 2, fullName: 'Rahul Verma', email: 'rahul@example.com', role: 'CANDIDATE' };
const NOT_LOGGED_IN = { status: 401, statusText: 'Unauthorized' };

/** One page in the API's shape. */
function page<T>(items: T[], pageNo = 0, totalItems = items.length, size = 20) {
  return { items, page: pageNo, size, totalItems, totalPages: Math.ceil(totalItems / size) };
}
const JOB = { id: 1, recruiterId: 1, title: 'Backend', description: 'd', requiredSkills: ['Java'], status: 'OPEN', passMark: 60 };
function candidate(id: number, name: string) {
  return {
    id, jobId: 1, candidateId: id, candidateName: name, candidateEmail: 'c@x.com',
    stage: 'APPLIED', parseStatus: 'DONE', matchScore: 75, extractedSkills: ['Java'], appliedAt: '2026-11-29T10:00:00',
    rejectionShownToCandidateAt: null as string | null,
    atsDecision: null as string | null,
    scoreBreakdown: null as unknown,
  };
}

describe('App', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify()); // fails if the app made a request we did not expect

  async function render() {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    return fixture;
  }

  async function settle(fixture: Awaited<ReturnType<typeof render>>) {
    await fixture.whenStable();
    fixture.detectChanges();
    // A logged-in dashboard also loads the AI suggestions awaiting approval (none here).
    http.match(`${API_BASE}/suggestions`).forEach((req) => req.flush([]));
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  it('should render the dashboard title', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await settle(fixture);
    expect((fixture.nativeElement as HTMLElement).querySelector('h1')?.textContent).toContain('Smart ATS');
  });

  it('shows the login form when not logged in, and loads no jobs', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    const text = await settle(fixture);
    expect(text).toContain('Recruiter login');
    // http.verify() in afterEach proves no /jobs request was made
  });

  it('shows the login form for a candidate cookie, never the dashboard', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(CANDIDATE);
    const text = await settle(fixture);
    expect(text).toContain('Recruiter login');
    expect(text).not.toContain('Ranked Candidates');
  });

  it('a logged-in recruiter sees only their own jobs, with names and scores', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([candidate(7, 'Rahul Verma')]));
    const text = await settle(fixture);
    expect(text).toContain('Priya Sharma');
    expect(text).toContain('Rahul Verma');
    expect(text).toContain('75% Match');
    expect(text).not.toContain('Next →'); // everything fits on one page: no pager
  });

  it('offers the candidates of the selected job as a CSV download', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([candidate(7, 'Rahul Verma')]));
    await settle(fixture);
    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLAnchorElement>('a[download]');
    expect(link?.textContent).toContain('Export CSV');
    expect(link?.getAttribute('href')).toBe(`${API_BASE}/applications/job/1/export`);
  });

  it('tells the recruiter when a rejection reaches the candidate', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    const later = { ...candidate(7, 'Rahul Verma'), stage: 'REJECTED', rejectionShownToCandidateAt: '2099-01-01T00:00:00Z' };
    const told = { ...candidate(8, 'Neha Gupta'), stage: 'REJECTED', rejectionShownToCandidateAt: '2020-01-01T00:00:00Z' };
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([later, told]));
    const text = await settle(fixture);
    expect(text).toContain('The candidate sees this from');
    expect(text).toContain('The candidate has been told.');
  });

  it('shows what the ATS decided for each candidate, and the job\'s pass mark', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([
      { ...candidate(7, 'Rahul Verma'), stage: 'SCREENING', atsDecision: 'ADVANCED' },
      { ...candidate(8, 'Neha Gupta'), atsDecision: 'NEEDS_REVIEW' },
      { ...candidate(9, 'Amit Shah'), stage: 'REJECTED', atsDecision: 'REJECTED' },
    ]));
    const text = await settle(fixture);
    expect(text).toContain('pass mark 60%');
    expect(text).toContain('ATS: auto-advanced');
    expect(text).toContain('ATS: needs your review');
    expect(text).toContain('ATS: auto-rejected');
  });

  it('explains a score by part of the job, leaving out parts with no keywords', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    const explained = {
      ...candidate(7, 'Rahul Verma'),
      scoreBreakdown: {
        weights: { required: 0.7, description: 0.2, title: 0.1 },
        required: { matched: ['Java', 'Spring Boot'], missing: ['PostgreSQL'] },
        description: { matched: ['Docker'], missing: ['AWS'] },
        title: { matched: [], missing: [] },
      },
    };
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([explained, candidate(8, 'Neha Gupta')]));
    const text = await settle(fixture);
    const root = fixture.nativeElement as HTMLElement;

    expect(root.querySelectorAll('details.reasons').length).toBe(1); // Neha was scored before breakdowns: none
    expect(root.querySelector('details.reasons summary')?.textContent).toContain('Why this score?');
    expect(text).toContain('Required skills (70%):');
    expect(text).toMatch(/2\s+of\s+3 found/);
    expect(text).toContain('Job description (20%):');
    expect(text).not.toContain('Job title (10%)'); // no keywords in the title: left out
    expect(text).toContain('✗ PostgreSQL');
    expect(text).toContain('✓ Docker');
  });

  it('shows what the AI\'s checked evidence did to the score', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    const checked = {
      ...candidate(7, 'Rahul Verma'),
      matchScore: 50,
      scoreBreakdown: {
        weights: { required: 0.7 },
        keywordScore: 75,
        required: {
          matched: ['Java', 'Docker', 'Kubernetes'], missing: ['PostgreSQL'],
          ai: { Java: 'FOUND', Docker: 'UNVERIFIED', Kubernetes: 'NOT_FOUND', PostgreSQL: 'FOUND' },
        },
        description: null, title: null,
      },
    };
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([checked]));
    const text = await settle(fixture);

    expect(text).toMatch(/Keyword match 75%\s*→\s*50%\s*after the AI checked the evidence/);
    expect(text).toContain('✓ Java · AI-verified');
    expect(text).toContain('½ Docker · proof not in resume');
    expect(text).toContain('✗ Kubernetes · named, but AI found no experience');
    expect(text).toContain('✓ PostgreSQL · found by AI');
  });

  it('lets the recruiter overrule an automatic rejection, but not a rejection a person made', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([
      { ...candidate(9, 'Amit Shah'), stage: 'REJECTED', atsDecision: 'REJECTED' },
      { ...candidate(8, 'Neha Gupta'), stage: 'REJECTED', atsDecision: 'ADVANCED' },
    ]));
    await settle(fixture);
    const buttons = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button'))
      .filter((b) => b.textContent?.includes('Overrule ATS'));
    expect(buttons.length).toBe(1); // only on Amit's card

    buttons[0].click();
    const req = http.expectOne(`${API_BASE}/applications/9/stage`);
    expect(req.request.body).toEqual({ stage: 'SCREENING' });
    req.flush({});
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([]));
  });

  it('sends the pass mark when posting a job', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([], 0, 0, 10));
    await settle(fixture);
    const app = fixture.componentInstance;
    app.newTitle = 'Data Engineer';
    app.newSkills = 'Python, SQL';
    app.newPassMark = 75;
    app.createJob();
    const req = http.expectOne(`${API_BASE}/jobs`);
    expect(req.request.body.passMark).toBe(75);
    expect(req.request.body.requiredSkills).toEqual(['Python', 'SQL']);
    req.flush({ ...JOB, id: 2, title: 'Data Engineer', passMark: 75 });
    http.match(() => true).forEach((r) => r.flush(page([], 0, 0, 10)));
  });

  it('pages through candidates and keeps the rank across pages', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([JOB], 0, 1, 10));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([candidate(7, 'Rahul Verma')], 0, 25));
    let text = await settle(fixture);
    expect(text).toContain('Ranked Candidates (25, best match first)');
    expect(text).toContain('Page 1 of 2');

    const next = [...(fixture.nativeElement as HTMLElement).querySelectorAll('button')]
      .find((b) => b.textContent?.includes('Next'))!;
    next.click();
    http.expectOne(`${API_BASE}/applications/job/1?page=1&size=20`).flush(page([candidate(9, 'Neha Gupta')], 1, 25));
    text = await settle(fixture);
    expect(text).toContain('Page 2 of 2');
    expect(text).toContain('#21'); // first on page 2 is 21st overall
    expect(text).toContain('Neha Gupta');
  });

  it('says it is loading, never "no jobs", until the jobs arrive', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    const req = http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`);
    let text = await settle(fixture);
    expect(text).toContain('Loading your jobs');
    expect(text).not.toContain('You have no open jobs yet');
    req.flush(page([], 0, 0, 10));
    text = await settle(fixture);
    expect(text).not.toContain('Loading your jobs');
    expect(text).toContain('You have no open jobs yet');
  });

  it('points a candidate on the recruiter login to the career portal', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await settle(fixture);
    const link = (fixture.nativeElement as HTMLElement).querySelector('.login-note a');
    expect(link?.textContent).toContain('Candidate Career Portal');
    expect(link?.getAttribute('href')).toBeTruthy();
  });

  it('"Forgot your password?" sends the email and shows the server\'s neutral answer', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await settle(fixture);
    const el = fixture.nativeElement as HTMLElement;
    const forgotBtn = [...el.querySelectorAll('button')].find((b) => b.textContent?.includes('Forgot your password?'));
    forgotBtn!.click();
    let text = await settle(fixture);
    expect(text).toContain('Reset your password');
    expect(el.querySelector('input[name="password"]')).toBeNull();

    const input = el.querySelector('input[name="email"]') as HTMLInputElement;
    input.value = 'priya@smartats.com';
    input.dispatchEvent(new Event('input'));
    await settle(fixture);
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    const req = http.expectOne(`${API_BASE}/auth/forgot-password`);
    expect(req.request.body).toEqual({ email: 'priya@smartats.com' });
    req.flush({ message: 'If an account exists for that email, we have sent a link.' }, { status: 202, statusText: 'Accepted' });
    text = await settle(fixture);
    expect(text).toContain('If an account exists for that email, we have sent a link.');
  });

  it('a reset link opens "Choose a new password", hides the secret, then goes back to login', async () => {
    window.history.replaceState(null, '', '/#reset=abc_DEF-123');
    const fixture = await render();
    // No "am I logged in?" call: a reset link always shows the reset form (http.verify proves it).
    let text = await settle(fixture);
    expect(text).toContain('Choose a new password');
    expect(window.location.hash).toBe('');

    const el = fixture.nativeElement as HTMLElement;
    for (const name of ['password', 'confirm']) {
      const input = el.querySelector(`input[name="${name}"]`) as HTMLInputElement;
      input.value = 'new-password-1';
      input.dispatchEvent(new Event('input'));
    }
    await settle(fixture);
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    const req = http.expectOne(`${API_BASE}/auth/reset-password`);
    expect(req.request.body).toEqual({ token: 'abc_DEF-123', password: 'new-password-1' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    text = await settle(fixture);
    expect(text).toContain('Your password has been changed');
    expect(text).toContain('Recruiter login');
  });

  it('a reset link pasted into the already open dashboard switches to "Choose a new password"', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    expect(await settle(fixture)).toContain('Recruiter login');
    window.history.replaceState(null, '', '/#reset=pasted123');
    window.dispatchEvent(new HashChangeEvent('hashchange'));
    expect(await settle(fixture)).toContain('Choose a new password');
    expect(window.location.hash).toBe('');
  });

  it('goes back to the login form when the session expires', async () => {
    const fixture = await render();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    const text = await settle(fixture);
    expect(text).toContain('Your session has ended');
    expect(text).toContain('Recruiter login');
  });
});

describe('apiInterceptor', () => {
  let http: HttpTestingController;
  let client: HttpClient;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    });
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(HttpClient);
  });

  it('sends the login cookie on reads, without the CSRF header', () => {
    client.get(`${API_BASE}/jobs/mine`).subscribe();
    const req = http.expectOne(`${API_BASE}/jobs/mine`);
    expect(req.request.withCredentials).toBe(true);
    expect(req.request.headers.has('X-Requested-With')).toBe(false);
    req.flush([]);
  });

  it('names the dashboard on every call, so the server uses the recruiter login', () => {
    client.get(`${API_BASE}/jobs/mine`).subscribe();
    client.post(`${API_BASE}/auth/logout`, {}).subscribe();
    const read = http.expectOne(`${API_BASE}/jobs/mine`);
    const change = http.expectOne(`${API_BASE}/auth/logout`);
    expect(read.request.headers.get('X-ATS-App')).toBe('recruiter');
    expect(change.request.headers.get('X-ATS-App')).toBe('recruiter');
    read.flush([]);
    change.flush(null);
  });

  it('adds the CSRF header on changes', () => {
    client.patch(`${API_BASE}/applications/7/stage`, { stage: 'SCREENING' }).subscribe();
    const req = http.expectOne(`${API_BASE}/applications/7/stage`);
    expect(req.request.withCredentials).toBe(true);
    expect(req.request.headers.get('X-Requested-With')).toBe('XMLHttpRequest');
    req.flush({});
  });

  it('never sends our cookie to other websites', () => {
    client.get('https://example.com/data').subscribe();
    const req = http.expectOne('https://example.com/data');
    expect(req.request.withCredentials).toBe(false);
    req.flush({});
  });
});
