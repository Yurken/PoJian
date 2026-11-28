import importlib.util
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import threading
import unittest
import zipfile

spec = importlib.util.spec_from_file_location(
    "demo_readiness", Path(__file__).parents[1] / "check-demo-readiness.py"
)
readiness = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = readiness
spec.loader.exec_module(readiness)


class DemoReadinessTest(unittest.TestCase):
    def _make_fake_repo(self, root: Path, *, pin_match: bool = True):
        (root / "app").mkdir(parents=True)
        (root / "server").mkdir(parents=True)
        (root / "app/build.gradle.kts").write_text(
            'applicationId = "com.zhiheng.app"\nversionCode = 102\nversionName = "0.6.35"\n',
            encoding="utf-8",
        )
        (root / "app/signing-certificate.sha256").write_text("0" * 64 + "\n", encoding="utf-8")
        (root / "keystore.properties").write_text("storeFile=demo.jks\n", encoding="utf-8")
        for name in readiness.MEASURED_SERVER_FILES:
            (root / "server" / name).write_text(f"# {name}\n", encoding="utf-8")
        measurement = readiness.compute_server_measurement(root / "server")
        pin = measurement if pin_match else ("f" * 64)
        (root / "local.properties").write_text(
            f"pojian.codeMeasurement={pin}\npojian.attestationPublicKey=pub-key-1\n",
            encoding="utf-8",
        )
        return measurement

    def test_measurement_matches_crypto_guard(self):
        repo_root = Path(__file__).resolve().parents[2]
        import sys
        sys.path.insert(0, str(repo_root / "server"))
        from crypto_guard import code_measurement
        self.assertEqual(readiness.compute_server_measurement(repo_root / "server"), code_measurement())

    def test_local_mismatch_and_snapshot_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._make_fake_repo(root, pin_match=False)
            snap_dir = root / "snap"
            snap_dir.mkdir()
            db_path = root / "zhiheng.db"
            conn = sqlite3.connect(db_path)
            conn.executescript(
                "PRAGMA user_version=11; CREATE TABLE browse_events (id INTEGER PRIMARY KEY); INSERT INTO browse_events VALUES (1);"
            )
            conn.commit()
            conn.close()
            with zipfile.ZipFile(snap_dir / "demo-snapshot.zip", "w") as archive:
                archive.write(db_path, "databases/zhiheng.db")

            report = readiness.run_preflight(root, snapshot_dir=snap_dir)
            self.assertFalse(report["ok"])
            by_name = {c["name"]: c for c in report["checks"]}
            self.assertEqual(by_name["local_measurement_pin"]["status"], "FAIL")
            self.assertEqual(by_name["demo_snapshot"]["status"], "PASS")
            self.assertIn("Room v11", by_name["demo_snapshot"]["detail"])

    def test_live_probe_detects_active_attack_simulation_and_passes_when_clean(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            measurement = self._make_fake_repo(root, pin_match=True)
            state = {"tamper": True, "rollback": False}

            class Handler(BaseHTTPRequestHandler):
                def log_message(self, *args):
                    pass

                def do_GET(self):
                    if self.path == "/health":
                        payload = {"status": "ok", "model_configured": True}
                    elif self.path == "/capabilities":
                        payload = {"model_configured": True, "vision_configured": True, "retrieval_configured": True}
                    elif self.path == "/api/v1/health":
                        if self.headers.get("Authorization") != "Bearer secret-tok":
                            self.send_response(401)
                            self.end_headers()
                            self.wfile.write(b'{"error":"unauthorized"}')
                            return
                        payload = {
                            "code_measurement_hash": measurement,
                            "signing_public_key": "pub-key-1",
                            "debug_enabled": True,
                            "simulate_tamper_attack": state["tamper"],
                            "simulate_rollback_attack": state["rollback"],
                            "current_version": 3,
                        }
                    else:
                        self.send_response(404)
                        self.end_headers()
                        return
                    body = json.dumps(payload).encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)

            server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                base = f"http://127.0.0.1:{server.server_port}"
                # Attack left ON -> FAIL
                bad = readiness.run_preflight(root, endpoint=base, token="secret-tok", live=True)
                self.assertFalse(bad["ok"])
                by_name = {c["name"]: c for c in bad["checks"]}
                self.assertEqual(by_name["live_attack_switches"]["status"], "FAIL")

                # Attack OFF -> PASS
                state["tamper"] = False
                good = readiness.run_preflight(root, endpoint=base, token="secret-tok", live=True)
                self.assertTrue(good["ok"])
                by_name = {c["name"]: c for c in good["checks"]}
                self.assertEqual(by_name["live_measurement_match"]["status"], "PASS")
                self.assertEqual(by_name["live_attack_switches"]["status"], "PASS")
            finally:
                server.shutdown()
                server.server_close()


if __name__ == "__main__":
    unittest.main()
