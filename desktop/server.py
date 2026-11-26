"""A small authenticated LAN server. Training runs separately from this process."""
import argparse
import hmac
import json
import secrets
from functools import partial
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from PIL import UnidentifiedImageError, Image
from data import Dataset, MAX_UPLOAD


class Handler(BaseHTTPRequestHandler):
    def __init__(self, *args, dataset, runs, token, **kwargs):
        self.dataset, self.runs, self.token = dataset, Path(runs).resolve(), token
        super().__init__(*args, **kwargs)

    def log_message(self, fmt, *args):
        # Query strings can contain family labels; log only method and status.
        if args and isinstance(args[0], str):
            print(f"{self.client_address[0]} {self.command}")

    def reply(self, status, value):
        body = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authorized(self):
        if hmac.compare_digest(self.headers.get("Authorization", "").encode(), f"Bearer {self.token}".encode()):
            return True
        self.reply(401, {"error": "连接口令不正确"})
        return False

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/health":
            self.reply(200, {"status": "ok"})
            return
        if not self.authorized():
            return
        if path == "/labels":
            self.reply(200, {"labels": self.dataset.labels()})
        elif path == "/stats":
            self.reply(200, {"stats": self.dataset.stats()})
        elif path == "/model":
            try:
                current = json.loads((self.runs / "current.json").read_text())
                bundle = (self.runs / current["run_id"] / "bundle.zip").resolve()
                if not bundle.is_relative_to(self.runs):
                    raise ValueError("Invalid model path")
                content = bundle.read_bytes()
            except (FileNotFoundError, KeyError, ValueError):
                self.reply(404, {"error": "尚未训练模型，请先运行 train.py"})
                return
            self.send_response(200)
            self.send_header("Content-Type", "application/zip")
            self.send_header("Content-Length", str(len(content)))
            self.end_headers()
            self.wfile.write(content)
        else:
            self.reply(404, {"error": "接口不存在"})

    def do_POST(self):
        if not self.authorized():
            return
        parsed = urlparse(self.path)
        if parsed.path != "/photos":
            self.reply(404, {"error": "接口不存在"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= MAX_UPLOAD:
                self.reply(413, {"error": "照片大小须为 1 字节到 15 MB"})
                return
            self.connection.settimeout(30)
            content = self.rfile.read(length)
            if len(content) != length:
                raise ValueError("照片上传不完整")
            query = parse_qs(parsed.query)
            label = query.get("label", [""])[0]
            captured_at = query.get("captured_at", [None])[0]
            row, created = self.dataset.add_photo(content, label, captured_at)
            self.reply(201 if created else 200, {"id": row["id"], "created": created})
        except (ValueError, UnidentifiedImageError, OSError, Image.DecompressionBombError) as exc:
            self.reply(400, {"error": str(exc)})


def make_server(host, port, dataset, runs, token):
    return ThreadingHTTPServer((host, port), partial(Handler, dataset=dataset, runs=runs, token=token))


def main():
    parser = argparse.ArgumentParser(description="家庭局域网照片与模型服务")
    parser.add_argument("--data", default="data")
    parser.add_argument("--runs", default="runs")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--labels", nargs="*", default=[])
    args = parser.parse_args()
    ds = Dataset(args.data)
    ds.add_labels(args.labels)
    token_file = ds.root / "server-token.txt"
    if not token_file.exists():
        token_file.write_text(secrets.token_urlsafe(24))
        token_file.chmod(0o600)
    token = token_file.read_text().strip()
    if not token:
        parser.error("server-token.txt 为空，请删除该文件后重新启动")
    print(f"服务端口：{args.port}\n连接口令：{token}\n标签：{', '.join(ds.labels())}", flush=True)
    print("手机填写电脑的局域网 IP，例如 http://192.168.1.10:8765", flush=True)
    server = make_server(args.host, args.port, ds, args.runs, token)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
