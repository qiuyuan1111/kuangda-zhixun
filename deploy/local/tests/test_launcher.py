import contextlib
import importlib.util
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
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
