"""The LangGraph screening workflow: every branch, and errors left to the worker."""
import pytest

import ai_analysis
import screening_graph as sg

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
THREE_OF_FOUR = answer({"Java": "Built Java services for payments.", "Docker": "Shipped them with Docker.",
                        "SQL": "Wrote SQL reports."})
WEAK = answer({"Java": "Built Java services for payments."})
INVENTED = answer({"Java": "Built Java services for payments.", "Docker": "Shipped them with Docker.",
                   "Kubernetes": "Led a 50-node Kubernetes migration.",  # not in the resume
                   "SQL": "Wrote SQL reports."})


def run(client, resume=RESUME):
    return sg.screen(sg.build(client), "Backend", "", SKILLS, resume)


def test_a_strong_verified_match_is_proposed_for_interview():
    state = run(FakeClient(ALL_FOUND))
    assert state["outcome"] == sg.PROPOSE_INTERVIEW
    assert state["coverage"] == 1.0
    assert "100%" in state["reason"]


def test_the_proposal_threshold_is_inclusive():
    assert run(FakeClient(THREE_OF_FOUR))["outcome"] == sg.PROPOSE_INTERVIEW  # 75%


def test_a_weak_match_ends_with_no_action():
    state = run(FakeClient(WEAK))
    assert state["outcome"] == sg.NO_ACTION
    assert state["coverage"] == 0.25


def test_evidence_the_resume_does_not_contain_goes_to_a_person_and_names_the_skill():
    state = run(FakeClient(INVENTED))
    assert state["outcome"] == sg.HUMAN_REVIEW
    assert state["unverified"] == ["Kubernetes"]
    assert "Kubernetes" in state["reason"]


def test_unverified_evidence_wins_even_over_a_strong_match():
    # 3 of 4 proven would be a proposal, but one invented quote means a person decides.
    assert run(FakeClient(INVENTED))["coverage"] == 0.75


def test_the_analysis_and_token_counts_come_back_for_the_worker():
    state = run(FakeClient(ALL_FOUND))
    assert [s.verdict for s in state["analysis"].skills] == [ai_analysis.FOUND] * 4
    assert state["reply"].prompt_tokens == 10


@pytest.mark.parametrize("error", [ai_analysis.TransientLlmError("429"), ai_analysis.PermanentLlmError("bad key")])
def test_model_errors_reach_the_worker_which_retries_from_the_database(error):
    client = FakeClient(error, ALL_FOUND)
    with pytest.raises(type(error)):
        run(client)
    assert client.calls == 1  # no hidden in-memory retries
