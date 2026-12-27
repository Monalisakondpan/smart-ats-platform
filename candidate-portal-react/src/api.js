// One place for every call to the Java service, so login rules are applied the same way everywhere.

export const API_BASE = import.meta.env.VITE_API_URL || 'http://localhost:8080/api';
// The recruiter dashboard, linked from the header.
export const DASHBOARD_URL = import.meta.env.VITE_DASHBOARD_URL || 'http://localhost:4200';

/** An error from the server, with the HTTP status (401 = not logged in, 403, 409, ...). */
export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

/** A list with nothing loaded yet, in the API's page shape. */
export const EMPTY_PAGE = { items: [], page: 0, size: 0, totalItems: 0, totalPages: 0 };

/**
 * fetch() with our two security rules built in:
 *  1. credentials: 'include'  -> the browser sends the HttpOnly login cookie
 *     (JavaScript can never read that cookie; the browser just attaches it).
 *  2. X-Requested-With on every change (POST/PATCH...) -> the server's CSRF check
 *     (CsrfHeaderFilter) refuses changes without it.
 *  3. X-ATS-App: candidate on every call -> the server uses the candidate login cookie, so a
 *     recruiter logged in on the dashboard in the same browser is never mixed up with you.
 * Returns the parsed JSON (or null for an empty reply). Throws ApiError on any non-2xx.
 */
export async function api(path, { method = 'GET', body, json } = {}) {
  const headers = { 'X-ATS-App': 'candidate' };
  if (method !== 'GET') headers['X-Requested-With'] = 'XMLHttpRequest';

  let payload = body; // FormData (file upload) is sent as-is; the browser sets its Content-Type
  if (json !== undefined) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(json);
  }

  let response;
  try {
    response = await fetch(`${API_BASE}${path}`, {
      method,
      headers,
      body: payload,
      credentials: 'include',
    });
  } catch {
    throw new ApiError(0, 'Could not reach the server. Is the Java service running on port 8080?');
  }

  const data = await response.json().catch(() => null);
  if (!response.ok) {
    throw new ApiError(response.status, data?.error || `Request failed (${response.status}).`);
  }
  return data;
}
