#!/usr/bin/env python3
"""10-second preflight check before a live PoJian demo.

Verifies local signing config, server golden code_measurement alignment,
optional demo-snapshot.zip integrity, and (with --live / --endpoint) live
gateway health, capabilities, V2 security status, and attack-simulation flags.
Never prints raw bearer tokens or secrets.
"""
from __future__ import annotations

import argparse
from contextlib import closing
from dataclasses import asdict, dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile


MEASURED_SERVER_FILES = (
    "monitor_server.py", "emerge_server.py", "claim_presentation.py", "fact_check_cache.py",
    "information_supplement.py", "source_provenance.py", "capture_cleanup.py", "admin.py",
    "semantic_contract.py", "crypto_guard.py", "cognitive_api.py", "secure_gateway.py", "requirements.txt",
)


@dataclass
class CheckResult:
    name: str
    status: str  # "PASS", "WARN", "FAIL"
    detail: str


def compute_server_measurement(server_dir: Path) -> str:
    """Matches server/crypto_guard.py:code_measurement() without requiring third-party imports."""
    digest = hashlib.sha256()
    for name in MEASURED_SERVER_FILES:
        raw = (server_dir / name).read_bytes()
        digest.update(name.encode() + b"\x00" + str(len(raw)).encode() + b"\x00" + raw)
    return digest.hexdigest()


def parse_properties(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    if not path.is_file():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or line.startswith("!"):
            continue
        if "=" in line:
            key, val = line.split("=", 1)
            values[key.strip()] = val.strip().replace("\\:", ":")
    return values


def read_gradle_app_info(gradle_file: Path) -> dict[str, str]:
    text = gradle_file.read_text(encoding="utf-8")
    info: dict[str, str] = {}
    for key, pattern in (
        ("applicationId", r'applicationId\s*=\s*"([^"]+)"'),
        ("versionName", r'versionName\s*=\s*"([^"]+)"'),
        ("versionCode", r"versionCode\s*=\s*(\d+)"),
    ):
        match = re.search(pattern, text)
        if match:
            info[key] = match.group(1)
    return info


def check_snapshot(snapshot_dir: Path) -> CheckResult:
    archive_path = snapshot_dir / "demo-snapshot.zip"
    if not archive_path.is_file():
        return CheckResult("demo_snapshot", "FAIL", f"Missing {archive_path}")
    try:
        with zipfile.ZipFile(archive_path) as archive:
            if "databases/zhiheng.db" not in archive.namelist():
                return CheckResult("demo_snapshot", "FAIL", "Archive missing databases/zhiheng.db")
            with tempfile.TemporaryDirectory(prefix="pojian-preflight-") as tmp:
                db_path = Path(tmp) / "zhiheng.db"
                db_path.write_bytes(archive.read("databases/zhiheng.db"))
                with closing(sqlite3.connect(db_path)) as db:
                    integrity = db.execute("PRAGMA integrity_check").fetchone()
                    if integrity != ("ok",):
                        return CheckResult("demo_snapshot", "FAIL", f"SQLite integrity check failed: {integrity}")
                    version = db.execute("PRAGMA user_version").fetchone()[0]
                    if version < 9:
                        return CheckResult("demo_snapshot", "FAIL", f"Unsupported Room user_version={version}")
                    events = db.execute("SELECT COUNT(*) FROM browse_events").fetchone()[0]
                    if events == 0:
                        return CheckResult("demo_snapshot", "WARN", f"Room v{version}, 0 browse_events (empty snapshot)")
                    return CheckResult(
                        "demo_snapshot",
                        "PASS",
                        f"Room v{version}, {events} browse_events ({archive_path.stat().st_size // 1024} KiB)",
                    )
    except Exception as exc:
        return CheckResult("demo_snapshot", "FAIL", f"Snapshot unreadable: {exc}")


def http_json(url: str, token: str = "", timeout: float = 10.0) -> tuple[int, dict, float]:
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(url, headers=headers, method="GET")
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            body = json.loads(resp.read().decode("utf-8"))
            return resp.status, body, (time.perf_counter() - started) * 1000.0
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw)
        except Exception:
            body = {"error": raw[:200]}
        return err.code, body, (time.perf_counter() - started) * 1000.0


def run_preflight(
    repo_root: Path,
    *,
    endpoint: str = "",
    token: str = "",
    live: bool = False,
    snapshot_dir: Path | None = None,
    timeout: float = 10.0,
) -> dict:
    checks: list[CheckResult] = []

    gradle_info = read_gradle_app_info(repo_root / "app/build.gradle.kts")
    checks.append(
        CheckResult(
            "app_version",
            "PASS" if gradle_info.get("versionName") and gradle_info.get("versionCode") else "FAIL",
            f"{gradle_info.get('applicationId', '?')} v{gradle_info.get('versionName', '?')} (code {gradle_info.get('versionCode', '?')})",
        )
    )

    # Fixed signing presence
    has_keystore = (repo_root / "keystore.properties").is_file() or bool(os.getenv("POJIAN_SIGNING_PROPERTIES"))
    has_cert_pin = (repo_root / "app/signing-certificate.sha256").is_file()
    if has_keystore and has_cert_pin:
        checks.append(CheckResult("signing_config", "PASS", "Fixed keystore properties & certificate pin present"))
    else:
        checks.append(CheckResult("signing_config", "WARN", "Missing keystore.properties or signing-certificate.sha256"))

    # Server code measurement
    measurement = compute_server_measurement(repo_root / "server")
    checks.append(CheckResult("server_measurement", "PASS", measurement))

    # Local properties check
    local_props = parse_properties(repo_root / "local.properties")
    pinned_measurement = local_props.get("pojian.codeMeasurement", "")
    pinned_endpoint = local_props.get("pojian.secureEndpoint", "")
    pinned_pubkey = local_props.get("pojian.attestationPublicKey", "")
    local_token = local_props.get("pojian.serviceToken", "")

    if pinned_measurement:
        if pinned_measurement == measurement:
            checks.append(CheckResult("local_measurement_pin", "PASS", "local.properties pojian.codeMeasurement matches server"))
        else:
            checks.append(
                CheckResult(
                    "local_measurement_pin",
                    "FAIL",
                    f"Mismatch in local.properties; update to pojian.codeMeasurement={measurement}",
                )
            )
    else:
        checks.append(
            CheckResult(
                "local_measurement_pin",
                "WARN",
                f"pojian.codeMeasurement not set in local.properties (expected {measurement[:16]}...)",
            )
        )

    if snapshot_dir is not None:
        checks.append(check_snapshot(snapshot_dir))

    target_endpoint = (endpoint or os.getenv("POJIAN_SECURE_ENDPOINT", "") or pinned_endpoint).rstrip("/")
    target_token = token or os.getenv("POJIAN_SERVICE_TOKEN", "") or local_token

    if live or endpoint:
        if not target_endpoint:
            checks.append(CheckResult("live_endpoint", "FAIL", "No endpoint provided (--endpoint or local.properties pojian.secureEndpoint)"))
        else:
            try:
                code, health, ms = http_json(f"{target_endpoint}/health", timeout=timeout)
                if code == 200 and health.get("status") == "ok":
                    model_ok = bool(health.get("model_configured"))
                    checks.append(
                        CheckResult(
                            "live_health",
                            "PASS" if model_ok else "FAIL",
                            f"HTTP 200 in {ms:.0f} ms (model_configured={model_ok})",
                        )
                    )
                else:
                    checks.append(CheckResult("live_health", "FAIL", f"HTTP {code}: {health}"))
            except Exception as exc:
                checks.append(CheckResult("live_health", "FAIL", f"Unreachable: {exc}"))

            try:
                code, caps, ms = http_json(f"{target_endpoint}/capabilities", timeout=timeout)
                if code == 200:
                    retrieval = bool(caps.get("retrieval_configured"))
                    vision = bool(caps.get("vision_configured"))
                    model_ok = bool(caps.get("model_configured"))
                    status = "PASS" if (model_ok and retrieval) else ("WARN" if model_ok else "FAIL")
                    checks.append(
                        CheckResult(
                            "live_capabilities",
                            status,
                            f"model={model_ok}, vision={vision}, retrieval={retrieval} ({ms:.0f} ms)",
                        )
                    )
                else:
                    checks.append(CheckResult("live_capabilities", "FAIL", f"HTTP {code}: {caps}"))
            except Exception as exc:
                checks.append(CheckResult("live_capabilities", "FAIL", f"Unreachable: {exc}"))

            if not target_token:
                checks.append(CheckResult("live_v2_security", "WARN", "No service token supplied; skipped /api/v1/health"))
            else:
                try:
                    code, sec, ms = http_json(f"{target_endpoint}/api/v1/health", token=target_token, timeout=timeout)
                    if code != 200:
                        checks.append(CheckResult("live_v2_security", "FAIL", f"HTTP {code}: {sec}"))
                    else:
                        remote_meas = sec.get("code_measurement_hash", "")
                        remote_pub = sec.get("signing_public_key", "")
                        tamper_on = bool(sec.get("simulate_tamper_attack"))
                        rollback_on = bool(sec.get("simulate_rollback_attack"))
                        debug_on = bool(sec.get("debug_enabled"))
                        if remote_meas != measurement:
                            checks.append(
                                CheckResult(
                                    "live_measurement_match",
                                    "FAIL",
                                    f"Deployed server measurement ({remote_meas[:12]}...) != local repo ({measurement[:12]}...); redeploy server!",
                                )
                            )
                        else:
                            checks.append(CheckResult("live_measurement_match", "PASS", f"Deployed server matches local code ({ms:.0f} ms)"))
                        if pinned_pubkey and remote_pub and pinned_pubkey != remote_pub:
                            checks.append(CheckResult("live_pubkey_match", "FAIL", "Deployed signing_public_key != local.properties pojian.attestationPublicKey"))
                        if tamper_on or rollback_on:
                            checks.append(
                                CheckResult(
                                    "live_attack_switches",
                                    "FAIL",
                                    f"Attack simulation left ON (tamper={tamper_on}, rollback={rollback_on}); turn off before demo!",
                                )
                            )
                        else:
                            checks.append(
                                CheckResult(
                                    "live_attack_switches",
                                    "PASS" if debug_on else "WARN",
                                    f"All attacks OFF; debug_enabled={debug_on} (v{sec.get('current_version', 0)})",
                                )
                            )
                except Exception as exc:
                    checks.append(CheckResult("live_v2_security", "FAIL", f"Unreachable: {exc}"))

    has_fail = any(c.status == "FAIL" for c in checks)
    return {
        "ok": not has_fail,
        "code_measurement": measurement,
        "app": gradle_info,
        "checks": [asdict(c) for c in checks],
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--endpoint", default="", help="Gateway base URL, e.g. https://demo.example.com")
    parser.add_argument("--token", default="", help="Bearer service token for /api/v1/health")
    parser.add_argument("--live", action="store_true", help="Probe live endpoint from --endpoint / env / local.properties")
    parser.add_argument("--snapshot", type=Path, default=None, help="Directory containing demo-snapshot.zip to validate")
    parser.add_argument("--timeout", type=float, default=10.0, help="HTTP probe timeout in seconds")
    parser.add_argument("--json", action="store_true", dest="as_json", help="Emit JSON summary")
    args = parser.parse_args(argv)

    repo_root = Path(__file__).resolve().parents[1]
    report = run_preflight(
        repo_root,
        endpoint=args.endpoint,
        token=args.token,
        live=args.live,
        snapshot_dir=args.snapshot,
        timeout=args.timeout,
    )
    if args.as_json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        for item in report["checks"]:
            print(f"[{item['status']:4}] {item['name']}: {item['detail']}")
        print(f"\nOverall: {'READY' if report['ok'] else 'ACTION REQUIRED'}")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
