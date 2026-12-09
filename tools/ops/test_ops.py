"""Failure-path tests for local operations; no Docker daemon or repository credentials used."""
import base64
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import sys
import unittest
from unittest.mock import patch

import tropicube_ops as ops
import windows_task
import smoke_test
import incident_alerts


class OperationsTest(unittest.TestCase):
    def test_interactive_bedrock_uses_the_same_private_port_for_both_protocols(self):
        java = smoke_test.interactive_ports()
        self.assertEqual(1, len(java))
        ports = smoke_test.interactive_ports(19142)
        self.assertEqual(java[0], ports[0])
        self.assertEqual({"tcp", "udp"}, {port["protocol"] for port in ports[1:]})
        for port in ports[1:]:
            self.assertEqual(("127.0.0.1", "19142", 19132),
                             (port["host_ip"], port["published"], port["target"]))
        with self.assertRaises(ValueError):
            smoke_test.interactive_ports(80)

    def test_incident_retries_delivery_with_stable_identity_and_recovers_once(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "alerts.json"
            sent = []

            def failing_sender(event):
                sent.append(event)
                raise RuntimeError("offline")

            incident_alerts.update(path, ["backup>26h"], 0, sent.append, ops.write_json)
            self.assertEqual([], sent)
            with self.assertRaises(RuntimeError):
                incident_alerts.update(path, ["backup>26h"], 60, failing_sender, ops.write_json)
            incident_alerts.update(path, [], 120, sent.append, ops.write_json)
            incident_alerts.update(path, [], 180, sent.append, ops.write_json)
            self.assertEqual(sent[0], sent[1])
            self.assertEqual(["opened", "opened", "recovered"], [event["status"] for event in sent])
            self.assertEqual(sent[0]["incident_id"], sent[2]["incident_id"])
    def test_smoke_result_depends_on_project_cleanup(self):
        images = {"velocity": "sha256:test"}
        tag = "20261209-000000"
        with tempfile.TemporaryDirectory() as temporary:
            manifest = Path(temporary) / "candidate.json"
            manifest.write_text(json.dumps({"images": images, "smoke": None}), encoding="utf-8")
            with patch.object(ops, "candidate_manifest", return_value=manifest), patch.object(ops, "image_ids", return_value=images):
                def fail_cleanup(_):
                    self.assertEqual("running", json.loads(manifest.read_text())["smoke"]["state"])
                    raise RuntimeError("compose down failed")

                with patch.object(smoke_test, "run_smoke", side_effect=fail_cleanup):
                    with self.assertRaisesRegex(RuntimeError, "compose down failed"):
                        smoke_test.qualify(tag)
                self.assertEqual("failed", json.loads(manifest.read_text())["smoke"]["state"])

                with patch.object(smoke_test, "run_smoke"), patch.object(smoke_test, "command", return_value="revision"):
                    smoke_test.qualify(tag)
                self.assertEqual("passed", json.loads(manifest.read_text())["smoke"]["state"])

    def test_isolated_stacks_do_not_inherit_the_main_stack_solo_flag(self):
        def compose(*args, **kwargs):
            if args[1] == "compose":
                env = kwargs["env"]
                self.assertNotIn("TROPICUBE_SOLO_TESTS", env)
                return json.dumps({"networks": {}, "volumes": {}, "services": {
                    service: {"environment": {"TROPICUBE_SOLO_TESTS": "false"}}
                    for service in ("mysql", "redis", "velocity", "docker-proxy")
                }})
            return 'docker:\n  network: "tropicube-net"'

        with tempfile.TemporaryDirectory() as temporary, patch.dict(os.environ, {"TROPICUBE_SOLO_TESTS": "true"}):
            stage = Path(temporary)
            with patch.object(smoke_test, "command", side_effect=compose):
                for interactive in (False, True):
                    smoke_test.prepare_stack("smoke-isolated", stage, "20261209-000000", interactive=interactive)
                    velocity = json.loads((stage / "compose.json").read_text())["services"]["velocity"]
                    env = velocity["environment"]
                    self.assertEqual(str(interactive).lower(), env["TROPICUBE_SOLO_TESTS"])
                    if interactive:
                        self.assertEqual("true", env["TROPICUBE_PRIVATE_BACKEND_PORTS"])
                        self.assertEqual("127.0.0.1", velocity["ports"][0]["host_ip"])

    @unittest.skipUnless(os.name == "nt", "Windows deployment regression")
    def test_windows_deploy_recovers_java_home_from_path(self):
        powershell = shutil.which("pwsh") or shutil.which("powershell")
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            shutil.copyfile(ops.ROOT / "deploy.ps1", root / "deploy.ps1")
            (root / ".env").write_text("TOTP_MASTER_KEY=" + base64.b64encode(bytes(32)).decode("ascii"))
            (root / "docker.cmd").write_text("@exit /b 0\n")
            (root / "mvnw.cmd").write_text("@set JAVA_HOME\n@exit /b 1\n")
            jdk = root / "Test JDK 25"
            bin_dir = jdk / "bin"
            bin_dir.mkdir(parents=True)
            for executable in ("java.exe", "javac.exe"):
                (bin_dir / executable).touch()
            (jdk / "release").write_text('JAVA_VERSION="25.0.1"\n')

            for java_home in ("", str(bin_dir), str(root / "removed JDK")):
                with self.subTest(java_home=java_home):
                    environment = dict(os.environ, JAVA_HOME=java_home, BEDROCK_PORT="19132",
                                       PATH=os.pathsep.join((str(root), str(bin_dir), os.environ["PATH"])))
                    result = subprocess.run(
                        [powershell, "-NoProfile", "-File", str(root / "deploy.ps1"), "-ValidateOnly"],
                        env=environment, capture_output=True, text=True, timeout=30
                    )
                    self.assertEqual(1, result.returncode, result.stdout + result.stderr)
                    self.assertIn(f"JAVA_HOME={jdk}", result.stdout.splitlines())
                    self.assertIn("Maven build failed.", result.stdout)

    @unittest.skipUnless(ops.os.name == "nt", "Windows console regression")
    def test_child_process_has_no_console_and_preserves_output(self):
        result = ops.run([sys.executable, "-c",
                          "import ctypes; print(ctypes.windll.kernel32.GetConsoleWindow())"])
        self.assertEqual("0", result)

    def test_windowless_task_logs_output_and_propagates_failure(self):
        with tempfile.TemporaryDirectory() as temporary, patch.dict(ops.os.environ):
            settings = {name: temporary for name in ("RESTIC_REPOSITORY", "RESTIC_PASSWORD_FILE",
                        "TROPICUBE_OPS_STATE", "TROPICUBE_BACKUP_MODE", "toolsDirectory", "dockerDirectory", "gitDirectory")}
            def failed(arguments):
                self.assertEqual(["diagnose"], arguments)
                print("diagnostic failure", file=sys.stderr)
                return 1
            with patch.object(ops, "main", side_effect=failed):
                self.assertEqual(1, windows_task.run_task("diagnose", settings))
            self.assertIn("diagnostic failure", (Path(temporary) / "diagnose-task.log").read_text())

    def test_windowless_backup_skips_stopped_stack_without_advancing_success(self):
        with tempfile.TemporaryDirectory() as temporary, patch.dict(ops.os.environ):
            settings = {name: temporary for name in ("RESTIC_REPOSITORY", "RESTIC_PASSWORD_FILE",
                        "TROPICUBE_OPS_STATE", "TROPICUBE_BACKUP_MODE", "toolsDirectory", "dockerDirectory", "gitDirectory")}
            last = Path(temporary) / "last-backup.json"
            last.write_text('{"completed_at": 10}')
            with patch.object(ops, "docker", return_value=""), patch.object(ops, "main") as operation:
                self.assertEqual(0, windows_task.run_task("backup", settings))
                operation.assert_not_called()
            self.assertEqual(10, json.loads(last.read_text())["completed_at"])
            self.assertIn("skipped", (Path(temporary) / "backup-task.log").read_text())

    def test_local_backup_requires_explicit_development_mode(self):
        with tempfile.TemporaryDirectory() as temporary:
            environment = {"RESTIC_REPOSITORY": "local:" + temporary, "RESTIC_PASSWORD_FILE": "/test"}
            with patch.dict(ops.os.environ, environment, clear=True):
                with self.assertRaises(ValueError): ops.validate_backup_configuration()
                ops.os.environ["TROPICUBE_BACKUP_MODE"] = "local-development"
                ops.validate_backup_configuration()
                for destination in ("local:relative", "local:" + str(ops.ROOT / "backups"), "sftp:test:/backup"):
                    ops.os.environ["RESTIC_REPOSITORY"] = destination
                    with self.assertRaises(ValueError): ops.validate_backup_configuration()

    def test_backup_configuration_rejects_unknown_mode_and_missing_password(self):
        with patch.dict(ops.os.environ, {"RESTIC_REPOSITORY": "sftp:test:/backup"}, clear=True):
            with self.assertRaises(ValueError): ops.validate_backup_configuration()
            ops.os.environ["RESTIC_PASSWORD_FILE"] = "/test"
            ops.validate_backup_configuration()
            ops.os.environ["TROPICUBE_BACKUP_MODE"] = "local"
            with self.assertRaises(ValueError): ops.validate_backup_configuration()

    def test_manifest_rejects_tampering_and_traversal(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            names = ("mysql.sql", "redis.rdb", "configs.tar.gz", "worlds.tar.gz", "environment.env")
            for name in names: (root / name).write_bytes(b"test")
            manifest = {"format": 1, "files": {name: ops.checksum(root / name) for name in names}}
            ops.write_json(root / "manifest.json", manifest)
            ops.verify_backup(root)
            (root / "mysql.sql").write_bytes(b"altered")
            with self.assertRaises(ValueError): ops.verify_backup(root)
            manifest["files"] = {"../outside": "0" * 64}
            ops.write_json(root / "manifest.json", manifest)
            with self.assertRaises(ValueError): ops.verify_backup(root)

    def test_archive_excludes_player_state(self):
        import tarfile
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / "world"; source.mkdir()
            (source / "region").mkdir(); (source / "region" / "r.0.0.mca").write_bytes(b"region")
            (source / "playerdata").mkdir(); (source / "playerdata" / "player.dat").write_bytes(b"private")
            (source / "session.lock").write_bytes(b"lock")
            ops.archive_tree(source, root / "archive.tar.gz")
            with tarfile.open(root / "archive.tar.gz") as archive:
                self.assertEqual(["region/r.0.0.mca"], [name.replace("\\", "/") for name in archive.getnames()])

    def test_missing_image_never_changes_tags(self):
        calls = []
        def docker(*args, **kwargs):
            calls.append(args)
            if "tropicube-sheepwars:20260906-120000" in args: raise RuntimeError("missing image")
            return "sha256:test"
        with patch.object(ops, "docker", side_effect=docker):
            with self.assertRaises(RuntimeError): ops.activate("20260906-120000", True)
        self.assertFalse(any(call[0] == "tag" for call in calls))

    def test_release_lot_covers_every_runtime_image(self):
        self.assertEqual(("lobby", "sheepwars", "fallenkingdoms", "velocity"), ops.IMAGES)
        self.assertEqual(("mysql", "redis", "docker-proxy"), ops.STATIC_SERVICES)

    def test_captures_only_the_deployed_velocity_runtime_selectors(self):
        with patch.object(ops, "docker", return_value="VELOCITY_VERSION=4.2.0\n"):
            self.assertEqual({"VELOCITY_VERSION": "4.2.0", "VELOCITY_BUILD_ID": ""},
                             ops.deployed_velocity_runtime())

    def test_rollback_requires_a_complete_previous_image_set(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(ops, "state_dir", return_value=Path(temporary)):
            releases = Path(temporary) / "releases"
            releases.mkdir()
            ops.write_json(releases / "20260917-120000.json", {"previous": {}, "static_previous": {}})
            with self.assertRaises(ValueError):
                ops.rollback("20260917-120000")

    def test_rollback_refuses_unrelated_live_tags_even_after_an_interrupted_activation(self):
        tag = "20260917-120000"
        target = {name: "sha256:candidate-" + name for name in ops.IMAGES}
        previous = {name: "sha256:previous-" + name for name in ops.IMAGES}
        live = dict(target, velocity="sha256:unrelated")
        with tempfile.TemporaryDirectory() as temporary, patch.object(ops, "state_dir", return_value=Path(temporary)), \
                patch.object(ops, "image_ids", return_value=live), patch.object(ops, "docker") as docker:
            ops.write_json(Path(temporary) / "releases" / (tag + ".json"), {
                "state": "failed_after_tags", "images": target, "previous": previous,
                "static_previous": {name: "sha256:previous-" + name for name in ops.STATIC_SERVICES},
            })
            with self.assertRaisesRegex(ValueError, "do not belong"):
                ops.rollback(tag)
            docker.assert_not_called()

    def test_rollback_refuses_to_retag_while_dynamic_backends_remain(self):
        calls = []
        responses = iter(("velocity", "dynamic-backend"))

        def docker(*args, **kwargs):
            calls.append(args)
            if args[:2] == ("image", "inspect"):
                return "sha256:candidate"
            if args[0] == "ps":
                return next(responses)
            return ""

        with tempfile.TemporaryDirectory() as temporary, patch.object(ops, "state_dir", return_value=Path(temporary)), \
                patch.object(ops, "docker", side_effect=docker), patch.object(ops.time, "sleep"), \
                patch.object(ops, "require_network_maintenance"):
            releases = Path(temporary) / "releases"
            releases.mkdir()
            manifest = {
                "images": {name: "sha256:candidate" for name in ops.IMAGES},
                "state": "active",
                "velocity_previous": {"VELOCITY_VERSION": "4.2.0", "VELOCITY_BUILD_ID": ""},
                "previous": {name: "sha256:" + name for name in ops.IMAGES},
                "static_previous": {name: "sha256:" + name for name in ops.STATIC_SERVICES},
            }
            ops.write_json(releases / "20260917-120000.json", manifest)
            with self.assertRaisesRegex(RuntimeError, "Dynamic backends"):
                ops.rollback("20260917-120000")
            failed = json.loads((releases / "20260917-120000.json").read_text())
            self.assertEqual("rollback_failed", failed["state"])
            self.assertEqual("rollback_drain", failed["phase"])
        self.assertFalse(any(call[0] == "tag" for call in calls))

    def test_unconfirmed_maintenance_records_failure_before_retagging(self):
        calls = []

        def docker(*args, **kwargs):
            calls.append(args)
            if args[:2] == ("compose", "config"):
                return json.dumps({"services": {name: {"image": name} for name in ops.STATIC_SERVICES}})
            if args[0] == "ps":
                return "velocity"
            return "sha256:test"

        with tempfile.TemporaryDirectory() as temporary, patch.object(ops, "state_dir", return_value=Path(temporary)), \
                patch.object(ops, "docker", side_effect=docker), patch.object(ops, "validate_backup_configuration"), \
                patch.object(ops, "redis", side_effect=["PONG", ""]):
            with self.assertRaisesRegex(RuntimeError, "retry activation"):
                ops.activate("20260917-120000", True)
            manifest = json.loads((Path(temporary) / "releases" / "20260917-120000.json").read_text())
            self.assertEqual("failed_before_tags", manifest["state"])
            self.assertEqual("maintenance", manifest["phase"])
        self.assertFalse(any(call[0] == "tag" for call in calls))

    def test_failed_backup_never_replaces_last_success(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(ops, "state_dir", return_value=Path(temporary)), \
                patch.dict(ops.os.environ, {"RESTIC_REPOSITORY": "sftp:test:/backup", "RESTIC_PASSWORD_FILE": "/test"}), \
                patch.object(ops, "schema_lock", side_effect=RuntimeError("locked")):
            ops.write_json(Path(temporary) / "last-backup.json", {"completed_at": 10})
            with self.assertRaises(RuntimeError): ops.backup()
            self.assertEqual(10, json.loads((Path(temporary) / "last-backup.json").read_text())["completed_at"])
            self.assertEqual("failed", json.loads((Path(temporary) / "backup-status.json").read_text())["state"])


if __name__ == "__main__": unittest.main()
