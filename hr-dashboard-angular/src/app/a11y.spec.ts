import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import axe from 'axe-core';
import { App } from './app';
import { API_BASE, apiInterceptor } from './api';

/**
 * Accessibility checks (WCAG 2.1 A/AA + best practices, via axe-core) on the real templates.
 * jsdom cannot compute colours, so colour contrast is checked in a real browser instead
 * (see docs/accessibility.md); every other axe rule runs here, in CI, on every change.
 */
const RECRUITER = { id: 1, fullName: 'Priya Sharma', email: 'recruiter@smartats.com', role: 'RECRUITER' };
const NOT_LOGGED_IN = { status: 401, statusText: 'Unauthorized' };
const job = (id: number, title: string) =>
  ({ id, recruiterId: 1, title, description: 'd', requiredSkills: ['Java', 'Docker'], status: 'OPEN' });
const page = <T>(items: T[], size = 10) =>
  ({ items, page: 0, size, totalItems: items.length, totalPages: 1 });
const candidate = {
  id: 7, jobId: 1, candidateId: 7, candidateName: 'Rahul Verma', candidateEmail: 'c@x.com',
  stage: 'INTERVIEW', parseStatus: 'DONE', matchScore: 75, extractedSkills: ['Java'],
  appliedAt: '2026-11-29T10:00:00', rejectionShownToCandidateAt: null,
};

async function axeViolations(root: Element) {
  const result = await axe.run(root, {
    runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice'] },
    rules: { 'color-contrast': { enabled: false } }, // needs a real browser
  });
  return result.violations.map((v) => `${v.id}: ${v.help} (${v.nodes.map((n) => n.target.join(' ')).join(', ')})`);
}

describe('Accessibility', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideHttpClient(withInterceptors([apiInterceptor])), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function loggedInDashboard() {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne(`${API_BASE}/auth/me`).flush(RECRUITER);
    http.expectOne(`${API_BASE}/jobs/mine?page=0&size=10`).flush(page([job(1, 'Backend'), job(2, 'Frontend')]));
    http.expectOne(`${API_BASE}/applications/job/1?page=0&size=20`).flush(page([candidate], 20));
    await fixture.whenStable();
    fixture.detectChanges();
    http.match(`${API_BASE}/suggestions`).forEach((req) => req.flush([]));
    fixture.detectChanges();
    return fixture;
  }

  it('the login page breaks no axe rule', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await fixture.whenStable();
    fixture.detectChanges();
    expect(await axeViolations(fixture.nativeElement)).toEqual([]);
  });

  it('"Show password" reveals the password, and hides it again', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await fixture.whenStable();
    fixture.detectChanges();
    const el: HTMLElement = fixture.nativeElement;
    const password = el.querySelector<HTMLInputElement>('input[name="password"]')!;
    const toggle = el.querySelector<HTMLInputElement>('input[name="showPassword"]')!;
    expect(password.type).toBe('password');
    expect(toggle.closest('label')?.textContent).toContain('Show password');

    toggle.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(password.type).toBe('text');
    expect(await axeViolations(el)).toEqual([]);

    toggle.click();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(password.type).toBe('password');
  });

  it('the logged-in dashboard breaks no axe rule', async () => {
    const fixture = await loggedInDashboard();
    expect(await axeViolations(fixture.nativeElement)).toEqual([]);
  });

  it('the logged-out header links to the candidate portal in a new tab', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne(`${API_BASE}/auth/me`).flush({ error: 'Please log in.' }, NOT_LOGGED_IN);
    await fixture.whenStable();
    fixture.detectChanges();
    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLAnchorElement>('a.header-link')!;
    expect(link.textContent).toContain('Candidate portal');
    expect(link.getAttribute('href')).toBe('http://localhost:5173');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
  });

  it('has one main landmark, and every job-form field has a label', async () => {
    const el: HTMLElement = (await loggedInDashboard()).nativeElement;
    expect(el.querySelectorAll('main').length).toBe(1);
    for (const field of Array.from(el.querySelectorAll('.job-form input, .job-form textarea'))) {
      expect(field.closest('label')?.textContent?.trim()).toBeTruthy();
    }
  });

  it('jobs are real buttons, so the keyboard can reach and choose them', async () => {
    const fixture = await loggedInDashboard();
    const el: HTMLElement = fixture.nativeElement;
    const buttons = Array.from(el.querySelectorAll<HTMLButtonElement>('.job-list button.job-select'));
    expect(buttons.map((b) => b.textContent?.trim())).toEqual(['Backend', 'Frontend']);
    expect(buttons.map((b) => b.getAttribute('aria-pressed'))).toEqual(['true', 'false']);
    expect(buttons.every((b) => b.tabIndex === 0)).toBe(true);

    buttons[1].click(); // Enter or Space on a focused <button> fires the same click
    http.expectOne(`${API_BASE}/applications/job/2?page=0&size=20`).flush(page([], 20));
    fixture.detectChanges();
    expect(buttons.map((b) => b.getAttribute('aria-pressed'))).toEqual(['false', 'true']);
  });
});
