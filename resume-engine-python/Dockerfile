# ---------------------------------------------------------------------------
# Resume engine (FastAPI + RabbitMQ worker). Reads resumes, scores them, saves the score.
# Build:  docker build -t smart-ats/resume-engine resume-engine-python
# ---------------------------------------------------------------------------
FROM python:3.14-slim

# PYTHONUNBUFFERED: print logs immediately, so "docker logs" shows them live.
# PYTHONDONTWRITEBYTECODE: no .pyc files cluttering the container.
ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

# Never run as root. Fixed id 10001, the SAME as in the Java image,
# so both agree on who owns the shared uploads folder.
RUN groupadd --system --gid 10001 app && useradd --system --no-create-home --uid 10001 --gid app app

WORKDIR /app

# Libraries first, on their own layer: they only reinstall when requirements.txt changes.
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# The search embedding model (65 MB), downloaded once at BUILD time into the image. At run time
# the service is offline for it (HF_HUB_OFFLINE): no download on start, no outside dependency.
ENV EMBEDDING_CACHE_DIR=/app/models
RUN python -c "from fastembed import TextEmbedding; TextEmbedding('BAAI/bge-small-en-v1.5', cache_dir='/app/models')" \
    && chmod -R a+rX /app/models
ENV HF_HUB_OFFLINE=1

# Only the code that runs. Tests stay out of the image (CI runs them).
COPY main.py dsa_matcher.py replay_failed.py ai_analysis.py search_index.py ats_decision.py jd_keywords.py screening_graph.py ./

# docker-compose mounts the SAME volume here as the Java service's /app/uploads (read-only for Python).
# Created here too, owned by app: whichever container starts first, the volume gets the right owner.
RUN mkdir -p /app/uploads && chown app:app /app/uploads
ENV UPLOADS_DIR=/app/uploads

USER app
EXPOSE 8000
# 0.0.0.0 = accept connections from outside the container (127.0.0.1 would only allow itself).
# --no-access-log: the health check calls every 10s; one line each would bury the real events.
CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8000", "--no-access-log"]
