"""Java and Python both declare the queues, and RabbitMQ refuses a declare whose settings differ.
This reads the Java config, so a change on one side only fails here instead of in production."""

import re
from pathlib import Path

import pytest

import main

JAVA = Path(__file__).resolve().parent.parent / (
    "core-service-java/src/main/java/com/smartats/core_service/config/RabbitMQConfig.java")


@pytest.fixture(scope="module")
def java_constants():
    if not JAVA.is_file():
        pytest.skip("Java sources are not next to this folder (e.g. inside the Docker image)")
    source = JAVA.read_text(encoding="utf-8")
    return dict(re.findall(r"static final \w+ (\w+) = \"?([^\";]+)\"?;", source)), source


def test_queue_names_and_delivery_limit_match_java(java_constants):
    constants, _ = java_constants
    assert constants["RESUME_QUEUE"] == main.RESUME_QUEUE
    assert constants["FAILED_QUEUE"] == main.FAILED_QUEUE
    assert int(constants["DELIVERY_LIMIT"]) == main.QUEUE_ARGUMENTS[main.RESUME_QUEUE]["x-delivery-limit"]


def test_java_declares_the_same_kind_of_main_queue(java_constants):
    _, source = java_constants
    assert ".quorum()" in source
    assert ".deadLetterRoutingKey(FAILED_QUEUE)" in source
    assert main.QUEUE_ARGUMENTS[main.RESUME_QUEUE]["x-queue-type"] == "quorum"
    assert main.QUEUE_ARGUMENTS[main.RESUME_QUEUE]["x-dead-letter-routing-key"] == main.FAILED_QUEUE
