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
const JOB = { id: 1, recruiterId: 1, title: 'Backend', description: 'd', requiredSkills: ['Java'], status: 'OPEN' };
function candidate(id: number, name: string) {
  return {
    id, jobId: 1, candidateId: id, candidateName: name, candidateEmail: 'c@x.com',
    stage: 'APPLIED', parseStatus: 'DONE', matchScore: 75, extractedSkills: ['Java'], appliedAt: '2026-11-29T10:00:00',
    rejectionShownToCandidateAt: null as string | null,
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
