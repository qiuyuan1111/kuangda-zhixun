import contextlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import types
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]
LOCAL = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(LOCAL))

import run  # noqa: E402


class LauncherTests(unittest.TestCase):
    def test_java_major_parser(self):
        self.assertEqual(run.parse_java_major('openjdk version "21.0.13" 2026-10-20 LTS'), 21)
        self.assertEqual(run.parse_java_major('java version "17.0.18"'), 17)
        self.assertIsNone(run.parse_java_major("unknown"))

    def test_running_current_process(self):
        self.assertTrue(run.running(os.getpid()))

    def test_urls_and_paths(self):
        self.assertEqual(run.URL, "http://127.0.0.1:5396/")
        self.assertTrue(run.COMPOSE.is_file())
        self.assertTrue(run.REMOTE.is_dir())

    def test_remote_connection_config(self):
        endpoint = json.loads((ROOT / "services/monitor-service/remote/endpoint.json").read_text(encoding="utf-8"))
        self.assertEqual(endpoint["user"], "seatview")
        self.assertEqual(endpoint["port"], 22222)
        bindings = json.loads((ROOT / "services/monitor-service/remote/bindings.json").read_text(encoding="utf-8"))
        self.assertEqual(len(bindings["media"]), 10)
        layouts = json.loads((LOCAL / "layouts.json").read_text(encoding="utf-8"))
        self.assertEqual(len(layouts), 10)
        media_rooms = {v["room_id"] for v in bindings["media"].values()}
        self.assertEqual(media_rooms, set(layouts))
        notice = json.loads((LOCAL / "演示开放公告.json").read_text(encoding="utf-8"))
        self.assertEqual(set(notice["rooms"]), media_rooms)

    def test_compose_services(self):
        compose = (ROOT / "deploy/compose/docker-compose.yml").read_text(encoding="utf-8")
        for key in (
            "mysql:8.0",
            "redis:7-alpine",
            "apache/kafka:3.8.1",
            "127.0.0.1:${LOCAL_MYSQL_PORT:-13306}:3306",
            "127.0.0.1:${LOCAL_REDIS_PORT:-16379}:6379",
            "127.0.0.1:${LOCAL_KAFKA_PORT:-19092}:9092",
        ):
            self.assertIn(key, compose)
        docker = shutil.which("docker")
        if docker:
            result = subprocess.run(
                [docker, "compose", "-f", str(ROOT / "deploy/compose/docker-compose.yml"), "config"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=30,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.count("host_ip: 127.0.0.1"), 3)

    def test_settings_env_defaults(self):
        old_java = os.environ.get("JAVA_HOME")
        old_port = os.environ.get("LOCAL_MYSQL_PORT")
        with tempfile.TemporaryDirectory() as tmp:
            java = Path(tmp) / "bin" / ("java.exe" if os.name == "nt" else "java")
            java.parent.mkdir(parents=True)
            java.write_text("fake", encoding="utf-8")
            os.environ["JAVA_HOME"] = tmp
            os.environ["LOCAL_MYSQL_PORT"] = "14406"
            try:
                spec = importlib.util.spec_from_file_location("local_settings_test", LOCAL / "settings.py")
                module = importlib.util.module_from_spec(spec)
                spec.loader.exec_module(module)
                self.assertEqual(module.MYSQL_PORT, 14406)
                self.assertEqual(module.MYSQL_ADMIN_USER, "root")
                self.assertEqual(module.MYSQL_ADMIN_PASSWORD, "campus_local_root")
                self.assertEqual(module.REDIS_PORT, 16379)
                self.assertEqual(module.KAFKA_BOOTSTRAP, "127.0.0.1:19092")
                with self.assertRaises(RuntimeError):
                    module.ensure_may_reset(["campus_resource"], False)
                module.ensure_may_reset([], False)
                module.ensure_may_reset(["campus_resource"], True)
            finally:
                if old_java is None:
                    os.environ.pop("JAVA_HOME", None)
                else:
                    os.environ["JAVA_HOME"] = old_java
                if old_port is None:
                    os.environ.pop("LOCAL_MYSQL_PORT", None)
                else:
                    os.environ["LOCAL_MYSQL_PORT"] = old_port


    def test_load_dotenv_parses_quotes_bom_comments_and_preserves_shell(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / ".env"
            path.write_text(
                "\ufeff# comment line\n"
                'export EXPORTED="quoted value"\n'
                "SINGLE='single value'\n"
                "PLAIN=plain # inline comment\n"
                'INLINE_HASH="a#b"\n'
                "EMPTY=\n"
                "KEEP=from-dotenv\n",
                encoding="utf-8",
            )
            with mock.patch.dict(os.environ, {"KEEP": "from-shell"}, clear=True):
                run.load_dotenv(path)
                self.assertEqual(os.environ.get("EXPORTED"), "quoted value")
                self.assertEqual(os.environ.get("SINGLE"), "single value")
                self.assertEqual(os.environ.get("PLAIN"), "plain")
                self.assertEqual(os.environ.get("INLINE_HASH"), "a#b")
                self.assertNotIn("EMPTY", os.environ)
                self.assertEqual(os.environ.get("KEEP"), "from-shell")

    def test_load_dotenv_missing_file_and_invalid_ports_use_defaults(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(os.environ, {}, clear=True):
            run.load_dotenv(Path(tmp) / "missing.env")
            self.assertEqual(run.env_port("LOCAL_MYSQL_PORT", 13306), 13306)
        with mock.patch.dict(
            os.environ,
            {"LOCAL_MYSQL_PORT": "", "LOCAL_REDIS_PORT": "bad", "LOCAL_KAFKA_PORT": "-1"},
            clear=True,
        ):
            self.assertEqual(run.env_port("LOCAL_MYSQL_PORT", 13306), 13306)
            self.assertEqual(run.env_port("LOCAL_REDIS_PORT", 16379), 16379)
            self.assertEqual(run.env_port("LOCAL_KAFKA_PORT", 19092), 19092)
        with mock.patch.dict(os.environ, {"LOCAL_MYSQL_PORT": " 14406 "}, clear=True):
            self.assertEqual(run.env_port("LOCAL_MYSQL_PORT", 13306), 14406)

    def _load_units_module(self):
        fake_httpx = types.ModuleType("httpx")
        fake_httpx.Client = object
        fake_jwt = types.ModuleType("jwt")
        fake_jwt.encode = lambda *args, **kwargs: "token"
        saved = {name: sys.modules.get(name) for name in ("settings", "httpx", "jwt")}
        try:
            with tempfile.TemporaryDirectory() as tmp:
                java = Path(tmp) / "bin" / ("java.exe" if os.name == "nt" else "java")
                java.parent.mkdir(parents=True)
                java.write_text("fake", encoding="utf-8")
                with mock.patch.dict(os.environ, {"JAVA_HOME": tmp}, clear=False):
                    sys.modules.pop("settings", None)
                    with mock.patch.dict(sys.modules, {"httpx": fake_httpx, "jwt": fake_jwt}):
                        spec = importlib.util.spec_from_file_location("units_local_test", LOCAL / "units.py")
                        module = importlib.util.module_from_spec(spec)
                        spec.loader.exec_module(module)
                        return module
        finally:
            for name, value in saved.items():
                if value is None:
                    sys.modules.pop(name, None)
                else:
                    sys.modules[name] = value

    def _fake_stack_state(self):
        return types.SimpleNamespace(
            brokers=types.SimpleNamespace(bootstrap="127.0.0.1:19092", redis_port=16379, redis_pass="redis-pass"),
            accounts={
                mod: {"app": [mod + "_app", "pw"], "migration": [mod + "_migration", "mig"]}
                for mod in ("search", "seatmap", "governance")
            },
            repo=ROOT,
            tokens={"STUDENT": "student-token", "GOVERNANCE_ADMIN": "governor-token", "MONITOR_ADMIN": "monitor-token"},
            services={"C": "service-c", "D": "service-d", "E": "service-e"},
            signing="signing-key",
            layouts={"B2-B204": {}},
            portdb=3306,
        )

    def test_component_passes_ai_and_asr_config_only_to_c(self):
        units = self._load_units_module()
        state = self._fake_stack_state()
        base_env = {
            "ASR_API_KEY": "asr-key",
            "ASR_API_SECRET": "asr-secret",
            "AGENT_PROVIDER": "deepseek",
            "AGENT_MODEL": "deepseek-chat",
            "AGENT_REASONING_EFFORT": "none",
            "LLM_BASE_URL": "https://api.deepseek.com",
            "LLM_API_KEY": "llm-key",
            "UNRELATED": "no",
        }
        with mock.patch.dict(os.environ, base_env, clear=True):
            component = units.Component(state)
            env_c = component.settings("search", 3)
            self.assertEqual(env_c.get("ASR_API_KEY"), "asr-key")
            self.assertEqual(env_c.get("ASR_API_SECRET"), "asr-secret")
            self.assertEqual(env_c.get("AGENT_PROVIDER"), "deepseek")
            self.assertEqual(env_c.get("AGENT_MODEL"), "deepseek-chat")
            self.assertEqual(env_c.get("AGENT_REASONING_EFFORT"), "none")
            self.assertEqual(env_c.get("LLM_BASE_URL"), "https://api.deepseek.com")
            self.assertEqual(env_c.get("LLM_API_KEY"), "llm-key")
            self.assertNotIn("UNRELATED", env_c)

            for mod, num in (("seatmap", 4), ("governance", 5)):
                env_other = component.settings(mod, num)
                for key in ("ASR_API_KEY", "ASR_API_SECRET", "AGENT_PROVIDER", "AGENT_MODEL", "LLM_BASE_URL", "LLM_API_KEY"):
                    self.assertNotIn(key, env_other, f"{mod} 不应接收 {key}")

    def test_component_skips_agent_config_when_llm_key_is_blank(self):
        units = self._load_units_module()
        state = self._fake_stack_state()
        base_env = {
            "ASR_API_KEY": "asr-key",
            "AGENT_PROVIDER": "deepseek",
            "LLM_BASE_URL": "https://api.deepseek.com",
            "LLM_API_KEY": "   ",
        }
        with mock.patch.dict(os.environ, base_env, clear=True):
            env_c = units.Component(state).settings("search", 3)
            self.assertEqual(env_c.get("ASR_API_KEY"), "asr-key")
            for key in ("AGENT_PROVIDER", "LLM_BASE_URL", "LLM_API_KEY"):
                self.assertNotIn(key, env_c)

    def test_component_c_uses_fixed_coordinates_without_amap_key(self):
        units = self._load_units_module()
        state = self._fake_stack_state()
        fixed = json.loads((LOCAL / "geo_fixed.json").read_text(encoding="utf-8"))
        with mock.patch.dict(os.environ, {"AMAP_WEB_KEY": "should-not-be-used"}, clear=True):
            env_c = units.Component(state).settings("search", 3)
        props = json.loads(env_c["SPRING_APPLICATION_JSON"])
        geo = props["campus"]["search"]["geo"]
        self.assertTrue(geo["enabled"])
        self.assertTrue(geo["precomputeOnStartup"])
        self.assertEqual(geo["apiKey"], "")
        self.assertEqual(geo["manualCoordinates"], fixed)
        self.assertEqual(len(fixed), 14)
        self.assertNotIn("AMAP_WEB_KEY", env_c)
        self.assertNotIn("GEO_ENABLED", env_c)
        self.assertNotIn("GEO_PRECOMPUTE_ON_STARTUP", env_c)
        for coord in fixed.values():
            lng, lat = coord.split(",")
            self.assertAlmostEqual(float(lng), 117.14, delta=0.02)
            self.assertAlmostEqual(float(lat), 34.21, delta=0.02)

    def test_stop_without_owned_instance_does_not_touch_docker(self):
        with mock.patch.object(run, "status", return_value=None), mock.patch.object(run, "docker") as docker:
            with contextlib.redirect_stdout(io.StringIO()):
                run.stop()
        docker.assert_not_called()

    def test_project_name_is_deterministic(self):
        self.assertTrue(run.PROJECT.startswith("campus-local-"))
        self.assertEqual(len(run.PROJECT), len("campus-local-") + 8)


if __name__ == "__main__":
    unittest.main()
