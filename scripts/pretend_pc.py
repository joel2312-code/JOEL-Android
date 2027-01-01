"""Stands in for JOEL on a PC while the app is tried on an emulator: answers 12 seconds after it was asked."""
import json, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

lines, version = [], 1


def answer(text):
    global version
    time.sleep(12)
    lines.extend([["you", text], ["joel", "Your report is ready."]])
    version += 1


class Pc(BaseHTTPRequestHandler):
    def reply(self, what):
        data = json.dumps(what).encode()
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        end = time.time() + 20
        while f"wait={version}" in self.path and time.time() < end:
            time.sleep(0.2)
        self.reply({"version": version, "state": "listening", "lines": lines, "reminders": [], "notes": []})

    def do_POST(self):
        asked = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if "text" in asked:
            threading.Thread(target=answer, args=(asked["text"],), daemon=True).start()
        self.reply({})


ThreadingHTTPServer(("0.0.0.0", 8765), Pc).serve_forever()
