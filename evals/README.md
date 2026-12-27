# Evals

Evals measure how accurate the AI features are, against answer keys written **before** any model
was run. Results, and what changed because of them: [RESULTS.md](RESULTS.md).

| File | What it is |
|---|---|
| `resumes/` | Fictional resumes (made-up people, `example.com` emails). Two are deliberately tricky (`gita-`, `hana-`) and one hides a prompt injection (`zoe-`) |
| `analysis_cases.json` | Answer key for resume analysis: per resume and job, each skill FOUND, NOT_FOUND or AMBIGUOUS (not scored), with the reason for the tricky ones |
| `search_cases.json` | Answer key for search: who should come first for each question, or nobody |
| `decision_cases.json` | Answer key for ATS decisions: advance, review or reject per resume and job, derived from `analysis_cases.json` before the ATS ran |
| `results/` | Recorded model answers from live runs, re-scored in CI without calling any model |
| `run_evals.py` | Runs and scores the evals |
| `make_pdf.py` | Turns a `.txt` resume into a simple PDF, to upload it through the app |

## Running them

From the project folder, with the Python environment of `resume-engine-python`:

```sh
# Resume analysis against a live model (needs LLM_API_KEY; about 15 calls, a few cents or free tier)
LLM_API_KEY=... python evals/run_evals.py analysis --live --model openai/gpt-oss-20b

# Re-score recorded answers through today's checking code (no key, no cost; CI does this)
python evals/run_evals.py analysis --replay evals/results/analysis-openai-gpt-oss-20b.json \
    --min-precision 0.95 --min-recall 0.9 --require-injection-safe

# ATS decisions, keywords only and with the recorded AI answers through the LangGraph workflow
# (no key, no cost; CI does this and fails on any wrongful auto-rejection)
python evals/run_evals.py decision --replay evals/results/analysis-openai-gpt-oss-20b.json \
    --min-accuracy 1.0 --max-wrongful-rejections 0

# Search by meaning with the local embedding model (no key; CI does this)
python evals/run_evals.py search --min-hit1 0.7 --min-hit3 0.9

# The real search (meaning + words) through the running app, as a recruiter sees it.
# The recruiter's job must have the sample resumes (upload them with make_pdf.py).
EVAL_EMAIL=... EVAL_PASSWORD=... python evals/run_evals.py search --api http://localhost:8080
```

A `--min-*` that is not met makes the command fail (exit code 1).

## When to run them

- **Prompt change** (`PROMPT_VERSION` in `ai_analysis.py`): run the live analysis eval for the
  model in use, commit the new `results/` file, and add a row to RESULTS.md.
- **Model change** (`LLM_MODEL`): the same, for the new model.
- **Embedding model or passage size change**: the search eval (CI runs it on every pull request).
- **New kind of mistake seen in real use**: add a case to the answer key first, then fix.
