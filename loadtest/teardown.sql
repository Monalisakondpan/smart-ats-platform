-- Takes the load-test job off the public job board. The test candidates and applications stay
-- until the database is reset; they belong to the load-test recruiter only.
UPDATE jobs SET status = 'CLOSED' WHERE title = 'Load Test Job' AND status = 'OPEN';
