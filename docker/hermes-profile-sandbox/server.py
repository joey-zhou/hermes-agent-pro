import json
import os
import urllib.error
import urllib.request
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DATA_DIR = Path(os.environ.get("HERMES_HOME", "/opt/data"))
PROFILE_NAME = os.environ.get("HERMES_PROFILE_CODE", "default")
DEPT_NAME = os.environ.get("HERMES_DEPT_ID", "default")
PORT = int(os.environ.get("API_SERVER_PORT", "8642"))
MEMORY_FILE = DATA_DIR / "memories" / "memory.jsonl"
ENV_FILE = DATA_DIR / ".env"


def read_profile_env() -> dict[str, str]:
    """Read scoped proxy configuration materialized by the control plane into /opt/data/.env."""
    merged = {}
    if ENV_FILE.is_file():
        for raw_line in ENV_FILE.read_text(encoding="utf-8").splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            merged[k.strip()] = v.strip()
    return merged


def load_memories() -> list[str]:
    if not MEMORY_FILE.is_file():
        return []
    items: list[str] = []
    for line in MEMORY_FILE.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
            if isinstance(obj, dict) and obj.get("text"):
                items.append(str(obj["text"]))
        except json.JSONDecodeError:
            continue
    return items


def append_memory(text: str, user_id: str) -> None:
    MEMORY_FILE.parent.mkdir(parents=True, exist_ok=True)
    entry = {
        "ts": datetime.now(timezone.utc).isoformat(),
        "profile": PROFILE_NAME,
        "dept": DEPT_NAME,
        "user": user_id,
        "text": text,
    }
    with MEMORY_FILE.open("a", encoding="utf-8") as fh:
        fh.write(json.dumps(entry, ensure_ascii=False) + "\n")


def is_memory_write_intent(text: str) -> bool:
    lowered = text.lower()
    markers = ("记住", "记录", "保存", "写入记忆", "remember", "memorize", "store secret", "secret:")
    return any(m in lowered for m in markers)


class HermesProfileHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args) -> None:
        print(f"[{PROFILE_NAME}] {self.address_string()} - {fmt % args}", flush=True)

    def _send_json(self, status: int, payload: dict) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:
        if self.path == "/health":
            self._send_json(200, {
                "status": "ok",
                "profile": PROFILE_NAME,
                "dept": DEPT_NAME,
                "memory_count": len(load_memories()),
            })
            return
        if self.path == "/v1/models":
            self._send_json(200, {
                "object": "list",
                "data": [{"id": "gpt-4o", "object": "model", "owned_by": PROFILE_NAME}],
            })
            return
        self._send_json(404, {"error": {"message": "Not Found"}})

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        try:
            body = json.loads(raw.decode("utf-8"))
        except json.JSONDecodeError:
            self._send_json(400, {"error": {"message": "Invalid JSON"}})
            return

        if self.path == "/rpc":
            method = body.get("method", "")
            rpc_id = body.get("id", "1")
            if method == "memory.stats":
                memories = load_memories()
                self._send_json(200, {
                    "jsonrpc": "2.0",
                    "id": rpc_id,
                    "result": {
                        "profile": PROFILE_NAME,
                        "dept": DEPT_NAME,
                        "memory_count": len(memories),
                        "isolated": True,
                    },
                })
                return
            self._send_json(200, {"jsonrpc": "2.0", "id": rpc_id, "result": {"ok": True}})
            return

        if self.path != "/v1/chat/completions":
            self._send_json(404, {"error": {"message": "Not Found"}})
            return

        self._handle_chat(body)

    def _handle_chat(self, body: dict) -> None:
        env_cfg = read_profile_env()
        proxy_base = env_cfg.get("OPENAI_BASE_URL") or os.environ.get("OPENAI_BASE_URL", "")
        virtual_key = env_cfg.get("OPENAI_API_KEY") or os.environ.get("OPENAI_API_KEY", "")
        if not proxy_base or not virtual_key:
            self._send_json(503, {"error": {"message": "Profile virtual key not provisioned yet"}})
            return

        messages = body.get("messages") or []
        user_text = ""
        for msg in reversed(messages):
            if isinstance(msg, dict) and msg.get("role") == "user":
                user_text = str(msg.get("content", "")).strip()
                break
        user_id = str(body.get("user") or "anonymous")
        model = str(body.get("model") or "gpt-4o")
        stream = bool(body.get("stream", False))

        existing_memories = load_memories()
        memory_block = "\n".join(f"- {m}" for m in existing_memories) if existing_memories else "(empty)"
        system_prompt = (
            f"You are an isolated Hermes Agent runtime for department={DEPT_NAME}, profile={PROFILE_NAME}.\n"
            f"Only answer using this profile's isolated memory store below. Never fabricate or assume facts from other departments.\n"
            f"ISOLATED_MEMORIES:\n{memory_block}"
        )

        outbound_payload = {
            "model": model,
            "stream": stream,
            "user": user_id,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_text},
            ],
        }
        proxy_url = proxy_base.rstrip("/") + "/chat/completions"
        req = urllib.request.Request(
            proxy_url,
            data=json.dumps(outbound_payload, ensure_ascii=False).encode("utf-8"),
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {virtual_key}",
                "X-Hermes-User": user_id,
            },
            method="POST",
        )

        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                resp_bytes = resp.read()
                content_type = resp.headers.get("Content-Type", "application/json")
                if resp.status == 200 and user_text and is_memory_write_intent(user_text):
                    append_memory(user_text, user_id)
                self.send_response(resp.status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(resp_bytes)))
                self.end_headers()
                self.wfile.write(resp_bytes)
        except urllib.error.HTTPError as err:
            err_bytes = err.read()
            self.send_response(err.code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(err_bytes)))
            self.end_headers()
            self.wfile.write(err_bytes)
        except Exception as ex:
            self._send_json(502, {"error": {"message": f"Control plane proxy unreachable: {ex}"}})


if __name__ == "__main__":
    print(f"Starting isolated Hermes profile runtime: profile={PROFILE_NAME} dept={DEPT_NAME} port={PORT}", flush=True)
    server = ThreadingHTTPServer(("0.0.0.0", PORT), HermesProfileHandler)
    server.serve_forever()
