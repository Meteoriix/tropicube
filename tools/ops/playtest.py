#!/usr/bin/env python3
"""Start, administer and stop the isolated Minecraft playtest stack."""
import argparse
from hashlib import sha256
import json
import os
import re
import subprocess
import time

from smoke_test import ROOT, command, compose_command, interactive_ports, prepare_stack
from tropicube_ops import operation_lock

PROJECT = "tropicube-playtest-" + sha256(str(ROOT).encode()).hexdigest()[:10]
STAGE = ROOT / ".runtime" / "playtest"


def owned_containers(template=None, include_stopped=False):
    args = ["docker", "ps", "-aq" if include_stopped else "-q",
            "--filter", "label=fr.tropicube.owner=" + PROJECT]
    if template:
        args.extend(("--filter", "label=fr.tropicube.template-id=" + template))
    return command(*args).splitlines()


def ready_lobby():
    for container in owned_containers("lobby"):
        if "TROPICUBE_BACKEND_READY" in command("docker", "logs", container, timeout=15):
            return container
    return None


def latest_lot():
    tags = None
    for service in ("velocity", "lobby", "sheepwars", "fallenkingdoms"):
        available = set(command("docker", "image", "ls", "--format", "{{.Tag}}",
                                "tropicube-" + service).splitlines())
        tags = available if tags is None else tags & available
    lot = max((candidate for candidate in tags if re.fullmatch(r"\d{8}-\d{6}", candidate)), default=None)
    if lot is None:
        raise RuntimeError("Construis d’abord un lot local avec l’option SkipRestart.")
    return lot


def start(tag, bedrock_port=None):
    if tag is not None and not re.fullmatch(r"\d{8}-\d{6}", tag):
        raise ValueError("Indique le tag UTC du lot au format AAAAMMJJ-HHMMSS.")
    if (STAGE / "compose.json").exists():
        spec = json.loads((STAGE / "compose.json").read_text(encoding="utf-8"))
        if tag is not None and spec["services"]["velocity"]["image"] != "tropicube-velocity:" + tag:
            raise RuntimeError("Arrête la pile de test avant de changer de lot.")
        if bedrock_port is not None and spec["services"]["velocity"]["ports"] != interactive_ports(bedrock_port):
            raise RuntimeError("Arrête la pile de test avant de modifier le port Bedrock.")
        compose = compose_command(PROJECT, STAGE)
    else:
        tag = tag or latest_lot()
        for service in ("velocity", "lobby", "sheepwars", "fallenkingdoms"):
            command("docker", "image", "inspect", "tropicube-" + service + ":" + tag, "--format", "{{.Id}}")
        STAGE.mkdir(parents=True, exist_ok=True)
        compose = prepare_stack(PROJECT, STAGE, tag, interactive=True,
                                backend_port_offset=12000, bedrock_port=bedrock_port)
    command(*compose, "up", "-d", timeout=300)
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        if ready_lobby():
            spec = json.loads((STAGE / "compose.json").read_text(encoding="utf-8"))
            endpoints = {"Java": command(*compose, "port", "velocity", "25577")}
            if any(port["target"] == 19132 for port in spec["services"]["velocity"]["ports"]):
                endpoints["Bedrock"] = command(*compose, "port", "--protocol", "udp", "velocity", "19132")
            return endpoints
        time.sleep(3)
    raise RuntimeError("Le lobby de test n'est pas prêt. Consulte les journaux avec playtest.py logs.")


def stop():
    if not (STAGE / "compose.json").exists():
        return
    compose = compose_command(PROJECT, STAGE)
    command(*compose, "stop", "velocity", timeout=180)
    for container in owned_containers(include_stopped=True):
        command("docker", "rm", "-f", "-v", container)
    for volume in command("docker", "volume", "ls", "-q",
                          "--filter", "label=fr.tropicube.owner=" + PROJECT).splitlines():
        command("docker", "volume", "rm", volume)
    command(*compose, "down", "--volumes", "--remove-orphans", timeout=180)
    (STAGE / "compose.json").unlink()
    (STAGE / "config.yml").unlink(missing_ok=True)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    start_parser = actions.add_parser("start")
    start_parser.add_argument("tag", nargs="?")
    start_parser.add_argument("--bedrock-port", nargs="?", const=19142, type=int)
    actions.add_parser("grant").add_argument("player")
    actions.add_parser("logs")
    actions.add_parser("stop")
    args = parser.parse_args()
    try:
        if args.action == "start":
            STAGE.mkdir(parents=True, exist_ok=True)
            with operation_lock(STAGE / "operation.lock"):
                for edition, endpoint in start(args.tag, args.bedrock_port).items():
                    print(f"Minecraft {edition}: {endpoint}")
        elif args.action == "grant":
            if not re.fullmatch(r"(?:[A-Za-z0-9_]{3,16}|\.[A-Za-z0-9_]{1,16})", args.player):
                raise ValueError("Indique le pseudo affiché en jeu, avec le préfixe Floodgate pour Bedrock.")
            lobby = ready_lobby()
            if lobby is None:
                raise RuntimeError("Démarre la pile et connecte-toi au lobby de test.")
            print(command("docker", "exec", lobby, "rcon-cli", "level", args.player, "mod", "3"))
        elif args.action == "logs":
            if (STAGE / "compose.json").exists():
                print(command(*compose_command(PROJECT, STAGE), "logs", "--tail", "100"))
                for container in owned_containers(include_stopped=True):
                    print(command("docker", "logs", "--tail", "100", container))
        elif STAGE.exists():
            with operation_lock(STAGE / "operation.lock"):
                stop()
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
