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
from fastapi import FastAPI, Query, Response
from fastapi.middleware.cors import CORSMiddleware
from prometheus_client import Counter, Histogram, make_asgi_app
from pypdf import PdfReader

from dsa_matcher import CandidateRanking, calculate_match_score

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
    ["outcome"],  # done | no_text (scanned PDF) | failed | retried
)
PROCESSING_SECONDS = Histogram(
    "ats_resume_processing_seconds",
    "Time to read, score and save one resume",
    buckets=(0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30),
)
# Create every outcome at 0 now. A counter that first appears already at 1 has no earlier value
# to compare with, so Prometheus' increase() would miss that first resume.
for _outcome in ("done", "no_text", "failed", "retried"):
    RESUMES_PROCESSED.labels(outcome=_outcome)


class PermanentError(Exception):
    """Retrying will never help (bad file, missing job, bad message)."""


# ---------------------------------------------------------------- database
# Connections are reused. Opening one costs ~5 ms (network + password check), a third of the
# time to score one resume (measured, see docs/performance.md). Idle ones wait here; at most one
# per worker plus one (health checks) is kept, any extra is closed after use.
_idle_connections: queue.LifoQueue = queue.LifoQueue(maxsize=SCORING_WORKERS + 1)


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


def process_resume_event(payload: dict) -> str:
    try:
        application_id = int(payload["applicationId"])
        job_id = int(payload["jobId"])
        resume_file = str(payload["resumeFileName"])
    except (KeyError, TypeError, ValueError) as exc:
        raise PermanentError(f"Bad message shape: {exc}") from exc

    pdf_path = (UPLOADS_DIR / resume_file).resolve()

    # Never read outside the uploads folder, whatever the message says.
    if not pdf_path.is_relative_to(UPLOADS_DIR):
        raise PermanentError(f"Path escapes uploads dir: {resume_file}")
    if not pdf_path.is_file():
        raise PermanentError(f"File not found: {pdf_path}")

    log.info("Processing application #%s -> %s", application_id, resume_file)

    resume_text = extract_text_from_pdf(pdf_path)
    has_text = bool(resume_text.strip())
    if not has_text:
        # Scanned / image PDF. We have no OCR yet. Mark it so a human reads it.
        log.warning("Application #%s: no extractable text (scanned PDF?)", application_id)
    parse_status = "DONE" if has_text else "NO_TEXT"

    with db_cursor() as cur:
        cur.execute("SELECT required_skills FROM jobs WHERE id = %s;", (job_id,))
        row = cur.fetchone()
        if row is None:
            raise PermanentError(f"Job #{job_id} not found")
        required_skills = row[0] or []

        score, matched_skills = calculate_match_score(required_skills, resume_text)

        # Only move APPLIED -> SCREENING, and only when the resume had readable text.
        # If a recruiter already moved the application, leave their decision alone.
        # previous_stage and stage_changed_at record the move, like Java does for recruiters.
        # (Every CASE reads the row as it was before this UPDATE, so they all agree.)
        cur.execute(
            """
            UPDATE applications
            SET match_score = %s,
                extracted_skills = %s,
                parse_status = %s,
                previous_stage = CASE WHEN stage = 'APPLIED' AND %s THEN stage ELSE previous_stage END,
                stage_changed_at = CASE WHEN stage = 'APPLIED' AND %s THEN now() ELSE stage_changed_at END,
                stage = CASE WHEN stage = 'APPLIED' AND %s THEN 'SCREENING' ELSE stage END
            WHERE id = %s;
            """,
            (score, matched_skills, parse_status, has_text, has_text, has_text, application_id),
        )
        if cur.rowcount == 0:
            raise PermanentError(f"Application #{application_id} not found")

    with rankings_lock:
        job_rankings.setdefault(job_id, CandidateRanking()).push(score, application_id, resume_file)

    log.info("Application #%s scored %s%% (%s) | matched: %s", application_id, score, parse_status, matched_skills)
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


# ---------------------------------------------------------------- API
@asynccontextmanager
async def lifespan(_: FastAPI):
    rebuild_rankings()
    for worker in range(1, SCORING_WORKERS + 1):
        threading.Thread(target=start_rabbitmq_consumer, args=(worker,), name=f"scoring-worker-{worker}",
                         daemon=True).start()
    yield


app = FastAPI(title="Smart ATS Resume Intelligence Engine", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_methods=["GET"],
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
    return {"status": "UP" if ready else "DOWN", "checks": checks, "workers": f"{connected}/{SCORING_WORKERS}"}


@app.get("/api/rankings/{job_id}")
def get_top_candidates(job_id: int, top_k: int = Query(5, ge=1, le=100)):
    with rankings_lock:
        ranking = job_rankings.get(job_id)
        top = ranking.get_top_k(top_k) if ranking else []
    return {"job_id": job_id, "top_candidates": top}
