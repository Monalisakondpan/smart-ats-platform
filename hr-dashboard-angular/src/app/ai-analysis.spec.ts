import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AiAnalysisPanel } from './ai-analysis';
import { API_BASE, apiInterceptor } from './api';

const URL = `${API_BASE}/applications/7/ai-analysis`;
const DONE = {
  status: 'DONE', model: 'openai/gpt-oss-20b', promptVersion: 'v1',
  summary: 'Java backend developer; no PostgreSQL.', analysedAt: '2026-12-10T08:52:00Z',
  skills: [
    { skill: 'Java', verdict: 'FOUND', evidence: 'Built REST services in Java 17.' },
    { skill: 'PostgreSQL', verdict: 'NOT_FOUND', evidence: null },
    { skill: 'Docker', verdict: 'UNVERIFIED', evidence: null },
  ],
};

describe('AiAnalysisPanel', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [AiAnalysisPanel],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify()); // no request we did not expect

  function render() {
    const fixture = TestBed.createComponent(AiAnalysisPanel);
    fixture.componentRef.setInput('applicationId', 7);
    fixture.detectChanges();
    return fixture;
  }

  function openPanel(fixture: ReturnType<typeof render>) {
    (fixture.nativeElement.querySelector('button.btn-ai') as HTMLButtonElement).click();
    fixture.detectChanges();
  }

  it('fetches nothing until the recruiter asks', () => {
    const fixture = render();
    expect(fixture.nativeElement.querySelector('.ai-panel')).toBeNull();
    // http.verify() in afterEach proves no request was sent
  });

  it('shows the summary, each verdict and the evidence, labelled as a suggestion', () => {
    const fixture = render();
    openPanel(fixture);
    const req = http.expectOne(URL);
    expect(req.request.withCredentials).toBe(true); // the login cookie goes along
    req.flush(DONE);
    fixture.detectChanges();

    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('AI suggestion. Check the evidence before you decide.');
    expect(text).toContain('Java backend developer; no PostgreSQL.');
    expect(text).toContain('✓ Found');
    expect(text).toContain('“Built REST services in Java 17.”');
    expect(text).toContain('✗ Not found');
    expect(text).toContain('its quote is not in the resume');
    expect(text).toContain('openai/gpt-oss-20b · prompt v1');
    const button = fixture.nativeElement.querySelector('button.btn-ai') as HTMLButtonElement;
    expect(button.getAttribute('aria-expanded')).toBe('true');
  });

  it('opening it again does not fetch again', () => {
    const fixture = render();
    openPanel(fixture);
    http.expectOne(URL).flush(DONE);
    openPanel(fixture); // close
    openPanel(fixture); // open again
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('✓ Found');
  });

  it('explains when there is no analysis', () => {
    const fixture = render();
    openPanel(fixture);
    http.expectOne(URL).flush({ ...DONE, status: 'NOT_AVAILABLE', skills: [], summary: null });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('No AI analysis for this application');
  });

  it('resume text is shown as text, never as HTML', () => {
    const fixture = render();
    openPanel(fixture);
    http.expectOne(URL).flush({ ...DONE, summary: '<img src=x onerror=alert(1)>' });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.ai-panel img')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('<img src=x onerror=alert(1)>');
  });

  it('shows the server message when it is refused', () => {
    const fixture = render();
    openPanel(fixture);
    http.expectOne(URL).flush({ error: 'Application not found.' }, { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Application not found.');
  });
});
