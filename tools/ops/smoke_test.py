#!/usr/bin/env python3
"""Boot a verified image lot in a separate Compose project, with owned dynamic resources."""
import argparse
import base64
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]


def command(*args, timeout=120, env=None):
    result = subprocess.run(args, cwd=ROOT, capture_output=True, text=True, timeout=timeout, env=env)
    if result.returncode: raise RuntimeError(f"{args[0]} failed (exit {result.returncode}); test logs retained privately")
    return result.stdout.strip()


def compose_command(project, stage):
    return ["docker", "compose", "--env-file", ".env.example", "-p", project, "-f", str(stage / "compose.json")]


def interactive_ports(bedrock_port=None):
    ports = [{"host_ip": "127.0.0.1", "target": 25577, "protocol": "tcp"}]
    if bedrock_port is not None:
        if not 1024 <= bedrock_port <= 65535:
            raise ValueError("Le port Bedrock doit être compris entre 1024 et 65535.")
        ports.extend({"host_ip": "127.0.0.1", "published": str(bedrock_port), "target": 19132, "protocol": protocol}
                     for protocol in ("tcp", "udp"))
    return ports


def prepare_stack(project, stage, tag, *, interactive=False, backend_port_offset=10000, bedrock_port=None):
    """Render a separate Compose project and its Velocity configuration."""
    # Discard production settings inherited from the shell before resolving the model.
    example = (ROOT / ".env.example").read_text(encoding="utf-8")
    keys = set(re.findall(r"(?m)^([A-Z][A-Z_0-9]*)=", example))
    env = {key: value for key, value in os.environ.items()
           if key.upper() not in keys and not key.upper().startswith("COMPOSE_")}
    for key in ("MYSQL_ROOT_PASSWORD", "MYSQL_PASSWORD", "REDIS_PASSWORD", "RCON_PASSWORD", "FORWARDING_SECRET"):
        env[key] = uuid.uuid4().hex + uuid.uuid4().hex
    env["TOTP_MASTER_KEY"] = base64.b64encode(os.urandom(32)).decode()
    spec = json.loads(command("docker", "compose", "--env-file", ".env.example",
                              "config", "--format", "json", env=env))
    spec["name"] = project
    for name, network in spec["networks"].items(): network["name"] = project + "-" + name
    for name, volume in spec["volumes"].items(): volume["name"] = project + "-" + name
    services = {name: spec["services"][name] for name in ("mysql", "redis", "docker-proxy", "velocity")}
    spec["services"] = services
    for name, service in services.items():
        service["container_name"] = project + "-" + name
        service.pop("build", None)
        service.pop("ports", None)
        if name == "velocity":
            service["image"] = "tropicube-velocity:" + tag
            if interactive:
                service["environment"]["TROPICUBE_SOLO_TESTS"] = "true"
                service["environment"]["TROPICUBE_PRIVATE_BACKEND_PORTS"] = "true"
                service["ports"] = interactive_ports(bedrock_port)
                service["environment"]["CFG_BEDROCK_PORT"] = "19132"
    source = command("docker", "run", "--rm", "--entrypoint", "cat",
                     "tropicube-velocity:" + tag,
                     "/opt/tropicube/server/plugins/tropicube-velocity/config.yml") + "\n"
    source = source.replace('network: "tropicube-net"', 'network: "' + project + '-tropicube-net"')
    source = source.replace('container-prefix: "tropicube"', 'container-prefix: "' + project + '"')
    source = source.replace(":latest", ":" + tag)
    # Dynamic backend bindings use a dedicated range; refuse a collision rather than stopping anything.
    source = re.sub(r"(?m)(^\s+(?:port-range-start|port-range-end|rcon-port-range-start|rcon-port-range-end|port-min|port-max):\s+)(\d+)",
                    lambda match: match[1] + str(int(match[2]) + backend_port_offset), source)
    (stage / "config.yml").write_text(source, encoding="utf-8")
    services["velocity"].setdefault("volumes", []).append({"type": "bind", "source": str(stage / "config.yml"),
            "target": "/opt/tropicube/server/plugins/tropicube-velocity/config.yml", "read_only": True})
    (stage / "compose.json").write_text(json.dumps(spec), encoding="utf-8")
    return compose_command(project, stage)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    args = parser.parse_args()
    if not re.fullmatch(r"\d{8}-\d{6}", args.tag): raise ValueError("Expected UTC image lot")
    qualify(args.tag)


def qualify(tag):
    import tropicube_ops as ops
    candidate = ops.candidate_manifest(tag)
    manifest = json.loads(candidate.read_text(encoding="utf-8")) if candidate.exists() else None
    if manifest is not None:
        if manifest["images"] != ops.image_ids(tag):
            raise RuntimeError("Candidate images differ from the build manifest")
        manifest["smoke"] = {"state": "running", "at": time.time()}
        ops.write_json(candidate, manifest)
    try:
        run_smoke(tag)
        if manifest is not None:
            manifest["smoke"] = {"state": "passed", "at": time.time(), "runner_revision":
                                 command("git", "rev-parse", "HEAD")}
            ops.write_json(candidate, manifest)
    except Exception:
        if manifest is not None:
            manifest["smoke"] = {"state": "failed", "at": time.time()}
            ops.write_json(candidate, manifest)
        raise


def run_smoke(tag):
    project = "tropicube-smoke-" + uuid.uuid4().hex[:8]
    for name in ("lobby", "sheepwars", "fallenkingdoms", "velocity"):
        command("docker", "image", "inspect", f"tropicube-{name}:{tag}", "--format", "{{.Id}}")
    private = ROOT / ".runtime" / "smoke"
    private.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=project, dir=private) as temporary:
        stage = Path(temporary)
        compose = prepare_stack(project, stage, tag)
        logs = private / (project + ".log")
        backend_logs = {}
        try:
            command(*compose, "up", "-d", timeout=300)
            deadline = time.monotonic() + 180
            while time.monotonic() < deadline:
                try:
                    command("docker", "exec", project + "-velocity", "rcon-cli", "tropi", "list", timeout=10)
                    break
                except (RuntimeError, subprocess.TimeoutExpired):
                    time.sleep(3)
            else:
                raise RuntimeError("Velocity did not become ready through RCON")
            command("docker", "exec", project + "-velocity", "rcon-cli", "tropi", "start", "sheepwars")
            command("docker", "exec", project + "-velocity", "rcon-cli", "tropi", "start", "fallenkingdoms")
            deadline = time.monotonic() + 240
            while time.monotonic() < deadline:
                containers = command("docker", "ps", "-q", "--filter", "label=fr.tropicube.owner=" + project).splitlines()
                ready = {}
                for container in containers:
                    output = command("docker", "logs", container, timeout=15)
                    backend_logs[container] = output
                    if "TROPICUBE_BACKEND_READY" in output:
                        template = command("docker", "inspect", container, "--format", '{{index .Config.Labels "fr.tropicube.template-id"}}')
                        ready[template] = container
                if {"lobby", "sheepwars", "fallenkingdoms"}.issubset(ready):
                    print("Isolated lot ready: Velocity, Lobby, SheepWars and Fallen Kingdoms")
                    break
                time.sleep(3)
            else: raise RuntimeError("Backends failed to become ready")
            fatal_markers = ("[ERROR]", "Exception:", "java.lang.")
            if any(marker in output for output in backend_logs.values() for marker in fatal_markers):
                raise RuntimeError("A backend logged an error or exception")
            targets = {
                project + "-velocity": "/server/plugins/tropicube-velocity",
                ready["lobby"]: "/data/plugins/TropicubeCore",
                ready["sheepwars"]: "/data/plugins/TropicubeCore",
                ready["fallenkingdoms"]: "/data/plugins/TropicubeCore",
            }
            for container, directory in targets.items():
                token = uuid.uuid4().hex
                receipt = directory + "/.language-editor-reload-" + token + ".status"
                command("docker", "exec", container, "rcon-cli", "languageeditorreload " + token)
                status = command("docker", "exec", container, "sh", "-c",
                                 'i=0; while [ ! -f "$1" ] && [ "$i" -lt 20 ]; do '
                                 'i=$((i+1)); sleep 1; done; cat "$1"', "sh", receipt, timeout=25)
                if status != "ok":
                    raise RuntimeError("The live language reload was rejected by " + container)
                command("docker", "exec", container, "rm", "-f", receipt)
            print("Isolated live language reload acknowledged by Velocity and all Paper backends")

            sheepwars = ready["sheepwars"]
            instance_id = command("docker", "inspect", sheepwars, "--format",
                                  '{{index .Config.Labels "fr.tropicube.instance-id"}}')
            key = "tropicube:game:return:" + instance_id
            volume = command("docker", "inspect", sheepwars, "--format",
                             '{{range .Mounts}}{{if eq .Destination "/data"}}{{.Name}}{{end}}{{end}}')
            if not instance_id or not volume:
                raise RuntimeError("The smoke backend has no managed instance and data volume")

            def handoff(*args):
                return command("docker", "exec", project + "-redis", "sh", "-c",
                               'export REDISCLI_AUTH="$REDIS_PASSWORD"; exec redis-cli "$@"', "sh", *args)

            handoff("SET", key, "PENDING", "EX", "120")
            time.sleep(7)
            if command("docker", "inspect", sheepwars, "--format", "{{.State.Running}}") != "true":
                raise RuntimeError("A backend awaiting persistence was stopped")
            handoff("SET", key, "READY", "EX", "120")
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                containers = command("docker", "ps", "-aq", "--no-trunc",
                                     "--filter", "label=fr.tropicube.instance-id=" + instance_id).splitlines()
                volumes = command("docker", "volume", "ls", "-q",
                                  "--filter", "label=fr.tropicube.owner=" + project).splitlines()
                if not containers and volume not in volumes and not handoff("GET", key):
                    break
                time.sleep(2)
            else:
                raise RuntimeError("Ready game did not complete container, volume and Redis cleanup")
            print("Isolated game handoff: held while pending, then removed with its volume and Redis record")

            command(*compose, "stop", "velocity", timeout=180)
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                owner = "label=fr.tropicube.owner=" + project
                containers = command("docker", "ps", "-aq", "--filter", owner)
                volumes = command("docker", "volume", "ls", "-q", "--filter", owner)
                if not containers and not volumes:
                    break
                time.sleep(2)
            else:
                raise RuntimeError("Dynamic containers or volumes survived proxy shutdown")
            print("Isolated lot shutdown: owned dynamic containers and volumes removed")
        finally:
            try:
                with logs.open("w", encoding="utf-8") as output:
                    subprocess.run([*compose, "logs", "--no-color"], cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
                    for container, content in backend_logs.items():
                        output.write("\n--- " + container + " ---\n" + content + "\n")
                    containers = command("docker", "ps", "-aq", "--filter", "label=fr.tropicube.owner=" + project).splitlines()
                    for container in containers:
                        subprocess.run(["docker", "logs", container], stdout=output, stderr=subprocess.STDOUT)
                        command("docker", "rm", "-f", "-v", container)
                volumes = command("docker", "volume", "ls", "-q", "--filter", "label=fr.tropicube.owner=" + project).splitlines()
                for volume in volumes: command("docker", "volume", "rm", volume)
            finally:
                command(*compose, "down", "--volumes", "--remove-orphans", timeout=180)
            print("Private test logs:", logs)


if __name__ == "__main__": main()
