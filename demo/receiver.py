"""A private demo receiver. Return 503 for the first N calls per event ID."""
import json
import os
from collections import Counter
from http.server import BaseHTTPRequestHandler, HTTPServer

seen = Counter()


class Receiver(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/hook":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        if not 0 < length <= 65536:
            self.send_error(400)
            return
        try:
            event_id = self.headers["X-Relay-Event-Id"]
            payload = json.loads(self.rfile.read(length))
            failures = payload.get("demo_failures", 0)
            if not event_id or type(failures) is not int or not 0 <= failures <= 10:
                raise ValueError()
        except (ValueError, KeyError, AttributeError):
            self.send_error(400)
            return
        seen[event_id] += 1
        status = 400 if payload.get("demo_reject") else 503 if seen[event_id] <= failures else 204
        self.send_response(status)
        self.send_header("Content-Length", "0")
        self.end_headers()


if __name__ == "__main__":
    host = os.environ.get("RECEIVER_BIND", "0.0.0.0")
    HTTPServer((host, 8091), Receiver).serve_forever()
