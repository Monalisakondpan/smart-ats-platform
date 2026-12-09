from dsa_matcher import CandidateRanking, calculate_match_score

REQ = ["Java", "Spring Boot", "PostgreSQL", "Docker"]
ALL = ["Docker", "Java", "PostgreSQL", "Spring Boot"]


def score(text, req=REQ):
    return calculate_match_score(req, text)[0]


def test_honest_resume():
    text = "Built services in Java and Spring Boot with PostgreSQL, deployed using Docker."
    assert calculate_match_score(REQ, text) == (100.0, ALL)


def test_line_wrap_in_pdf():
    assert score("Java and Spring\nBoot with PostgreSQL and Docker") == 100.0


def test_alias_postgres():
    assert score("Java, Spring Boot, Postgres, Docker") == 100.0


def test_extra_spaces_and_hyphen():
    assert score("Spring  Boot developer, java, postgresql, docker") == 100.0
    assert score("spring-boot, java, postgresql, docker") == 100.0


def test_bullets_glued():
    assert score("\u2022Java\u2022Spring Boot\u2022PostgreSQL\u2022Docker") == 100.0


def test_negation_is_not_a_match():
    assert score("I have never used Java, Spring Boot, PostgreSQL or Docker.") == 0.0
    assert score("No experience with Docker. Java and Spring Boot and PostgreSQL daily.") == 75.0


def test_negation_stops_at_sentence_end():
    assert score("Never used Docker. Java, Spring Boot, PostgreSQL expert.") == 75.0


def test_javascript_is_not_java():
    assert score("Expert in JavaScript, TypeScript, React") == 0.0


def test_c_vs_cpp():
    assert score("I write C++ daily", ["C"]) == 0.0
    assert score("I write C++ daily", ["C++"]) == 100.0


def test_nosql_not_negated():
    assert score("Worked with No-SQL and SQL databases", ["SQL"]) == 100.0


def test_go_needs_golang():
    assert score("Ready to go and learn", ["Go"]) == 0.0
    assert score("Services written in Golang", ["Go"]) == 100.0


def test_empty_and_scanned_pdf():
    assert score("") == 0.0
    assert calculate_match_score([], "java") == (0.0, [])
    assert calculate_match_score(["", "  "], "java") == (0.0, [])


def test_duplicate_required_skills_counted_once():
    assert calculate_match_score(["Java", "java", "JAVA"], "I know java") == (100.0, ["Java"])


def test_k8s_alias():
    assert score("Deployed on k8s", ["Kubernetes"]) == 100.0


def test_ranking_no_duplicates_and_order():
    r = CandidateRanking()
    r.push(80, 1, "a.pdf")
    r.push(80, 1, "a.pdf")  # redelivery
    r.push(95, 2, "b.pdf")
    r.push(80, 3, "c.pdf")
    top = r.get_top_k(5)
    assert [t["application_id"] for t in top] == [2, 1, 3]
    assert len(top) == 3
