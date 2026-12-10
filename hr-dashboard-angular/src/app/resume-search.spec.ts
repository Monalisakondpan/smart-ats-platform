import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ResumeSearch } from './resume-search';
import { API_BASE, apiInterceptor } from './api';

const HIT = {
  applicationId: 41895, jobId: 1, jobTitle: 'Backend Software Engineer', candidateName: 'Chen Wei',
  stage: 'SCREENING', passage: 'Ran 120 microservices on Kubernetes (EKS).', matchedBy: 'BOTH',
};

describe('ResumeSearch', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ResumeSearch],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function render(jobId: number | null = null) {
    const fixture = TestBed.createComponent(ResumeSearch);
    fixture.componentRef.setInput('jobId', jobId);
    fixture.detectChanges();
    await fixture.whenStable();
    return fixture;
  }

  async function searchFor(fixture: Awaited<ReturnType<typeof render>>, text: string, onlyThisJob = false) {
    fixture.componentInstance.query = text;
    fixture.componentInstance.onlyThisJob = onlyThisJob;
    fixture.componentInstance.search();
    fixture.detectChanges();
  }

  it('sends the question and shows each resume with the passage that matched', async () => {
    const fixture = await render();
    await searchFor(fixture, '  Kubernetes in production ');
    const req = http.expectOne((r) => r.url === `${API_BASE}/search/resumes`);
    expect(req.request.params.get('q')).toBe('Kubernetes in production');
    expect(req.request.params.has('jobId')).toBe(false);
    req.flush({ query: 'Kubernetes in production', byMeaning: true, results: [HIT] });
    fixture.detectChanges();

    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('1 resume for “Kubernetes in production”');
    expect(text).toContain('Chen Wei');
    expect(text).toContain('Ran 120 microservices on Kubernetes (EKS).');
    expect(text).toContain('meaning + words');
    expect(text).not.toContain('unavailable');
    const link = fixture.nativeElement.querySelector('.search-results a') as HTMLAnchorElement;
    expect(link.getAttribute('href')).toBe(`${API_BASE}/applications/41895/resume`);
  });

  it('can narrow the search to the selected job', async () => {
    const fixture = await render(1);
    await searchFor(fixture, 'Kafka', true);
    const req = http.expectOne((r) => r.url === `${API_BASE}/search/resumes`);
    expect(req.request.params.get('jobId')).toBe('1');
    req.flush({ query: 'Kafka', byMeaning: true, results: [] });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('No resume matches “Kafka”.');
  });

  it('says so when only exact words could be searched', async () => {
    const fixture = await render();
    await searchFor(fixture, 'Kubernetes');
    http.expectOne((r) => r.url === `${API_BASE}/search/resumes`).flush({ query: 'Kubernetes', byMeaning: false, results: [HIT] });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('showing exact word matches only');
  });

  it('does not send a question that is too short', async () => {
    const fixture = await render();
    await searchFor(fixture, ' a ');
    expect(fixture.nativeElement.textContent).toContain('Type at least 2 characters.');
    // http.verify() in afterEach proves nothing was sent
  });
});
