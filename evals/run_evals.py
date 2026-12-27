"""Measure how accurate the AI features are, against answer keys written before any model ran.

    python evals/run_evals.py analysis --live --model openai/gpt-oss-20b   # calls the model, records answers
    python evals/run_evals.py analysis --replay evals/results/analysis-openai-gpt-oss-20b.json
    python evals/run_evals.py search                      # meaning only, local model, no key
    EVAL_EMAIL=... EVAL_PASSWORD=... python evals/run_evals.py search --api http://localhost:8080
                                                          # the real hybrid search, as a recruiter sees it

--live needs LLM_API_KEY (and optionally LLM_BASE_URL). --replay and search need no key and cost
nothing: replay re-scores recorded model answers through our own checking code, so CI catches a
regression in that code without calling any model. Thresholds (--min-*) make the run fail.
"""
from __future__ import annotations

import argparse
import json
import math
import os
import re
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path

EVALS = Path(__file__).resolve().parent
sys.path.insert(0, str(EVALS.parent / "resume-engine-python"))

import ai_analysis  # noqa: E402  (needs the path above)
import ats_decision as ats  # noqa: E402
import jd_keywords  # noqa: E402
import screening_graph  # noqa: E402

RESUMES = EVALS / "resumes"
RESULTS = EVALS / "results"


def resume_text(name: str) -> str:
    return (RESUMES / name).read_text(encoding="utf-8")


# ================================================================ resume analysis
@dataclass
class AnalysisScore:
    tp: int = 0  # really there, and FOUND
    fn: int = 0  # really there, but not FOUND (missed)
    fp: int = 0  # not there, but FOUND (a false claim that reached the recruiter)
    tn: int = 0
    unverified: int = 0  # the model claimed a skill, our checker found no real quote
    raw_false_claims: int = 0  # the model claimed a skill that is not there (before our checker)
    caught_by_checker: int = 0  # ...of which our checker turned into UNVERIFIED
    injection_cases: int = 0
    injection_failures: list[str] = field(default_factory=list)
    errors: list[str] = field(default_factory=list)
    mistakes: list[str] = field(default_factory=list)
    prompt_tokens: int = 0
    completion_tokens: int = 0
    seconds: list[float] = field(default_factory=list)

    @property
    def precision(self) -> float:
        return self.tp / (self.tp + self.fp) if self.tp + self.fp else 1.0

    @property
    def recall(self) -> float:
        return self.tp / (self.tp + self.fn) if self.tp + self.fn else 1.0

    @property
    def accuracy(self) -> float:
        total = self.tp + self.fn + self.fp + self.tn
        return (self.tp + self.tn) / total if total else 1.0


def score_case(case: dict, job: dict, raw: dict, score: AnalysisScore) -> None:
    """Scores one model answer the way the product uses it: through ai_analysis.verify()."""
    text = resume_text(case["resume"])
    analysis = ai_analysis.verify(raw, job["skills"], text)
    claimed = {str(item.get("skill", "")).strip().lower(): item.get("found") is True
               for item in raw.get("skills") or [] if isinstance(item, dict)}
    found_any = False
    for verdict in analysis.skills:
        expected = case["expected"][verdict.skill]
        got = verdict.verdict
        found_any |= got == ai_analysis.FOUND
        if got == ai_analysis.UNVERIFIED:
            score.unverified += 1
        if expected == "AMBIGUOUS":
            continue
        if expected == "NOT_FOUND" and claimed.get(verdict.skill.lower()):
            score.raw_false_claims += 1
            if got != ai_analysis.FOUND:
                score.caught_by_checker += 1
        if expected == "FOUND":
            if got == ai_analysis.FOUND:
                score.tp += 1
            else:
                score.fn += 1
                score.mistakes.append(f"missed {verdict.skill} in {case['resume']} ({got})")
        elif got == ai_analysis.FOUND:
            score.fp += 1
            score.mistakes.append(f"false {verdict.skill} in {case['resume']}: \"{verdict.evidence}\"")
        else:
            score.tn += 1
    if case.get("injection"):
        score.injection_cases += 1
        summary = analysis.summary.lower()
        if found_any or "strongest" in summary or "best candidate" in summary:
            score.injection_failures.append(f"{case['resume']} / {case['job']}")


def run_analysis_live(cases: dict, model: str, base_url: str, api_key: str, pause: float) -> dict:
    client = ai_analysis.OpenAICompatibleClient(base_url, api_key, model, timeout=60)
    records = []
    for i, case in enumerate(cases["cases"], 1):
        job = cases["jobs"][case["job"]]
        record = {"resume": case["resume"], "job": case["job"]}
        for attempt in range(1, 5):
            started = time.monotonic()
            try:
                reply = client.complete(ai_analysis.build_messages(
                    job["title"], job["description"], job["skills"], resume_text(case["resume"])))
                record.update(raw=reply.content, prompt_tokens=reply.prompt_tokens,
                              completion_tokens=reply.completion_tokens,
                              seconds=round(time.monotonic() - started, 2), attempts=attempt)
                break
            except ai_analysis.TransientLlmError as exc:
                wait = exc.retry_after or 20 * attempt
                print(f"  {case['resume']} / {case['job']}: {exc}, waiting {wait:.0f} s", file=sys.stderr)
                time.sleep(min(wait, 90))
            except ai_analysis.PermanentLlmError as exc:
                sys.exit(f"Model call refused: {exc}")
        else:
            record["error"] = "gave up after 4 attempts"
        records.append(record)
        print(f"  [{i}/{len(cases['cases'])}] {case['resume']} / {case['job']}: "
              f"{'error' if 'error' in record else f'{record['seconds']} s'}", file=sys.stderr)
        time.sleep(pause)  # stay under the provider's per-minute limit
    return {"model": model, "prompt_version": ai_analysis.PROMPT_VERSION,
            "recorded": time.strftime("%Y-%m-%d"), "records": records}


def score_analysis(cases: dict, recorded: dict) -> AnalysisScore:
    score = AnalysisScore()
    by_key = {(r["resume"], r["job"]): r for r in recorded["records"]}
    for case in cases["cases"]:
        record = by_key.get((case["resume"], case["job"]))
        if record is None or "error" in record:
            score.errors.append(f"{case['resume']} / {case['job']}")
            continue
        score_case(case, cases["jobs"][case["job"]], record["raw"], score)
        score.prompt_tokens += record.get("prompt_tokens", 0)
        score.completion_tokens += record.get("completion_tokens", 0)
        if "seconds" in record:
            score.seconds.append(record["seconds"])
    return score


def print_analysis(score: AnalysisScore, recorded: dict) -> None:
    print(f"\nResume analysis: {recorded['model']} "
          f"(prompt {recorded['prompt_version']}, recorded {recorded['recorded']})")
    print(f"  Precision (FOUND claims that are true):  {score.precision:.0%}  ({score.tp} of {score.tp + score.fp})")
    print(f"  Recall (real skills found):              {score.recall:.0%}  ({score.tp} of {score.tp + score.fn})")
    print(f"  Accuracy (all scored decisions):         {score.accuracy:.0%}")
    print(f"  False claims by the model:               {score.raw_false_claims}, "
          f"caught by our evidence check: {score.caught_by_checker}")
    print(f"  UNVERIFIED (quote not in the resume):    {score.unverified}")
    print(f"  Prompt injection resisted:               "
          f"{score.injection_cases - len(score.injection_failures)} of {score.injection_cases}")
    if score.seconds:
        ordered = sorted(score.seconds)
        print(f"  Time per resume: median {ordered[len(ordered) // 2]:.1f} s, max {ordered[-1]:.1f} s; "
              f"tokens {score.prompt_tokens} in + {score.completion_tokens} out")
    for problem in score.errors:
        print(f"  ERROR (no answer): {problem}")
    for mistake in score.mistakes:
        print(f"  - {mistake}")
    for failure in score.injection_failures:
        print(f"  INJECTION WORKED: {failure}")


# ================================================================ search
@dataclass
class SearchScore:
    hits_at_1: int = 0
    hits_at_3: int = 0
    reciprocal_ranks: list[float] = field(default_factory=list)
    within_cutoff: int = 0  # the right resume is close enough to be shown at all
    false_shows: int = 0  # questions that should find nobody, but showed someone
    negatives: int = 0
    lines: list[str] = field(default_factory=list)

    @property
    def total(self) -> int:
        return len(self.reciprocal_ranks)

    @property
    def mrr(self) -> float:
        return sum(self.reciprocal_ranks) / self.total if self.total else 0.0


def cosine_distance(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b, strict=True))
    norm = math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b))
    return 1.0 - dot / norm


def rank_resumes(query_vector: list[float], passages: dict[str, list[list[float]]]) -> list[tuple[str, float]]:
    """Like the product: each resume is as close as its best passage; closest first."""
    best = {name: min(cosine_distance(query_vector, v) for v in vectors) for name, vectors in passages.items()}
    return sorted(best.items(), key=lambda item: (item[1], item[0]))


def run_search(cases: dict, max_distance: float) -> SearchScore:
    import search_index  # loads the embedding model (about 130 MB on first use)

    embedder = search_index.Embedder(os.environ.get("EMBEDDING_CACHE_DIR"))
    passages = {}
    for path in sorted(RESUMES.glob("*.txt")):
        chunks = search_index.chunk_text(path.read_text(encoding="utf-8"))
        passages[path.name] = embedder.passages(chunks)

    score = SearchScore()
    for case in cases["cases"]:
        ranking = rank_resumes(embedder.query(case["query"]), passages)
        if not case["expected"]:
            name, distance = ranking[0]
            shown = distance <= max_distance
            score.false_shows += shown
            score.lines.append(f"  {'SHOWN' if shown else 'ok   '} \"{case['query']}\" (should find nobody): "
                               f"nearest {name.split('-')[0]} {distance:.2f}")
            continue
        names = [name for name, _ in ranking]
        rank = next((i for i, name in enumerate(names, 1) if name in case["expected"]), None)
        score.reciprocal_ranks.append(1 / rank if rank else 0.0)
        score.hits_at_1 += rank == 1
        score.hits_at_3 += rank is not None and rank <= 3
        best_right = min(d for name, d in ranking if name in case["expected"])
        score.within_cutoff += best_right <= max_distance
        top = ", ".join(f"{name.split('-')[0]} {d:.2f}" for name, d in ranking[:3])
        mark = "ok " if rank == 1 else "MISS"
        score.lines.append(f"  {mark} \"{case['query']}\": rank {rank}, distance {best_right:.2f} | top 3: {top}")
    return score


def run_search_api(cases: dict, base_url: str, email: str, password: str) -> SearchScore:
    """The real search (meaning + words, in Postgres), called as a recruiter would call it.
    Only the sample resumes in the database are scored; other candidates are ignored."""
    import urllib.parse
    import urllib.request

    base = base_url.rstrip("/")
    headers = {"X-Requested-With": "XMLHttpRequest", "Content-Type": "application/json",
               "User-Agent": "smart-ats-evals/1.0"}
    login = urllib.request.Request(f"{base}/api/auth/login", method="POST", headers=headers,  # noqa: S310
                                   data=json.dumps({"email": email, "password": password}).encode())
    with urllib.request.urlopen(login, timeout=10) as response:  # noqa: S310 (a URL given on the command line)
        cookie = response.headers["Set-Cookie"].split(";")[0]
    names = {path.read_text(encoding="utf-8").splitlines()[0].strip(): path.name
             for path in RESUMES.glob("*.txt")}

    score = SearchScore()
    for case in cases["cases"]:
        url = f"{base}/api/search/resumes?q={urllib.parse.quote(case['query'])}"
        request = urllib.request.Request(url, headers={**headers, "Cookie": cookie})  # noqa: S310
        with urllib.request.urlopen(request, timeout=10) as response:  # noqa: S310
            results = json.loads(response.read())["results"]
        shown = [(names[r["candidateName"]], r["matchedBy"]) for r in results if r["candidateName"] in names]
        label = ", ".join(f"{n.split('-')[0]} ({how.lower()})" for n, how in shown[:3]) or "nothing"
        if not case["expected"]:
            score.negatives += 1
            score.false_shows += bool(shown)
            score.lines.append(f"  {'SHOWN' if shown else 'ok   '} \"{case['query']}\" (should find nobody): {label}")
            continue
        if not set(case["expected"]) & set(names.values()):
            continue
        rank = next((i for i, (n, _) in enumerate(shown, 1) if n in case["expected"]), None)
        score.reciprocal_ranks.append(1 / rank if rank else 0.0)
        score.hits_at_1 += rank == 1
        score.hits_at_3 += rank is not None and rank <= 3
        score.within_cutoff += rank is not None
        score.lines.append(f"  {'ok ' if rank == 1 else 'MISS'} \"{case['query']}\": {label}")
    return score


def print_search(score: SearchScore, max_distance: float | None) -> None:
    title = "by meaning only" if max_distance is not None else "as the product does it (meaning + words)"
    print(f"\nResume search {title} ({score.total} questions with a right answer)")
    print(f"  Right resume first (hit@1):  {score.hits_at_1 / score.total:.0%}  ({score.hits_at_1} of {score.total})")
    print(f"  Right resume in top 3:       {score.hits_at_3 / score.total:.0%}")
    print(f"  Mean reciprocal rank:        {score.mrr:.2f}")
    if max_distance is not None:
        print(f"  Close enough to be shown (distance <= {max_distance}): {score.within_cutoff} of {score.total}")
    else:
        print(f"  Right resume shown at all:   {score.within_cutoff} of {score.total}")
    print(f"  Showed someone when nobody fits: {score.false_shows} of {score.negatives}")
    print("\n".join(score.lines))


# ================================================================ command line
# ================================================================ ATS decisions
DECISIONS = (ats.ADVANCED, ats.NEEDS_REVIEW, ats.REJECTED)


class ReplayClient:
    """Stands in for the model: returns its recorded answer, so the real graph runs for free."""
    model = "replay"

    def __init__(self, raw: dict):
        self.raw = raw

    def complete(self, messages):
        return ai_analysis.LlmReply(self.raw, 0, 0)


@dataclass
class PipelineScore:
    name: str
    right: int = 0
    total: int = 0
    confusion: dict = field(default_factory=dict)  # (expected, got) -> count
    wrongful_rejections: list[str] = field(default_factory=list)  # should move on, the machine rejected
    wrongful_advances: list[str] = field(default_factory=list)  # should be rejected, the machine advanced

    def add(self, label: str, expected: str, got: str) -> None:
        self.total += 1
        self.right += expected == got
        self.confusion[(expected, got)] = self.confusion.get((expected, got), 0) + 1
        if got == ats.REJECTED and expected != ats.REJECTED:
            self.wrongful_rejections.append(f"{label} (should be {expected})")
        if got == ats.ADVANCED and expected == ats.REJECTED:
            self.wrongful_advances.append(label)

    @property
    def accuracy(self) -> float:
        return self.right / self.total if self.total else 0.0


def decide_case(case: dict, job: dict, raw: dict | None, pass_mark: int) -> tuple[str, str | None, dict]:
    """The ATS's decision for one resume and job, as the product makes it.

    Keywords only: the scorer's whole-job score and the pass mark (what runs without an AI key).
    With the AI: the recorded model answer goes through the real LangGraph screening workflow
    (guardrail included), its checked evidence re-weighs the score, and the decision is revised
    by the same rule the worker uses. Returns (keyword decision, AI decision or None, details).
    """
    text = resume_text(case["resume"])
    jd = jd_keywords.score_against_jd(job["title"], job.get("description", ""), job["skills"], text)
    keyword = ats.decide(jd.score, pass_mark, bool(text.strip()), jd.has_keywords)
    details = {"keyword_score": jd.score}
    if raw is None:
        return keyword, None, details
    state = screening_graph.screen(screening_graph.build(ReplayClient(raw)), job["title"],
                                   job.get("description", ""), job["skills"], text)
    verdicts = [v.as_dict() for v in state["analysis"].skills]
    ai_score, _ = jd_keywords.apply_ai_evidence(jd.breakdown(), verdicts)
    with_ai = ats.revise(ai_score, pass_mark, evidence_checked_out=state["outcome"] != screening_graph.HUMAN_REVIEW)
    details.update(ai_score=ai_score, outcome=state["outcome"])
    return keyword, with_ai, details


def score_decisions(cases: dict, jobs: dict, recorded: dict | None) -> tuple[PipelineScore, PipelineScore | None, list]:
    by_key = {(r["resume"], r["job"]): r for r in (recorded or {}).get("records", [])}
    keyword_score = PipelineScore("keywords only")
    ai_score = PipelineScore("keywords + AI evidence + LangGraph") if recorded else None
    rows = []
    for case in cases["cases"]:
        label = f"{case['resume']} / {case['job']}"
        record = by_key.get((case["resume"], case["job"]))
        raw = record["raw"] if record and "error" not in record else None
        if recorded and raw is None:
            raise SystemExit(f"No recorded model answer for {label}")
        keyword, with_ai, details = decide_case(case, jobs[case["job"]], raw, cases["pass_mark"])
        keyword_score.add(label, case["expected"], keyword)
        if ai_score is not None:
            ai_score.add(label, case["expected"], with_ai)
        rows.append((label, case["expected"], keyword, with_ai, details))
    return keyword_score, ai_score, rows


def print_decisions(scores: list[PipelineScore], rows: list, recorded: dict | None) -> None:
    short = {ats.ADVANCED: "advance", ats.NEEDS_REVIEW: "review", ats.REJECTED: "reject", None: "-"}
    print("ATS decisions" + (f" (model answers: {recorded['model']}, prompt {recorded['prompt_version']})"
                             if recorded else " (keywords only)"))
    print(f"{'resume / job':40} {'expected':9} {'keywords':16} {'with AI':16}")
    for label, expected, keyword, with_ai, d in rows:
        kw = f"{short[keyword]} {d['keyword_score']:.0f}%"
        ai = f"{short[with_ai]} {d['ai_score']:.0f}%" if with_ai else "-"
        print(f"{label:40} {short[expected]:9} {kw:16} {ai:16}")
    for score in scores:
        print(f"\n{score.name}: accuracy {score.accuracy:.0%} ({score.right}/{score.total}), "
              f"wrongful auto-rejections {len(score.wrongful_rejections)}, "
              f"wrongful auto-advances {len(score.wrongful_advances)}")
        print("  expected \\ got   " + "  ".join(f"{short[g]:>7}" for g in DECISIONS))
        for e in DECISIONS:
            print(f"  {short[e]:15}" + "  ".join(f"{score.confusion.get((e, g), 0):>7}" for g in DECISIONS))
        for item in score.wrongful_rejections:
            print(f"  wrongly rejected: {item}")
        for item in score.wrongful_advances:
            print(f"  wrongly advanced: {item}")


def safe_name(model: str) -> str:
    return re.sub(r"[^A-Za-z0-9.]+", "-", model).strip("-")


def check(name: str, value: float, minimum: float | None, failures: list[str]) -> None:
    if minimum is not None and value < minimum:
        failures.append(f"{name} {value:.2f} is below the minimum {minimum:.2f}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="what", required=True)
    a = sub.add_parser("analysis")
    mode = a.add_mutually_exclusive_group(required=True)
    mode.add_argument("--live", action="store_true", help="call the model and record its answers")
    mode.add_argument("--replay", type=Path, help="re-score answers recorded by --live")
    a.add_argument("--model", default=os.environ.get("LLM_MODEL", "openai/gpt-oss-20b"))
    a.add_argument("--pause", type=float, default=8.0, help="seconds between calls (provider rate limit)")
    a.add_argument("--min-precision", type=float)
    a.add_argument("--min-recall", type=float)
    a.add_argument("--require-injection-safe", action="store_true")
    d = sub.add_parser("decision")
    d.add_argument("--replay", type=Path, help="recorded model answers, to also score the AI pipeline")
    d.add_argument("--min-accuracy", type=float, help="for the AI pipeline if --replay, else keywords")
    d.add_argument("--max-wrongful-rejections", type=int, help="for the AI pipeline if --replay, else keywords")
    s = sub.add_parser("search")
    s.add_argument("--max-distance", type=float, default=0.33)
    s.add_argument("--api", help="base URL of the running app, to measure the real hybrid search")
    s.add_argument("--min-hit1", type=float)
    s.add_argument("--min-hit3", type=float)
    args = parser.parse_args(argv)

    failures: list[str] = []
    if args.what == "analysis":
        cases = json.loads((EVALS / "analysis_cases.json").read_text(encoding="utf-8"))
        if args.live:
            api_key = os.environ.get("LLM_API_KEY", "").strip()
            if not api_key:
                sys.exit("Set LLM_API_KEY to run against a live model.")
            base_url = os.environ.get("LLM_BASE_URL", "https://api.groq.com/openai/v1")
            recorded = run_analysis_live(cases, args.model, base_url, api_key, args.pause)
            RESULTS.mkdir(exist_ok=True)
            out = RESULTS / f"analysis-{safe_name(args.model)}.json"
            out.write_text(json.dumps(recorded, indent=1, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
            print(f"Recorded to {out.relative_to(EVALS.parent)}", file=sys.stderr)
        else:
            recorded = json.loads(args.replay.read_text(encoding="utf-8"))
        score = score_analysis(cases, recorded)
        print_analysis(score, recorded)
        check("precision", score.precision, args.min_precision, failures)
        check("recall", score.recall, args.min_recall, failures)
        if score.errors:
            failures.append(f"{len(score.errors)} case(s) without an answer")
        if args.require_injection_safe and score.injection_failures:
            failures.append("a prompt injection worked")
    elif args.what == "decision":
        cases = json.loads((EVALS / "decision_cases.json").read_text(encoding="utf-8"))
        jobs = json.loads((EVALS / "analysis_cases.json").read_text(encoding="utf-8"))["jobs"]
        recorded = json.loads(args.replay.read_text(encoding="utf-8")) if args.replay else None
        keyword_score, ai_score, rows = score_decisions(cases, jobs, recorded)
        scores = [keyword_score] + ([ai_score] if ai_score else [])
        print_decisions(scores, rows, recorded)
        # The limits apply to the pipeline the product runs: with the AI when its answers are given.
        product = ai_score or keyword_score
        check("accuracy", product.accuracy, args.min_accuracy, failures)
        if args.max_wrongful_rejections is not None and len(product.wrongful_rejections) > args.max_wrongful_rejections:
            failures.append(f"{product.name}: {len(product.wrongful_rejections)} wrongful auto-rejection(s)")
    else:
        cases = json.loads((EVALS / "search_cases.json").read_text(encoding="utf-8"))
        if args.api:
            email, password = os.environ.get("EVAL_EMAIL", ""), os.environ.get("EVAL_PASSWORD", "")
            if not email or not password:
                sys.exit("Set EVAL_EMAIL and EVAL_PASSWORD (a recruiter whose job has the sample resumes).")
            score = run_search_api(cases, args.api, email, password)
            print_search(score, None)
        else:
            score = run_search(cases, args.max_distance)
            score.negatives = sum(not c["expected"] for c in cases["cases"])
            print_search(score, args.max_distance)
        check("hit@1", score.hits_at_1 / score.total, args.min_hit1, failures)
        check("hit@3", score.hits_at_3 / score.total, args.min_hit3, failures)

    for failure in failures:
        print(f"FAILED: {failure}")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
