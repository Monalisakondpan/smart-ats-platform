"""Scoring a resume against the WHOLE job description, not only its required-skills list.

A job has three parts that name what it wants:

    required skills   what the recruiter listed explicitly            weight 0.70
    description       tech terms the job text mentions ("REST APIs")  weight 0.20
    title             tech terms in the title ("Backend", "Java")     weight 0.10

Each part scores the share of its keywords the resume mentions, and the parts are combined by
weight. A keyword counts once, in the first part that names it (a skill listed AND mentioned in
the description belongs to the required part). A part with no keywords drops out and the others
share its weight, so a job with a short description scores exactly as it did before: on its
required skills alone.

The description and title are read with a fixed vocabulary of tech terms (below), using the same
matching as resumes: aliases ("k8s" = Kubernetes), whole words only ("Java" is not "JavaScript"),
and negations skipped ("no Kubernetes needed" does not ask for Kubernetes).
"""

from dataclasses import dataclass, field
from functools import lru_cache

from dsa_matcher import _mentioned, _names_for, normalize

WEIGHTS = {"required": 0.70, "description": 0.20, "title": 0.10}

# Terms looked for in a job's description and title, written the way they are shown. Words that are
# also ordinary English ("go", "rest", "express", "spring") are left out, or only their longer,
# unambiguous forms are listed ("golang", "rest api", "express.js", "spring boot").
VOCABULARY: tuple[str, ...] = (
    # languages
    "Java", "Python", "JavaScript", "TypeScript", "C++", "C#", "Golang", "Kotlin", "Scala", "Rust",
    "Ruby", "PHP", "SQL", "Bash",
    # backend and frameworks
    "Spring Boot", "Hibernate", "Node.js", "Express.js", "Django", "Flask", "FastAPI", ".NET",
    "REST API", "GraphQL", "gRPC", "Microservices", "OOP", "Design Patterns", "System Design",
    # frontend
    "React", "Angular", "Vue", "Next.js", "HTML", "CSS", "Redux", "Tailwind",
    # data
    "PostgreSQL", "MySQL", "MongoDB", "Redis", "Elasticsearch", "SQL Server", "Oracle", "Kafka",
    "RabbitMQ", "Spark", "Pandas", "NumPy",
    # cloud and operations
    "AWS", "GCP", "Azure", "Docker", "Kubernetes", "Terraform", "Ansible", "Jenkins",
    "GitHub Actions", "CI/CD", "Linux", "Git", "Nginx", "Prometheus", "Grafana",
    # practice
    "Unit Testing", "JUnit", "Pytest", "Agile", "Scrum", "Security", "OAuth", "JWT",
    # AI
    "Machine Learning", "Deep Learning", "NLP", "LLM", "Generative AI", "RAG", "LangChain",
    "LangGraph", "TensorFlow", "PyTorch", "Scikit-learn", "Prompt Engineering", "Embeddings",
    # roles named in titles
    "Backend", "Frontend", "Full Stack", "DevOps", "Data Engineering", "Cloud",
)


def _key(term: str) -> tuple[str, ...]:
    """One key per skill, whatever name it is written with ("k8s" and "Kubernetes" share one)."""
    return _names_for(normalize(term))


@lru_cache(maxsize=256)
def keywords_in(text: str) -> tuple[str, ...]:
    """The vocabulary terms a piece of job text asks for, in vocabulary order."""
    normalized = normalize(text or "")
    if not normalized:
        return ()
    return tuple(term for term in VOCABULARY if _mentioned(normalized, normalize(term)))


@dataclass
class PartResult:
    matched: list[str] = field(default_factory=list)
    missing: list[str] = field(default_factory=list)

    @property
    def total(self) -> int:
        return len(self.matched) + len(self.missing)

    def to_dict(self) -> dict:
        return {"matched": self.matched, "missing": self.missing}


@dataclass
class JdScore:
    score: float  # 0-100, rounded to 2 decimals
    required_matched: list[str]  # the required skills found, written the way the job wrote them
    parts: dict[str, PartResult]  # "required", "description", "title"

    @property
    def has_keywords(self) -> bool:
        return any(part.total for part in self.parts.values())

    def breakdown(self) -> dict:
        """What is stored with the application, for the recruiter to see why it scored so."""
        return {
            "weights": WEIGHTS,
            **{name: part.to_dict() for name, part in self.parts.items()},
        }


def score_against_jd(title: str, description: str, required_skills: list[str], resume_text: str) -> JdScore:
    resume = normalize(resume_text or "")
    seen: set[tuple[str, ...]] = set()

    def part(terms) -> PartResult:
        result = PartResult()
        for term in terms:
            cleaned = (term or "").strip()
            key = _key(cleaned)
            if not cleaned or key in seen:
                continue  # empty, or already counted in an earlier part
            seen.add(key)
            (result.matched if _mentioned(resume, normalize(cleaned)) else result.missing).append(cleaned)
        return result

    parts = {
        "required": part(required_skills or []),
        "description": part(keywords_in(description or "")),
        "title": part(keywords_in(title or "")),
    }

    used = {name: p for name, p in parts.items() if p.total}
    weight_total = sum(WEIGHTS[name] for name in used)
    score = 0.0
    if weight_total:
        score = sum(WEIGHTS[name] * len(p.matched) / p.total for name, p in used.items()) / weight_total * 100
    return JdScore(round(score, 2), sorted(parts["required"].matched), parts)


# ---------------------------------------------------------------- AI evidence
# How much a required skill counts once the AI has checked the resume for it. The AI's quote is
# verified against the resume text before it is trusted (ai_analysis.find_evidence), so FOUND
# always comes with a real line from the resume.
AI_CREDIT = {"FOUND": 1.0, "UNVERIFIED": 0.5, "NOT_FOUND": 0.0}


def apply_ai_evidence(breakdown: dict, verdicts: list[dict]) -> tuple[float, dict]:
    """The score again, with the required skills weighed by the AI's checked evidence.

    FOUND (a real quote) counts fully, also for a skill the keyword search missed; UNVERIFIED (a
    keyword was there but the model's quote was not) counts half; NOT_FOUND counts nothing, even
    if the keyword appears ("I want to learn Kubernetes"). A skill the AI said nothing about keeps
    its keyword result. The description and title parts are unchanged.
    Returns (new score, breakdown with an "ai" verdict per required skill and the keyword score).
    """
    by_key = {_key(v.get("skill") or ""): v.get("verdict") for v in verdicts or [] if v.get("skill")}
    weights = breakdown.get("weights") or WEIGHTS
    required = breakdown.get("required") or {"matched": [], "missing": []}

    ai: dict[str, str] = {}
    credit = 0.0
    for skill, keyword_found in [(s, True) for s in required.get("matched", [])] + \
                                [(s, False) for s in required.get("missing", [])]:
        verdict = by_key.get(_key(skill))
        if verdict in AI_CREDIT:
            ai[skill] = verdict
            credit += AI_CREDIT[verdict]
        else:
            credit += 1.0 if keyword_found else 0.0

    shares = _shares(breakdown)
    total_required = len(required.get("matched", [])) + len(required.get("missing", []))
    if total_required:
        shares["required"] = credit / total_required

    updated = {**breakdown, "required": {**required, "ai": ai}}
    updated.setdefault("keyword_score", _combine(_shares(breakdown), weights))
    return _combine(shares, weights), updated


def _shares(breakdown: dict) -> dict[str, float]:
    """Each part's share of keywords found, for the parts that have keywords."""
    shares = {}
    for name in ("required", "description", "title"):
        part = breakdown.get(name) or {}
        total = len(part.get("matched", [])) + len(part.get("missing", []))
        if total:
            shares[name] = len(part.get("matched", [])) / total
    return shares


def _combine(shares: dict[str, float], weights: dict) -> float:
    """The weighted score 0-100; parts without keywords are absent and the others share their weight."""
    weight_total = sum(weights.get(name, 0) for name in shares)
    if not weight_total:
        return 0.0
    return round(sum(weights.get(name, 0) * share for name, share in shares.items()) / weight_total * 100, 2)
