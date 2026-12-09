"""Track persistent diagnostics and deliver a transition once per incident."""
import json
import re
from http.client import HTTPException
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener
from uuid import uuid4


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *_):
        return None


def sender(endpoint):
    try:
        url = urlsplit(endpoint)
        if url.scheme != "https" or not url.hostname or url.username or url.password or url.fragment:
            raise ValueError
    except ValueError:
        raise ValueError("Invalid diagnostics webhook configuration; use an HTTPS endpoint") from None
    opener = build_opener(NoRedirect())

    def send(event):
        request = Request(endpoint, json.dumps(event).encode("utf-8"),
                          {"Content-Type": "application/json", "Idempotency-Key": event["id"]}, method="POST")
        try:
            with opener.open(request, timeout=5) as response:
                if not 200 <= response.status < 300:
                    raise OSError
        except (OSError, ValueError, HTTPException):
            raise RuntimeError("Diagnostics webhook delivery failed") from None

    return send


def record(state, alerts, observed_at):
    """Queue an opening after two persistent observations and recovery once an alert clears."""
    active = {alert for alert in alerts if re.fullmatch(r"[a-z0-9_:>-]{1,80}", alert)}
    for alert in sorted(active | state["incidents"].keys()):
        incident = state["incidents"].get(alert)
        if alert not in active:
            if incident["opened"]:
                state["pending"].append(event(alert, "recovered", incident["id"], observed_at))
            del state["incidents"][alert]
        elif incident is None:
            state["incidents"][alert] = {"id": uuid4().hex, "since": observed_at, "opened": False}
        elif not incident["opened"] and observed_at - incident["since"] >= 30:
            incident["opened"] = True
            state["pending"].append(event(alert, "opened", incident["id"], observed_at))


def event(alert, status, incident_id, at):
    return {"id": f"{incident_id}-{status}", "incident_id": incident_id, "status": status, "alert": alert, "at": at}


def update(path, alerts, observed_at, send, write_json):
    try:
        state = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        state = {"incidents": {}, "pending": []}
    # Retry the oldest notification first with its original idempotency key.
    # A webhook outage must not prevent recording new diagnostic transitions.
    record(state, alerts, observed_at)
    if len(state["pending"]) > 256:
        # Drain oldest events to make space. A failed delivery leaves the prior
        # state intact, so a later report can retry rather than wedge the queue.
        while len(state["pending"]) > 256:
            send(state["pending"][0])
            del state["pending"][0]
    write_json(path, state)
    for _ in range(min(3, len(state["pending"]))):
        send(state["pending"][0])
        del state["pending"][0]
        write_json(path, state)


def simulate():
    state = {"incidents": {}, "pending": []}
    record(state, ["backup>26h"], 0)
    record(state, ["backup>26h"], 60)
    record(state, [], 120)
    return state["pending"]
