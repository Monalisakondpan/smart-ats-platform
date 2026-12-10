import Pager from './Pager';

// Friendly words for the candidate. "REJECTED" is the recruiter's word, not the candidate's.
const STAGE_LABELS = {
  APPLIED: 'Applied',
  SCREENING: 'Under review',
  INTERVIEW: 'Interview',
  OFFER: 'Offer',
  REJECTED: 'Not selected',
};

/** One page of the logged-in candidate's own applications (from GET /api/applications/mine). */
export default function MyApplications({ applications, onPageChange }) {
  return (
    <section className="card">
      <h2>My Applications ({applications.totalItems})</h2>
      {applications.items.length === 0 ? (
        <p className="muted">You have not applied to any job yet.</p>
      ) : (
        <ul className="my-apps">
          {applications.items.map((app) => (
            <li key={app.id} className="my-app">
              <div>
                <strong>{app.jobTitle || `Job #${app.jobId}`}</strong>
                <div className="muted small">
                  Applied {new Date(app.appliedAt).toLocaleDateString()}
                  {app.jobStatus === 'CLOSED' && ' · this job is now closed'}
                </div>
              </div>
              <span className={`stage stage-${app.stage.toLowerCase()}`}>
                {STAGE_LABELS[app.stage] || app.stage}
              </span>
            </li>
          ))}
        </ul>
      )}
      <Pager
        page={applications.page}
        totalPages={applications.totalPages}
        onChange={onPageChange}
        label="My applications pages"
      />
    </section>
  );
}
