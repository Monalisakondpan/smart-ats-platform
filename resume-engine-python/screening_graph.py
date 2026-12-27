"""The AI screening workflow, as a LangGraph state graph. The AI worker runs it for every analysis.

    analyse ──> guardrail ──(any evidence the resume does not contain)──> human_review
                          ──(enough required skills proven)────────────> propose
                          └─(otherwise)────────────────────────────────> no_action

    analyse     the model reads the resume and names its evidence for each required skill
    guardrail   every quote is checked against the resume text (ai_analysis.find_evidence):
                a quote that is not there makes that skill UNVERIFIED, never FOUND
    outcomes    HUMAN_REVIEW       the ATS must not decide on evidence that did not check out:
                                   the application goes to a recruiter (NEEDS_REVIEW)
                PROPOSE_INTERVIEW  a suggestion for the recruiter, who must approve it in the
                                   dashboard (ADR 0002): the graph never changes a stage itself
                NO_ACTION          the ATS's pass-mark decision stands

The graph is pure: no database, no sleeping, no in-memory pauses. Two things a long-running
service must survive a restart for are left to the worker, which keeps them in the database:
retrying a failed model call (an error here propagates and the worker reschedules the analysis),
and waiting for a person (the review and the suggestion live in the dashboard).
"""
from typing import Any, TypedDict

from langgraph.graph import END, START, StateGraph

import ai_analysis

HUMAN_REVIEW = "HUMAN_REVIEW"
PROPOSE_INTERVIEW = "PROPOSE_INTERVIEW"
NO_ACTION = "NO_ACTION"

STRONG_MATCH = 0.75  # share of required skills proven by verified quotes to propose an interview


class ScreeningState(TypedDict, total=False):
    job_title: str
    job_description: str
    required_skills: list[str]
    resume_text: str
    analysis: Any  # ai_analysis.Analysis
    reply: Any  # ai_analysis.LlmReply (token counts for the metrics)
    coverage: float
    unverified: list[str]
    outcome: str
    reason: str


def _analyse(client):
    def node(state: ScreeningState) -> dict:
        # The verdicts come back already checked: ai_analysis.analyse marks a quote it cannot find
        # in the resume UNVERIFIED. Model errors propagate: the worker retries from the database.
        analysis, reply = ai_analysis.analyse(client, state["job_title"], state["job_description"],
                                              state["required_skills"], state["resume_text"])
        return {"analysis": analysis, "reply": reply}
    return node


def _guardrail(state: ScreeningState) -> dict:
    skills = state["analysis"].skills
    found = sum(s.verdict == ai_analysis.FOUND for s in skills)
    return {"coverage": found / len(skills) if skills else 0.0,
            "unverified": [s.skill for s in skills if s.verdict == ai_analysis.UNVERIFIED]}


def _route(state: ScreeningState) -> str:
    if state["unverified"]:
        return "human_review"  # the model claimed something its quote does not prove
    return "propose" if state["coverage"] >= STRONG_MATCH else "no_action"


def _human_review(state: ScreeningState) -> dict:
    return {"outcome": HUMAN_REVIEW,
            "reason": "AI evidence not found in the resume for: " + ", ".join(state["unverified"])}


def _propose(state: ScreeningState) -> dict:
    return {"outcome": PROPOSE_INTERVIEW,
            "reason": f"{state['coverage']:.0%} of required skills proven by quotes from the resume"}


def _no_action(state: ScreeningState) -> dict:
    return {"outcome": NO_ACTION,
            "reason": f"{state['coverage']:.0%} of required skills proven by quotes from the resume"}


def build(client):
    g = StateGraph(ScreeningState)
    g.add_node("analyse", _analyse(client))
    g.add_node("guardrail", _guardrail)
    g.add_node("human_review", _human_review)
    g.add_node("propose", _propose)
    g.add_node("no_action", _no_action)
    g.add_edge(START, "analyse")
    g.add_edge("analyse", "guardrail")
    g.add_conditional_edges("guardrail", _route, ["human_review", "propose", "no_action"])
    for end in ("human_review", "propose", "no_action"):
        g.add_edge(end, END)
    return g.compile()


def screen(graph, title: str, description: str, required_skills: list[str], resume_text: str) -> ScreeningState:
    """Runs one screening to its end. Raises the model's errors (TransientLlmError, PermanentLlmError)."""
    return graph.invoke({"job_title": title, "job_description": description or "",
                         "required_skills": list(required_skills or []), "resume_text": resume_text})
