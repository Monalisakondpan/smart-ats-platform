# Resume engine (Python, FastAPI)

A worker with no public port. It takes new resumes from RabbitMQ, reads the PDF text, scores it
against the job's skills and moves good matches to SCREENING. In the background it asks the
language model for an analysis with checked evidence (`ai_analysis.py`) and splits resumes into
passages with embeddings for search (`search_index.py`).

## Run it on its own (for development)

```sh
python -m venv venv && venv/Scripts/activate      # macOS/Linux: source venv/bin/activate
pip install -r requirements-dev.txt
docker compose up -d postgres rabbitmq            # from the project folder
docker compose stop resume-engine
DB_PASSWORD=... MQ_PASSWORD=... uvicorn main:app --port 8000
```

`LLM_API_KEY` turns on the AI analysis; without it everything else still works. Health:
`/health/live` and `/health/ready`; metrics: `/metrics/`.

## Test

```sh
ruff check . ../evals    # lint, including security rules
pytest                   # unit tests, no network; AI tests use a fake model
```

## Where things are

| File | What |
|---|---|
| `main.py` | Queue consumer, retries and the parked queue, scoring, the AI and search-index workers, HTTP endpoints |
| `ai_analysis.py` | Prompt, redaction of contact details, the model client, and `verify()`, which keeps a "found" only with a real quote |
| `search_index.py` | Splitting resumes into passages, the local embedding model |
| `dsa_matcher.py` | Skill matching and the ranking heap |
| `replay_failed.py` | Re-sends parked resumes once the cause is fixed (see the runbook) |
