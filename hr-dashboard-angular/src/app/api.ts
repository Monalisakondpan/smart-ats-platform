import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';

/** The Java core service. One place to change it. */
export const API_BASE = 'http://localhost:8080/api';

/** The candidate portal, linked from the header. */
export const PORTAL_URL = 'http://localhost:5173';

/** The logged-in person, as GET /api/auth/me returns it. */
export interface User {
  id: number;
  fullName: string;
  email: string;
  role: 'RECRUITER' | 'CANDIDATE';
}

/**
 * Runs on EVERY HttpClient request, so no call can forget the login rules:
 *  1. withCredentials -> the browser sends the HttpOnly login cookie
 *     (JavaScript never reads that cookie; the browser just attaches it).
 *  2. X-Requested-With on every change (POST/PATCH...) -> the server's CSRF check
 *     (CsrfHeaderFilter) refuses changes without it.
 *  3. X-ATS-App: recruiter on every call -> the server uses the recruiter login cookie, so a
 *     candidate logged in on the career portal in the same browser never replaces this login.
 * Only requests to our own API get these; any other URL is left alone.
 */
export const apiInterceptor: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith(API_BASE)) {
    return next(req);
  }
  const isChange = req.method !== 'GET' && req.method !== 'HEAD';
  return next(
    req.clone({
      withCredentials: true,
      setHeaders: isChange
        ? { 'X-ATS-App': 'recruiter', 'X-Requested-With': 'XMLHttpRequest' }
        : { 'X-ATS-App': 'recruiter' },
    })
  );
};

/** One page of a list, as every list endpoint returns it. page 0 = the first page. */
export interface Page<T> {
  items: T[];
  page: number;
  size: number;
  totalItems: number;
  totalPages: number;
}

/** A list with nothing loaded yet. */
export function emptyPage<T>(): Page<T> {
  return { items: [], page: 0, size: 0, totalItems: 0, totalPages: 0 };
}

/** The server's {"error": "..."} message, or a fallback. */
export function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof HttpErrorResponse) {
    if (err.status === 0) return 'Could not reach the server. Is the Java service running on port 8080?';
    if (typeof err.error?.error === 'string') return err.error.error;
  }
  return fallback;
}
