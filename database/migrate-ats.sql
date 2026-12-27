-- ATS decision: a pass mark per job and the decision per application. Safe to run more than once.

ALTER TABLE jobs ADD COLUMN IF NOT EXISTS pass_mark INT NOT NULL DEFAULT 60
    CHECK (pass_mark BETWEEN 0 AND 100);

ALTER TABLE applications ADD COLUMN IF NOT EXISTS ats_decision VARCHAR(20)
    CHECK (ats_decision IN ('ADVANCED', 'NEEDS_REVIEW', 'REJECTED', 'OVERRIDDEN'));

-- Step 2: scoring against the whole job description keeps its reasons.
ALTER TABLE applications ADD COLUMN IF NOT EXISTS score_breakdown JSONB;
