"""How many resumes per second the scorer handles. Run inside the resume-engine container:

    docker compose exec -T resume-engine python - JOB_ID [COUNT] < loadtest/scoring_throughput.py

Queues COUNT scoring messages (default 500) for the load-test job's existing applications all at
once, then times how long until the worker has handled all of them. Scoring is idempotent, so
scoring the same applications again changes nothing.
"""

import json
import sys
import time
import urllib.request

import pika

import main

DONE_OUTCOMES = ("done", "no_text", "failed")  # "retried" is not finished yet


def handled() -> float:
    """The worker's own count of finished resumes (its /metrics/ page, same container)."""
    page = urllib.request.urlopen("http://127.0.0.1:8000/metrics/").read().decode()
    total = 0.0
    for line in page.splitlines():
        if line.startswith("ats_resumes_processed_total{") and any(f'"{o}"' in line for o in DONE_OUTCOMES):
            total += float(line.rsplit(" ", 1)[1])
    return total


def main_(job_id: int, count: int) -> None:
    with main.db_cursor() as cur:
        cur.execute("SELECT id, resume_file_path FROM applications WHERE job_id = %s ORDER BY id LIMIT 1000",
                    (job_id,))
        rows = cur.fetchall()
    if not rows:
        sys.exit(f"No applications for job {job_id}: run the k6 load test first.")

    before = handled()
    connection = pika.BlockingConnection(main.mq_parameters())
    channel = connection.channel()
    start = time.monotonic()
    for i in range(count):
        application_id, resume = rows[i % len(rows)]
        body = json.dumps({"applicationId": application_id, "jobId": job_id, "resumeFileName": resume}).encode()
        main._publish(channel, main.RESUME_QUEUE, body, {"x-request-id": f"throughput-{i:08d}"})
    connection.close()

    while handled() - before < count:
        if time.monotonic() - start > 600:
            sys.exit("Gave up after 10 minutes")
        time.sleep(0.05)
    seconds = time.monotonic() - start
    print(f"workers={main.SCORING_WORKERS} resumes={count} seconds={seconds:.2f} per_second={count / seconds:.1f}")


if __name__ == "__main__":
    main_(int(sys.argv[1]), int(sys.argv[2]) if len(sys.argv) > 2 else 500)
