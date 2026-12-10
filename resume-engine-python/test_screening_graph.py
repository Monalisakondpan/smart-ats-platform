"""The LangGraph screening workflow: every branch, retries, and the human review pause."""
import itertools

import pytest
from langgraph.types import Command

import ai_analysis
import screening_graph

SKILLS = ["Java", "Docker", "Kubernetes", "SQL"]
RESUME = ("Backend engineer.\nBuilt Java services for payments.\nShipped them with Docker.\n"
          "Ran workloads on Kubernetes.\nWrote SQL reports.\n")


def answer(found: dict[str, str | None]) -> ai_analysis.LlmReply:
    """A model reply: skill -> quote (found) or None (not found)."""
    return ai_analysis.LlmReply(
        content={"summary": "A backend engineer.",
                 "skills": [{"skill": s, "found": found.get(s) is not None,
                             "evidence": found.get(s) or ""} for s in SKILLS]},
        prompt_tokens=10, completion_tokens=10)


class FakeClient:
    def __init__(self, *replies):
        self.replies = iter(replies)
        self.calls = 0

    def complete(self, messages):
        self.calls += 1
        reply = next(self.replies)
        if isinstance(reply, Exception):
            raise reply
        return reply


ALL_FOUND = answer({"Java": "Built Java services for payments.", "Docker": "Shipped them with Docker.",
                    "Kubernetes": "Ran workloads on Kubernetes.", "SQL": "Wrote SQL reports."})
WEAK = answer({"Java": "Built Java services for payments."})
INVENTED = answer({"Java": "Built Java services for payments.", "Docker": "Shipped them with Docker.",
                   "Kubernetes": "Led a 50-node Kubernetes migration.",  # not in the resume
                   "SQL": "Wrote SQL reports."})

_threads = itertools.count()


def run(client, resume=RESUME):
    graph = screening_graph.build(client)
    config = {"configurable": {"thread_id": f"t{next(_threads)}"}}
    state = graph.invoke({"job_title": "Backend", "job_description": "", "required_skills": SKILLS,
                          "resume_text": resume}, config)
    return graph, config, state


def test_verified_strong_match_is_proposed_without_review():
    _, _, state = run(FakeClient(ALL_FOUND))
    assert state["outcome"] == "PROPOSE_INTERVIEW"
    assert state["coverage"] == 1.0
    assert "__interrupt__" not in state


def test_weak_match_ends_with_no_action():
    _, _, state = run(FakeClient(WEAK))
    assert state["outcome"] == "NO_ACTION"
    assert state["coverage"] == 0.25


def test_transient_errors_are_retried_then_succeed():
    client = FakeClient(ai_analysis.TransientLlmError("429"), ai_analysis.TransientLlmError("timeout"),
                        ALL_FOUND)
    _, _, state = run(client)
    assert client.calls == 3
    assert state["outcome"] == "PROPOSE_INTERVIEW"


def test_retries_stop_at_the_limit():
    client = FakeClient(*[ai_analysis.TransientLlmError("429")] * 5)
    _, _, state = run(client)
    assert client.calls == screening_graph.MAX_ATTEMPTS
    assert state["outcome"] == "FAILED"


def test_permanent_errors_are_not_retried():
    client = FakeClient(ai_analysis.PermanentLlmError("bad key"), ALL_FOUND)
    _, _, state = run(client)
    assert client.calls == 1
    assert state["outcome"] == "FAILED"


def test_invented_evidence_pauses_for_a_human_and_names_the_skill():
    _, _, state = run(FakeClient(INVENTED))
    assert "outcome" not in state  # paused, nothing decided
    (pause,) = state["__interrupt__"]
    assert pause.value["unverified_skills"] == ["Kubernetes"]


@pytest.mark.parametrize("accept, outcome", [(True, "PROPOSE_INTERVIEW"), (False, "NO_ACTION")])
def test_the_reviewer_decides_after_the_pause(accept, outcome):
    graph, config, _ = run(FakeClient(INVENTED))
    state = graph.invoke(Command(resume={"accept": accept}), config)
    assert state["outcome"] == outcome
    assert "reviewer" in state["reason"]


def test_anything_but_an_explicit_accept_is_a_rejection():
    graph, config, _ = run(FakeClient(INVENTED))
    state = graph.invoke(Command(resume="yes"), config)
    assert state["outcome"] == "NO_ACTION"
