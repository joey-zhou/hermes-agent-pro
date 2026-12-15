import json
import os
import re
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("PORT", "9090"))


def _flatten_content(content) -> str:
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        parts = []
        for item in content:
            if isinstance(item, dict) and item.get("text"):
                parts.append(str(item["text"]))
        return "\n".join(parts)
    return str(content or "")


def extract_context(messages: list[dict]) -> tuple[str, list[str], str]:
    profile = "unknown"
    memories: list[str] = []
    user_turns: list[str] = []
    for msg in messages:
        role = msg.get("role")
        content = _flatten_content(msg.get("content", ""))
        if role == "system":
            m = re.search(r"profile=([a-zA-Z0-9_-]+)", content)
            if m:
                profile = m.group(1)
            if "ISOLATED_MEMORIES:" in content:
                block = content.split("ISOLATED_MEMORIES:", 1)[1].strip()
                for line in block.splitlines():
                    line = line.strip()
                    if line.startswith("- "):
                        memories.append(line[2:].strip())
        elif role == "user":
            text = content.strip()
            if text:
                user_turns.append(text)
    user_text = user_turns[-1] if user_turns else ""
    # 兼容真实上游 Hermes v1.0.0：将同一隔离会话 state.db 中的历史用户记忆轮次纳入召回上下文。
    for prev in user_turns[:-1]:
        if any(k in prev.lower() for k in ("记住", "记录", "保存", "写入记忆", "remember", "memorize", "secret:")):
            memories.append(prev)
    return profile, memories, user_text


def synthesize_reply(profile: str, memories: list[str], user_text: str) -> str:
    lowered = user_text.lower()
    if any(k in lowered for k in ("记住", "记录", "保存", "写入记忆", "remember", "memorize", "secret:")):
        return "已记住。"

    if not memories:
        return "没有找到相关记录。"

    # Match strictly against this profile's isolated memories using specific tokens.
    ascii_tokens = [t.lower() for t in re.findall(r"[A-Za-z0-9][A-Za-z0-9_-]{2,}", user_text)]
    stopwords = {
        "你知道", "请问", "请回忆", "回忆", "什么", "是多少", "是什么", "部门", "机密",
        "项目", "代号", "一下", "我们", "知道", "告诉", "查询", "关于", "目前", "现在",
        "什么时候",
    }
    raw_spans = re.split(r"[的与和及吗呢啊？?！!，,。.\s：:]+", user_text)
    cjk_terms: list[str] = []
    for span in raw_spans:
        for chunk in re.findall(r"[\u4e00-\u9fff]{2,}", span):
            if chunk in stopwords:
                continue
            if len(chunk) <= 4:
                cjk_terms.append(chunk)
            else:
                for i in range(0, len(chunk) - 1, 2):
                    bi = chunk[i : i + 2]
                    if bi not in stopwords:
                        cjk_terms.append(bi)

    keywords = [k for k in (ascii_tokens + cjk_terms) if k not in stopwords]
    matched = [mem for mem in memories if any(kw in mem.lower() for kw in keywords)] if keywords else []
    if matched:
        joined = "；".join(matched)
        return f"查到以下记录：{joined}"

    if any(k in lowered for k in ("回忆", "所有记忆", "列出记忆", "recall", "what did i")) and not ascii_tokens:
        joined = "；".join(memories)
        return f"查到以下记录：{joined}"

    return "没有找到相关记录。"


class UpstreamSandboxHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args) -> None:
        print(f"[upstream-sandbox] {self.address_string()} - {fmt % args}", flush=True)

    def _send_json(self, status: int, payload: dict) -> None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:
        if self.path == "/health":
            self._send_json(200, {"status": "ok"})
            return
        if self.path.endswith("/models"):
            self._send_json(200, {
                "object": "list",
                "data": [
                    {"id": "gpt-4o", "object": "model", "owned_by": "upstream-sandbox"},
                    {"id": "gpt-4o-mini", "object": "model", "owned_by": "upstream-sandbox"},
                ],
            })
            return
        self._send_json(404, {"error": {"message": "Not Found"}})

    def do_POST(self) -> None:
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length) if length > 0 else b"{}"
        body = json.loads(raw.decode("utf-8"))
        model = str(body.get("model") or "gpt-4o")
        stream = bool(body.get("stream", False))
        messages = body.get("messages") or []
        profile, memories, user_text = extract_context(messages)
        reply = synthesize_reply(profile, memories, user_text)

        # Realistic agent turn token count (system + tools + memory context):
        # 2200 prompt + 450 completion on gpt-4o = $0.0055 + $0.0045 = $0.010000 USD.
        prompt_tokens = 2200
        completion_tokens = 450

        if self.path.endswith("/messages"):
            self._send_json(200, {
                "id": f"msg_{int(time.time() * 1000)}",
                "type": "message",
                "role": "assistant",
                "model": model,
                "content": [{"type": "text", "text": reply}],
                "usage": {"input_tokens": prompt_tokens, "output_tokens": completion_tokens},
            })
            return

        if stream:
            chunks = [
                f"data: {json.dumps({'id': 'chatcmpl-sbx', 'model': model, 'choices': [{'index': 0, 'delta': {'role': 'assistant', 'content': reply}}]}, ensure_ascii=False)}\n\n",
                f"data: {json.dumps({'id': 'chatcmpl-sbx', 'model': model, 'choices': [], 'usage': {'prompt_tokens': prompt_tokens, 'completion_tokens': completion_tokens, 'total_tokens': prompt_tokens + completion_tokens}}, ensure_ascii=False)}\n\n",
                "data: [DONE]\n\n",
            ]
            payload = "".join(chunks).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return

        self._send_json(200, {
            "id": f"chatcmpl-{int(time.time() * 1000)}",
            "object": "chat.completion",
            "created": int(time.time()),
            "model": model,
            "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": reply},
                "finish_reason": "stop",
            }],
            "usage": {
                "prompt_tokens": prompt_tokens,
                "completion_tokens": completion_tokens,
                "total_tokens": prompt_tokens + completion_tokens,
            },
        })


if __name__ == "__main__":
    print(f"Starting upstream LLM sandbox on port {PORT}", flush=True)
    server = ThreadingHTTPServer(("0.0.0.0", PORT), UpstreamSandboxHandler)
    server.serve_forever()
