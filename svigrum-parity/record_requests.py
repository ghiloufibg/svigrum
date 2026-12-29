"""Records what Headroom's own proxy sends to the provider, for each kind of login.

Every conversation is sent turn by turn. Only the last message and the tools of the last request are
kept: how earlier messages are treated differs on purpose, see
"Intended differences" in the README.
"""

import argparse
import concurrent.futures
import gzip
import http.server
import json
import os
import pathlib
import random
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

import corpus_messages

MAX_BODY = 40_000
LOGINS = {
    "payg": {"Authorization": "Bearer sk-x"},
    "oauth": {"Authorization": "Bearer header.payload.signature"},
    "subscription": {"Authorization": "Bearer tid=x;exp=1", "User-Agent": "github-copilot/1.0"},
}
PARAMETERS = {"type": "object", "properties": {"command": {"type": "string"}}}
ANSWERS = {
    "/v1/chat/completions": {
        "choices": [
            {
                "index": 0,
                "message": {"role": "assistant", "content": "ok"},
                "finish_reason": "stop",
            }
        ],
        "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
    },
    "/v1/responses": {
        "object": "response",
        "status": "completed",
        "output": [],
        "usage": {"input_tokens": 1, "output_tokens": 1, "total_tokens": 2},
    },
    "/v1/messages": {
        "type": "message",
        "role": "assistant",
        "content": [{"type": "text", "text": "ok"}],
        "stop_reason": "end_turn",
        "usage": {"input_tokens": 1, "output_tokens": 1},
    },
}


class Provider(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def answer(self, value, streaming=False):
        body = json.dumps(value).encode()
        if streaming:
            choice = {"index": 0, "delta": {"content": "ok"}, "finish_reason": "stop"}
            chunk = json.dumps({"object": "chat.completion.chunk", "choices": [choice]})
            body = f"data: {chunk}\n\ndata: [DONE]\n\n".encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream" if streaming else "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.answer({"data": []})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        self.server.bodies.append(body)
        answer = ANSWERS[self.path.partition("?")[0]]
        if self.server.next_blocks:
            answer = {**answer, "content": self.server.next_blocks}
        self.answer(answer, body.get("stream", False))


def request(rng):
    path = rng.choice(sorted(ANSWERS))
    if path == "/v1/chat/completions":
        function = {"name": "bash", "description": "Runs it", "parameters": PARAMETERS}
        return path, {
            "model": "gpt-4o",
            # The CLI always streams. In this format the reference then compresses less.
            "stream": True,
            "messages": corpus_messages.conversation(rng, False),
            "tools": [{"type": "function", "function": function}],
        }
    if path == "/v1/responses":
        tool = {"type": "function", "name": "bash", "description": "Runs it"}
        return path, {
            "model": "gpt-5",
            "input": corpus_messages.items(rng),
            "tools": [{**tool, "parameters": PARAMETERS}],
        }
    return path, {
        "model": "claude-sonnet-4-5",
        "max_tokens": 100,
        # The reference tells conversations apart by it.
        "system": f"You are agent {rng.getrandbits(64):x}.",
        "messages": corpus_messages.conversation(rng, True),
        "tools": [{"name": "bash", "description": "Runs it", "input_schema": PARAMETERS}],
    }


def is_from_model(message):
    return message.get("role") == "assistant" or message.get("type") in ("reasoning", "function_call")


def turns(history):
    """How many messages each request for the conversation has."""
    ends = [
        i
        for i in range(1, len(history))
        if is_from_model(history[i]) and not is_from_model(history[i - 1])
    ]
    return [*ends, len(history)]


def blocks(content):
    return [{"type": "text", "text": content}] if isinstance(content, str) else content


def without_added_marker(sent, given):
    """The proxy marks a message for the cache if there is no mark. The CLI always sets its own."""
    if not isinstance(sent.get("content"), list):
        return sent
    blocks = [
        {k: v for k, v in block.items() if k != "cache_control" or k in original}
        for block, original in zip(sent["content"], given["content"], strict=True)
    ]
    return {**sent, "content": blocks}


def free_port():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cases", type=int, default=60)
    parser.add_argument("--seed", type=int, default=1)
    folder = pathlib.Path(__file__).parent / "corpus"
    parser.add_argument("--out", type=pathlib.Path, default=folder)
    options = parser.parse_args()

    cases = make_cases(options)
    # One proxy each, so that no login profits from what another one sent.
    with concurrent.futures.ThreadPoolExecutor() as threads:
        recorded = threads.map(lambda login: record(login, cases), LOGINS)
        outputs = dict(zip(LOGINS, recorded, strict=True))
    lines = [
        json.dumps(
            {
                "in": {
                    "path": path,
                    "body": body,
                    "turns": turns(body.get("input") or body["messages"]),
                },
                "out": {login: output[i] for login, output in outputs.items()},
            }
        )
        for i, (path, body) in enumerate(cases)
    ]
    changed = sum(
        output["last"] != newest(body)
        for (_, body), output in zip(cases, outputs["payg"], strict=True)
    )
    if changed == 0:
        parser.error("Nothing was compressed. Can tiktoken load its vocabularies?")
    path = options.out / "requests.jsonl.gz"
    path.write_bytes(gzip.compress(("\n".join(lines) + "\n").encode(), mtime=0))
    print(f"{path}: {len(lines)} cases, {path.stat().st_size} bytes")


def newest(body):
    return (body.get("input") or body["messages"])[-1]


def make_cases(options):
    rng = random.Random(f"requests-{options.seed}")
    cases = []
    while len(cases) < options.cases:
        path, body = request(rng)
        if len(json.dumps(body)) <= MAX_BODY and not is_from_model(newest(body)):
            cases.append((path, body))
    return cases


def record(login, cases):
    provider = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Provider)
    provider.bodies = []
    provider.next_blocks = None
    threading.Thread(target=provider.serve_forever, daemon=True).start()
    upstream = f"http://127.0.0.1:{provider.server_port}"
    proxy = f"http://127.0.0.1:{free_port()}"
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    headers = {
        "Content-Type": "application/json",
        "User-Agent": "copilot-agent-runtime/1.0.129",
        "anthropic-version": "2023-06-01",
        **LOGINS[login],
    }

    def send(path, body):
        content = json.dumps(body).encode()
        opener.open(urllib.request.Request(proxy + path, content, headers), timeout=60).read()
        return provider.bodies.pop()

    with tempfile.TemporaryDirectory() as home:
        environment = {k: v for k, v in os.environ.items() if not k.lower().endswith("_proxy")}
        environment |= {
            "HOME": home,
            "HEADROOM_WORKSPACE_DIR": home,
            "HEADROOM_DETECT_BACKEND": "python",
            "HEADROOM_DISABLE_KOMPRESS": "1",
            "HEADROOM_TELEMETRY": "off",
            "OPENAI_TARGET_API_URL": upstream,
            "ANTHROPIC_TARGET_API_URL": upstream,
        }
        headroom = pathlib.Path(sys.executable).with_name("headroom")
        port = proxy.rpartition(":")[2]
        command = [headroom, "proxy", "--port", port, "--no-rate-limit", "--no-cache"]
        process = subprocess.Popen(
            command, env=environment, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
        )
        try:
            for _ in range(120):
                try:
                    opener.open(proxy + "/readyz", timeout=2)
                    break
                except (urllib.error.URLError, OSError):
                    time.sleep(1)
            outputs = []
            for path, body in cases:
                name = "input" if path == "/v1/responses" else "messages"
                for end in turns(body[name]):
                    # The reference checks that the next request holds the answer it saw.
                    if path == "/v1/messages" and end < len(body[name]):
                        provider.next_blocks = blocks(body[name][end]["content"])
                    sent = send(path, {**body, name: body[name][:end]})
                    provider.next_blocks = None
                last = without_added_marker(sent[name][-1], newest(body))
                outputs.append({"last": last, "tools": sent["tools"]})
            return outputs
        finally:
            process.terminate()
            process.wait()
            provider.shutdown()


if __name__ == "__main__":
    main()
