/**
 * Previous / Next for one page of a list ({page, totalPages} from the API; page 0 = the first).
 * Hidden when everything fits on one page.
 */
export default function Pager({ page, totalPages, onChange, label }) {
  if (totalPages <= 1) return null;
  return (
    <nav className="pager" aria-label={label}>
      <button type="button" onClick={() => onChange(page - 1)} disabled={page === 0}>
        ← Previous
      </button>
      <span aria-live="polite">
        Page {page + 1} of {totalPages}
      </span>
      <button type="button" onClick={() => onChange(page + 1)} disabled={page >= totalPages - 1}>
        Next →
      </button>
    </nav>
  );
}
