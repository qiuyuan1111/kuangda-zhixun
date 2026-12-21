"""用临时值验证 TEST 配置与 B 原有显式配置的边界。"""

from uuid import uuid4

import pytest

from monitor.config import runtime_env


@pytest.fixture
def shared():
    return {
        "APP_ENV": "TEST",
        "AUTH_JWKS_URI": "http://127.0.0.1:8086/api/v1/auth/jwks",
        "AUTH_ISSUER": "test-issuer",
        "AUTH_AUDIENCE": "monitor",
        "MYSQL_HOST": "127.0.0.1",
        "MYSQL_PORT": "13306",
        "MONITOR_DB_NAME": "campus_monitor",
        "MONITOR_DB_USER": "svc_monitor_app",
        "MONITOR_DB_PASSWORD": str(uuid4()),
        "MONITOR_SERVICE_TOKEN": str(uuid4()),
        "B_CATALOG": "catalog.json",
        "B_IDEMPOTENCY_HOURS": "24",
    }


def test_shared_test_config_only_reads_b_credentials(shared):
    env = runtime_env(shared | {"FEEDBACK_CONTEXT_KEY": str(uuid4()), "B_QUERY_POLICY": "policy.json"})
    assert env["B_JWKS_URL"] == shared["AUTH_JWKS_URI"]
    assert env["B_ISSUER"] == shared["AUTH_ISSUER"]
    assert env["B_AUDIENCE"] == env["B_SERVICE_AUDIENCE"] == "monitor"
    assert env["B_RESOURCE_URL"] == "http://127.0.0.1:8081"
    assert env["B_DB_HOST"] == shared["MYSQL_HOST"] and env["B_DB_PORT"] == "13306"
    assert env["B_DB_USER"] == "svc_monitor_app"
    assert env["B_DB_PASSWORD"] == shared["MONITOR_DB_PASSWORD"]
    assert env["B_SERVICE_TOKEN"] == shared["MONITOR_SERVICE_TOKEN"]
    assert env["B_QUERY_POLICY"] == "policy.json"
    assert "FEEDBACK_CONTEXT_KEY" not in env


def test_explicit_b_settings_override_shared_values(shared):
    overrides = dict(
        B_RESOURCE_URL="https://a.invalid",
        B_JWKS_URL="https://auth.invalid/jwks",
        B_ISSUER="issuer",
        B_AUDIENCE="user",
        B_SERVICE_AUDIENCE="service",
        B_DB_PORT="3307",
        B_SERVICE_TOKEN=str(uuid4()),
    )
    actual = runtime_env(shared | overrides)
    assert all(actual[k] == v for k, v in overrides.items())
    assert "B_QUERY_POLICY" not in actual


@pytest.mark.parametrize("stage", ["production", "local", ""])
def test_shared_test_jwks_never_enabled_in_other_environments(shared, stage):
    with pytest.raises(ValueError, match="B_JWKS_URL") as error:
        runtime_env(shared | {"APP_ENV": stage})
    assert "B_ISSUER" in str(error.value) and "B_AUDIENCE" in str(error.value)
    assert shared["MONITOR_SERVICE_TOKEN"] not in str(error.value)
    assert shared["MONITOR_DB_PASSWORD"] not in str(error.value)


def test_conflicting_environment_and_cross_module_database_are_rejected(shared):
    with pytest.raises(ValueError, match="APP_ENV"):
        runtime_env(shared | {"APP_ENV": "production", "B_ENV": "test"})
    with pytest.raises(ValueError, match="MONITOR_DB_NAME"):
        runtime_env(shared | {"MONITOR_DB_NAME": "campus_resource"})


def test_shared_audience_list_needs_explicit_b_target(shared):
    shared["AUTH_AUDIENCE"] = "resource,monitor"
    with pytest.raises(ValueError, match="B_AUDIENCE"):
        runtime_env(shared)
    assert runtime_env(shared | {"B_AUDIENCE": "monitor"})["B_AUDIENCE"] == "monitor"


def test_other_services_or_migration_credentials_cannot_replace_b(shared):
    del shared["MONITOR_SERVICE_TOKEN"]
    del shared["MONITOR_DB_PASSWORD"]
    shared["SEATMAP_SERVICE_TOKEN"] = str(uuid4())
    shared["MONITOR_FLYWAY_PASSWORD"] = str(uuid4())
    with pytest.raises(ValueError, match="B_SERVICE_TOKEN") as error:
        runtime_env(shared)
    assert "B_DB_PASSWORD" in str(error.value)
