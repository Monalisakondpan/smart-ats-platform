# 0003. Resume search combines meaning and words, inside Postgres

- Status: Accepted
- Built in: pull request #5 (Phase 5, AI)

## Context

Recruiters want to ask "who has worked with container orchestration?" and find the resume that says
"ran services on Kubernetes", which shares no word with the question. They also search exact terms
("on-call", "Kafka") where a word match is what they mean. Constraints: resumes are personal data;
the language model provider (Groq) offers no embedding model; the system should stay small enough to
run with one `docker compose up`; and a recruiter may only search their own jobs' applicants.

## Options considered

1. **Words only** (Postgres full-text search). Simple and exact, but misses every synonym.
2. **Meaning only** (embeddings). Finds synonyms, but is weak on exact names and short terms, and
   returns "closest" results even when nothing really matches.
3. **A separate vector database** (Pinecone, Qdrant, ...). Built for scale, but one more system to
   run and secure, and the "own jobs only" rule would have to be copied there and kept in sync.
4. **An external embedding API** (OpenAI and others). No model to host, but every resume leaves the
   system, it costs per call, and search stops when the provider is down.
5. **Hybrid search in Postgres with a local model (chosen).**

## Decision

Resumes are split into passages of about 200 characters (contact details removed) and embedded by
`BAAI/bge-small-en-v1.5`, running on the CPU inside `resume-engine`. Passages and their vectors live
in `resume_chunks` (pgvector HNSW index plus a full-text index). One SQL query, limited to the
logged-in recruiter's jobs, ranks passages by meaning and by words and merges the two lists with
Reciprocal Rank Fusion (each list scores 1 / (60 + position)), which needs no tuning between their
very different scores. A meaning match counts up to cosine distance 0.33, chosen from measurements.

## Consequences

- Resumes never leave the system for search, and there is no per-search cost.
- Access control stays in one SQL query, next to the data (a test fails if the scope is removed).
- If the embedding service is down, search falls back to words only and says so.
- A small model has limits: "relational database tuning" finds nothing in the sample set. A larger
  model would do better at about three times the size; the evals decide such a change.
- pgvector made us switch the Postgres image (with a backup and an index rebuild).
- Indexing is asynchronous: a resume becomes searchable a few seconds after scoring.

## How we know it works

- Search evals on six sample resumes with answer keys written in advance: the right person first in
  9 of 11 questions and in the top 3 in 11 of 11; CI fails below 70% / 90% (`evals/RESULTS.md`).
- Integration test: a recruiter never sees another recruiter's applicants in results.
