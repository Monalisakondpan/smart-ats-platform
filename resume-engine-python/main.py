import contextvars
import json
import logging
import os
import queue
import re
import threading
import time
from contextlib import asynccontextmanager, contextmanager
from datetime import UTC, datetime
from pathlib import Path

import pika
import psycopg2
from fastapi import FastAPI, HTTPException, Query, Response
from fastapi.middleware.cors import CORSMiddleware
from prometheus_client import Counter, Histogram, make_asgi_app
from pydantic import BaseModel, Field
from pypdf import PdfReader

import ai_analysis as ai
import ats_decision as ats
import jd_keywords
import screening_graph
import search_index
from dsa_matcher import CandidateRanking

# ---------------------------------------------------------------- logging
# The request ID of the upload that is being processed. Java puts it on the RabbitMQ message;
# every log line written while handling that message carries it, so one search finds the
# whole story of one resume across both services. A ContextVar is like a global, but each
# thread (and each asyncio task) sees its own value.
request_id_var: contextvars.ContextVar[str | None] = contextvars.ContextVar("request_id", default=None)
REQUEST_ID_HEADER = "x-request-id"
# Same rule as Java: anything else could forge fake fields in JSON logs ("log injection").
SAFE_REQUEST_ID = re.compile(r"[A-Za-z0-9-]{8,64}")


class RequestIdFilter(logging.Filter):
    """Adds the current request ID to every log record."""

    def filter(self, record: logging.LogRecord) -> bool:
        record.request_id = request_id_var.get() or "-"
        return True


class JsonFormatter(logging.Formatter):
    """One JSON object per line, with the same field names as the Java service's logs."""

    def format(self, record: logging.LogRecord) -> str:
        entry = {
            "@timestamp": datetime.fromtimestamp(record.created, UTC).isoformat(timespec="milliseconds"),
            "level": record.levelname,
            "logger_name": record.name,
            "message": record.getMessage(),
            "service": "resume-engine",
        }
        request_id = getattr(record, "request_id", "-")
        if request_id != "-":
            entry["requestId"] = request_id
        if record.exc_info:
            entry["stack_trace"] = self.formatException(record.exc_info)
        return json.dumps(entry, ensure_ascii=False)


def configure_logging(log_format: str) -> None:
    """LOG_FORMAT=json in Docker (machines read it); readable text when you run it yourself."""
    handler = logging.StreamHandler()
    handler.addFilter(RequestIdFilter())
    if log_format == "json":
        handler.setFormatter(JsonFormatter())
    else:
        handler.setFormatter(logging.Formatter("%(asctime)s [%(levelname)s] [%(request_id)s] %(message)s"))
    root = logging.getLogger()
    root.handlers = [handler]
    root.setLevel(logging.INFO)
    # uvicorn sets up its own text handlers before importing this file; send its lines through ours.
    # (uvicorn.access is left alone: "--no-access-log" switches it off, and must stay off.)
    for name in ("uvicorn", "uvicorn.error"):
        logging.getLogger(name).handlers = []
        logging.getLogger(name).propagate = True
    # The RabbitMQ library logs every connection step at INFO; only its warnings are worth reading.
    logging.getLogger("pika").setLevel(logging.WARNING)


configure_logging(os.getenv("LOG_FORMAT", "text").lower())
log = logging.getLogger("resume-engine")

# ---------------------------------------------------------------- config
# Every value can be overridden with an environment variable.
# Defaults match docker-compose.yml so local dev still works with zero setup.
DB_HOST = os.getenv("DB_HOST", "localhost")
DB_PORT = int(os.getenv("DB_PORT", "5433"))
DB_NAME = os.getenv("DB_NAME", "smart_ats_db")
DB_USER = os.getenv("DB_USER", "ats_admin")
DB_PASSWORD = os.getenv("DB_PASSWORD", "")  # no default in code: docker-compose passes it from .env

MQ_HOST = os.getenv("MQ_HOST", "localhost")
MQ_PORT = int(os.getenv("MQ_PORT", "5672"))
MQ_USER = os.getenv("MQ_USER", "ats_admin")
MQ_PASSWORD = os.getenv("MQ_PASSWORD", "")

UPLOADS_DIR = Path(
    os.getenv("UPLOADS_DIR", Path(__file__).resolve().parent.parent / "uploads")
).resolve()

CORS_ORIGINS = os.getenv("CORS_ORIGINS", "http://localhost:5173,http://localhost:4200").split(",")

# ---------------------------------------------------------------- AI analysis (optional)
# Any service that speaks the OpenAI chat-completions format. No key = AI analysis switched off;
# keyword scoring works exactly the same either way.
LLM_API_KEY = os.getenv("LLM_API_KEY", "").strip()
LLM_BASE_URL = os.getenv("LLM_BASE_URL", "https://api.groq.com/openai/v1")
LLM_MODEL = os.getenv("LLM_MODEL", "openai/gpt-oss-20b")
AI_ENABLED = bool(LLM_API_KEY)
AI_MAX_ATTEMPTS = 4
# At most one model call per this many seconds: free tiers limit requests (and tokens) per minute.
AI_MIN_INTERVAL_SECONDS = float(os.getenv("AI_MIN_INTERVAL_SECONDS", "3"))
AI_IDLE_POLL_SECONDS = 2.0

# ---------------------------------------------------------------- resume search index
# Local embedding model, no key needed. Off = no new resumes are indexed (search shows older ones).
SEARCH_INDEX_ENABLED = os.getenv("SEARCH_INDEX_ENABLED", "true").lower() == "true"
# ATS decision. An automatic rejection is told to the candidate only after the same delay Java
# uses for a recruiter's rejection (portal and email), so both read REJECTION_NOTICE_DELAY.
REJECTION_NOTICE_DELAY = ats.parse_duration(os.getenv("REJECTION_NOTICE_DELAY", "48h"))
# Write the candidate's rejection email to the outbox (Java's sender delivers it). Off without a mail server.
REJECTION_EMAIL_ENABLED = os.getenv("REJECTION_EMAIL_ENABLED", "true").lower() == "true"
INDEX_MAX_ATTEMPTS = 3

# ---------------------------------------------------------------- queues
# resume.parse.queue   new resumes. Java publishes here; the scoring workers read it.
# resume.parse.retry   waiting room. Nobody reads it: RabbitMQ holds each message RETRY_DELAY_MS,
#                      then moves it back to resume.parse.queue ("dead-lettering" after a timeout).
#                      So a retry never blocks a worker with sleep().
# resume.parse.failed  parked: needs a person. `python replay_failed.py` sends them back.
RESUME_QUEUE = "resume.parse.queue"
RETRY_QUEUE = "resume.parse.retry"
FAILED_QUEUE = "resume.parse.failed"
MAX_RETRIES = 5
RETRY_DELAY_MS = 10_000
# The main queue is a quorum queue: it counts how often each message was handed out without being
# confirmed (a worker died or lost its connection while working on it) in the x-delivery-count
# header. A message that was in progress during MAX_INTERRUPTIONS such events is parked instead of
# tried again: otherwise one PDF that crashes the worker would crash it forever (a "poison message").
MAX_INTERRUPTIONS = 2
# RabbitMQ's own backstop: after this many unconfirmed deliveries it parks the message itself.
DELIVERY_LIMIT = 3
# Worker threads, each with its own RabbitMQ connection (pika connections are not thread-safe).
SCORING_WORKERS = max(1, int(os.getenv("SCORING_WORKERS", "2")))

# Declared by both services, so the queues exist whichever starts first. RabbitMQ refuses a declare
# whose settings differ from the existing queue, so resume.parse.queue and resume.parse.failed
# must stay identical to core-service-java RabbitMQConfig (test_queue_contract.py checks this).
# Order matters: a dead-letter target is declared before the queue that sends to it.
QUEUE_ARGUMENTS = {
    FAILED_QUEUE: {},
    RESUME_QUEUE: {
        "x-queue-type": "quorum",
        "x-delivery-limit": DELIVERY_LIMIT,
        "x-dead-letter-exchange": "",
        "x-dead-letter-routing-key": FAILED_QUEUE,
    },
    RETRY_QUEUE: {
        "x-message-ttl": RETRY_DELAY_MS,
        "x-dead-letter-exchange": "",
        "x-dead-letter-routing-key": RESUME_QUEUE,
    },
}

# In-memory ranking per job. Guarded by a lock: worker thread writes, API thread reads.
# The database is the source of truth; this is rebuilt from it on startup.
job_rankings: dict[int, CandidateRanking] = {}
rankings_lock = threading.Lock()

# Numbers of the workers that are connected to RabbitMQ right now; read by /health/ready.
connected_workers: set[int] = set()
workers_lock = threading.Lock()


# ---------------------------------------------------------------- metrics
# Read by Prometheus from /metrics/ (port 8000, only reachable inside Docker).
# Labels are a small fixed set; never an application id (every value = a new time series).
RESUMES_PROCESSED = Counter(
    "ats_resumes_processed",  # published as ats_resumes_processed_total
    "Resume messages handled, by outcome",
    ["outcome"],  # done | no_text (scanned PDF) | failed | retried | deleted (account erased)
)
PROCESSING_SECONDS = Histogram(
    "ats_resume_processing_seconds",
    "Time to read, score and save one resume",
    buckets=(0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30),
)
# Create every outcome at 0 now. A counter that first appears already at 1 has no earlier value
# to compare with, so Prometheus' increase() would miss that first resume.
for _outcome in ("done", "no_text", "failed", "retried", "deleted"):
    RESUMES_PROCESSED.labels(outcome=_outcome)


AI_ANALYSES = Counter(
    "ats_ai_analyses",  # published as ats_ai_analyses_total
    "AI resume analyses, by outcome",
    ["outcome"],  # done | retried | failed
)
for _outcome in ("done", "retried", "failed"):
    AI_ANALYSES.labels(outcome=_outcome)
AI_UNVERIFIED = Counter(
    "ats_ai_unverified_evidence",
    "Skills the model called found, with a quote that is not in the resume (dropped)",
)
AI_TOKENS = Counter("ats_ai_tokens", "Tokens sent to and received from the model", ["kind"])
for _kind in ("prompt", "completion"):
    AI_TOKENS.labels(kind=_kind)
AI_REQUEST_SECONDS = Histogram(
    "ats_ai_request_seconds",
    "Time for one model call",
    buckets=(0.25, 0.5, 1, 2, 4, 8, 15, 30),
)


RESUMES_INDEXED = Counter(
    "ats_search_indexed",
    "Resumes split into passages and embedded for search, by outcome",
    ["outcome"],  # done | retried | failed
)
for _outcome in ("done", "retried", "failed"):
    RESUMES_INDEXED.labels(outcome=_outcome)
EMBEDDING_SECONDS = Histogram(
    "ats_embedding_seconds",
    "Time to embed one resume's passages, or one search question",
    ["kind"],  # resume | query
    buckets=(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5),
)


class PermanentError(Exception):
    """Retrying will never help (bad file, missing job, bad message)."""


class ApplicationGone(Exception):
    """The application was deleted (the candidate erased their account) while its message waited.
    Nothing is broken and there is nothing to score: drop the message quietly, do not park it."""


def application_exists(application_id: int) -> bool:
    with db_cursor() as cur:
        cur.execute("SELECT 1 FROM applications WHERE id = %s;", (application_id,))
        return cur.fetchone() is not None


# ---------------------------------------------------------------- database
# Connections are reused. Opening one costs ~5 ms (network + password check), a third of the
# time to score one resume (measured, see docs/performance.md). Idle ones wait here; at most one
# per worker plus one (health checks) is kept, any extra is closed after use.
_idle_connections: queue.LifoQueue = queue.LifoQueue(maxsize=SCORING_WORKERS + 3)  # + health, AI, indexer


def _connect():
    return psycopg2.connect(host=DB_HOST, port=DB_PORT, dbname=DB_NAME, user=DB_USER, password=DB_PASSWORD)


def _checkout():
    """An idle connection that still works, or a new one. Never waits for another thread."""
    while True:
        try:
            conn = _idle_connections.get_nowait()
        except queue.Empty:
            return _connect()
        try:
            # Idle connections die when the database restarts. A quick ping (~0.2 ms) finds out
            # now, instead of failing the resume that would have used it.
            with conn.cursor() as cur:
                cur.execute("SELECT 1")
            conn.rollback()
            return conn
        except psycopg2.Error:
            conn.close()  # dead: drop it and try the next one


@contextmanager
def db_cursor():
    """A cursor on a reused connection. Commits on success, rolls back on error.
    A connection that hit a database error is closed, never handed out again."""
    conn = _checkout()
    broken = False
    try:
        # "with conn" = commit on success / rollback on error; the cursor closes itself
        with conn, conn.cursor() as cur:
            yield cur
    except (psycopg2.OperationalError, psycopg2.InterfaceError):
        broken = True
        raise
    finally:
        if broken or conn.closed:
            conn.close()
        else:
            try:
                _idle_connections.put_nowait(conn)
            except queue.Full:
                conn.close()


# ---------------------------------------------------------------- resume processing
def extract_text_from_pdf(pdf_path: Path) -> str:
    try:
        reader = PdfReader(str(pdf_path))
        return "\n".join((page.extract_text() or "") for page in reader.pages)
    except Exception as exc:  # corrupt / encrypted / not a PDF
        raise PermanentError(f"Cannot read PDF: {exc}") from exc


def resume_path(resume_file: str) -> Path:
    pdf_path = (UPLOADS_DIR / resume_file).resolve()
    # Never read outside the uploads folder, whatever the message or database says.
    if not pdf_path.is_relative_to(UPLOADS_DIR):
        raise PermanentError(f"Path escapes uploads dir: {resume_file}")
    if not pdf_path.is_file():
        raise PermanentError(f"File not found: {pdf_path}")
    return pdf_path


def queue_rejection_email(cur, application_id: int) -> None:
    """Writes an automatic rejection's email to the outbox, due after the notice delay.

    Call inside the transaction that rejects, so the email exists exactly when the rejection does.
    """
    if not REJECTION_EMAIL_ENABLED:
        return
    cur.execute(
        """
        INSERT INTO outbox_events (channel, application_id, payload, deliver_after, created_at)
        SELECT 'EMAIL', a.id,
               jsonb_build_object('eventId', gen_random_uuid()::text, 'toStage', 'REJECTED',
                                  'jobTitle', j.title, 'candidateName', u.full_name,
                                  'candidateEmail', u.email),
               now() + make_interval(secs => %s), now()
        FROM applications a JOIN jobs j ON j.id = a.job_id JOIN users u ON u.id = a.candidate_id
        WHERE a.id = %s;
        """,
        (REJECTION_NOTICE_DELAY.total_seconds(), application_id),
    )


def cancel_rejection_email(cur, application_id: int) -> None:
    """Takes back a rejection email that has not gone out yet (the same rule as Java's overrule)."""
    cur.execute(
        "DELETE FROM outbox_events WHERE application_id = %s AND channel = 'EMAIL' AND status = 'PENDING' "
        "AND payload->>'toStage' = 'REJECTED';",
        (application_id,),
    )


# The stage each automatic decision leaves an application in. While the application is still
# exactly there, no person has acted on it, and the ATS may revise its own decision.
_UNTOUCHED = {ats.ADVANCED: ("SCREENING", "APPLIED"), ats.NEEDS_REVIEW: ("APPLIED", None),
              ats.REJECTED: ("REJECTED", "APPLIED")}


def rescore_with_evidence(cur, application_id: int, verdicts: list[dict], force_review: bool = False) -> str | None:
    """After the AI analysis: weigh the score by its checked evidence and, if no person has acted
    on the application yet, revise the ATS decision. With force_review (evidence that did not
    check out) the revision is always NEEDS_REVIEW: the machine does not decide on it.
    Returns the new decision, or None.
    """
    cur.execute(
        """
        SELECT a.stage, a.previous_stage, a.ats_decision, a.score_breakdown, j.pass_mark
        FROM applications a JOIN jobs j ON j.id = a.job_id WHERE a.id = %s FOR UPDATE OF a;
        """,
        (application_id,),
    )
    row = cur.fetchone()
    if row is None or not row[3]:
        return None  # deleted, or scored before breakdowns existed: nothing to weigh
    stage, previous_stage, decision, breakdown, pass_mark = row
    if isinstance(breakdown, str):
        breakdown = json.loads(breakdown)

    score, breakdown = jd_keywords.apply_ai_evidence(breakdown, verdicts)
    cur.execute("UPDATE applications SET match_score = %s, score_breakdown = %s::jsonb WHERE id = %s;",
                (score, json.dumps(breakdown), application_id))

    untouched = decision in _UNTOUCHED and _UNTOUCHED[decision] == (stage, previous_stage)
    if not untouched:
        return None  # a recruiter moved or overruled it: their decision stands, only the score changed
    revised = ats.NEEDS_REVIEW if force_review else ats.decide(score, pass_mark, has_text=True)
    if revised == decision:
        return None

    new_stage = ats.NEXT_STAGE[revised]
    # The ATS's first decision was provisional: the stage "before" is APPLIED, as if it had decided
    # once. So a revised rejection shows the candidate APPLIED during the notice delay, never the
    # SCREENING the first decision gave for a moment.
    cur.execute(
        """
        UPDATE applications
        SET ats_decision = %s,
            previous_stage = CASE WHEN stage <> %s THEN 'APPLIED' ELSE previous_stage END,
            stage_changed_at = CASE WHEN stage <> %s THEN now() ELSE stage_changed_at END,
            stage = %s
        WHERE id = %s;
        """,
        (revised, new_stage, new_stage, new_stage, application_id),
    )
    if decision == ats.REJECTED:
        cancel_rejection_email(cur, application_id)
    if revised == ats.REJECTED:
        queue_rejection_email(cur, application_id)
    log.info("Application #%s: AI evidence moved the score to %s%%, ATS decision %s -> %s",
             application_id, score, decision, revised)
    return revised


_graphs: dict[int, object] = {}


def _graph_for(client):
    """One compiled screening graph per model client (compiling is cheap, but once is enough)."""
    if id(client) not in _graphs:
        _graphs[id(client)] = screening_graph.build(client)
    return _graphs[id(client)]


def propose_next_stage(cur, application_id: int, model: str, reason: str) -> None:
    """The graph's PROPOSE_INTERVIEW: a suggestion for the job's recruiter, never a stage change.

    It appears in the dashboard's approval panel like the assistant's suggestions; the recruiter
    approves (the normal, rule-checked move) or declines. Only one open suggestion per application
    (the database's unique index), so a re-run analysis adds nothing.
    """
    cur.execute(
        """
        INSERT INTO ai_suggestions (application_id, from_stage, to_stage, reason, model, requested_by, created_at)
        SELECT a.id, a.stage, CASE a.stage WHEN 'APPLIED' THEN 'SCREENING' ELSE 'INTERVIEW' END,
               %s, %s, j.recruiter_id, now()
        FROM applications a JOIN jobs j ON j.id = a.job_id
        WHERE a.id = %s AND a.stage IN ('APPLIED', 'SCREENING')
        ON CONFLICT DO NOTHING;
        """,
        ("AI screening: " + reason, model, application_id),
    )


def process_resume_event(payload: dict) -> str:
    try:
        application_id = int(payload["applicationId"])
        job_id = int(payload["jobId"])
        resume_file = str(payload["resumeFileName"])
    except (KeyError, TypeError, ValueError) as exc:
        raise PermanentError(f"Bad message shape: {exc}") from exc

    try:
        pdf_path = resume_path(resume_file)
    except PermanentError:
        # A missing file is a real problem, unless the whole application was deleted with it.
        # (Only checked on this rare path, so a normal resume costs no extra query.)
        if not application_exists(application_id):
            raise ApplicationGone(f"Application #{application_id} was deleted") from None
        raise

    log.info("Processing application #%s -> %s", application_id, resume_file)

    resume_text = extract_text_from_pdf(pdf_path)
    has_text = bool(resume_text.strip())
    if not has_text:
        # Scanned / image PDF. We have no OCR yet. Mark it so a human reads it.
        log.warning("Application #%s: no extractable text (scanned PDF?)", application_id)
    parse_status = "DONE" if has_text else "NO_TEXT"

    with db_cursor() as cur:
        cur.execute("SELECT required_skills, pass_mark, title, description FROM jobs WHERE id = %s;", (job_id,))
        row = cur.fetchone()
        if row is None:
            raise PermanentError(f"Job #{job_id} not found")
        required_skills, pass_mark, title, description = row[0] or [], row[1], row[2], row[3]

        # Scored against the whole job: required skills, plus tech terms in its description and title.
        jd = jd_keywords.score_against_jd(title, description, required_skills, resume_text)
        score, matched_skills = jd.score, jd.required_matched
        breakdown = json.dumps(jd.breakdown())

        # The ATS decision: pass mark met -> SCREENING, far below it -> REJECTED, else a person decides.
        decision = ats.decide(score, pass_mark, has_text, jd.has_keywords)
        new_stage = ats.NEXT_STAGE[decision]

        # Only an APPLIED application is decided. If a recruiter already moved it, their decision
        # stands (and a replayed message changes nothing). previous_stage and stage_changed_at
        # record a move like Java does for recruiters. The CTE locks the row and keeps its old
        # stage, so RETURNING tells us whether this update was the one that decided it.
        cur.execute(
            """
            WITH old AS (SELECT stage FROM applications WHERE id = %s FOR UPDATE)
            UPDATE applications a
            SET match_score = %s,
                extracted_skills = %s,
                score_breakdown = %s::jsonb,
                parse_status = %s,
                ats_decision = CASE WHEN old.stage = 'APPLIED' THEN %s ELSE a.ats_decision END,
                previous_stage = CASE WHEN old.stage = 'APPLIED' AND %s <> 'APPLIED'
                                      THEN old.stage ELSE a.previous_stage END,
                stage_changed_at = CASE WHEN old.stage = 'APPLIED' AND %s <> 'APPLIED'
                                        THEN now() ELSE a.stage_changed_at END,
                stage = CASE WHEN old.stage = 'APPLIED' THEN %s ELSE a.stage END
            FROM old
            WHERE a.id = %s
            RETURNING old.stage;
            """,
            (application_id, score, matched_skills, breakdown, parse_status, decision,
             new_stage, new_stage, new_stage, application_id),
        )
        updated = cur.fetchone()
        if updated is None:  # deleted between reading the file and saving the score
            raise ApplicationGone(f"Application #{application_id} was deleted")
        decided_now = updated[0] == "APPLIED"

        # The rejection email, in the same transaction, held back like a recruiter's rejection.
        if decided_now and decision == ats.REJECTED:
            queue_rejection_email(cur, application_id)

        # Put it on the AI worker's to-do list, in the same transaction as the score. Scoring
        # never waits for the model: that happens later, at the pace the model service allows.
        # A replayed message does not queue it twice.
        if AI_ENABLED and has_text:
            cur.execute("INSERT INTO ai_analyses (application_id) VALUES (%s) ON CONFLICT DO NOTHING;",
                        (application_id,))
        # The same for the search index (a replayed message re-indexes: same result, no duplicates).
        if SEARCH_INDEX_ENABLED and has_text:
            cur.execute("INSERT INTO search_index_queue (application_id) VALUES (%s) ON CONFLICT DO NOTHING;",
                        (application_id,))

    with rankings_lock:
        job_rankings.setdefault(job_id, CandidateRanking()).push(score, application_id, resume_file)

    log.info("Application #%s scored %s%% (%s) | ATS: %s | matched: %s",
             application_id, score, parse_status, decision if decided_now else "already decided", matched_skills)
    return parse_status


def mark_failed(body: bytes) -> None:
    """Best effort: tell the database this application could not be scored."""
    try:
        application_id = int(json.loads(body.decode("utf-8"))["applicationId"])
        with db_cursor() as cur:
            cur.execute(
                "UPDATE applications SET parse_status = 'FAILED' WHERE id = %s AND parse_status = 'PENDING';",
                (application_id,),
            )
    except Exception as exc:
        log.warning("Could not mark application as FAILED: %s", exc)


def rebuild_rankings() -> None:
    """After a restart the in-memory ranking is empty. Refill it from the database."""
    try:
        with db_cursor() as cur:
            cur.execute(
                "SELECT job_id, id, match_score, resume_file_path FROM applications "
                "WHERE parse_status IN ('DONE', 'NO_TEXT');"
            )
            rows = cur.fetchall()
    except Exception as exc:
        log.warning("Could not rebuild rankings (is the database migrated?): %s", exc)
        return
    with rankings_lock:
        for job_id, application_id, score, resume in rows:
            job_rankings.setdefault(job_id, CandidateRanking()).push(float(score or 0), application_id, resume)
    log.info("Rebuilt rankings from %s applications", len(rows))


# ---------------------------------------------------------------- RabbitMQ consumer
def _publish(channel, queue: str, body: bytes, headers: dict) -> None:
    channel.basic_publish(
        exchange="",
        routing_key=queue,
        body=body,
        properties=pika.BasicProperties(
            delivery_mode=2, content_type="application/json", headers=headers
        ),
    )


def carry_headers(headers: dict) -> dict:
    """Our own headers, for a message we publish again. RabbitMQ's x-... bookkeeping
    (delivery count, dead-letter history) belongs to the old copy; the request ID stays."""
    return {k: v for k, v in headers.items() if not k.startswith("x-") or k == REQUEST_ID_HEADER}


def park(channel, method, headers: dict, body: bytes, reason: str) -> None:
    """Move a message to resume.parse.failed for a person, and say so in the database."""
    log.error("Parking message in %s: %s", FAILED_QUEUE, reason)
    mark_failed(body)
    _publish(channel, FAILED_QUEUE, body, {**carry_headers(headers), "error": reason[:500]})
    RESUMES_PROCESSED.labels(outcome="failed").inc()
    channel.basic_ack(delivery_tag=method.delivery_tag)


def request_id_from(headers: dict) -> str | None:
    value = headers.get(REQUEST_ID_HEADER)
    if isinstance(value, bytes):
        value = value.decode("utf-8", errors="replace")
    return value if isinstance(value, str) and SAFE_REQUEST_ID.fullmatch(value) else None


def handle_message(channel, method, properties, body) -> None:
    headers = dict(properties.headers or {})
    token = request_id_var.set(request_id_from(headers))
    try:
        _handle_message(channel, method, headers, body)
    finally:
        request_id_var.reset(token)  # the next message must not inherit this ID


def _handle_message(channel, method, headers: dict, body: bytes) -> None:
    retries = int(headers.get("retries", 0))
    interruptions = int(headers.get("x-delivery-count", 0))  # set by the quorum queue

    if interruptions >= MAX_INTERRUPTIONS:
        park(channel, method, headers, body,
             f"Was being processed {interruptions} times when a worker stopped or lost its connection")
        return

    # Publish first, then ack. If the worker dies in between, RabbitMQ delivers the message again:
    # a resume can be scored twice, never lost. Scoring is idempotent (same file, same result), so
    # twice is harmless.
    try:
        payload = json.loads(body.decode("utf-8"))
        with PROCESSING_SECONDS.time():  # recorded even when it fails
            parse_status = process_resume_event(payload)

    except ApplicationGone as exc:
        # Not a failure: the candidate deleted their data. Never mark_failed (there is no row).
        log.info("Skipping message: %s", exc)
        RESUMES_PROCESSED.labels(outcome="deleted").inc()
        channel.basic_ack(delivery_tag=method.delivery_tag)

    except (PermanentError, json.JSONDecodeError, UnicodeDecodeError) as exc:
        # Can never succeed (bad file, missing job, bad message): park it at once.
        park(channel, method, headers, body, f"Permanent failure: {exc}")

    except Exception as exc:  # likely temporary (database down, etc.)
        if retries >= MAX_RETRIES:
            park(channel, method, headers, body, f"Gave up after {retries} retries: {exc}")
        else:
            log.warning("Temporary failure, retry %s/%s in %ss: %s",
                        retries + 1, MAX_RETRIES, RETRY_DELAY_MS // 1000, exc)
            _publish(channel, RETRY_QUEUE, body, {**carry_headers(headers), "retries": retries + 1})
            RESUMES_PROCESSED.labels(outcome="retried").inc()
            channel.basic_ack(delivery_tag=method.delivery_tag)

    else:
        RESUMES_PROCESSED.labels(outcome=parse_status.lower()).inc()  # done | no_text
        channel.basic_ack(delivery_tag=method.delivery_tag)


def mq_parameters() -> pika.ConnectionParameters:
    credentials = pika.PlainCredentials(MQ_USER, MQ_PASSWORD)
    return pika.ConnectionParameters(host=MQ_HOST, port=MQ_PORT, credentials=credentials)


def declare_queues(channel) -> None:
    for queue_name, arguments in QUEUE_ARGUMENTS.items():
        channel.queue_declare(queue=queue_name, durable=True, arguments=arguments or None)


def workers_connected() -> int:
    with workers_lock:
        return len(connected_workers)


def start_rabbitmq_consumer(worker: int) -> None:
    while True:
        try:
            connection = pika.BlockingConnection(mq_parameters())
            channel = connection.channel()
            declare_queues(channel)
            # One unconfirmed message per worker at a time: the next one goes to whichever worker
            # is free, and a dying worker only ever loses track of one message.
            channel.basic_qos(prefetch_count=1)
            channel.basic_consume(queue=RESUME_QUEUE, on_message_callback=handle_message)
            log.info("Worker %s connected to RabbitMQ, waiting for resumes...", worker)
            with workers_lock:
                connected_workers.add(worker)
            channel.start_consuming()
        except Exception as exc:
            with workers_lock:
                connected_workers.discard(worker)
            log.warning("Worker %s: RabbitMQ connection lost, retry in 3s: %s", worker, exc)
            time.sleep(3)


# ---------------------------------------------------------------- AI worker
def claim_next_analysis() -> tuple[int, int] | None:
    """The next PENDING analysis that is due, as (application id, attempt number), or None.
    Counting the attempt first means a crash halfway still counts, so one bad resume cannot
    loop forever. SKIP LOCKED lets several workers share the list without taking the same row."""
    with db_cursor() as cur:
        cur.execute("""
            UPDATE ai_analyses SET attempts = attempts + 1, updated_at = now()
            WHERE application_id = (
                SELECT application_id FROM ai_analyses
                WHERE status = 'PENDING' AND next_attempt_at <= now()
                ORDER BY next_attempt_at LIMIT 1
                FOR UPDATE SKIP LOCKED)
            RETURNING application_id, attempts;
        """)
        return cur.fetchone()


def retry_delay_seconds(attempt: int, retry_after: float | None) -> float:
    """30 s, 60 s, 120 s... (at most 10 min), or longer if the service asked for that."""
    return max(retry_after or 0, min(600, 30 * 2 ** (attempt - 1)))


def run_analysis(client, application_id: int, attempt: int) -> str:
    """Analyse one application and store the result. Returns the outcome for the metrics."""
    try:
        with db_cursor() as cur:
            cur.execute("""
                SELECT a.resume_file_path, j.title, j.description, j.required_skills
                FROM applications a JOIN jobs j ON j.id = a.job_id WHERE a.id = %s;
            """, (application_id,))
            row = cur.fetchone()
        if row is None:
            raise PermanentError("application no longer exists")
        resume_file, title, description, skills = row
        resume_text = extract_text_from_pdf(resume_path(resume_file))

        started = time.perf_counter()
        try:
            # The LangGraph workflow: analyse -> guardrail -> human_review | propose | no_action.
            screening = screening_graph.screen(_graph_for(client), title, description, skills, resume_text)
        finally:
            AI_REQUEST_SECONDS.observe(time.perf_counter() - started)
        analysis, reply = screening["analysis"], screening["reply"]
    except (ai.TransientLlmError, psycopg2.OperationalError) as exc:
        if attempt < AI_MAX_ATTEMPTS:
            delay = retry_delay_seconds(attempt, getattr(exc, "retry_after", None))
            log.warning("AI analysis of application #%s failed (attempt %s), retry in %.0fs: %s",
                        application_id, attempt, delay, exc)
            with db_cursor() as cur:
                cur.execute("UPDATE ai_analyses SET next_attempt_at = now() + make_interval(secs => %s), "
                            "error = %s, updated_at = now() WHERE application_id = %s;",
                            (delay, str(exc)[:500], application_id))
            return "retried"
        return _fail_analysis(application_id, f"gave up after {attempt} attempts: {exc}")
    except (ai.PermanentLlmError, PermanentError) as exc:
        return _fail_analysis(application_id, str(exc))

    AI_TOKENS.labels(kind="prompt").inc(reply.prompt_tokens)
    AI_TOKENS.labels(kind="completion").inc(reply.completion_tokens)
    AI_UNVERIFIED.inc(analysis.unverified)
    with db_cursor() as cur:
        cur.execute("""
            UPDATE ai_analyses SET status = 'DONE', model = %s, prompt_version = %s, summary = %s,
                skills = %s, unverified_count = %s, error = NULL, updated_at = now()
            WHERE application_id = %s;
        """, (client.model, ai.PROMPT_VERSION, analysis.summary,
              json.dumps([s.as_dict() for s in analysis.skills]), analysis.unverified, application_id))
        # The same transaction: the score and the graph's outcome never disagree with the analysis.
        outcome = screening["outcome"]
        rescore_with_evidence(cur, application_id, [s.as_dict() for s in analysis.skills],
                              force_review=outcome == screening_graph.HUMAN_REVIEW)
        if outcome == screening_graph.PROPOSE_INTERVIEW:
            propose_next_stage(cur, application_id, client.model, screening["reason"])
    found = sum(s.verdict == ai.FOUND for s in analysis.skills)
    # Counts only: resume text and model output stay out of the logs (personal data).
    log.info("AI analysis of application #%s done: %s/%s skills with evidence, %s unverified, %s+%s tokens, "
             "screening outcome %s", application_id, found, len(analysis.skills), analysis.unverified,
             reply.prompt_tokens, reply.completion_tokens, outcome)
    return "done"


def _fail_analysis(application_id: int, reason: str) -> str:
    log.error("AI analysis of application #%s failed for good: %s", application_id, reason)
    try:
        with db_cursor() as cur:
            cur.execute("UPDATE ai_analyses SET status = 'FAILED', error = %s, updated_at = now() "
                        "WHERE application_id = %s;", (reason[:500], application_id))
    except psycopg2.Error as exc:
        log.warning("Could not mark AI analysis #%s as failed: %s", application_id, exc)
    return "failed"


def ai_worker(client) -> None:
    """One thread, one model call at a time, at most one per AI_MIN_INTERVAL_SECONDS."""
    log.info("AI analysis worker started (model %s)", client.model)
    while True:
        try:
            claimed = claim_next_analysis()
        except psycopg2.Error as exc:
            log.warning("AI worker: database unavailable, waiting: %s", exc)
            time.sleep(5)
            continue
        if claimed is None:
            time.sleep(AI_IDLE_POLL_SECONDS)
            continue
        started = time.monotonic()
        try:
            AI_ANALYSES.labels(outcome=run_analysis(client, *claimed)).inc()
        except Exception:  # never let one bad row stop the worker
            log.exception("AI worker: unexpected error on application #%s", claimed[0])
        time.sleep(max(0.0, AI_MIN_INTERVAL_SECONDS - (time.monotonic() - started)))


# ---------------------------------------------------------------- search indexer
embedder = search_index.Embedder()


def claim_next_index_job() -> tuple[int, int] | None:
    """Like claim_next_analysis: the next due resume to index, attempt counted first."""
    with db_cursor() as cur:
        cur.execute("""
            UPDATE search_index_queue SET attempts = attempts + 1
            WHERE application_id = (
                SELECT application_id FROM search_index_queue
                WHERE attempts < %s AND next_attempt_at <= now()
                ORDER BY next_attempt_at LIMIT 1
                FOR UPDATE SKIP LOCKED)
            RETURNING application_id, attempts;
        """, (INDEX_MAX_ATTEMPTS,))
        return cur.fetchone()


def index_resume(application_id: int, attempt: int) -> str:
    """Split one resume into passages, embed them, replace its old passages. Returns the outcome."""
    try:
        with db_cursor() as cur:
            cur.execute("SELECT resume_file_path FROM applications WHERE id = %s;", (application_id,))
            row = cur.fetchone()
        if row is None:
            raise PermanentError("application no longer exists")
        chunks = search_index.chunk_text(extract_text_from_pdf(resume_path(row[0])))
        started = time.perf_counter()
        vectors = embedder.passages(chunks) if chunks else []
        EMBEDDING_SECONDS.labels(kind="resume").observe(time.perf_counter() - started)

        with db_cursor() as cur:  # one transaction: old passages out, new ones in, queue row done
            cur.execute("DELETE FROM resume_chunks WHERE application_id = %s;", (application_id,))
            for number, (text, vector) in enumerate(zip(chunks, vectors, strict=True)):
                cur.execute("INSERT INTO resume_chunks (application_id, chunk_no, content, embedding) "
                            "VALUES (%s, %s, %s, %s::vector);",
                            (application_id, number, text, search_index.to_pgvector(vector)))
            cur.execute("DELETE FROM search_index_queue WHERE application_id = %s;", (application_id,))
        log.info("Indexed application #%s for search: %s passages", application_id, len(chunks))
        return "done"
    except Exception as exc:  # noqa: BLE001 (any failure: record it, maybe retry, keep the worker alive)
        permanent = isinstance(exc, PermanentError) or attempt >= INDEX_MAX_ATTEMPTS
        log.warning("Indexing application #%s failed (attempt %s%s): %s", application_id, attempt,
                    ", giving up" if permanent else "", exc)
        try:
            with db_cursor() as cur:
                # Given up = attempts set to the limit, so it is never picked again but stays visible.
                cur.execute("UPDATE search_index_queue SET error = %s, attempts = GREATEST(attempts, %s), "
                            "next_attempt_at = now() + interval '1 minute' WHERE application_id = %s;",
                            (str(exc)[:500], INDEX_MAX_ATTEMPTS if permanent else 0, application_id))
        except psycopg2.Error:
            pass
        return "failed" if permanent else "retried"


def search_indexer() -> None:
    log.info("Search indexer started (model %s)", search_index.EMBEDDING_MODEL)
    while True:
        try:
            claimed = claim_next_index_job()
        except psycopg2.Error as exc:
            log.warning("Search indexer: database unavailable, waiting: %s", exc)
            time.sleep(5)
            continue
        if claimed is None:
            time.sleep(1.0)
            continue
        RESUMES_INDEXED.labels(outcome=index_resume(*claimed)).inc()


# ---------------------------------------------------------------- API
@asynccontextmanager
async def lifespan(_: FastAPI):
    rebuild_rankings()
    for worker in range(1, SCORING_WORKERS + 1):
        threading.Thread(target=start_rabbitmq_consumer, args=(worker,), name=f"scoring-worker-{worker}",
                         daemon=True).start()
    if SEARCH_INDEX_ENABLED:
        threading.Thread(target=search_indexer, name="search-indexer", daemon=True).start()
    if AI_ENABLED:
        client = ai.OpenAICompatibleClient(LLM_BASE_URL, LLM_API_KEY, LLM_MODEL)
        threading.Thread(target=ai_worker, args=(client,), name="ai-worker", daemon=True).start()
    else:
        log.info("AI analysis is off: no LLM_API_KEY set")
    yield


app = FastAPI(title="Smart ATS Resume Intelligence Engine", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_methods=["GET"],  # browsers never get POST: /internal/embed is for Java only
    allow_headers=["*"],
)


# Prometheus format. Mounted as a sub-app, so the address is /metrics/ (with the slash).
app.mount("/metrics", make_asgi_app())


# ---------------------------------------------------------------- health
@app.get("/health/live")
def liveness():
    """The process is running. Deliberately checks nothing else: restarting this
    service never fixes a database outage, it only adds restarts on top of it."""
    return {"status": "UP"}


@app.get("/health/ready")
def readiness(response: Response):
    """Can it do its job right now? Needs the database AND at least one connected worker."""
    connected = workers_connected()
    checks = {"database": "DOWN", "queue": "UP" if connected > 0 else "DOWN"}
    try:
        with db_cursor() as cur:
            cur.execute("SELECT 1")
            checks["database"] = "UP"
    except Exception as exc:
        log.warning("Readiness: database check failed: %s", exc)

    ready = all(state == "UP" for state in checks.values())
    if not ready:
        response.status_code = 503  # "not ready": Docker and monitoring treat it as unhealthy
    # AI is optional, so it never makes the service "not ready"; shown for information only.
    return {"status": "UP" if ready else "DOWN", "checks": checks, "workers": f"{connected}/{SCORING_WORKERS}",
            "ai": "on" if AI_ENABLED else "off"}


class EmbedRequest(BaseModel):
    text: str = Field(min_length=1, max_length=search_index.MAX_QUERY_CHARS)


@app.post("/internal/embed")
def embed_query(request: EmbedRequest):
    """A search question as an embedding, for Java's search query. Only other containers can
    reach this service (no published port); Java decides who may search what."""
    started = time.perf_counter()
    try:
        vector = embedder.query(request.text)
    except Exception as exc:
        log.error("Embedding a search question failed: %s", exc)
        raise HTTPException(status_code=503, detail="Embedding model unavailable") from exc
    finally:
        EMBEDDING_SECONDS.labels(kind="query").observe(time.perf_counter() - started)
    return {"model": search_index.EMBEDDING_MODEL, "embedding": vector}


@app.get("/api/rankings/{job_id}")
def get_top_candidates(job_id: int, top_k: int = Query(5, ge=1, le=100)):
    with rankings_lock:
        ranking = job_rankings.get(job_id)
        top = ranking.get_top_k(top_k) if ranking else []
    return {"job_id": job_id, "top_candidates": top}
