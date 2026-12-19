#!/usr/bin/env python3
"""DroidDeck 쪽 '당근 도우미' (받은편지함 + 당근 켜기 + 설정).

'당근 보내기' 안드로이드 앱이 같은 폰 안(127.0.0.1)에서 사진을 보내면
가상 Windows의 C:\\CarrotInbox\\<화 이름>\\ 폴더에 페이지 순서대로 저장합니다.
당근망가번역기에서는 '새 원본 추가'로 이 폴더를 고르면 됩니다.

외부 접속을 막기 위해 127.0.0.1 에만 열립니다. 표준 라이브러리만 사용합니다.
사용법: python3 inbox_server.py <받은편지함 폴더> [포트]
"""
import hashlib
import json
import os
import re
import signal
import shutil
import subprocess
import sys
import threading
import time
import unicodedata
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

VERSION = 8
ARGS = [a for a in sys.argv[1:] if not a.startswith("--")]
INBOX = os.path.abspath(ARGS[0] if ARGS else "./CarrotInbox")
PORT = int(ARGS[1]) if len(ARGS) > 1 else 38517
SCRIPT = os.environ.get("CARROT_SCRIPT", "")      # carrot.sh 위치 (당근 켜기용)
DATA = os.environ.get("CARROT_DATA", "")          # 당근 데이터 폴더 (settings.json 있는 곳, 리눅스 경로)
APP_EXE = os.environ.get("CARROT_APP_EXE", "")    # 설치 확인용 (리눅스 경로)
PENDING = os.environ.get("CARROT_PENDING", "")    # 당근이 켜져 있을 때 미뤄 둔 설정 변경
LOGDIR = os.environ.get("CARROT_LOGDIR", "")      # carrot.sh 로그 폴더 (진행 단계 표시용)
DECK_DIR = os.environ.get("CARROT_DECK_DIR", "")  # DroidDeck '게임'용 사본 위치 (carrot.sh deck)
INBOX_WIN = os.environ.get("CARROT_INBOX_WIN", "C:\\CarrotInbox")
CONFIG = os.environ.get("CARROT_CONFIG", "")   # carrot.sh 설정 파일 (~/carrot/config)
SESSION = os.environ.get("CARROT_SESSION", "desktop")  # desktop: 데스크톱에서 켬 / game: DroidDeck 게임 방식(실행기)에서 켬
LOGIN_FILE = os.environ.get("CARROT_LOGIN_FILE", "")   # Claude·Codex 로그인 주소 (xdg-open 도우미가 씀)
APP_EXE_MARK = "carrotmangatranslator-app.exe"         # 게임 방식의 진짜 당근 (실행기 뒤에서 실행)
# 실행기가 -app.exe 대신 리눅스 안에 설치된 당근을 바로 켠 경우
INSTALL_EXE_MARKS = ("drive_c\\carrotmangatranslator\\carrotmangatranslator.exe", "drive_c/carrotmangatranslator/carrotmangatranslator.exe")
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
    conf = {"SCALE": "1", "WINDOW": "maximized", "AUTOSTART": "on"}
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


# ---------------------------------------------------------------- 당근 실행 상태
EXE_MARK = "carrotmangatranslator.exe"
_state_lock = threading.Lock()
_last_launch = [0.0]
_exe_seen_since = [0.0]
_renderer_seen_since = [0.0]
_win_cache = [0.0, False]
SCRIPT_SKIP_MODES = {"stop", "inbox", "helper", "deck", "game", "gamefix", "selfupdate", "log", "url", "mobile", "autostart", "shortcut", "doctor", "download"}


def scan_processes():
    """(당근 exe 실행 중?, carrot.sh 가 실행/설치 중?, 화면 그리는 프로세스 있음?)"""
    exe = script = renderer = False
    me = os.getpid()
    try:
        pids = [p for p in os.listdir("/proc") if p.isdigit()]
    except OSError:
        pids = []
    for pid in pids:
        if int(pid) == me:
            continue
        try:
            with open("/proc/%s/cmdline" % pid, "rb") as f:
                parts = [x.decode("utf-8", "replace") for x in f.read().split(b"\0") if x]
        except OSError:
            continue
        if not parts:
            continue
        line = " ".join(parts).lower()
        if EXE_MARK in line or APP_EXE_MARK in line:
            exe = True
            if "--type=renderer" in line:
                renderer = True   # Electron 이 창 내용을 그리기 시작함
        for i, a in enumerate(parts):
            if a.endswith("carrot.sh") and os.path.basename(parts[0]) in ("bash", "sh"):
                mode = parts[i + 1] if i + 1 < len(parts) else "run"
                if mode not in SCRIPT_SKIP_MODES:
                    script = True
    return exe, script, renderer


def window_visible():
    """당근 창이 화면에 떴는지 (wmctrl 있을 때만 확인 가능, 없으면 None)"""
    now = time.time()
    if now - _win_cache[0] < 2:
        return _win_cache[1]
    if not shutil.which("wmctrl"):
        result = None
    else:
        try:
            out = subprocess.run(["wmctrl", "-lx"], capture_output=True, text=True, timeout=4).stdout
            result = any(("carrotmangatranslator" in line.lower() or "당근" in line) for line in out.splitlines())
        except Exception:
            result = None
    _win_cache[0], _win_cache[1] = now, result
    return result


def carrot_state():
    exe, script, renderer = scan_processes()
    now = time.time()
    if exe:
        if not _exe_seen_since[0]:
            _exe_seen_since[0] = now
        if renderer and not _renderer_seen_since[0]:
            _renderer_seen_since[0] = now
        if not renderer:
            _renderer_seen_since[0] = 0.0
        # DroidDeck 화면 방식에 따라 wmctrl 이 Wine 창을 못 볼 수 있으므로 창 확인은 '빨리 알아채기'용으로만 씀
        if window_visible():
            return "running"
        if _renderer_seen_since[0] and now - _renderer_seen_since[0] > 6:
            return "running"
        if now - _exe_seen_since[0] > 45:
            return "running"
        return "starting"
    _exe_seen_since[0] = 0.0
    _renderer_seen_since[0] = 0.0
    if script or now - _last_launch[0] < 20:
        return "preparing"
    return "off"


STEP_RE = re.compile(r"^ \[(\d+)단계\] (.+)$")


def progress_text():
    """carrot.sh 마지막 로그에서 지금 단계와 마지막 메시지"""
    if not LOGDIR:
        return ""
    path = os.path.join(LOGDIR, "latest.log")
    try:
        with open(path, "rb") as f:
            f.seek(0, 2)
            size = f.tell()
            f.seek(max(0, size - 16384))
            lines = f.read().decode("utf-8", "replace").splitlines()
    except OSError:
        return ""
    step, last = "", ""
    for line in lines:
        m = STEP_RE.match(line)
        if m:
            step, last = "%s단계: %s" % (m.group(1), m.group(2).strip()), ""
        elif line.strip().startswith(("✔", "⚠", "·", "✘", "이유:")):
            last = line.strip()
    return (step + ("\n" + last if last else "")).strip()[:300]


def login_info():
    """최근(15분 안) 당근이 연 로그인 주소 → 폰 앱이 '로그인 창 열기'로 보여 줌"""
    if not LOGIN_FILE:
        return None
    try:
        st = os.stat(LOGIN_FILE)
        if time.time() - st.st_mtime > 15 * 60:
            return None
        with open(LOGIN_FILE, encoding="utf-8", errors="replace") as f:
            lines = f.read().strip().splitlines()
        url = lines[0].strip()
        handed = len(lines) > 1 and lines[1].strip() == "dd"
    except (OSError, IndexError):
        return None
    if not re.match(r"^https?://", url) or len(url) > 4096:
        return None
    return {"url": url, "at": int(st.st_mtime), "handed": handed}


def deck_ready():
    return bool(DECK_DIR) and os.path.isfile(os.path.join(DECK_DIR, "CarrotMangaTranslator.exe"))


def deck_status():
    st, log = "", ""
    if LOGDIR:
        try:
            st = open(os.path.join(LOGDIR, "deck.status"), encoding="utf-8").read().strip()
        except OSError:
            pass
        try:
            log = open(os.path.join(LOGDIR, "deck.log"), encoding="utf-8", errors="replace").read()[-3000:]
        except OSError:
            pass
    return {"ok": True, "status": st or "none", "log": log, "ready": deck_ready()}


def start_deck():
    if not SCRIPT or not os.path.isfile(SCRIPT) or not LOGDIR:
        return False
    out = open(os.path.join(LOGDIR, "deck.log"), "w", encoding="utf-8")
    subprocess.Popen(["bash", SCRIPT, "deck"], cwd=os.path.expanduser("~"), stdin=subprocess.DEVNULL,
                     stdout=out, stderr=subprocess.STDOUT, start_new_session=True)
    return True


def installed():
    return bool(APP_EXE) and os.path.isfile(APP_EXE)


def launch_carrot():
    """carrot.sh 를 새로 실행 (설치가 안 돼 있으면 설치부터). 화면이 있으면 터미널 창으로 보여 줌."""
    with _state_lock:
        state = carrot_state()
        if state != "off":
            return False, state
        if not SCRIPT or not os.path.isfile(SCRIPT):
            return False, "no-script"
        env = dict(os.environ)
        env.pop("PYTHONSAFEPATH", None)
        # 폰 앱에서 켤 때는 터미널 창 없이 뒤에서 실행 (진행 단계는 앱에 표시, 기록은 ~/carrot/logs)
        if os.environ.get("CARROT_LAUNCH_TERMINAL") == "1" and shutil.which("konsole") and (env.get("DISPLAY") or env.get("WAYLAND_DISPLAY")):
            cmd = ["konsole", "-p", "tabtitle=당근망가번역기", "-e", "bash", SCRIPT]
        else:
            cmd = ["bash", SCRIPT]
        subprocess.Popen(cmd, env=env, cwd=os.path.expanduser("~"), stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        _last_launch[0] = time.time()
        return True, "preparing"


def game_app_pids():
    out = []
    for pid in os.listdir("/proc"):
        if not pid.isdigit() or int(pid) == os.getpid():
            continue
        try:
            with open("/proc/%s/cmdline" % pid, "rb") as f:
                line = f.read().replace(b"\0", b" ").decode("utf-8", "replace").lower()
        except OSError:
            continue
        if APP_EXE_MARK in line or any(m in line for m in INSTALL_EXE_MARKS):
            out.append(int(pid))
    return out


def stop_carrot():
    if SESSION == "game":
        # 게임 방식: 진짜 당근(-app.exe)만 끔. 실행기는 남아서 다시 켬 (carrot.sh stop 은 세션 전체를 꺼 버림)
        for sig in (signal.SIGTERM, signal.SIGKILL):
            for pid in game_app_pids():
                try:
                    os.kill(pid, sig)
                except OSError:
                    pass
            for _ in range(10):
                if not game_app_pids():
                    return True
                time.sleep(1)
        return not game_app_pids()
    if SCRIPT and os.path.isfile(SCRIPT):
        try:
            subprocess.run(["bash", SCRIPT, "stop"], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=60)
        except Exception:
            pass
    for _ in range(20):
        if not scan_processes()[0]:
            return True
        time.sleep(1)
    return False


# ---------------------------------------------------------------- 당근 설정 (settings.json)
# 당근은 settings.json 을 '공개 설정 + 암호화 보관함' 짝으로, 해시를 적은 settings.commit.json 과 함께 저장합니다.
# 여기서는 공개 설정의 아래 항목만 바꾸고 해시를 다시 계산합니다. (API 키 등 비밀 값은 건드리지 않음)
LANG_RE = re.compile(r"^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})?$")
SETTING_RULES = {
    "ui.locale": ("choice", ["ko", "ja", "en", "zh-Hans", "zh-Hant"]),
    "ui.checkUpdatesOnStartup": ("bool", None),
    "modelProvider": ("choice", ["gemma", "openai-codex", "claude-code", "openai-api"]),
    "translation.sourceLanguage": ("lang", True),
    "translation.targetLanguage": ("lang", False),
    "ocr.pipeline": ("choice", ["hayai", "hunyuan", "paddle-legacy"]),
    "ocr.device": ("choice", ["cpu", "gpu"]),
    "ocr.qualityMode": ("choice", ["economy", "full"]),
    "inpainting.model": ("choice", ["qwen-image-2.1", "flux-klein", "aot-inpainting", "lama-manga"]),
    "hardware.graphicsGpuPreference": ("choice", ["auto", "high-performance"]),
}
DEFAULTS = {
    "ui.locale": "ko", "ui.checkUpdatesOnStartup": True, "modelProvider": "gemma",
    "translation.sourceLanguage": "auto", "translation.targetLanguage": "ko",
    "ocr.pipeline": "hayai", "ocr.device": "cpu", "ocr.qualityMode": "economy",
    "inpainting.model": "qwen-image-2.1", "hardware.graphicsGpuPreference": "auto",
}


def check_setting(key, value):
    rule = SETTING_RULES.get(key)
    if not rule:
        return False
    kind, arg = rule
    if kind == "choice":
        return value in arg
    if kind == "bool":
        return isinstance(value, bool)
    if kind == "lang":
        return isinstance(value, str) and (bool(LANG_RE.match(value)) or (arg and value == "auto"))
    return False


def sha256_text(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def dump_json(obj):
    # 당근(JSON.stringify(x, null, 2) + "\n")과 같은 모양
    return json.dumps(obj, ensure_ascii=False, indent=2) + "\n"


def write_text(path, text):
    tmp = "%s.droiddeck-%d.tmp" % (path, os.getpid())
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def settings_files():
    """(공개 설정 파일 경로, 커밋 포인터 경로 또는 None, 포인터 dict 또는 None)"""
    if not DATA:
        return None, None, None
    commit = os.path.join(DATA, "settings.commit.json")
    if os.path.isfile(commit):
        pointer = json.load(open(commit, encoding="utf-8"))
        gen = str(pointer.get("generation", ""))
        if not re.fullmatch(r"[0-9a-fA-F-]{36}", gen):
            raise ValueError("settings.commit.json 의 generation 값이 이상합니다.")
        return os.path.join(DATA, ".settings-pairs", gen, "settings.json"), commit, pointer
    plain = os.path.join(DATA, "settings.json")
    return (plain if os.path.isfile(plain) else None), None, None


def read_settings():
    path, commit, pointer = settings_files()
    if not path:
        return None
    text = open(path, encoding="utf-8").read()
    if pointer and sha256_text(text) != str(pointer.get("publicSha256", "")).lower():
        raise ValueError("당근 설정 파일의 해시가 맞지 않습니다. (당근에서 설정을 한 번 저장하면 해결됩니다)")
    return json.loads(text)


def get_path(obj, key):
    cur = obj
    for part in key.split("."):
        if not isinstance(cur, dict) or part not in cur:
            return None
        cur = cur[part]
    return cur


def set_path(obj, key, value):
    parts = key.split(".")
    cur = obj
    for part in parts[:-1]:
        if not isinstance(cur.get(part), dict):
            cur[part] = {}
        cur = cur[part]
    cur[parts[-1]] = value


def read_pending():
    if PENDING and os.path.isfile(PENDING):
        try:
            data = json.load(open(PENDING, encoding="utf-8"))
            return {k: v for k, v in data.items() if check_setting(k, v)} if isinstance(data, dict) else {}
        except Exception:
            return {}
    return {}


def write_pending(changes):
    if not PENDING:
        raise ValueError("대기 파일 위치가 없습니다.")
    if changes:
        write_text(PENDING, dump_json(changes))
    elif os.path.isfile(PENDING):
        os.remove(PENDING)


# 폰 앱 우편함: DroidDeck이 백그라운드에서 일시 중지돼 도우미에 연결이 안 될 때,
# 앱이 폰 저장소 Download/CarrotMangaTranslator/carrot-app-settings.json 에 바꿀 설정을 적어 둠 → 여기서 가져감
def mailbox_path():
    return os.path.join(DECK_DIR, "carrot-app-settings.json") if DECK_DIR else ""


def log(msg):
    sys.stderr.write("[inbox] %s - %s\n" % (time.strftime("%H:%M:%S"), msg))


def start_restart():
    """당근 끄기 → 대기 설정 적용 → 다시 켜기 (뒤에서). 게임 방식이면 실행기가 다시 켬"""
    _last_launch[0] = time.time()   # 다시 켜는 동안 '준비 중'으로 보이게

    def work():
        if SESSION == "game":
            try:
                with open(os.path.join(DECK_DIR, ".carrot-restart"), "w") as f:
                    f.write(str(time.time()))
            except OSError as e:
                log("다시 켜기 표시 실패: %s" % e)
            stop_carrot()
            return
        stop_carrot()
        try:
            apply_pending()
        except Exception as e:
            log("설정 적용 실패: %s" % e)
        _last_launch[0] = 0.0
        launch_carrot()
    threading.Thread(target=work, daemon=True).start()


_restart_seen = [None]


def mailbox_watch():
    """앱이 우편함에 남긴 설정·'다시 켜기' 요청을 DroidDeck이 다시 깨어나면 바로 처리"""
    while True:
        time.sleep(2)
        try:
            p = mailbox_path()
            if not p or not os.path.isfile(p):
                continue
            with open(p, encoding="utf-8") as f:
                text = f.read().strip()
            box = json.loads(text) if text else {}
            if not isinstance(box, dict):
                continue
            req = box.get("restart")
            n = merge_mailbox()
            if req and req != _restart_seen[0]:
                _restart_seen[0] = req
                try:
                    with open(p, "w", encoding="utf-8") as f:
                        f.write(json.dumps({"changes": {}, "restartTaken": req, "at": int(time.time())}))
                except OSError:
                    pass
                if carrot_state() == "off":
                    apply_pending()
                    if SESSION != "game":
                        launch_carrot()
                else:
                    start_restart()
                log("앱 우편함: 다시 켜기 요청 처리")
            elif n and carrot_state() == "off":
                apply_pending()
        except Exception as e:
            log("우편함 확인 실패: %s" % e)


def merge_mailbox():
    """우편함의 설정 변경을 대기 목록으로 옮기고 우편함을 비움. 반환: 옮긴 개수"""
    p = mailbox_path()
    if not p or not os.path.isfile(p):
        return 0
    try:
        with open(p, encoding="utf-8") as f:
            text = f.read().strip()
        box = json.loads(text) if text else {}
    except (OSError, ValueError):
        return 0
    changes = box.get("changes") if isinstance(box, dict) else None
    if not isinstance(changes, dict) or not changes:
        return 0
    good = {k: v for k, v in changes.items() if check_setting(k, v)}
    pending = read_pending()
    pending.update(good)
    write_pending(pending)
    try:
        with open(p, "w", encoding="utf-8") as f:   # 앱이 만든 파일이라 지우지 않고 내용만 비움
            keep = {"changes": {}, "taken": box.get("id"), "at": int(time.time())}
            if box.get("restart"):
                keep["restart"] = box.get("restart")   # '다시 켜기' 요청은 우편함 감시가 처리
            f.write(json.dumps(keep))
    except OSError:
        pass
    return len(good)


def apply_pending():
    """미뤄 둔 설정을 당근 설정 파일에 적용. 당근이 꺼져 있을 때만 호출해야 함. 반환: 적용한 개수"""
    merge_mailbox()
    changes = read_pending()
    if not changes:
        return 0
    path, commit, pointer = settings_files()
    if not path:
        return 0          # 당근을 아직 한 번도 안 켰음 → 다음에
    obj = read_settings()
    for k, v in changes.items():
        set_path(obj, k, v)
    text = dump_json(obj)
    if pointer is not None:
        backup = path + ".droiddeck-backup"
        if not os.path.exists(backup):
            shutil.copyfile(path, backup)
        write_text(path, text)
        pointer["publicSha256"] = sha256_text(text)
        write_text(commit, dump_json(pointer))
    write_text(os.path.join(DATA, "settings.json"), text)   # 호환용 사본
    write_pending({})
    return len(changes)


def settings_json():
    try:
        obj = read_settings()
        error = None
    except Exception as e:
        obj, error = None, str(e)
    pending = read_pending()
    values = {}
    for key in SETTING_RULES:
        v = get_path(obj, key) if obj else None
        values[key] = v if v is not None else DEFAULTS.get(key)
    values.update(pending)
    hw = (obj or {}).get("runtimeHardware") or {}
    return {"ok": True, "values": values, "pending": sorted(pending), "found": obj is not None,
            "error": error, "carrot": carrot_state(),
            "hardware": {k: hw.get(k) for k in ("gpuVendor", "gpuName", "gpuMemoryMb", "unifiedMemoryMb")}}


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
            try:
                if merge_mailbox() and carrot_state() == "off":
                    apply_pending()
            except Exception as e:
                self.log_message("우편함 설정 처리 실패: %s", e)
            return self.send_json(200, {"ok": True, "app": "carrot-droiddeck-inbox", "version": VERSION, "inbox": INBOX_WIN,
                                        "carrot": carrot_state(), "installed": installed(), "progress": progress_text(), "deck": deck_ready(),
                                        "canLaunch": bool(SCRIPT) and os.path.isfile(SCRIPT), "session": SESSION,
                                        "login": login_info()})
        if url.path == "/settings":
            return self.send_json(200, settings_json())
        if url.path == "/deck":
            return self.send_json(200, deck_status())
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

    def read_body_json(self, limit=64 * 1024):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length <= 0 or length > limit:
            raise ValueError("body")
        data = json.loads(self.rfile.read(length).decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError("body")
        return data

    def post_settings(self):
        try:
            changes = self.read_body_json()
        except Exception:
            return self.send_json(400, {"ok": False, "error": "잘못된 요청"})
        bad = [k for k, v in changes.items() if not check_setting(k, v)]
        if bad:
            return self.send_json(400, {"ok": False, "error": "바꿀 수 없는 값: " + ", ".join(bad)})
        pending = read_pending()
        pending.update(changes)
        write_pending(pending)
        applied = 0
        note = "당근을 다시 켜면 적용됩니다."
        if carrot_state() == "off":
            try:
                applied = apply_pending()
                note = "적용했습니다." if applied else "당근을 처음 켤 때 적용됩니다."
            except Exception as e:
                note = "지금은 적용하지 못했습니다(%s). 당근을 켤 때 다시 시도합니다." % e
        self.log_message("당근 설정 변경 %s (바로 적용 %d)", changes, applied)
        res = settings_json()
        res["note"] = note
        return self.send_json(200, res)

    def do_POST(self):
        url = urlparse(self.path)
        if url.path == "/config":
            return self.post_config(parse_qs(url.query))
        if url.path == "/settings":
            return self.post_settings()
        if url.path == "/deck":
            if not start_deck():
                return self.send_json(503, {"ok": False, "error": "carrot.sh 를 찾지 못했습니다."})
            self.log_message("DroidDeck 게임용 사본 준비 시작")
            return self.send_json(200, {"ok": True, "status": "running"})
        if url.path == "/launch" and SESSION == "game":
            # 게임 방식에서는 DroidDeck이 실행기를 켜야 함 (앱이 DroidDeck 게임 링크를 엶)
            return self.send_json(200, {"ok": True, "started": False, "carrot": carrot_state(), "session": SESSION, "installed": installed()})
        if url.path == "/launch":
            started, state = launch_carrot()
            if state == "no-script":
                return self.send_json(503, {"ok": False, "error": "carrot.sh 를 찾지 못했습니다. 설치 명령을 다시 실행하세요."})
            self.log_message("당근 켜기 요청 → %s", "실행" if started else state)
            return self.send_json(200, {"ok": True, "started": started, "carrot": state, "installed": installed()})
        if url.path == "/restart":
            start_restart()
            self.log_message("당근 다시 켜기 요청 (%s)", SESSION)
            return self.send_json(200, {"ok": True, "carrot": "preparing", "session": SESSION})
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
    if "--apply-pending" in sys.argv:
        # carrot.sh 가 당근을 켜기 직전에 호출: 미뤄 둔 설정 적용
        try:
            n = apply_pending()
            print("당근 설정 %d개 적용" % n if n else "적용할 설정 없음")
        except Exception as e:
            print("설정 적용 실패: %s" % e)
            sys.exit(1)
        return
    os.makedirs(INBOX, exist_ok=True)
    httpd = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    threading.Thread(target=mailbox_watch, daemon=True).start()
    sys.stderr.write("[inbox] 받은편지함 수신기 시작: 127.0.0.1:%d → %s (%s)\n" % (PORT, INBOX_WIN, INBOX))
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
