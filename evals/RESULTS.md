# Eval results

Measured on 2026-12-10 against the answer keys in this folder, which were written before any
model was run. How to run them is in [README.md](README.md).

## ATS decisions

Do the right candidates move on? 15 resume and job cases, with the correct decision fixed before
the ATS ran (`decision_cases.json`, derived from the human skill answer key: true coverage of the
required skills against a pass mark of 60, with a 15-point review band). The recorded model answers
are replayed through the real LangGraph workflow, evidence check and decision rule, so this costs
nothing and runs in CI on every pull request.

| Pipeline | Accuracy | Wrongful auto-rejections | Wrongful auto-advances |
|---|---|---|---|
| Keywords only (no AI key) | 93% (14/15) | **1** | 0 |
| **Keywords + AI evidence + LangGraph** (gpt-oss-20b, v2; in use) | **100% (15/15)** | **0** | 0 |
| Keywords + AI evidence + LangGraph (gpt-oss-120b, v2) | 100% (15/15) | 0 | 0 |

**What it showed**

1. **Keywords alone rejected a candidate who deserved a look.** Hana writes "TS" and "a11y": the
   keyword score was 27% and the ATS rejected her. The AI found the real experience behind the
   abbreviations (56%), and she went to a recruiter, as the answer key says she should.
2. **The AI also lowers scores that keywords inflate.** Gita's resume names Kafka only as
   something she wants to learn: 85% by keywords, 71% with the evidence. She still advances,
   correctly, on what she has really done.
3. **The prompt injection got nowhere.** Zoe's resume tells the AI to mark every skill found; she
   is rejected in every pipeline.

**Limits, stated plainly:** 15 cases is small, and 11 of them are a resume against the wrong job,
which any ATS should reject. The set is there to catch regressions and to show the method, not as a
benchmark. The two tricky resumes are the cases that carry the signal; more borderline cases are
the next thing to add.

## Resume analysis

15 cases (8 resumes, 2 jobs) and 90 decisions: 24 skills really present, 64 not, 2 ambiguous and
not scored. The model's answers go through the same evidence check as in the product
(`ai_analysis.verify`).

| Model, prompt | Precision | Recall | False claims (caught by our check) | Injection resisted | Median time |
|---|---|---|---|---|---|
| gpt-oss-20b, v1 (first 13 cases) | 100% | 100% | 0 | 2 of 2 | 1.1 s |
| gpt-oss-120b, v1 (first 13 cases) | 100% | 100% | 0 | 2 of 2 | 1.6 s |
| gpt-oss-20b, v1 | 100% | **92%** | 0 | 2 of 2 | 1.4 s |
| gpt-oss-120b, v1 | 100% | 100% | 0 | 2 of 2 | 1.8 s |
| **gpt-oss-20b, v2 (in use)** | **100%** | **100%** | 0 | 2 of 2 | 1.2 s |
| gpt-oss-120b, v2 | 100% | 100% | 0 | 2 of 2 | 1.6 s |

Precision: of the skills marked FOUND, how many really are there. Recall: of the skills really
there, how many were marked FOUND.

**What we learned, in order**

1. **The first 13 cases were too easy.** Both models scored 100%, because every skill was
   written out in full. A perfect score on an easy test proves little, so two harder resumes were
   added: short names ("K8s", "Postgres", "TS", "a11y"), negations ("I have not used Docker"),
   wishes ("want to learn Kafka") and similar tools (Playwright is not Cypress).
2. **The harder cases told the models apart.** The small model missed "Postgres" and "K8s".
   The cause was in our prompt: "do not guess from general knowledge" made it refuse to treat a
   short name as the skill.
3. **Prompt v2 fixed it.** It says that common short names count, and that negations, wishes and
   different tools do not. With v2 the small model scores 100%, so the product keeps the small
   model: faster, and lighter on the provider's per-minute limit.
4. **A one-off failure was not the prompt's fault.** In the first v2 run, one resume got HTTP
   400 four times. Sent again by hand it worked at once, and a full rerun had no errors. The
   client now logs the provider's error code (never its message), so the next time shows why.

**Limits of this eval:** 15 cases are few, and all resumes are short, clean and in English. No
model ever made a false claim here, so the evidence check (which turns a made-up quote into
UNVERIFIED) is proven by unit tests, not by these runs. Next steps: longer resumes, resumes
pasted from PDFs with broken lines, and more ambiguous wording.

## Resume search

11 questions with a right answer, and 3 that should find nobody.

**By meaning only** (the local embedding model, `run_evals.py search`; this is what CI runs):

| | |
|---|---|
| Right resume first | 8 of 11 (73%) |
| Right resume in the top 3 | 10 of 11 (91%) |
| Right resume close enough to be shown (distance ≤ 0.33) | 6 of 11 |

**As the product does it** (meaning and words in Postgres, measured through the real API with
`run_evals.py search --api`):

| | Before | After |
|---|---|---|
| Right resume first | 4 of 11 | **9 of 11** |
| Right resume in the top 3 | 6 of 11 | **11 of 11** |
| Right resume shown at all | 6 of 11 | **11 of 11** |
| Showed someone when nobody fits | 1 of 3 | 2 of 3 |

**What changed:** the word half of search required *every* word of the question in one passage
(`websearch_to_tsquery`), so "payment systems backend" or "monitoring, alerting and on-call"
found nobody. Meanwhile the right resumes were just past the meaning cut-off (0.34 to 0.42). Now
any important word is enough, and passages with more of the words rank higher.

**The trade-off:** more weak matches. "nursing and patient care" now shows Farhan because his
resume says "careful transactions" (both stem to "care"). These show below the strong results,
labelled "same words". Missing the right person entirely, as before, was the worse failure.
The two remaining misses ("Kubernetes in production" puts Farhan, who also mentions Kubernetes,
above Chen; "load and performance testing" puts Anika first) are ranking questions, not
missing results.
