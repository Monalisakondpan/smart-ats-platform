"""AI screening workflow as a LangGraph state graph.

    analyse ──(transient error, tries left)──> analyse        retries
       │──(error)──────────────────────────> failed
       └──> guardrail ──(all evidence verified, strong match)──> propose
                     ──(any UNVERIFIED evidence)─────────────────> human_review ──(accept)──> propose
                     │                                                         └─(reject)──> no_action
                     └──(weak match)──────────────────────────────> no_action

The graph never changes a candidate's stage. "propose" only produces a suggestion, which a
recruiter must still approve in the dashboard (ADR 0002). human_review pauses the run with
LangGraph's interrupt(); the run is resumed with the reviewer's answer.
"""
from typing import TypedDict

from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt

import ai_analysis

MAX_ATTEMPTS = 3
STRONG_MATCH = 0.75  # share of required skills FOUND (with verified quotes) to propose an interview


class ScreeningState(TypedDict, total=False):
    job_title: str
    job_description: str
    required_skills: list[str]
    resume_text: str
    attempts: int
    error: str | None
    transient: bool
    analysis: dict | None
    coverage: float
    outcome: str  # PROPOSE_INTERVIEW, NO_ACTION, FAILED
    reason: str


def _analyse(client):
    def node(state: ScreeningState) -> dict:
        attempts = state.get("attempts", 0) + 1
        try:
            analysis, _ = ai_analysis.analyse(client, state["job_title"], state["job_description"],
                                              state["required_skills"], state["resume_text"])
        except ai_analysis.TransientLlmError as e:
            return {"attempts": attempts, "error": str(e), "transient": True}
        except ai_analysis.PermanentLlmError as e:
            return {"attempts": attempts, "error": str(e), "transient": False}
        return {"attempts": attempts, "error": None, "transient": False,
                "analysis": {"summary": analysis.summary,
                             "skills": [s.as_dict() for s in analysis.skills]}}
    return node


def _after_analyse(state: ScreeningState) -> str:
    if state.get("error"):
        if state.get("transient") and state["attempts"] < MAX_ATTEMPTS:
            return "analyse"
        return "failed"
    return "guardrail"


def _guardrail(state: ScreeningState) -> dict:
    skills = state["analysis"]["skills"]
    found = sum(s["verdict"] == ai_analysis.FOUND for s in skills)
    return {"coverage": found / len(skills) if skills else 0.0}


def _after_guardrail(state: ScreeningState) -> str:
    if any(s["verdict"] == ai_analysis.UNVERIFIED for s in state["analysis"]["skills"]):
        return "human_review"  # the model claimed something its quote does not prove
    return "propose" if state["coverage"] >= STRONG_MATCH else "no_action"


def _human_review(state: ScreeningState) -> Command:
    unverified = [s["skill"] for s in state["analysis"]["skills"]
                  if s["verdict"] == ai_analysis.UNVERIFIED]
    answer = interrupt({"question": "The AI's evidence could not be verified. Accept its analysis?",
                        "unverified_skills": unverified})
    if isinstance(answer, dict) and answer.get("accept") is True:
        return Command(goto="propose", update={"reason": "reviewer accepted unverified evidence"})
    return Command(goto="no_action", update={"reason": "reviewer rejected the analysis"})


def _propose(state: ScreeningState) -> dict:
    return {"outcome": "PROPOSE_INTERVIEW",
            "reason": state.get("reason") or f"{state['coverage']:.0%} of required skills verified"}


def _no_action(state: ScreeningState) -> dict:
    return {"outcome": "NO_ACTION",
            "reason": state.get("reason") or f"only {state['coverage']:.0%} of required skills verified"}


def _failed(state: ScreeningState) -> dict:
    return {"outcome": "FAILED", "reason": f"AI analysis failed after {state['attempts']} attempt(s)"}


def build(client, checkpointer=None):
    g = StateGraph(ScreeningState)
    g.add_node("analyse", _analyse(client))
    g.add_node("guardrail", _guardrail)
    g.add_node("human_review", _human_review, destinations=("propose", "no_action"))
    g.add_node("propose", _propose)
    g.add_node("no_action", _no_action)
    g.add_node("failed", _failed)
    g.add_edge(START, "analyse")
    g.add_conditional_edges("analyse", _after_analyse, ["analyse", "guardrail", "failed"])
    g.add_conditional_edges("guardrail", _after_guardrail, ["human_review", "propose", "no_action"])
    for end in ("propose", "no_action", "failed"):
        g.add_edge(end, END)
    return g.compile(checkpointer=checkpointer or InMemorySaver())
