// Load test for the Java API, run with k6 (https://k6.io) inside the Docker network.
// See docs/performance.md for how to run it and the latest results.
//
// Three kinds of users at once, each at a fixed number of requests per second ("arrival rate"),
// so a slow server cannot quietly lower the load the way a fixed number of users would:
//   browse     anyone opening the public job board
//   recruiter  a recruiter opening the ranked candidates of their job
//   apply      a new candidate signing up and uploading a resume (bcrypt + file + queue)
import http from 'k6/http';
import { check, fail } from 'k6';
import exec from 'k6/execution';
import { Rate } from 'k6/metrics';

const BASE = __ENV.BASE_URL || 'http://core-service:8080/api';
const JOB_ID = __ENV.JOB_ID || fail('Set JOB_ID (printed by loadtest/setup.sql)');
const RATE = Number(__ENV.RATE || 1); // multiplies every rate below: RATE=2 = twice the load
const DURATION = __ENV.DURATION || '1m';
// Optional: sign-ups per second on their own (default 2 x RATE), to tell their cost apart from the rest.
const APPLY_RATE = __ENV.APPLY_RATE ? Number(__ENV.APPLY_RATE) : 2 * RATE;
const PDF = open('./resume.pdf', 'b');
const CHANGE = { 'X-Requested-With': 'XMLHttpRequest' }; // the API's CSRF check
// Share of sign-ups the password-hashing bulkhead answered with 503 "busy, try again".
const signupsTurnedAway = new Rate('signups_turned_away');

function rate(perSecond, scenario) {
  return {
    executor: 'constant-arrival-rate', exec: scenario, rate: Math.max(1, Math.round(perSecond)),
    timeUnit: '1s', duration: DURATION, preAllocatedVUs: 50, maxVUs: 1000,
  };
}

export const options = {
  scenarios: {
    browse: rate(50 * RATE, 'browse'),
    recruiter: rate(10 * RATE, 'recruiter'),
    apply: rate(APPLY_RATE, 'apply'),
  },
  // The test "fails" (exit code 99) if any of these is broken, so it can gate a release.
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{scenario:browse}': ['p(95)<300'],
    'http_req_duration{scenario:recruiter}': ['p(95)<500'],
    'http_req_duration{name:upload}': ['p(95)<1000'],
    // Sign-up hashes the password with bcrypt, which is slow on purpose (it slows down cracking).
    // A 503 from the bulkhead answers in milliseconds, so this only measures sign-ups that ran.
    'http_req_duration{name:sign up}': ['p(95)<1000'],
  },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

/** Runs once: the recruiter logs in; every recruiter request reuses that login cookie. */
export function setup() {
  const res = http.post(`${BASE}/auth/login`,
    JSON.stringify({ email: 'loadtest-recruiter@smartats.com', password: 'LoadTest-Recruiter-1' }),
    { headers: { 'Content-Type': 'application/json', ...CHANGE } });
  if (res.status !== 200) fail(`recruiter login failed: ${res.status} ${res.body}`);
  return { cookie: `ats_recruiter=${res.cookies.ats_recruiter[0].value}` };
}

export function browse() {
  const page = Math.floor(Math.random() * 3);
  const res = http.get(`${BASE}/jobs?page=${page}&size=10`, { tags: { name: 'job board' } });
  check(res, { 'job board 200': (r) => r.status === 200 });
}

export function recruiter(data) {
  const res = http.get(`${BASE}/applications/job/${JOB_ID}?page=0&size=20`,
    { headers: { Cookie: data.cookie }, tags: { name: 'ranked candidates' } });
  check(res, { 'ranked candidates 200': (r) => r.status === 200 });
}

export function apply() {
  // A new candidate every time. k6 keeps each virtual user's cookies, like a browser.
  const email = `load-${Date.now()}-${exec.scenario.iterationInTest}@example.com`;
  const signup = http.post(`${BASE}/auth/register`,
    JSON.stringify({ fullName: 'Load Test Candidate', email, password: 'LoadTest-Candidate-1' }),
    {
      headers: { 'Content-Type': 'application/json', ...CHANGE }, tags: { name: 'sign up' },
      // 503 "busy, try again" is the bulkhead doing its job, not an error; a real client retries.
      responseCallback: http.expectedStatuses(201, 503),
    });
  check(signup, { 'sign up 201 or 503 busy': (r) => r.status === 201 || r.status === 503 });
  signupsTurnedAway.add(signup.status === 503);
  if (signup.status !== 201) return;

  const upload = http.post(`${BASE}/applications`,
    { jobId: JOB_ID, resume: http.file(PDF, 'resume.pdf', 'application/pdf') },
    { headers: CHANGE, tags: { name: 'upload' } });
  check(upload, { 'upload 201': (r) => r.status === 201 });

  const mine = http.get(`${BASE}/applications/mine`, { tags: { name: 'my applications' } });
  check(mine, { 'my applications 200': (r) => r.status === 200 });
}
