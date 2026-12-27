import heapq
import re
from functools import lru_cache

# ---------------------------------------------------------------- text cleaning
# Characters turned into spaces. We KEEP: letters, digits, + # . ; '  (c++, c#, node.js, sentence ends)
_SEPARATORS = re.compile(r"[\u2010-\u2015\-_/\\|\u2022\u00b7\u25cf\u25aa\u25e6\u25ba*,:()\[\]{}\"\u201c\u201d]")
_SPACES = re.compile(r"\s+")


def normalize(text: str) -> str:
    text = text.lower().replace("\u2019", "'").replace("\u2018", "'")
    text = _SEPARATORS.sub(" ", text)
    return _SPACES.sub(" ", text).strip()


# ---------------------------------------------------------------- skill names
# Every name in one group means the same skill. Written in normalized form
# (lowercase, no dashes/slashes).
_ALIAS_GROUPS: list[list[str]] = [
    ["postgresql", "postgres", "postgre sql"],
    ["mysql", "my sql"],
    ["mongodb", "mongo db", "mongo"],
    ["kubernetes", "k8s"],
    ["javascript", "java script"],
    ["typescript", "type script"],
    ["node.js", "nodejs", "node js"],
    ["react", "react.js", "reactjs", "react js"],
    ["next.js", "nextjs", "next js"],
    ["vue", "vue.js", "vuejs"],
    ["spring boot", "springboot"],
    ["aws", "amazon web services"],
    ["gcp", "google cloud", "google cloud platform"],
    ["azure", "microsoft azure"],
    ["ci cd", "cicd", "continuous integration"],
    ["rest api", "rest apis", "restful api", "restful apis", "restful"],
    ["machine learning", "ml"],
    ["natural language processing", "nlp"],
    ["c#", "csharp", "c sharp"],
    [".net", "dotnet", "dot net"],
    ["golang", "go lang"],
    ["elasticsearch", "elastic search"],
    ["rabbitmq", "rabbit mq"],
    ["sql server", "mssql", "microsoft sql server"],
    ["tensorflow", "tensor flow"],
    ["scikit learn", "sklearn"],
    ["microservices", "microservice", "micro services", "micro service"],
    ["backend", "back end"],
    ["frontend", "front end"],
    ["full stack", "fullstack"],
    ["express.js", "expressjs", "express js"],
    ["graphql", "graph ql"],
    ["oop", "object oriented programming", "object oriented"],
    ["design patterns", "design pattern"],
    ["unit testing", "unit tests", "unit test"],
    ["llm", "llms", "large language model", "large language models"],
    ["generative ai", "genai", "gen ai"],
    ["embeddings", "embedding", "vector embeddings"],
    ["data engineering", "data engineer"],
    ["github actions", "github action"],
]

# Skill names that are also common English words. Only these longer forms count.
_STRICT_ONLY: dict[str, list[str]] = {
    "go": ["golang", "go lang"],
    "r": ["r programming", "r language", "rstudio"],
}

_ALIAS_LOOKUP: dict[str, tuple[str, ...]] = {}
for _group in _ALIAS_GROUPS:
    for _name in _group:
        _ALIAS_LOOKUP[_name] = tuple(_group)


def _names_for(skill_normalized: str) -> tuple[str, ...]:
    if skill_normalized in _STRICT_ONLY:
        return tuple(_STRICT_ONLY[skill_normalized])
    return _ALIAS_LOOKUP.get(skill_normalized, (skill_normalized,))


@lru_cache(maxsize=512)
def _pattern_for(names: tuple[str, ...]) -> "re.Pattern[str]":
    parts = []
    for name in names:
        # spaces inside a name may be any whitespace, so "spring boot" survives line wraps
        parts.append(r"\s+".join(re.escape(word) for word in name.split(" ")))
    body = "|".join(sorted(parts, key=len, reverse=True))
    # not inside a longer word: "java" must not match "javascript"; "c" must not match "c++"
    return re.compile(r"(?<![a-z0-9])(?:" + body + r")(?![a-z0-9+#])")


# ---------------------------------------------------------------- negation guard
_NEGATION = re.compile(
    r"\b(?:no|never|not|without|lack(?:s|ing)?\s+of|haven't|hasn't|don't|doesn't|didn't|unfamiliar\s+with)\b"
    r"[^.;]{0,60}$"
)


def _is_negated(text: str, start: int) -> bool:
    window = text[max(0, start - 80):start]
    cut = max(window.rfind("."), window.rfind(";"))  # only look inside the current sentence
    window = window[cut + 1:]
    if re.search(r"\bno\s*$", window) and text.startswith("sql", start):
        return False  # "No-SQL", "no sql": the word "no" belongs to the skill name
    return bool(_NEGATION.search(window))


def _mentioned(text: str, skill_normalized: str) -> bool:
    pattern = _pattern_for(_names_for(skill_normalized))
    return any(not _is_negated(text, m.start()) for m in pattern.finditer(text))


# ---------------------------------------------------------------- scoring
def calculate_match_score(required_skills: list[str], resume_text: str) -> tuple[float, list[str]]:
    """Returns (score 0-100, matched skills written the way the job wrote them)."""
    unique: dict[str, str] = {}
    for skill in required_skills or []:
        cleaned = (skill or "").strip()
        key = normalize(cleaned)
        if key and key not in unique:
            unique[key] = cleaned
    if not unique:
        return 0.0, []

    text = normalize(resume_text or "")
    matched = sorted(original for key, original in unique.items() if _mentioned(text, key))
    return round(len(matched) / len(unique) * 100.0, 2), matched


# ---------------------------------------------------------------- in-memory ranking
class CandidateRanking:
    """Keeps the best score per application, per job. One entry per application (no duplicates)."""

    def __init__(self) -> None:
        self._entries: dict[int, tuple[float, str]] = {}

    def push(self, match_score: float, application_id: int, resume_name: str) -> None:
        self._entries[application_id] = (float(match_score), resume_name)

    def get_top_k(self, k: int = 5) -> list[dict]:
        # highest score first; on a tie the earlier application (lower id) wins
        top = heapq.nlargest(k, self._entries.items(), key=lambda item: (item[1][0], -item[0]))
        return [
            {"application_id": app_id, "match_score": round(score, 2), "resume_file": resume}
            for app_id, (score, resume) in top
        ]
