"""解析 B 的运行配置。只在 TEST 采用首轮联调的公钥配置。"""

from collections.abc import Mapping


def runtime_env(source: Mapping[str, str]) -> dict[str, str]:
    def read(*names: str, default: str = "", preserve: bool = False) -> str:
        for name in names:
            value = source.get(name, "")
            if stripped := value.strip():
                return value if preserve else stripped
        return default

    module_env = read("B_ENV")
    app_env = read("APP_ENV")
    if module_env and app_env and module_env.lower() != app_env.lower():
        raise ValueError("B_ENV 与 APP_ENV 不一致")
    mode = module_env or app_env
    testing = mode.lower() == "test"

    # 生产配置始终使用 B 显式指定的信任来源。不要从调用方的令牌推断签发者或受众。
    jwks = read("B_JWKS_URL")
    issuer = read("B_ISSUER")
    audience = read("B_AUDIENCE")
    if testing:
        jwks = jwks or read("AUTH_JWKS_URI")
        issuer = issuer or read("AUTH_ISSUER", "JWT_ISSUER")
        audience = audience or read("AUTH_AUDIENCE")
        if "," in audience:
            raise ValueError("请用 B_AUDIENCE 指定 B 的单个受众，服务受众用 B_SERVICE_AUDIENCE")

    env = {
        "B_ENV": mode,
        "B_JWKS_URL": jwks,
        "B_ISSUER": issuer,
        "B_AUDIENCE": audience,
        "B_SERVICE_AUDIENCE": read("B_SERVICE_AUDIENCE", default=audience),
        "B_RESOURCE_URL": read(
            "B_RESOURCE_URL", "RESOURCE_BASE_URL", default="http://127.0.0.1:8081" if testing else ""
        ),
        "B_SERVICE_TOKEN": read("B_SERVICE_TOKEN", "MONITOR_SERVICE_TOKEN", preserve=True),
        "B_DB_HOST": read("B_DB_HOST", "MYSQL_HOST"),
        "B_DB_PORT": read("B_DB_PORT", "MYSQL_PORT", default="3306"),
        "B_DB_USER": read("B_DB_USER", "MONITOR_DB_USER"),
        "B_DB_PASSWORD": read("B_DB_PASSWORD", "MONITOR_DB_PASSWORD", preserve=True),
        "B_CATALOG": read("B_CATALOG"),
        "B_IDEMPOTENCY_HOURS": read("B_IDEMPOTENCY_HOURS"),
    }
    missing = [name for name, value in env.items() if not value]
    if missing:
        raise ValueError("缺少 B 启动配置 " + ", ".join(missing))
    if read("MONITOR_DB_NAME", default="campus_monitor") != "campus_monitor":
        raise ValueError("MONITOR_DB_NAME 必须指向 B 的 campus_monitor 库")
    if policy := read("B_QUERY_POLICY"):
        env["B_QUERY_POLICY"] = policy
    return env
