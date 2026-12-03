import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { App } from './app';

describe('App', () => {
  let http: HttpTestingController;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
  });

  it('should create the app', () => {
    const fixture = TestBed.createComponent(App);
    expect(fixture.componentInstance).toBeTruthy();
  });

  it('should render the dashboard title', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne('http://localhost:8080/api/jobs').flush([]);
    await fixture.whenStable();
    const compiled = fixture.nativeElement as HTMLElement;
    expect(compiled.querySelector('h1')?.textContent).toContain('Smart ATS');
  });

  it('should show candidate name and scoring state', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    http.expectOne('http://localhost:8080/api/jobs').flush([
      { id: 1, recruiterId: 1, title: 'Backend', description: 'd', requiredSkills: ['Java'], status: 'OPEN' },
    ]);
    http.expectOne('http://localhost:8080/api/applications/job/1').flush([
      {
        id: 7, jobId: 1, candidateId: 2, candidateName: 'Rahul Verma', candidateEmail: 'r@x.com',
        stage: 'APPLIED', parseStatus: 'DONE', matchScore: 75, extractedSkills: ['Java'], appliedAt: '2026-11-29T10:00:00',
      },
    ]);
    await fixture.whenStable();
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Rahul Verma');
    expect(text).toContain('75% Match');
  });
});