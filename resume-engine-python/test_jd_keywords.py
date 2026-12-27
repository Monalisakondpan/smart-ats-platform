import pytest

import jd_keywords as jd
from dsa_matcher import calculate_match_score

JOB_TEXT = (
    "We build microservices with Spring Boot and REST APIs, deployed through CI/CD with Docker on AWS. "
    "No Kubernetes needed. Nice to have: React, LLMs."
)


def test_tech_terms_are_found_in_the_job_text():
    found = jd.keywords_in(JOB_TEXT)
    for term in ("Spring Boot", "REST API", "Microservices", "CI/CD", "Docker", "AWS", "React", "LLM"):
        assert term in found


def test_a_term_the_job_says_it_does_not_need_is_not_asked_for():
    assert "Kubernetes" not in jd.keywords_in(JOB_TEXT)


@pytest.mark.parametrize("text", ["Let's go!", "Take a rest.", "Express yourself.", "Spring hiring drive"])
def test_ordinary_english_words_are_not_read_as_skills(text):
    assert jd.keywords_in(text) == ()


def test_aliases_and_whole_words():
    assert jd.keywords_in("k8s and back-end work") == ("Kubernetes", "Backend")
    assert jd.keywords_in("JavaScript only") == ("JavaScript",)  # not "Java"


def test_the_title_counts_too():
    assert jd.keywords_in("Senior Backend Engineer (Java)") == ("Java", "Backend")


def test_parts_are_weighted_and_a_keyword_counts_once():
    result = jd.score_against_jd(
        title="Backend Engineer (Java)",
        description="Java services with REST APIs and Docker on AWS.",
        required_skills=["Java", "PostgreSQL"],
        resume_text="Java and PostgreSQL. Built REST APIs.",
    )
    assert result.parts["required"].to_dict() == {"matched": ["Java", "PostgreSQL"], "missing": []}
    # "Java" is required, so the description and title do not count it again
    assert result.parts["description"].to_dict() == {"matched": ["REST API"], "missing": ["AWS", "Docker"]}
    assert result.parts["title"].to_dict() == {"matched": [], "missing": ["Backend"]}
    # 0.7 x 2/2 + 0.2 x 1/3 + 0.1 x 0/1
    assert result.score == round((0.7 + 0.2 / 3) * 100, 2)


def test_a_job_with_only_required_skills_scores_as_before():
    skills, resume = ["Java", "Docker", "Kubernetes"], "Java and Docker in production."
    result = jd.score_against_jd("Associate", "Open position", skills, resume)
    assert (result.score, result.required_matched) == calculate_match_score(skills, resume)


def test_a_job_without_required_skills_is_scored_on_its_description():
    result = jd.score_against_jd("Engineer", "Python and SQL every day.", [], "Python developer.")
    assert result.score == 50.0
    assert result.has_keywords


def test_a_job_with_no_keywords_at_all_has_nothing_to_score():
    result = jd.score_against_jd("Associate", "Open position", [], "Anything")
    assert (result.score, result.has_keywords) == (0.0, False)


def test_the_breakdown_carries_the_weights_and_every_part():
    breakdown = jd.score_against_jd("Backend", "Docker", ["Java"], "Java").breakdown()
    assert breakdown["weights"] == jd.WEIGHTS
    assert set(breakdown) == {"weights", "required", "description", "title"}
