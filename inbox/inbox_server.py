#!/usr/bin/env python3
"""DroidDeck 쪽 '당근 받은편지함' 수신기.

'당근 보내기' 안드로이드 앱이 같은 폰 안(127.0.0.1)에서 사진을 보내면
가상 Windows의 C:\\CarrotInbox\\<화 이름>\\ 폴더에 페이지 순서대로 저장합니다.
당근망가번역기에서는 '새 원본 추가'로 이 폴더를 고르면 됩니다.

외부 접속을 막기 위해 127.0.0.1 에만 열립니다. 표준 라이브러리만 사용합니다.
사용법: python3 inbox_server.py <받은편지함 폴더> [포트]
"""
import json
import os
import re
import sys
import time
import unicodedata
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

VERSION = 2
INBOX = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else "./CarrotInbox")
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 38517
INBOX_WIN = os.environ.get("CARROT_INBOX_WIN", "C:\\CarrotInbox")
CONFIG = os.environ.get("CARROT_CONFIG", "")   # carrot.sh 설정 파일 (~/carrot/config)
MAX_BYTES = 80 * 1024 * 1024
ALLOWED_EXT = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".avif", ".heic", ".heif", ".tif", ".tiff", ".zip", ".cbz", ".pdf"}
# Windows에서 쓸 수 없는 글자와 제어 문자 제거
BAD_CHARS = re.compile(r'[<>:"/\\|?*\x00-\x1f]')


def clean_name(text, fallback):
    text = unicodedata.normalize("NFC", (text or "").strip())
    text = BAD_CHARS.sub("_", text).strip(" .")
    text = re.sub(r"\.{2,}", ".", text)
    return text[:80] or fallback


def read_config():
    conf = {"SCALE": "1.5", "WINDOW": "maximized", "AUTOSTART": "on"}
    if CONFIG and os.path.isfile(CONFIG):
        for line in open(CONFIG, encoding="utf-8"):
            if "=" in line:
                k, v = line.strip().split("=", 1)
                if k in conf:
                    conf[k] = v
    return conf


def write_config(updates):
    conf = read_config()
    conf.update(updates)
    tmp = CONFIG + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        for k, v in conf.items():
            f.write("%s=%s\n" % (k, v))
    os.replace(tmp, CONFIG)
    return conf


def config_json(conf):
    return {"ok": True, "scale": conf["SCALE"], "window": conf["WINDOW"], "autostart": conf["AUTOSTART"],
            "note": "당근을 다시 켜면 적용됩니다 (자동 실행은 다음 DroidDeck 시작부터)."}


def batch_dir(batch):
    name = clean_name(batch, time.strftime("carrot-%Y%m%d-%H%M%S"))
    path = os.path.join(INBOX, name)
    # INBOX 밖으로 나가지 않도록 확인
    if os.path.commonpath([INBOX, os.path.abspath(path)]) != INBOX:
        raise ValueError("bad batch name")
    return name, path


class Handler(BaseHTTPRequestHandler):
    server_version = "CarrotInbox/%d" % VERSION

    def log_message(self, fmt, *args):
        sys.stderr.write("[inbox] %s - %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    def send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/ping":
            return self.send_json(200, {"ok": True, "app": "carrot-droiddeck-inbox", "version": VERSION, "inbox": INBOX_WIN})
        if url.path == "/config":
            if not CONFIG:
                return self.send_json(503, {"ok": False, "error": "설정 파일 위치가 없습니다."})
            return self.send_json(200, config_json(read_config()))
        if url.path == "/batches":
            items = []
            if os.path.isdir(INBOX):
                for name in sorted(os.listdir(INBOX), key=lambda n: os.path.getmtime(os.path.join(INBOX, n)), reverse=True)[:30]:
                    p = os.path.join(INBOX, name)
                    if os.path.isdir(p):
                        items.append({"name": name, "files": len(os.listdir(p)), "path": INBOX_WIN + "\\" + name})
            return self.send_json(200, {"ok": True, "batches": items})
        self.send_json(404, {"ok": False, "error": "not found"})

    def post_config(self, q):
        if not CONFIG:
            return self.send_json(503, {"ok": False, "error": "설정 파일 위치가 없습니다."})
        updates = {}
        scale = q.get("scale", [None])[0]
        if scale is not None:
            if not re.fullmatch(r"[1-3](\.[0-9]{1,2})?", scale) or float(scale) > 3:
                return self.send_json(400, {"ok": False, "error": "배율은 1 ~ 3"})
            updates["SCALE"] = scale
        window = q.get("window", [None])[0]
        if window is not None:
            if window not in ("maximized", "fullscreen", "normal"):
                return self.send_json(400, {"ok": False, "error": "창 모양 값이 잘못됨"})
            updates["WINDOW"] = window
        auto = q.get("autostart", [None])[0]
        if auto is not None:
            if auto not in ("on", "off"):
                return self.send_json(400, {"ok": False, "error": "자동 실행 값은 on/off"})
            updates["AUTOSTART"] = auto
        conf = write_config(updates)
        self.log_message("설정 변경 %s", updates)
        self.send_json(200, config_json(conf))

    def do_POST(self):
        url = urlparse(self.path)
        if url.path == "/config":
            return self.post_config(parse_qs(url.query))
        if url.path != "/upload":
            return self.send_json(404, {"ok": False, "error": "not found"})
        q = parse_qs(url.query)
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0 or length > MAX_BYTES:
            return self.send_json(413, {"ok": False, "error": "파일 크기가 0이거나 80MB를 넘습니다."})
        original = q.get("file", [""])[0]
        ext = os.path.splitext(original)[1].lower()
        if ext not in ALLOWED_EXT:
            mime = (self.headers.get("Content-Type") or "").lower()
            ext = {"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp", "image/gif": ".gif",
                   "image/bmp": ".bmp", "image/avif": ".avif", "image/heic": ".heic", "image/heif": ".heif",
                   "application/zip": ".zip", "application/pdf": ".pdf"}.get(mime.split(";")[0].strip(), "")
        if ext not in ALLOWED_EXT:
            return self.send_json(415, {"ok": False, "error": "이미지(jpg/png/webp 등)나 zip/cbz/pdf만 받을 수 있습니다."})
        try:
            index = max(0, min(int(q.get("index", ["0"])[0]), 99999))
        except ValueError:
            index = 0
        try:
            name, folder = batch_dir(q.get("batch", [""])[0])
        except ValueError:
            return self.send_json(400, {"ok": False, "error": "잘못된 화 이름"})
        os.makedirs(folder, exist_ok=True)
        # 페이지 순서 = 파일 이름 순서 (001.jpg, 002.png …)
        filename = "%03d%s" % (index + 1, ext)
        final = os.path.join(folder, filename)
        tmp = final + ".part"
        remaining = length
        with open(tmp, "wb") as f:
            while remaining > 0:
                chunk = self.rfile.read(min(1 << 20, remaining))
                if not chunk:
                    break
                f.write(chunk)
                remaining -= len(chunk)
        if remaining:
            os.remove(tmp)
            return self.send_json(400, {"ok": False, "error": "전송이 중간에 끊겼습니다."})
        os.replace(tmp, final)
        self.log_message("저장 %s\\%s (%d bytes)", name, filename, length)
        self.send_json(200, {"ok": True, "batch": name, "file": filename,
                             "path": INBOX_WIN + "\\" + name + "\\" + filename,
                             "folder": INBOX_WIN + "\\" + name})


def main():
    os.makedirs(INBOX, exist_ok=True)
    httpd = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    sys.stderr.write("[inbox] 받은편지함 수신기 시작: 127.0.0.1:%d → %s (%s)\n" % (PORT, INBOX_WIN, INBOX))
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
