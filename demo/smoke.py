"""Run from the project directory: python demo/smoke.py [--restart]."""
import argparse
import json
import shlex
import subprocess
import time
import urllib.error
import urllib.request
import uuid

parser = argparse.ArgumentParser()
parser.add_argument("--restart", action="store_true", help="Restart only the Compose app")
parser.add_argument("--restart-command", help="Optional local JVM harness restart command")
args = parser.parse_args()
BASE = "http://127.0.0.1:8090"


def call(method, path, payload=None):
    request = urllib.request.Request(
        BASE + path, data=None if payload is None else json.dumps(payload).encode(),
        method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=4) as result:
            data = result.read()
            return result.status, json.loads(data) if data else None
    except urllib.error.HTTPError as error:
        with error:
            return error.code, None


def wait_for(predicate, timeout=65):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            found = predicate()
            if found:
                return found
        except (ConnectionError, urllib.error.URLError, TimeoutError):
            pass
        time.sleep(0.15)
    raise AssertionError("Condition not met before timeout")


def enqueue(**payload):
    code, body = call("POST", "/events", {"type": "invoice.paid", **payload})
    assert code == 202, code
    return "/events/" + body["id"]


def state(path, status, tried):
    code, result = call("GET", path)
    return result if code == 200 and result["status"] == status and result["tried"] == tried else None


def codes(result):
    return [a["http_status"] for a in result["attempts"]]


wait_for(lambda: call("GET", "/events/" + str(uuid.uuid4()))[0] == 404)
assert call("POST", "/events", {})[0] == 400
assert call("POST", "/events", {"type": "invoice.paid", "data": "x" * 66000})[0] == 413
print("PASS: missing event → 404, invalid input → 400, oversized payload → 413", flush=True)

path = enqueue(demo_failures=2)
first = wait_for(lambda: state(path, "PENDING", 1))
assert codes(first) == [503], first
if args.restart or args.restart_command:
    cmd = shlex.split(args.restart_command) if args.restart_command else ["docker", "compose", "restart", "app"]
    subprocess.run(cmd, check=True)
done = wait_for(lambda: state(path, "DELIVERED", 3))
assert codes(done) == [503, 503, 204], done
assert call("POST", path + "/replay")[0] == 409
extra = " across an app restart" if args.restart or args.restart_command else ""
print(f"PASS: one event survived{extra}; 503 → 503 → 204; delivered replay → 409", flush=True)

path = enqueue(demo_failures=3)
failed = wait_for(lambda: state(path, "FAILED", 3))
assert codes(failed) == [503, 503, 503], failed
assert call("POST", path + "/replay")[0] == 202
done = wait_for(lambda: state(path, "DELIVERED", 1))
assert codes(done) == [503, 503, 503, 204], done
assert [a["cycle"] for a in done["attempts"]] == [1, 1, 1, 2], done
print("PASS: exhausted all three attempts; replay delivered and kept prior history", flush=True)

path = enqueue(demo_reject=True)
failed = wait_for(lambda: state(path, "FAILED", 1))
assert codes(failed) == [400], failed
print("PASS: permanent 400 stops retries immediately", flush=True)
