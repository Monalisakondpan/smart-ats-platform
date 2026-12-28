import { useState, useEffect, useRef } from 'react';
import { api, DASHBOARD_URL, EMPTY_PAGE } from './api';
import AuthPanel from './AuthPanel';
import DeleteAccount from './DeleteAccount';
import MyApplications from './MyApplications';
import Pager from './Pager';
import './App.css';

const MAX_RESUME_BYTES = 10 * 1024 * 1024; // matches Spring 10MB limit

// After applying, the resume is scored a moment later. Check again every 2s, at most 5 times.
const REFRESH_EVERY_MS = 2000;
const MAX_REFRESHES = 5;

// Lists come from the server one page at a time.
const JOBS_PER_PAGE = 10;
const APPS_PER_PAGE = 10;

// A password reset link: http://.../#reset=SECRET (AuthPanel reads the secret).
const RESET_LINK = /^#reset=/;

function App() {
  // undefined = still checking the login cookie | null = logged out | object = logged in
  // undefined = still checking. A password reset link starts logged out: it always shows
  // "Choose a new password", even to someone logged in here (the reset ends every session anyway).
  // Read once, on the first render: AuthPanel takes the secret out of the address bar right away.
  const [openedWithResetLink] = useState(() => RESET_LINK.test(window.location.hash));
  const [user, setUser] = useState(openedWithResetLink ? null : undefined);
  const [jobPage, setJobPage] = useState(EMPTY_PAGE);
  // Until the first answer arrives, say "Loading…", never "no open positions".
  const [jobsLoaded, setJobsLoaded] = useState(false);
  const [selectedJob, setSelectedJob] = useState(null);
  const [myApps, setMyApps] = useState(EMPTY_PAGE);
  const [resumeFile, setResumeFile] = useState(null);
  const [statusMsg, setStatusMsg] = useState({ type: '', text: '' });
  const [submitting, setSubmitting] = useState(false);

  // The pending auto-refresh timer. A ref, not state: changing it must not redraw the page.
  const refreshTimer = useRef(null);
  // Screen readers: one always-present live region, told when scoring finishes.
  const [announcement, setAnnouncement] = useState('');
  const applyTitle = useRef(null);

  const isCandidate = user?.role === 'CANDIDATE';

  const stopAutoRefresh = () => {
    clearTimeout(refreshTimer.current);
    refreshTimer.current = null;
  };

  // Leaving the page: never leave a timer running in the background.
  useEffect(() => stopAutoRefresh, []);

  // The login expired or the server restarted: go back to the login form, keep the job list.
  const sessionEnded = () => {
    stopAutoRefresh();
    setUser(null);
    setMyApps(EMPTY_PAGE);
    setStatusMsg({ type: 'error', text: 'Your session has ended. Please log in again.' });
  };

  /** Loads one page of my applications (newest first). Returns that page, or null if it failed. */
  const loadMyApps = async (page = 0) => {
    try {
      const data = await api(`/applications/mine?page=${page}&size=${APPS_PER_PAGE}`);
      setMyApps(data);
      return data;
    } catch (err) {
      if (err.status === 401) sessionEnded();
      else setStatusMsg({ type: 'error', text: err.message });
      return null;
    }
  };

  // Keeps reloading until this application leaves APPLIED (the scorer moved it on),
  // or we have tried MAX_REFRESHES times. A resume with no readable text stays APPLIED,
  // so the limit guarantees this always stops.
  function refreshUntilReviewed(applicationId, triesLeft = MAX_REFRESHES) {
    stopAutoRefresh();
    refreshTimer.current = setTimeout(async () => {
      refreshTimer.current = null;
      const data = await loadMyApps();
      // Newest first, so a new application is always on page 0, which is what loadMyApps() loads.
      const app = data?.items.find((a) => a.id === applicationId);
      if (app?.stage === 'APPLIED' && triesLeft > 1) {
        refreshUntilReviewed(applicationId, triesLeft - 1);
      } else if (app && app.stage !== 'APPLIED') {
        setAnnouncement(`Application #${app.id} has been processed and is now under review.`);
      }
    }, REFRESH_EVERY_MS);
  }

  // Called whenever someone becomes logged in (page load with a valid cookie, or the login form).
  const startSession = (loggedInUser) => {
    setUser(loggedInUser);
    if (loggedInUser.role === 'CANDIDATE') loadMyApps();
  };

  /** One page of the public job board (newest first). */
  const loadJobs = (page) =>
    api(`/jobs?page=${page}&size=${JOBS_PER_PAGE}`)
      .then((data) => {
        setJobPage(data);
        // Pre-select the first job on the first load only; turning pages keeps the current choice.
        setSelectedJob((current) => current ?? data.items[0] ?? null);
      })
      .catch((err) => setStatusMsg({ type: 'error', text: err.message }))
      .finally(() => setJobsLoaded(true));

  // On page load: the public job board, and "am I already logged in?" (the cookie may still be valid)
  useEffect(() => {
    loadJobs(0);

    if (!openedWithResetLink) {
      api('/auth/me')
        .then(startSession)
        .catch(() => setUser(null)); // 401 = not logged in, that is fine
    }
    // The same for a reset link pasted into this tab while it is open (only the #fragment changes).
    const onHashChange = () => {
      if (!RESET_LINK.test(window.location.hash)) return;
      stopAutoRefresh();
      setUser(null);
      setMyApps(EMPTY_PAGE);
      setResumeFile(null);
    };
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, [openedWithResetLink]); // never changes: runs once, on page load

  const handleLoggedIn = (loggedInUser) => {
    setStatusMsg({ type: '', text: '' });
    startSession(loggedInUser);
  };

  const handleLogout = async () => {
    try {
      await api('/auth/logout', { method: 'POST' });
    } catch {
      // Even if the server is unreachable, forget the user on this screen.
    }
    stopAutoRefresh();
    setUser(null);
    setMyApps(EMPTY_PAGE);
    setResumeFile(null);
    setStatusMsg({ type: 'success', text: 'You have been logged out.' });
  };

  // The server already deleted everything and cleared the login cookie: just forget the user here.
  const handleAccountDeleted = () => {
    stopAutoRefresh();
    setUser(null);
    setMyApps(EMPTY_PAGE);
    setResumeFile(null);
    setStatusMsg({ type: 'success', text: 'Your account and all your data have been deleted.' });
  };

  const handleFileChange = (e) => {
    const file = e.target.files?.[0] ?? null;
    if (!file) {
      setResumeFile(null);
      return;
    }
    const isPdf = file.type === 'application/pdf' || file.name.toLowerCase().endsWith('.pdf');
    if (!isPdf) {
      setStatusMsg({ type: 'error', text: 'Only PDF files are allowed.' });
      e.target.value = '';
      setResumeFile(null);
      return;
    }
    if (file.size > MAX_RESUME_BYTES) {
      setStatusMsg({ type: 'error', text: 'Resume is larger than 10MB.' });
      e.target.value = '';
      setResumeFile(null);
      return;
    }
    setStatusMsg({ type: '', text: '' });
    setResumeFile(file);
  };

  const handleApply = async (e) => {
    e.preventDefault();
    const form = e.currentTarget;
    if (!selectedJob || !resumeFile) {
      setStatusMsg({ type: 'error', text: 'Please select a job and upload a PDF resume.' });
      return;
    }

    setSubmitting(true);
    setStatusMsg({ type: '', text: '' });

    // No candidate id here: the server takes it from the login cookie.
    const formData = new FormData();
    formData.append('jobId', selectedJob.id);
    formData.append('resume', resumeFile);

    try {
      const result = await api('/applications', { method: 'POST', body: formData });
      setStatusMsg({
        type: 'success',
        text: `Application #${result.id} submitted! The recruiter will review it shortly.`,
      });
      setResumeFile(null);
      form.reset();
      await loadMyApps(0); // page 0 = newest: shows it straight away as "Applied"
      refreshUntilReviewed(result.id); // then switches to "Under review" once scored
    } catch (err) {
      if (err.status === 401) sessionEnded();
      else setStatusMsg({ type: 'error', text: err.message });
    } finally {
      setSubmitting(false);
    }
  };

  // Only checks the page of applications on screen. The server refuses a second application
  // to the same job anyway (409), so a miss here just means the message comes from the server.
  const alreadyApplied = selectedJob && myApps.items.some((a) => a.jobId === selectedJob.id);

  // ---------------------------------------------------------------- right-hand column
  let rightColumn;
  if (user === undefined) {
    rightColumn = (
      <section className="card">
        <p className="muted">Checking your login…</p>
      </section>
    );
  } else if (user === null) {
    rightColumn = <AuthPanel onLoggedIn={handleLoggedIn} />;
  } else if (!isCandidate) {
    rightColumn = (
      <section className="card">
        <h2>Recruiter account</h2>
        <p className="muted">
          This portal is for candidates. Please use the Recruiter Dashboard to manage your jobs.
        </p>
      </section>
    );
  } else {
    rightColumn = (
      <>
        <section className="card">
          <h2 ref={applyTitle} tabIndex={-1}>Apply for Selected Role</h2>
          {!selectedJob ? (
            <p className="muted">Select a job on the left to apply.</p>
          ) : alreadyApplied ? (
            <div className="selected-banner">
              You have already applied for <strong>{selectedJob.title}</strong>. See its status
              below.
            </div>
          ) : (
            <form onSubmit={handleApply} className="apply-form">
              <div className="selected-banner">
                Applying for: <strong>{selectedJob.title}</strong> (Job #{selectedJob.id})
              </div>

              <label>
                Upload Resume (PDF only, max 10MB)
                <input
                  type="file"
                  accept=".pdf,application/pdf"
                  onChange={handleFileChange}
                  required
                />
              </label>

              <button type="submit" className="submit-btn" disabled={submitting}>
                {submitting ? 'Uploading…' : 'Submit Application'}
              </button>
            </form>
          )}
        </section>
        <MyApplications applications={myApps} onPageChange={loadMyApps} />
        <DeleteAccount onDeleted={handleAccountDeleted} />
      </>
    );
  }

  return (
    <div className="portal-container">
      <header className="portal-header">
        <div>
          <h1>
            <span className="brand">Smart ATS</span> <span className="page-name">Candidate Career Portal</span>
          </h1>
          <p>Browse open engineering roles and apply with your PDF resume. A recruiter reviews every match.</p>
        </div>
        {user ? (
          <div className="user-box">
            <span className="signed-in">Signed in as <strong>{user.fullName}</strong></span>
            <button type="button" className="logout-btn" onClick={handleLogout}>
              Log out
            </button>
          </div>
        ) : (
          <a className="header-link" href={DASHBOARD_URL} target="_blank" rel="noopener noreferrer">
            Recruiter login <span aria-hidden="true">↗</span>
            <span className="visually-hidden"> (opens in a new tab)</span>
          </a>
        )}
      </header>

      <main>
      <p className="visually-hidden" aria-live="polite">{announcement}</p>
      {statusMsg.text && (
        <div
          className={`banner ${statusMsg.type}`}
          role={statusMsg.type === 'error' ? 'alert' : 'status'}
        >
          {statusMsg.text}
        </div>
      )}

      <div className="portal-grid">
        {/* Left: Open Jobs List (public, no login needed) */}
        <section className="card">
          <h2>Open Positions{jobsLoaded && ` (${jobPage.totalItems})`}</h2>
          {!jobsLoaded ? (
            <p className="muted" role="status">Loading open positions…</p>
          ) : jobPage.items.length === 0 ? (
            <p className="muted">No open positions available right now.</p>
          ) : (
            <div className="jobs-stack">
              {jobPage.items.map((job) => (
                // The title is the real button (keyboard + screen readers); CSS stretches its
                // click area over the whole card, so the mouse can still click anywhere on it.
                <div
                  key={job.id}
                  className={`job-item ${selectedJob?.id === job.id ? 'selected' : ''}`}
                >
                  <h3>
                    <button
                      type="button"
                      className="job-select"
                      aria-pressed={selectedJob?.id === job.id}
                      onClick={() => {
                        setSelectedJob(job);
                        setStatusMsg({ type: '', text: '' });
                        // Keyboard and screen-reader users land on the form for this job.
                        requestAnimationFrame(() => applyTitle.current?.focus());
                      }}
                    >
                      {job.title}
                    </button>
                  </h3>
                  <p className="job-desc">{job.description}</p>
                  <div className="skill-chips">
                    {job.requiredSkills?.map((skill) => (
                      <span key={skill} className="chip">
                        {skill}
                      </span>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          )}
          <Pager
            page={jobPage.page}
            totalPages={jobPage.totalPages}
            onChange={loadJobs}
            label="Open positions pages"
          />
        </section>

        {/* Right: login form, or apply form + my applications */}
        <div className="right-stack">{rightColumn}</div>
      </div>
      </main>
      <footer className="app-footer">
        Smart ATS · Only the recruiter of a job you apply to sees your resume, and you can delete your
        account and everything in it at any time.
      </footer>
    </div>
  );
}

export default App;
