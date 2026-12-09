#!/usr/bin/env python3
"""Local operations for the single-host Compose deployment. Never prints subprocess secrets."""
import argparse
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import incident_alerts

ROOT = Path(__file__).resolve().parents[2]
IMAGES = ("lobby", "sheepwars", "fallenkingdoms", "velocity")
STATIC_SERVICES = ("mysql", "redis", "docker-proxy")
VELOCITY_RUNTIME_KEYS = ("VELOCITY_VERSION", "VELOCITY_BUILD_ID")
MYSQL_CONTAINER = "tropicube-mysql"
REDIS_CONTAINER = "tropicube-redis"
# A windowless task has no console to inherit. Explicitly suppress console creation
# for every CLI child, including the long-lived SQL backup lock connection.
SUBPROCESS_FLAGS = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0


def run(args, *, output=None, timeout=120, input=None):
    result = subprocess.run(args, cwd=ROOT, input=input, stdout=output or subprocess.PIPE,
                            stderr=subprocess.PIPE, timeout=timeout, creationflags=SUBPROCESS_FLAGS)
    if result.returncode:
        # docker inspect and tool stderr can contain credentials; keep diagnostics deliberately bounded.
        raise RuntimeError(f"{args[0]} failed (exit {result.returncode}); inspect the service privately")
    return result.stdout.decode("utf-8").strip() if result.stdout else ""


def docker(*args, **kwargs):
    return run(["docker", *args], **kwargs)


def mysql(sql):
    return docker("exec", "-i", MYSQL_CONTAINER, "sh", "-c",
                  'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql --batch --skip-column-names --unbuffered -u "$MYSQL_USER" "$MYSQL_DATABASE"',
                  input=sql.encode(), timeout=10)


def redis(*args):
    result = docker("exec", REDIS_CONTAINER, "sh", "-c",
                  'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli --raw "$@"', "redis-cli", *args, timeout=120 if "--rdb" in args else 8)
    if re.match(r"^(?:NOAUTH|WRONGPASS|ERR|LOADING|MISCONF)\b", result):
        raise RuntimeError("Redis rejected the operation; check service health and authentication")
    return result


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def state_dir():
    path = Path(os.environ.get("TROPICUBE_OPS_STATE", str(ROOT / ".runtime" / "ops"))).resolve()
    path.mkdir(parents=True, exist_ok=True, mode=0o700)
    return path


@contextlib.contextmanager
def operation_lock(path=None):
    """Serializes operations on the same state, including after process termination."""
    lock_path = state_dir() / "operation.lock" if path is None else path
    with lock_path.open("a+b") as lock:
        if os.name == "nt":
            import msvcrt
            lock.seek(0)
            if lock.read(1) == b"":
                lock.write(b"0"); lock.flush()
            lock.seek(0)
            msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        try:
            yield
        finally:
            if os.name == "nt":
                lock.seek(0); msvcrt.locking(lock.fileno(), msvcrt.LK_UNLCK, 1)


@contextlib.contextmanager
def schema_lock():
    """Same MySQL advisory lock as Core, held by a dedicated connection during the dump."""
    command = ["docker", "exec", "-i", MYSQL_CONTAINER, "sh", "-c",
               'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysql --batch --skip-column-names --unbuffered -u "$MYSQL_USER" "$MYSQL_DATABASE"']
    process = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                               creationflags=SUBPROCESS_FLAGS)
    connection_id = None
    try:
        process.stdin.write(b"SELECT IF(GET_LOCK('tropicube:core:schema',30)=1,CONNECTION_ID(),0); DO SLEEP(3600);\n")
        process.stdin.close()
        # Read with a bounded helper; a stalled database must not wedge the timer indefinitely.
        import concurrent.futures
        executor = concurrent.futures.ThreadPoolExecutor(max_workers=1)
        try:
            line = executor.submit(process.stdout.readline).result(timeout=45).decode().strip()
            if not line.isdigit() or line == "0": raise RuntimeError("Cannot acquire schema backup lock")
            connection_id = int(line)
            yield process
        finally:
            if connection_id:
                mysql(f"KILL CONNECTION {connection_id};")
            process.kill()
            process.wait(timeout=10)
            executor.shutdown(wait=False, cancel_futures=True)
    finally:
        if process.poll() is None:
            process.kill(); process.wait(timeout=10)


def checksum(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def archive_tree(source, destination):
    """Only sources, never player data, symlink targets, third-party JARs or build output."""
    excluded = {"players", "playerdata", "stats", "advancements", "session.lock", "level.dat_old"}
    with tarfile.open(destination, "w:gz") as archive:
        for path in sorted(source.rglob("*")):
            relative = path.relative_to(source)
            if path.is_symlink() or any(part in excluded for part in relative.parts): continue
            if path.is_file(): archive.add(path, arcname=str(relative), recursive=False)


def validate_backup_configuration():
    mode = os.environ.get("TROPICUBE_BACKUP_MODE", "off-host")
    repository = os.environ.get("RESTIC_REPOSITORY", "")
    if mode == "off-host":
        if not repository.startswith("sftp:"):
            raise ValueError("RESTIC_REPOSITORY must name an off-host sftp: repository")
    elif mode == "local-development":
        # Explicit opt-in for development; never silently downgrade the production policy.
        if not repository.startswith("local:") or not Path(repository[6:]).is_absolute():
            raise ValueError("Local development requires local: followed by an absolute repository path")
        destination = Path(repository[6:]).resolve()
        if destination.is_relative_to(ROOT):
            raise ValueError("The local backup repository must be outside the source checkout")
    else:
        raise ValueError("TROPICUBE_BACKUP_MODE must be off-host or local-development")
    if not os.environ.get("RESTIC_PASSWORD_FILE"):
        raise ValueError("RESTIC_PASSWORD_FILE is required")


def backup():
    validate_backup_configuration()
    state = state_dir()
    write_json(state / "backup-status.json", {"state": "running", "at": time.time()})
    try:
        with tempfile.TemporaryDirectory(prefix="backup-", dir=state) as temporary:
            stage = Path(temporary)
            with schema_lock() as holder:
                with (stage / "mysql.sql").open("wb") as dump:
                    docker("exec", MYSQL_CONTAINER, "sh", "-c",
                           'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysqldump -u "$MYSQL_USER" --single-transaction --quick --routines --events --triggers --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE"',
                           output=dump, timeout=1800)
                if holder.poll() is not None: raise RuntimeError("Schema lock connection lost during dump")
            remote_rdb = "/tmp/tropicube-backup-" + stage.name + ".rdb"
            try:
                redis("--rdb", remote_rdb)
                docker("cp", REDIS_CONTAINER + ":" + remote_rdb, str(stage / "redis.rdb"))
            finally:
                docker("exec", REDIS_CONTAINER, "rm", "-f", remote_rdb)
            docker("cp", "tropicube-velocity:/server/plugins/floodgate", str(stage / "floodgate"))
            archive_tree(ROOT / "dockerfiles" / "configs", stage / "configs.tar.gz")
            archive_tree(ROOT / "dockerfiles" / "worlds", stage / "worlds.tar.gz")
            shutil.copy2(ROOT / ".env", stage / "environment.env")
            manifest = {"format": 1, "created_at": time.time(), "git_revision": run(["git", "rev-parse", "HEAD"]),
                        "images": {name: docker("image", "inspect", "tropicube-" + name + ":latest", "--format", "{{.Id}}") for name in IMAGES},
                        "files": {str(p.relative_to(stage)): checksum(p) for p in stage.rglob("*") if p.is_file()}}
            write_json(stage / "manifest.json", manifest)
            run(["restic", "backup", str(stage), "--tag", "tropicube", "--json"], timeout=3600)
            run(["restic", "forget", "--tag", "tropicube", "--group-by", "host,tags", "--keep-daily", "7",
                 "--keep-weekly", "4", "--keep-monthly", "3", "--prune"], timeout=3600)
            run(["restic", "check"], timeout=3600)
        write_json(state / "last-backup.json", {"completed_at": time.time(),
                   "mode": os.environ.get("TROPICUBE_BACKUP_MODE", "off-host")})
        write_json(state / "backup-status.json", {"state": "ok", "at": time.time()})
    except Exception:
        write_json(state / "backup-status.json", {"state": "failed", "at": time.time()})
        raise


def verify_backup(path):
    root = Path(path).resolve()
    manifest = json.loads((root / "manifest.json").read_text(encoding="utf-8"))
    if manifest.get("format") != 1: raise ValueError("Unsupported backup manifest")
    for name, expected in manifest["files"].items():
        candidate = (root / name).resolve()
        if not candidate.is_relative_to(root) or not candidate.is_file() or checksum(candidate) != expected:
            raise ValueError("Backup integrity failure")
    for required in ("mysql.sql", "redis.rdb", "configs.tar.gz", "worlds.tar.gz", "environment.env"):
        if required not in manifest["files"]: raise ValueError("Incomplete backup manifest")
    return manifest


def diagnose():
    result = {"at": time.time(), "alerts": [], "services": {}}
    for name in ("redis", "mysql", "docker-proxy", "velocity"):
        try:
            state = json.loads(docker("inspect", "tropicube-" + name, "--format", "{{json .State}}"))
            healthy = state.get("Running", False) and state.get("Health", {}).get("Status") == "healthy"
            result["services"][name] = "healthy" if healthy else "unavailable"
            if not healthy: result["alerts"].append("service:" + name)
        except Exception: result["alerts"].append("service:" + name)
    total, used, _ = shutil.disk_usage(state_dir())
    result["disk_used_percent"] = round(used * 100 / total, 1)
    if used / total > .8: result["alerts"].append("disk>80%")
    try:
        last_backup = json.loads((state_dir() / "last-backup.json").read_text())
        last = last_backup["completed_at"]
        result["backup_mode"] = last_backup.get("mode", "off-host")
        result["backup_age_hours"] = round((time.time() - last) / 3600, 2)
        if time.time() - last > 26 * 3600: result["alerts"].append("backup>26h")
        status = json.loads((state_dir() / "backup-status.json").read_text())
        if status["state"] == "failed": result["alerts"].append("backup_failed")
    except (OSError, ValueError, KeyError): result["alerts"].append("backup_missing")
    for name, operation in (("mysql", lambda: mysql("SELECT 1;")), ("redis", lambda: redis("PING"))):
        started = time.monotonic()
        try:
            operation()
            result[name + "_probe_millis"] = round((time.monotonic() - started) * 1000)
        except Exception: result["alerts"].append(name + "_probe_failed")
    try:
        raw = docker("stats", "--no-stream", "--format", "{{json .}}", timeout=30)
        # Explicit allowlist: never export environment, IPs, commands or player data.
        result["containers"] = [{key: row[key] for key in ("Name", "CPUPerc", "MemUsage", "MemPerc")}
                                for row in map(json.loads, raw.splitlines()) if row["Name"].startswith("tropicube-")]
        result["runtime"] = json.loads(redis("GET", "tropicube:health:proxy") or "null")
        if result["runtime"] is None: result["alerts"].append("proxy_metrics_missing")
        elif result["runtime"]["active_instances"] < result["runtime"]["expected_min"]:
            result["alerts"].append("instances_below_minimum")
        aggregate = {"active_sql": 0, "queued_sql": 0, "ready_backends": 0}
        keys = redis("--scan", "--pattern", "tropicube:health:backend:*").splitlines()
        values = redis("MGET", *keys[:100]).splitlines() if keys else []
        for raw_value in values:
            value = json.loads(raw_value or "null")
            if value:
                aggregate["active_sql"] += value["active_sql"]
                aggregate["queued_sql"] += value["queued_sql"]
                aggregate["ready_backends"] += int(value["ready"])
        result["backend_totals"] = aggregate
    except Exception: result["alerts"].append("runtime_metrics_unavailable")
    write_json(state_dir() / "diagnostic.json", result)
    print(json.dumps(result, indent=2))
    if endpoint := os.environ.get("TROPICUBE_ALERT_WEBHOOK", "").strip():
        with operation_lock(state_dir() / "incident-alerts.lock"):
            incident_alerts.update(state_dir() / "incident-alerts.json", result["alerts"], result["at"],
                                   incident_alerts.sender(endpoint), write_json)
    return 1 if result["alerts"] else 0


def require_network_maintenance(reason, *, drained=False):
    state = json.loads(redis("GET", "tropicube:maintenance:network") or "{}")
    if state.get("scope") != "network" or state.get("reason") != reason:
        raise RuntimeError("Velocity did not confirm the requested maintenance")
    if drained and state.get("deadlineAt", float("inf")) > time.time() * 1000:
        raise RuntimeError("Maintenance drain deadline has not elapsed")


def candidate_manifest(tag):
    return state_dir() / "candidates" / (tag + ".json")


def image_ids(tag):
    return {name: docker("image", "inspect", f"tropicube-{name}:{tag}", "--format", "{{.Id}}") for name in IMAGES}


def record_candidate(tag):
    if not re.fullmatch(r"[0-9]{8}-[0-9]{6}", tag):
        raise ValueError("Expected UTC image lot YYYYMMDD-HHMMSS")
    paper_check = 'set -eu; test -s "/data/paper-${TROPICUBE_PAPER_VERSION}-${TROPICUBE_PAPER_BUILD}.jar"; test -s "/data/cache/mojang_${TROPICUBE_PAPER_VERSION}.jar"; test -s "/data/versions/${TROPICUBE_PAPER_VERSION}/paper-${TROPICUBE_PAPER_VERSION}.jar"; test -s "/data/bukkit.yml"; test -s "/data/config/paper-world-defaults.yml"'
    for name in IMAGES:
        if name != "velocity":
            docker("run", "--rm", "--entrypoint", "/bin/sh", f"tropicube-{name}:{tag}", "-c", paper_check)
    bridge_files = {}
    dockerfile = (ROOT / "dockerfiles" / "Dockerfile.velocity").read_text(encoding="utf-8")
    for line in dockerfile.replace(chr(92) + chr(10), " ").splitlines():
        match = re.search(r"--checksum=sha256:([a-f0-9]{64}) .* (/opt/tropicube/server/plugins/[^ ]+[.]jar)$", line)
        if match:
            digest, path = match.groups()
            bridge_files[path] = digest
    if {Path(path).name for path in bridge_files} != {"Geyser-Velocity.jar", "floodgate-velocity.jar"}:
        raise ValueError("Both proxy bridges require checksums in Dockerfile.velocity")
    script = "set -eu; " + "; ".join(
        f"echo '{digest}  {path}' | sha256sum -c -" for path, digest in bridge_files.items()
    ) + "; test -s /opt/tropicube/server/plugins/Geyser-Velocity/config.yml; test -s /opt/tropicube/server/plugins/floodgate/config.yml"
    docker("run", "--rm", "--entrypoint", "/bin/sh", f"tropicube-velocity:{tag}", "-c", script)
    artifacts = {}
    for plugin in IMAGES:
        for path in sorted((ROOT / "dockerfiles" / "plugins" / plugin).glob("*.jar")):
            artifacts[path.relative_to(ROOT).as_posix()] = checksum(path)
    write_json(candidate_manifest(tag), {
        "lot": tag, "revision": run(["git", "rev-parse", "HEAD"]),
        "tracked_diff_sha256": hashlib.sha256(run(["git", "diff", "--binary", "HEAD"]).encode()).hexdigest(),
        "images": image_ids(tag), "artifacts": artifacts, "bridges": bridge_files, "smoke": None,
    })


def deployed_velocity_runtime():
    """Capture only the proxy download selectors, which can differ between Compose releases."""
    template = ('{{range .Config.Env}}{{if or (eq (index (split . "=") 0) "VELOCITY_VERSION") '
                '(eq (index (split . "=") 0) "VELOCITY_BUILD_ID")}}{{println .}}{{end}}{{end}}')
    try:
        values = dict(line.split("=", 1) for line in
                      docker("inspect", "tropicube-velocity", "--format", template).splitlines())
    except (RuntimeError, ValueError):
        return None
    return {key: values.get(key, "") for key in VELOCITY_RUNTIME_KEYS}


def activate(tag, restart):
    if not re.fullmatch(r"[0-9]{8}-[0-9]{6}", tag): raise ValueError("Expected UTC image lot YYYYMMDD-HHMMSS")
    # Resolve the entire lot before any live tag is changed.
    target = image_ids(tag)
    candidate = candidate_manifest(tag)
    if candidate.exists():
        qualification = json.loads(candidate.read_text(encoding="utf-8"))
        if qualification["images"] != target:
            raise ValueError("Candidate image IDs differ from the build manifest")
    previous = {}
    for name in IMAGES:
        try: previous[name] = docker("image", "inspect", f"tropicube-{name}:latest", "--format", "{{.Id}}")
        except RuntimeError: pass
    compose = json.loads(docker("compose", "config", "--format", "json"))
    static_references = {name: compose["services"][name]["image"] for name in STATIC_SERVICES}
    for reference in static_references.values():
        docker("pull", reference, timeout=900)
    static_target = {name: docker("image", "inspect", reference, "--format", "{{.Id}}")
                     for name, reference in static_references.items()}
    static_previous = {}
    for name in STATIC_SERVICES:
        try: static_previous[name] = docker("inspect", "tropicube-" + name, "--format", "{{.Image}}")
        except RuntimeError: pass
    manifest = {"lot": tag, "images": target, "previous": previous,
                "static_images": static_target, "static_previous": static_previous,
                "velocity_previous": deployed_velocity_runtime(),
                "state": "prepared", "created_at": time.time()}
    path = state_dir() / "releases" / (tag + ".json")
    if path.exists():
        existing = json.loads(path.read_text(encoding="utf-8"))
        resumable = existing["state"] in ("prepared", "failed_before_tags")
        if not resumable or existing["images"] != target or existing["previous"] != previous:
            raise ValueError("Release changed or requires rollback before retrying")
        manifest = existing
        if not manifest.get("velocity_previous"):
            manifest["velocity_previous"] = deployed_velocity_runtime()

    def phase(name):
        manifest["phase"] = name
        write_json(path, manifest)

    changed_tags = False
    drain_reason = "Infrastructure deployment " + tag
    try:
        phase("maintenance")
        running = docker("ps", "--filter", "name=^/tropicube-velocity$", "--format", "{{.ID}}")
        if running:
            validate_backup_configuration()
            if redis("PING") != "PONG": raise RuntimeError("Redis backup authentication unavailable")
            if not restart: raise ValueError("Cannot activate live tags with --skip-restart")
            docker("exec", "tropicube-velocity", "rcon-cli", "maintenance network on 1 " + drain_reason)
            require_network_maintenance(drain_reason)
            manifest["maintenance_required"] = True
            phase("drain")
            for _ in range(13): time.sleep(5)
            require_network_maintenance(drain_reason, drained=True)
            phase("backup")
            backup()
            phase("stop_proxy")
            docker("compose", "stop", "velocity", timeout=180)
        if manifest.get("maintenance_required"):
            require_network_maintenance(drain_reason, drained=True)
        remaining = docker("ps", "--filter", "label=fr.tropicube.dynamic=true", "--format", "{{.ID}}")
        if remaining: raise RuntimeError("Dynamic backends are still running; stop them before replacing the lot")
        # An interruption after this checkpoint must be treated as a partial transition.
        manifest["state"] = "changing_tags"
        phase("tags")
        changed_tags = True
        for name, image_id in previous.items():
            docker("tag", image_id, f"tropicube-{name}:previous")
        for name, image_id in target.items():
            docker("tag", image_id, f"tropicube-{name}:latest")
        if restart:
            phase("restart")
            for service in STATIC_SERVICES:
                docker("compose", "up", "-d", "--no-deps", "--force-recreate", "--wait",
                       "--wait-timeout", "180", service, timeout=240)
            docker("compose", "up", "-d", "--no-build", "--wait", "--wait-timeout", "180", "velocity", timeout=240)
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline:
                containers = docker("ps", "--filter", "label=fr.tropicube.dynamic=true", "--filter",
                                    "label=fr.tropicube.template-id=lobby", "--format", "{{.ID}}").splitlines()
                instance_ids = [docker("inspect", container, "--format", '{{index .Config.Labels "fr.tropicube.instance-id"}}')
                                for container in containers]
                if any(json.loads(redis("GET", "tropicube:health:backend:" + instance) or "{}").get("ready", False)
                       for instance in instance_ids): break
                time.sleep(3)
            else: raise RuntimeError("No ready backend after deployment")
            # Maintenance intentionally survives a restart; clear it only after backend health succeeds.
            if manifest.get("maintenance_required"):
                require_network_maintenance(drain_reason)
                docker("exec", "tropicube-velocity", "rcon-cli", "maintenance network off")
                if redis("GET", "tropicube:maintenance:network"):
                    raise RuntimeError("Velocity did not confirm that maintenance ended")
        manifest["state"] = "active"
        manifest.pop("error", None)
        phase("complete")
    except Exception as failure:
        manifest["state"] = "failed_after_tags" if changed_tags else "failed_before_tags"
        manifest["error"] = type(failure).__name__
        write_json(path, manifest)
        recovery = "review schema and rollback" if changed_tags else "resolve the failure and retry activation"
        raise RuntimeError(f"Activation failed at {manifest['phase']}: {recovery}") from None


def rollback(tag):
    if not re.fullmatch(r"[0-9]{8}-[0-9]{6}", tag): raise ValueError("Expected UTC image lot YYYYMMDD-HHMMSS")
    path = state_dir() / "releases" / (tag + ".json")
    manifest = json.loads(path.read_text(encoding="utf-8"))
    if manifest.get("state") in ("prepared", "failed_before_tags"):
        raise ValueError("Live tags have not changed; retry activation after resolving the failure")
    previous = manifest.get("previous", {})
    static_previous = manifest.get("static_previous", {})
    target = manifest.get("images", {})
    if set(previous) != set(IMAGES) or set(static_previous) != set(STATIC_SERVICES) or set(target) != set(IMAGES):
        raise ValueError("Release manifest has no complete rollback image set")
    current = image_ids("latest")
    current_state = manifest.get("state")
    changing = current_state in ("changing_tags", "failed_after_tags", "rollback_in_progress", "rollback_failed")
    if current != target and (not changing or any(value not in (target[name], previous[name])
                                                   for name, value in current.items())):
        raise ValueError("The live image tags do not belong to this release")
    previous_runtime = manifest.get("velocity_previous")
    if not isinstance(previous_runtime, dict) or set(previous_runtime) != set(VELOCITY_RUNTIME_KEYS):
        raise ValueError("The previous Velocity runtime selectors must be recorded before rollback")
    for image_id in set(previous.values()) | set(static_previous.values()):
        docker("image", "inspect", image_id, "--format", "{{.Id}}")

    def phase(name):
        manifest["phase"] = name
        write_json(path, manifest)

    reason = "Infrastructure rollback " + tag
    manifest["state"] = "rollback_in_progress"
    try:
        phase("rollback_drain")
        running = docker("ps", "--filter", "name=^/tropicube-velocity$", "--format", "{{.ID}}")
        if running:
            docker("exec", "tropicube-velocity", "rcon-cli", "maintenance network on 1 " + reason)
            require_network_maintenance(reason)
            for _ in range(13):
                time.sleep(5)
            require_network_maintenance(reason, drained=True)
            docker("compose", "stop", "velocity", timeout=180)
        remaining = docker("ps", "--filter", "label=fr.tropicube.dynamic=true", "--format", "{{.ID}}")
        if remaining:
            raise RuntimeError("Dynamic backends are still running; stop them before rollback")
        phase("rollback_tags")
        for name, image_id in previous.items():
            docker("tag", image_id, f"tropicube-{name}:latest")
        override = {"services": {name: {"image": image_id} for name, image_id in static_previous.items()}}
        override["services"]["velocity"] = {"image": previous["velocity"], "environment": previous_runtime}
        override_path = state_dir() / "releases" / (tag + "-rollback.json")
        write_json(override_path, override)
        compose_files = ("-f", str(ROOT / "docker-compose.yml"), "-f", str(override_path))
        phase("rollback_restart")
        for service in STATIC_SERVICES:
            docker("compose", *compose_files, "up", "-d", "--no-deps", "--force-recreate", "--wait",
                   "--wait-timeout", "180", service, timeout=240)
        docker("compose", *compose_files, "up", "-d", "--no-build", "--wait", "--wait-timeout", "180",
               "velocity", timeout=240)
        manifest["state"] = "rolled_back"
        manifest["rolled_back_at"] = time.time()
        manifest.pop("error", None)
        phase("rollback_complete")
    except Exception as failure:
        manifest["state"] = "rollback_failed"
        manifest["error"] = type(failure).__name__
        write_json(path, manifest)
        raise
    print("Rollback images restored; maintenance remains enabled pending data and gameplay validation")


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("backup")
    diagnostics = sub.add_parser("diagnose")
    diagnostics.add_argument("--simulate-alerts", action="store_true")
    candidate = sub.add_parser("record-candidate")
    candidate.add_argument("tag")
    verify = sub.add_parser("verify-backup"); verify.add_argument("directory")
    release = sub.add_parser("activate"); release.add_argument("tag"); release.add_argument("--skip-restart", action="store_true")
    rollback_parser = sub.add_parser("rollback"); rollback_parser.add_argument("tag")
    args = parser.parse_args(arguments)
    os.umask(0o077)
    try:
        if args.command == "diagnose":
            if args.simulate_alerts:
                print(json.dumps(incident_alerts.simulate(), indent=2))
                return 0
            return diagnose()
        if args.command == "record-candidate":
            record_candidate(args.tag)
            return 0
        if args.command == "verify-backup": verify_backup(args.directory); print("Backup integrity verified"); return 0
        with operation_lock():
            if args.command == "backup": backup()
            elif args.command == "activate": activate(args.tag, not args.skip_restart)
            elif args.command == "rollback": rollback(args.tag)
        return 0
    except Exception as error:
        print(f"Operations failed: {type(error).__name__}: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
