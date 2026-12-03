import { useState, useEffect } from 'react';
import './App.css';

function App() {
  const [jobs, setJobs] = useState([]);
  const [selectedJob, setSelectedJob] = useState(null);
  const [candidateId, setCandidateId] = useState('2');
  const [resumeFile, setResumeFile] = useState(null);
  const [statusMsg, setStatusMsg] = useState({ type: '', text: '' });
  const [submitting, setSubmitting] = useState(false);

  const apiBase = import.meta.env.VITE_API_URL || 'http://localhost:8080/api';
  const MAX_RESUME_BYTES = 10 * 1024 * 1024; // matches Spring 10MB limit

  useEffect(() => {
    fetch(`${apiBase}/jobs`)
      .then((res) => res.json())
      .then((data) => {
        setJobs(data);
        if (data.length > 0) setSelectedJob(data[0]);
      })
      .catch(() =>
        setStatusMsg({ type: 'error', text: 'Could not connect to Java Core Service (port 8080).' })
      );
  }, []);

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

    const formData = new FormData();
    formData.append('jobId', selectedJob.id);
    formData.append('candidateId', candidateId);
    formData.append('resume', resumeFile);

    try {
      const response = await fetch(`${apiBase}/applications`, {
        method: 'POST',
        body: formData,
      });
      const result = await response.json().catch(() => ({}));

      if (!response.ok) {
        setStatusMsg({ type: 'error', text: result.error || 'Application failed.' });
      } else {
        setStatusMsg({
          type: 'success',
          text: `Application #${result.id} submitted! Your resume is being scored. The recruiter will see it shortly.`,
        });
        setResumeFile(null);
        form.reset();
      }
    } catch {
      setStatusMsg({ type: 'error', text: 'Network error submitting application.' });
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="portal-container">
      <header className="portal-header">
        <div>
          <h1>Smart ATS — Candidate Career Portal</h1>
          <p>Browse open engineering roles and upload your PDF resume for instant skill matching</p>
        </div>
        <span className="portal-badge">Candidate View</span>
      </header>

      {statusMsg.text && (
        <div className={`banner ${statusMsg.type}`}>{statusMsg.text}</div>
      )}

      <div className="portal-grid">
        {/* Left: Open Jobs List */}
        <section className="card">
          <h2>Open Positions ({jobs.length})</h2>
          {jobs.length === 0 ? (
            <p className="muted">No open positions available right now.</p>
          ) : (
            <div className="jobs-stack">
              {jobs.map((job) => (
                <div
                  key={job.id}
                  className={`job-item ${selectedJob?.id === job.id ? 'selected' : ''}`}
                  onClick={() => {
                    setSelectedJob(job);
                    setStatusMsg({ type: '', text: '' });
                  }}
                >
                  <h3>{job.title}</h3>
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
        </section>

        {/* Right: Application & PDF Upload Form */}
        <section className="card">
          <h2>Apply for Selected Role</h2>
          {selectedJob ? (
            <form onSubmit={handleApply} className="apply-form">
              <div className="selected-banner">
                Applying for: <strong>{selectedJob.title}</strong> (Job #{selectedJob.id})
              </div>

              <label>
                Candidate User ID
                <input
                  type="number"
                  min="1"
                  value={candidateId}
                  onChange={(e) => setCandidateId(e.target.value)}
                  required
                />
              </label>

              <label>
                Upload Resume (PDF only)
                <input
                  type="file"
                  accept=".pdf,application/pdf"
                  onChange={handleFileChange}
                  required
                />
              </label>

              <button type="submit" className="submit-btn" disabled={submitting}>
                {submitting ? 'Uploading & Queuing...' : 'Submit Application'}
              </button>
            </form>
          ) : (
            <p className="muted">Select a job on the left to apply.</p>
          )}
        </section>
      </div>
    </div>
  );
}

export default App;