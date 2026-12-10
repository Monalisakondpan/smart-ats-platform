"""Send parked resumes (resume.parse.failed) back for scoring, once the cause is fixed.

Run it inside the resume-engine container, which already has the passwords:

    docker compose exec resume-engine python replay_failed.py                     # list, change nothing
    docker compose exec resume-engine python replay_failed.py --replay            # send all back
    docker compose exec resume-engine python replay_failed.py --replay --limit 5  # only the oldest 5

Each one sent back is marked PENDING again in the database ("Scoring..." on the dashboard), and
starts with a clean retry count. If the cause is not fixed, the worker parks it again.
"""

import argparse
import json
import sys

import pika

import main

log = main.log


def describe(properties, body: bytes) -> str:
    headers = properties.headers or {}
    try:
        application = f"application #{int(json.loads(body.decode('utf-8'))['applicationId'])}"
    except (ValueError, KeyError, TypeError, UnicodeDecodeError):
        application = "unreadable message"
    # "error" is our worker's reason; x-death is RabbitMQ's when it parked the message itself.
    reason = headers.get("error")
    if not reason:
        deaths = [d.get("reason") for d in headers.get("x-death", []) if isinstance(d, dict)]
        reason = f"parked by RabbitMQ ({', '.join(map(str, deaths))})" if deaths else "no reason recorded"
    if isinstance(reason, bytes):
        reason = reason.decode("utf-8", errors="replace")
    return f"{application}: {reason}"


def list_parked(channel, limit: int | None) -> int:
    """Read without taking: nothing is confirmed, so closing the channel puts every message back."""
    total = channel.queue_declare(queue=main.FAILED_QUEUE, passive=True).method.message_count
    print(f"{total} parked in {main.FAILED_QUEUE}")
    for _ in range(min(total, limit if limit is not None else total)):
        method, properties, body = channel.basic_get(main.FAILED_QUEUE, auto_ack=False)
        if method is None:
            break
        print(f"  - {describe(properties, body)}")
    return total


def set_pending(body: bytes) -> None:
    """The dashboard shows "Scoring..." again. A resume that was already scored is left alone."""
    try:
        application_id = int(json.loads(body.decode("utf-8"))["applicationId"])
    except (ValueError, KeyError, TypeError, UnicodeDecodeError):
        return  # unreadable: the worker will park it again, with the reason
    with main.db_cursor() as cur:
        cur.execute(
            "UPDATE applications SET parse_status = 'PENDING' WHERE id = %s AND parse_status = 'FAILED';",
            (application_id,),
        )


def replay(channel, limit: int | None) -> int:
    sent = 0
    while limit is None or sent < limit:
        method, properties, body = channel.basic_get(main.FAILED_QUEUE, auto_ack=False)
        if method is None:
            break
        set_pending(body)  # raises if the database is down: nothing is confirmed, nothing is lost
        headers = {k: v for k, v in main.carry_headers(properties.headers or {}).items()
                   if k not in ("retries", "error")}  # a fresh start
        main._publish(channel, main.RESUME_QUEUE, body, headers)
        channel.basic_ack(delivery_tag=method.delivery_tag)
        log.info("Replayed %s", describe(properties, body))
        sent += 1
    return sent


def run(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="List or re-send parked resumes.")
    parser.add_argument("--replay", action="store_true", help="send them back (default: only list them)")
    parser.add_argument("--limit", type=int, default=None, help="at most this many, oldest first")
    args = parser.parse_args(argv)
    if args.limit is not None and args.limit < 1:
        parser.error("--limit must be 1 or more")

    connection = pika.BlockingConnection(main.mq_parameters())
    try:
        channel = connection.channel()
        main.declare_queues(channel)
        if args.replay:
            sent = replay(channel, args.limit)
            print(f"Sent {sent} back to {main.RESUME_QUEUE}")
        else:
            list_parked(channel, args.limit)
            print("Nothing changed. Add --replay to send them back.")
    finally:
        connection.close()
    return 0


if __name__ == "__main__":
    sys.exit(run(sys.argv[1:]))
