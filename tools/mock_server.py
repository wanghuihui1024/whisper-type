#!/usr/bin/env python3
"""
本地假接口，用来调试输入法而不消耗真实额度。

用法：
    python tools/mock_server.py            # 默认监听 0.0.0.0:8787

然后应用里添加账号：
    类型：自定义（OpenAI 兼容）
    Base URL：http://10.0.2.2:8787/v1        # 模拟器访问宿主机
              http://192.168.x.x:8787/v1     # 真机与电脑同一 Wi-Fi
    模型：mock-model
    API Key：任意非空字符串

支持的接口：
    POST /v1/chat/completions    返回 3 条固定回复（JSON 数组字符串）
    GET  /v1/user/balance        返回余额与用户名
"""
import json
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8787

REPLIES = ["好呀，我周末有空，一起去", "几点？我提前把时间空出来", "两个人正好，票我来买吧"]


class Handler(BaseHTTPRequestHandler):
    def _json(self, code, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path.rstrip("/").endswith("/user/balance"):
            self._json(200, {
                "is_available": True,
                "username": "debug-user",
                "balance_infos": [{"currency": "CNY", "total_balance": "88.00"}],
            })
        else:
            self._json(404, {"error": {"message": "not found"}})

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        raw = self.rfile.read(length).decode("utf-8", "ignore")
        try:
            req = json.loads(raw)
        except Exception:
            req = {}
        prompt = ""
        for msg in req.get("messages", []):
            if msg.get("role") == "user":
                prompt = msg.get("content", "")
        print("---- prompt ----")
        print(prompt[:1200])
        print("----------------")
        content = json.dumps(REPLIES, ensure_ascii=False)
        self._json(200, {
            "id": "mock-1",
            "object": "chat.completion",
            "model": req.get("model", "mock-model"),
            "choices": [{"index": 0, "message": {"role": "assistant", "content": content}, "finish_reason": "stop"}],
            "usage": {"prompt_tokens": len(prompt), "completion_tokens": 30, "total_tokens": len(prompt) + 30},
        })

    def log_message(self, fmt, *args):
        pass


if __name__ == "__main__":
    print(f"mock server on http://0.0.0.0:{PORT}  (Ctrl+C 退出)")
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
