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

VERSION = 23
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



# ---------------------------------------------------------------- 폰에서 번역 시작 · 완성본 받기
# 실행기가 당근을 --remote-debugging-port=<무작위> 로 켜고 그 번호를 ~/carrot/cdp-port.txt 에 적음.
# 도우미가 그 통로(크롬 개발자 프로토콜)로 당근 화면 안의 window.mangaApi 를 불러
#   가져오기(previewDroppedImport → createImport, 결과물 자동 저장 켬) → 번역 흐름(startPageWorkflow) 을 시작.
# 완성본: 당근이 data/results/<작품>/<화>/ 에 자동 저장 → 폰 Download/CarrotMangaTranslator/완성/<화>/ 로 복사(갤러리에 보임).
import base64 as _b64
import socket as _socket
import struct as _struct
import urllib.request as _urlreq

CDP_PORT_FILE = os.path.expanduser("~/carrot/cdp-port.txt")
REMOTE_WORK = "폰에서 보낸 원고"
remote_jobs = {}          # id -> {"id","title","state","done","total","error","at"}
remote_lock = threading.Lock()


_CDP_ARG_RE = re.compile(rb"--remote-debugging-port=(\d{4,5})")


def cdp_port_from_proc():
    """켜져 있는 당근 명령줄에서 조종 통로 번호 찾기 (번호 파일이 없거나 옛것일 때)"""
    for pid in os.listdir("/proc"):
        if not pid.isdigit():
            continue
        try:
            with open("/proc/%s/cmdline" % pid, "rb") as f:
                line = f.read()
        except OSError:
            continue
        m = _CDP_ARG_RE.search(line)
        low = line.lower().decode("utf-8", "replace")
        # 당근 본체만 (DroidDeck 안의 Steam 등 다른 프로그램도 같은 통로를 열어 둠 → 절대 건드리지 않음)
        is_carrot = APP_EXE_MARK in low or any(mk in low for mk in INSTALL_EXE_MARKS)
        if m and is_carrot and b"--type=" not in line:
            port = int(m.group(1))
            if 1024 < port < 65536:
                return port
    return None


def cdp_port_candidates():
    out = []
    try:
        with open(CDP_PORT_FILE, encoding="utf-8") as f:
            port = int(f.read().strip())
        if 1024 < port < 65536:
            out.append(port)
    except (OSError, ValueError):
        pass
    p2 = cdp_port_from_proc()
    if p2 and p2 not in out:
        out.insert(0, p2)   # 지금 켜진 당근의 명령줄이 가장 정확
    return out


def cdp_port():
    c = cdp_port_candidates()
    return c[0] if c else None


def _cdp_targets(port, timeout=5):
    with _urlreq.build_opener(_urlreq.ProxyHandler({})).open("http://127.0.0.1:%d/json/list" % port, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8"))


_why_cache = [0.0, ""]


def remote_why_cached():
    if time.time() - _why_cache[0] > 5:
        try:
            _why_cache[1] = remote_why()
        except Exception as e:
            _why_cache[1] = "확인 실패: %s" % e
        _why_cache[0] = time.time()
    return _why_cache[1]


def remote_why():
    """폰 번역 통로가 안 될 때 이유 (앱 화면에 작게 표시)"""
    if carrot_state() != "running":
        return "당근 꺼짐"
    has_file = os.path.isfile(CDP_PORT_FILE)
    proc = cdp_port_from_proc()
    if not has_file and not proc:
        return "통로 번호 없음 (당근이 실행기 없이 켜짐, 또는 옛 실행기)"
    err = None
    for port in cdp_port_candidates():
        try:
            _cdp_targets(port, timeout=2)
            err = None
            break
        except Exception as e:
            err = "통로 %s 응답 없음: %s" % (port, str(e)[:80])
    if err:
        return err
    try:
        cdp_main_target()
        return "ok"
    except CarrotNotReady as e:
        return "당근 화면이 뜨는 중 " + str(e).replace("당근 화면이 아직 뜨는 중이에요", "").strip()
    except Exception as e:
        return "확인 실패: %s" % str(e)[:80]


class _WS:
    """아주 작은 웹소켓 클라이언트 (표준 라이브러리만)"""

    def __init__(self, url, timeout=30):
        u = urlparse(url)
        self.sock = _socket.create_connection((u.hostname, u.port), timeout=timeout)
        key = _b64.b64encode(os.urandom(16)).decode()
        req = ("GET %s HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
               "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n") % (u.path or "/", u.hostname, u.port, key)
        self.sock.sendall(req.encode())
        head = b""
        while b"\r\n\r\n" not in head:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise OSError("웹소켓 연결이 끊김")
            head += chunk
        if b" 101 " not in head.split(b"\r\n", 1)[0]:
            raise OSError("웹소켓 거절: " + head.split(b"\r\n", 1)[0].decode(errors="replace"))
        self.buf = head.split(b"\r\n\r\n", 1)[1]

    def send(self, text):
        data = text.encode("utf-8")
        mask = os.urandom(4)
        n = len(data)
        if n < 126:
            hdr = _struct.pack("!BB", 0x81, 0x80 | n)
        elif n < 65536:
            hdr = _struct.pack("!BBH", 0x81, 0x80 | 126, n)
        else:
            hdr = _struct.pack("!BBQ", 0x81, 0x80 | 127, n)
        self.sock.sendall(hdr + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def _read(self, n):
        while len(self.buf) < n:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise OSError("웹소켓 연결이 끊김")
            self.buf += chunk
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def recv(self):
        parts = []
        while True:
            b1, b2 = self._read(2)
            n = b2 & 0x7F
            if n == 126:
                n = _struct.unpack("!H", self._read(2))[0]
            elif n == 127:
                n = _struct.unpack("!Q", self._read(8))[0]
            payload = self._read(n)
            op = b1 & 0x0F
            if op == 8:
                raise OSError("웹소켓 닫힘")
            if op in (9, 10):
                continue
            parts.append(payload)
            if b1 & 0x80:
                return b"".join(parts).decode("utf-8", errors="replace")

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


class CarrotNotReady(RuntimeError):
    """당근 화면이 아직 뜨는 중 (실패로 치지 않고 기다림)"""


_main_target = [None]   # 지난번에 찾은 당근 메인 화면 (id)


def _ws_eval(target, expression, timeout):
    ws = _WS(target["webSocketDebuggerUrl"], timeout=timeout)
    try:
        ws.send(json.dumps({"id": 1, "method": "Runtime.evaluate", "params": {
            "expression": expression, "awaitPromise": True, "returnByValue": True, "userGesture": True}}))
        while True:
            msg = json.loads(ws.recv())
            if msg.get("id") == 1:
                break
    finally:
        ws.close()
    return msg.get("result", {})


def cdp_main_target():
    """window.mangaApi 가 있는 당근 메인 화면 찾기. 없으면 CarrotNotReady"""
    ports = cdp_port_candidates()
    if not ports:
        raise RuntimeError("당근이 폰 조종 모드로 켜져 있지 않아요. DroidDeck에서 당근을 끄고 앱의 '당근 열기'로 다시 켜 주세요.")
    targets, last = None, None
    for port in ports:
        try:
            targets = _cdp_targets(port)
            break
        except Exception as e:
            last = e
    if targets is None:
        raise CarrotNotReady("당근 조종 통로가 아직 대답하지 않아요: %s" % last)
    pages = [t for t in targets if t.get("webSocketDebuggerUrl") and t.get("type") in ("page", "webview", "other", "app")]
    # 지난번 화면 → index.html 화면 → page → 나머지 순서로 확인
    pages.sort(key=lambda t: (t.get("id") != _main_target[0], "index.html" not in t.get("url", ""), t.get("type") != "page"))
    notes = []
    for t in pages:
        name = "%s:%s" % (t.get("type"), (t.get("url") or "")[-28:])
        try:
            r = _ws_eval(t, "[typeof window.mangaApi, window.mangaApi ? typeof window.mangaApi.startPageWorkflow : '-', document.readyState].join('/')", 5)
            if "exceptionDetails" in r:
                notes.append(name + "=오류")
                continue
            v = str(r.get("result", {}).get("value"))
            if v.startswith("object/function"):
                _main_target[0] = t.get("id")
                return t
            notes.append(name + "=" + v)
        except Exception as e:
            notes.append(name + "=" + type(e).__name__ + ":" + str(e)[:60])
    raise CarrotNotReady("당근 화면이 아직 뜨는 중이에요 [창 %d개/%d] %s" % (len(pages), len(targets), "; ".join(notes)[:300]))


def cdp_eval(expression, timeout=60):
    """당근 화면(렌더러)에서 자바스크립트 실행 → 값"""
    res = _ws_eval(cdp_main_target(), expression, timeout)
    if "exceptionDetails" in res:
        d = res["exceptionDetails"]
        ex = d.get("exception", {})
        msg = ex.get("description") or d.get("text") or "자바스크립트 오류"
        raise RuntimeError(msg.split("\n")[0][:300])
    return res.get("result", {}).get("value")


# 당근 화면 안에서 돌아가는 부분. 시작만 하고 바로 돌아옴(진행은 window.__carrotPhone 에 기록)
REMOTE_JS = r"""
(async (jobId, folder, title, workTitle, fast, resume, codexErase) => {
  const api = window.mangaApi;
  if (!api) throw new Error('당근 화면이 아직 준비되지 않았어요');
  const all = window.__carrotPhone = window.__carrotPhone || {};
  const st = all[jobId] = { state: 'queued', done: 0, total: 0, error: null, chapterIds: [], workId: null, doneBase: 0, cur: [] };
  const fail = (e) => { st.state = 'failed'; st.error = String((e && e.message) || e).slice(0, 400); };
  // 여러 번 보내도 하나씩 차례로 (당근은 번역 흐름을 한 번에 하나만 돌림)
  window.__carrotPhoneQueue = (window.__carrotPhoneQueue || Promise.resolve()).then(async () => {
    try {
      let made;
      if (resume && resume.chapterIds && resume.chapterIds.length) {
        // 이어서: 전에 가져온 화를 그대로 다시 열기 (새로 가져오지 않음)
        made = { workId: resume.workId || undefined, chapterIds: resume.chapterIds };
      } else {
      st.state = 'import';
      const pv = await api.previewDroppedImport([folder]);
      if (!pv || pv.status !== 'ready') throw new Error('원고를 가져오지 못했어요: ' + (pv && pv.reason));
      const p = pv.preview;
      const lib = await api.getLibrary();
      const work = (lib.works || []).find((w) => w.title === workTitle);
      const target = work ? { mode: 'existing', workId: work.id } : { mode: 'new', title: workTitle };
      made = await api.createImport({
        previewId: p.previewId, target,
        selections: p.chapters.map((c) => ({ draftId: c.draftId, title: p.chapters.length === 1 ? title : c.title, enabled: true })),
        linkedWorkspace: { enabled: true, outputFormat: 'jpeg', jpegQuality: 92, webpQuality: 90 },
      });
      }
      st.chapterIds = made.chapterIds;
      st.workId = made.workId || null;
      const opened = [];
      for (const id of made.chapterIds) {
        const ch = await api.openChapter(id, made.workId);
        if (ch.pageOrder.length) opened.push({ chapterId: id, pageOrder: ch.pageOrder.slice(), pages: ch.pages || [] });
      }
      st.total = opened.reduce((n, s) => n + s.pageOrder.length, 0);
      if (!st.total) throw new Error(resume ? '이어서 할 원고를 당근에서 못 찾았어요. 다시 보내 주세요.' : '가져온 페이지가 없어요');
      const settings = await api.getSettings();
      const ui = (settings && settings.ui) || {};
      let plan = ui.pageWorkflowDefault;
      if (!plan) {
        const stages = ['ocr', 'translate'];
        if (ui.blockModeDefault !== 'keep') stages.unshift('detect');
        if (ui.autoFontMatchingDefault || ui.aiFontSizeMatchingDefault !== false) stages.push('typography');
        if (ui.eraseOriginalWorkflowDefault ?? true) stages.push('erase');
        if (ui.bubbleLayoutWorkflowDefault || ui.naturalTextLayoutDefault) stages.push('layout');
        stages.push('review');
        plan = { version: 1, stages, overwrite: [], rules: {},
          cumulative: ui.translationWorkflowDefault !== 'standard',
          cumulativeDetail: ui.cumulativeContextDetailDefault ?? 'detailed',
          autoFont: ui.autoFontMatchingDefault ?? false, autoSize: ui.aiFontSizeMatchingDefault ?? true,
          bubbleLayout: ui.bubbleLayoutWorkflowDefault ?? false, naturalLayout: ui.naturalTextLayoutDefault ?? false,
          erasureEngine: ui.codexErasureDefault ? 'codex' : 'local' };
      }
      const o = (settings && settings.ocr) || {};
      const inp = (settings && settings.inpainting) || {};
      const eraser0 = inp.model || 'qwen-image-2.1';
      if (fast) {
        // 폰 메모리 아끼기 (한 번만 바꾸면 계속 유지)
        //  - 글자 지우기: Qwen Image(모델 약 18GB)·Flux(수 GB) → LaMa 절약(만화 전용, 약 0.2GB)
        //  - 글자 읽기: Hunyuan 큰 버전 → q4 (약 0.7GB 덜 씀)
        const ns = JSON.parse(JSON.stringify(settings));
        const changed = [];
        if (eraser0 === 'qwen-image-2.1' || eraser0 === 'flux-klein') {
          ns.inpainting = Object.assign({}, inp, { model: 'lama-manga' });
          changed.push('글자 지우기 ' + eraser0 + '→lama-manga');
        }
        if (o.pipeline === 'hunyuan' && !(o.hunyuan && o.hunyuan.model === 'q4')) {
          ns.ocr.hunyuan = Object.assign({ device: 'auto' }, o.hunyuan || {}, { model: 'q4' });
          changed.push('글자 읽기 Hunyuan→q4');
        }
        if (changed.length) {
          try { await api.saveSettings(ns); st.saved = '메모리 절약으로 바꿈: ' + changed.join(', '); }
          catch (e) { st.saved = '설정 바꾸기 실패: ' + String((e && e.message) || e).slice(0, 120); }
        }
      }
      const eraser = (st.saved && st.saved.includes('lama-manga')) ? 'lama-manga' : eraser0;
      st.cfg = '번역 ' + (settings.modelProvider || 'gemma') + ' / 글자 읽기 ' + (o.pipeline || 'paddle-legacy')
        + (o.pipeline === 'hunyuan' ? ' (' + ((o.hunyuan && o.hunyuan.model) || 'auto') + (st.saved && st.saved.includes('q4') ? '→q4' : '') + ')' : '')
        + ' / 지우기 모델 ' + eraser;
      if (fast) {
        // 폰 빠른 모드: 검수·배치 다듬기 같은 추가 단계 빼고, 앞뒤 문맥은 핵심만
        plan = Object.assign({}, plan, {
          stages: plan.stages.filter((s) => s !== 'review' && s !== 'layout'),
          cumulativeDetail: 'essential',
        });
      }
      if (codexErase && plan.stages.includes('erase') && plan.erasureEngine !== 'codex') {
        // 원래 글자 지우기를 Codex(ChatGPT)에 맡기기: 폰 메모리를 안 쓰고, 그림 위 글자도 다시 그려 줌
        try {
          const acc = await Promise.race([api.getCodexAccount(), new Promise((r) => setTimeout(() => r(null), 30000))]);
          if (acc && acc.authenticated) plan = Object.assign({}, plan, { erasureEngine: 'codex' });
          else st.saved = (st.saved ? st.saved + ' / ' : '') + 'Codex 로그인 안 됨 → 폰에서 지움';
        } catch (e) { st.saved = (st.saved ? st.saved + ' / ' : '') + 'Codex 확인 실패 → 폰에서 지움'; }
      }
      st.cfg += ' / 지우기 ' + (plan.erasureEngine || 'local') + ' / 단계 ' + plan.stages.join(',');
      // 이미 끝난 쪽은 건너뜀 (튕긴 뒤 이어서 할 때)
      const finished = (pg) => {
        const steps = (pg && pg.pageWorkflow && pg.pageWorkflow.steps) || {};
        return plan.stages.every((s) => steps[s] && (steps[s].status === 'completed' || steps[s].status === 'empty'));
      };
      const selection = [];
      for (const o of opened) {
        const byId = new Map(o.pages.map((pg) => [pg.id, pg]));
        const left = o.pageOrder.filter((id) => !finished(byId.get(id)));
        st.doneBase += o.pageOrder.length - left.length;
        if (left.length) selection.push({ chapterId: o.chapterId, pageIds: left });
      }
      st.state = 'translate';
      // 폰은 느리고 메모리가 적어서 한 쪽씩 (끝난 쪽은 바로 남음)
      const CHUNK = 1;   // 한 쪽씩: 다 된 쪽이 바로 갤러리로, 튕겨도 덜 날아감
      const issues = [];
      let bad = 0;
      for (const sel of selection) {
        for (let i = 0; i < sel.pageIds.length; i += CHUNK) {
          const ids = sel.pageIds.slice(i, i + CHUNK);
          st.cur = ids;
          const r = await api.startPageWorkflow({ plan, selection: [{ chapterId: sel.chapterId, pageIds: ids }] });
          if (r.status !== 'completed') bad++;
          if (r.issues && r.issues.length) issues.push(...r.issues.map((x) => x.message));
          if (r.status === 'cancelled') { st.state = 'cancelled'; st.cur = []; return; }
          st.doneBase += ids.length;
          st.cur = [];
        }
      }
      st.state = bad ? 'partial' : 'done';
      if (issues.length) st.error = issues.slice(0, 3).join(' / ').slice(0, 400);
    } catch (e) { fail(e); }
  });
  return true;
})(%s)
"""

PROGRESS_JS = r"""
(async (ids) => {
  const all = window.__carrotPhone || {};
  let pages = [];
  try { const a = await window.mangaApi.getAppActivities(); pages = (a && a.pages) || []; } catch (e) {}
  const out = {};
  for (const id of ids) {
    const st = all[id];
    if (!st) { out[id] = null; continue; }
    const cur = pages.filter((p) => (st.cur || []).includes(p.pageId));
    const done = (st.doneBase || 0) + cur.filter((p) => p.phase === 'completed').length;
    const working = cur.filter((p) => p.phase === 'processing').length;
    out[id] = { state: st.state, total: st.total, done: st.state === 'done' ? st.total : Math.min(done, st.total), working, error: st.error, cfg: st.cfg || '', saved: st.saved || '', chapterIds: st.chapterIds || [], workId: st.workId || null };
  }
  return out;
})(%s)
"""


CARROT_IMAGE_EXT = (".png", ".jpg", ".jpeg", ".webp")   # 당근이 폴더에서 가져가는 그림 (그 밖의 파일은 무시됨)
CARROT_FILE_EXT = (".zip", ".cbz", ".rar", ".cbr", ".pdf")  # 당근이 파일 하나로 가져가는 것 (하나씩 따로)


def job_sources(folder_win):
    """당근에 넘길 것: 그림이 있으면 폴더 하나, 없으면 ZIP·PDF 등 파일 하나하나"""
    if not folder_win[:2].upper() == "Z:":
        return [folder_win]
    unix = folder_win[2:].replace("\\", "/")
    if not os.path.isdir(unix):
        if os.path.isfile(unix):
            return [folder_win]
        raise RuntimeError("원고 폴더를 찾지 못했어요: %s" % unix)
    names = sorted(n for n in os.listdir(unix) if not n.startswith("."))
    if any(n.lower().endswith(CARROT_IMAGE_EXT) for n in names):
        return [folder_win]
    files = [folder_win.rstrip("\\") + "\\" + n for n in names if n.lower().endswith(CARROT_FILE_EXT)]
    if files:
        return files
    if not names:
        raise RuntimeError("원고 폴더가 비어 보여요 (DroidDeck이 폰 파일을 못 보는 중일 수 있어요): %s" % unix)
    raise RuntimeError("당근이 읽을 수 있는 그림(jpg·png·webp)이나 ZIP·PDF가 없어요. 폴더 안: %s" % ", ".join(names[:6]))


def remote_start(folder_win, title, fast=True, codex=False):
    sources = job_sources(folder_win)
    first = None
    for i, src in enumerate(sources):
        t = title if len(sources) == 1 else "%s - %d" % (title, i + 1)
        jid = _remote_start_one(src, t, fast, codex)
        first = first or jid
    return first


def _remote_start_one(folder_win, title, fast=True, codex=False):
    with remote_lock:   # 같은 것이 이미 진행 중이면 또 시작하지 않음
        for j in remote_jobs.values():
            if j.get("folder") == folder_win and j["state"] in ("queued", "import", "translate"):
                return j["id"]
    job_id = "j%d%03d" % (int(time.time() * 1000), int.from_bytes(os.urandom(2), "big") % 1000)
    args = json.dumps([job_id, folder_win, title, REMOTE_WORK, bool(fast), None, bool(codex)], ensure_ascii=False)[1:-1]
    cdp_eval(REMOTE_JS % args, timeout=30)
    with remote_lock:
        remote_jobs[job_id] = {"id": job_id, "title": title, "folder": folder_win, "fast": bool(fast), "codex": bool(codex), "state": "queued", "done": 0, "total": 0, "error": None, "at": time.time()}
    save_jobs_state()
    log("폰에서 번역 시작: %s" % title)
    return job_id


STOPPED_MSG = "당근이 꺼져서 멈췄어요. 당근을 다시 켜면 끝난 쪽은 건너뛰고 이어서 해요."


def remote_resume(job_id):
    """튕겨서 멈춘 번역 이어서 하기 (같은 번호 그대로, 끝난 쪽은 건너뜀)"""
    with remote_lock:
        j = remote_jobs.get(job_id)
        if not j:
            raise ValueError("이어서 할 번역을 못 찾았어요. 다시 보내 주세요.")
        if j["state"] in ("queued", "import", "translate"):
            return job_id
        j = dict(j)
    resume = {"workId": j.get("workId"), "chapterIds": j.get("chapterIds") or []}
    if not resume["chapterIds"]:
        resume = None   # 가져오기 전에 멈춤 → 처음부터 가져오기
    args = json.dumps([job_id, j.get("folder", ""), j["title"], REMOTE_WORK, j.get("fast", True) is not False, resume, bool(j.get("codex"))], ensure_ascii=False)[1:-1]
    cdp_eval(REMOTE_JS % args, timeout=30)
    with remote_lock:
        rj = remote_jobs[job_id]
        rj.update({"state": "queued", "error": None, "working": 0, "at_resume": time.time(),
                   "resume_tries": rj.get("resume_tries", 0) + 1})
    save_jobs_state()
    log("멈춘 번역 이어서: %s (%s/%s쪽 끝남)" % (j["title"], j.get("done"), j.get("total")))
    return job_id


def jobs_state_path():
    return os.path.join(DECK_DIR, ".carrot-jobs-state.json") if DECK_DIR else ""


_jobs_state_last = None


def save_jobs_state():
    """번역 기록을 폰 저장소에 (DroidDeck이 꺼져도 남아서 다시 켜면 이어서 함)"""
    global _jobs_state_last
    p = jobs_state_path()
    if not p:
        return
    with remote_lock:
        jobs = sorted(remote_jobs.values(), key=lambda j: -j["at"])[:20]
        text = json.dumps({"jobs": jobs}, ensure_ascii=False)
    if text == _jobs_state_last:
        return
    try:
        with open(p + ".tmp", "w", encoding="utf-8") as f:
            f.write(text)
        os.replace(p + ".tmp", p)
        _jobs_state_last = text
    except Exception:
        pass


def load_jobs_state():
    """도우미가 새로 켜짐 = 당근도 새로 켜짐 → 하던 번역은 '멈춤'으로 (이어서 할 수 있게)"""
    p = jobs_state_path()
    try:
        with open(p, encoding="utf-8") as f:
            jobs = json.load(f).get("jobs") or []
    except Exception:
        return
    with remote_lock:
        for j in jobs:
            if not isinstance(j, dict) or not j.get("id") or time.time() - float(j.get("at", 0)) > 3 * 86400:
                continue
            if j.get("state") in ("queued", "import", "translate", "stopped"):
                j["state"], j["error"], j["working"] = "stopped", STOPPED_MSG, 0
            remote_jobs.setdefault(j["id"], j)
            jobs_done_ids.add(j["id"])


def auto_resume():
    """당근이 다시 켜지고 폰 조종이 되면, 멈춘 번역을 오래된 것부터 하나씩 이어서"""
    with remote_lock:
        if any(j["state"] in ("queued", "import", "translate") for j in remote_jobs.values()):
            return
        cand = sorted((j for j in remote_jobs.values() if j["state"] == "stopped" and j.get("resume_tries", 0) < 3),
                      key=lambda j: j["at"])
    if not cand or remote_why_cached() != "ok":
        return
    try:
        remote_resume(cand[0]["id"])
    except CarrotNotReady:
        pass
    except Exception as e:
        with remote_lock:
            j = remote_jobs.get(cand[0]["id"])
            if j:
                j["resume_tries"] = j.get("resume_tries", 0) + 1
                j["error"] = "이어서 하기 실패: %s" % str(e)[:200]


def remote_refresh():
    with remote_lock:
        live = [j for j in remote_jobs.values() if j["state"] in ("queued", "import", "translate")]
    if not live:
        return
    try:
        res = cdp_eval(PROGRESS_JS % json.dumps([j["id"] for j in live]), timeout=15) or {}
    except Exception:
        if carrot_state() != "running":     # 당근이 꺼짐
            with remote_lock:
                for j in live:
                    j["state"], j["error"], j["working"] = "stopped", STOPPED_MSG, 0
            save_jobs_state()
        return
    with remote_lock:
        for j in live:
            r = res.get(j["id"])
            if r is None:          # 당근이 다시 켜져서 기록이 사라짐 → 이어서 할 수 있게
                j["state"], j["error"], j["working"] = "stopped", STOPPED_MSG, 0
            else:
                j.update({k: r.get(k) for k in ("state", "done", "total", "error", "working", "cfg", "saved")})
                if r.get("chapterIds"):
                    j["chapterIds"], j["workId"] = r.get("chapterIds"), r.get("workId")
                if j["state"] == "translate":
                    if not j.get("page_started") or j.get("done") != j.get("_done_seen"):
                        if j.get("page_started") and (j.get("done") or 0) > (j.get("_done_seen") or 0):
                            per = (time.time() - j["page_started"]) / ((j.get("done") or 0) - (j.get("_done_seen") or 0))
                            j["avg_secs"] = int(per if not j.get("avg_secs") else (j["avg_secs"] * 0.6 + per * 0.4))
                        j["page_started"], j["_done_seen"] = time.time(), j.get("done")
                    j["step"] = carrot_step(j["title"])
                    j["page_secs"] = int(time.time() - j["page_started"])
    save_jobs_state()


_PROGRESS_RE = None


def carrot_step(title):
    """당근 기록에서 이 원고의 지금 단계 (예: '블록 검출 · p002.webp')"""
    global _PROGRESS_RE
    import re
    if _PROGRESS_RE is None:
        _PROGRESS_RE = re.compile(r'"progressText":"([^"]*)"')
    logs = os.path.join(DATA, "logs") if DATA else ""
    try:
        files = [os.path.join(logs, n) for n in os.listdir(logs)]
        files = [f for f in files if os.path.isfile(f)]
        if not files:
            return ""
        newest = max(files, key=os.path.getmtime)
        with open(newest, "rb") as f:
            f.seek(max(0, os.path.getsize(newest) - 40000))
            text = f.read().decode("utf-8", "replace")
    except Exception:
        return ""
    found = [m.group(1) for m in _PROGRESS_RE.finditer(text) if m.group(1).startswith(title)]
    if not found:
        return ""
    step = found[-1][len(title):].lstrip(" ·")
    return step[:60]


def remote_status():
    with remote_lock:
        jobs = sorted(remote_jobs.values(), key=lambda j: -j["at"])[:10]
        return [dict(j) for j in jobs]


# 완성본 → 폰 갤러리
RESULT_EXT = (".jpg", ".jpeg", ".png", ".webp")
results_seen = {}


def results_root():
    return os.path.join(DATA, "results") if DATA else ""


def mirror_results():
    root = results_root()
    if not DECK_DIR or not root or not os.path.isdir(root):
        return 0
    out_root = os.path.join(DECK_DIR, "완성")
    copied = 0
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if not d.startswith(".")]
        imgs = [f for f in filenames if f.lower().endswith(RESULT_EXT) and not f.startswith(".")]
        if not imgs:
            continue
        rel = os.path.relpath(dirpath, root).split(os.sep)
        # 갤러리 앨범 이름 = 마지막 폴더 이름 → "<화> (작품)" 로 한 단계에
        album = clean_name(rel[-1] + (" (" + rel[0] + ")" if len(rel) > 1 else ""), "완성본")
        dst_dir = os.path.join(out_root, album)
        for f in imgs:
            src = os.path.join(dirpath, f)
            try:
                st = os.stat(src)
            except OSError:
                continue
            sig = (st.st_size, int(st.st_mtime))
            if results_seen.get(src) == sig:
                continue
            if time.time() - st.st_mtime < 3:      # 아직 쓰는 중일 수 있음
                continue
            dst = os.path.join(dst_dir, f)
            try:
                os.makedirs(dst_dir, exist_ok=True)
                tmp = os.path.join(dst_dir, "." + f + ".tmp")
                shutil.copyfile(src, tmp)
                os.replace(tmp, dst)
                results_seen[src] = sig
                copied += 1
            except OSError as e:
                log("완성본 복사 실패 %s: %s" % (f, e))
    if copied:
        log("완성본 %d장을 폰 갤러리 폴더로 보냄" % copied)
        try:
            rp = os.path.join(DECK_DIR, "carrot-app-results.txt")
            if os.path.exists(rp):
                with open(rp, "w", encoding="utf-8") as f:
                    f.write("%d %d\n" % (int(time.time()), copied))
        except Exception:
            pass
    return copied


def _meminfo():
    m = {}
    try:
        with open("/proc/meminfo") as f:
            for line in f:
                k, v = line.split(":", 1)
                m[k] = int(v.split()[0]) // 1024
    except Exception:
        pass
    return m


def _carrot_rss_mb():
    total = 0
    for pid in game_app_pids():
        try:
            with open("/proc/%d/status" % pid) as f:
                for line in f:
                    if line.startswith("VmRSS:"):
                        total += int(line.split()[1]) // 1024
        except Exception:
            pass
    return total


def _top_procs(n=6):
    """메모리를 많이 쓰는 프로그램 (리눅스·윈도우 쪽 전부)"""
    out = []
    for d in os.listdir("/proc"):
        if not d.isdigit():
            continue
        try:
            with open("/proc/%s/status" % d) as f:
                rss = 0
                for line in f:
                    if line.startswith("VmRSS:"):
                        rss = int(line.split()[1]) // 1024
            if rss < 50:
                continue
            with open("/proc/%s/cmdline" % d, "rb") as f:
                cmd = f.read().split(b"\0")
            name = cmd[0].decode("utf-8", "replace").replace("\\", "/").split(" --")[0].rsplit("/", 1)[-1] or "?"
            typ = next((c.decode("utf-8", "replace")[7:] for c in cmd if c.startswith(b"--type=")), "")
            out.append((rss, name[:40] + (" [" + typ[:20] + "]" if typ else "")))
        except Exception:
            pass
    out.sort(reverse=True)
    return out[:n]


LAYOUT_PATCH = {"state": "확인 전"}


def patch_layout_memory():
    """말풍선 찾기 모델(KoharuLayout) 메모리 옵션만 바꾸기 — 같은 모델이라 결과(품질)는 똑같음.
    당근은 CPU에서 이 모델의 계산 메모리를 계속 붙잡아 두는 설정(메모리 풀·미리 할당)으로 돌려서
    폰에서는 3.5GB까지 커짐 → 쓰고 나면 돌려주게 바꿈. app.asar 안 같은 길이로만 바꿔서 파일 구조는 그대로.
    원래 내용은 .carrot-asar-patch.json 에 남겨 되돌릴 수 있게 함."""
    import mmap
    import re
    if not DECK_DIR:
        LAYOUT_PATCH["state"] = "당근 폴더 모름"
        return
    asar = os.path.join(DECK_DIR, "resources", "app.asar")
    if not os.path.isfile(asar):
        LAYOUT_PATCH["state"] = "app.asar 없음"
        return
    if carrot_state() == "running":
        LAYOUT_PATCH["state"] = "당근이 켜져 있어서 다음에"
        return
    mem_pat = re.compile(rb'enableMemPattern:\s*(?:[\w$.]+\s*===\s*"cpu"|"cpu"\s*===\s*[\w$.]+)')
    done_pat = re.compile(rb'enableCpuMemArena:\s*(?:false|!1)')
    with open(asar, "r+b") as f:
        mm = mmap.mmap(f.fileno(), 0)
        try:
            edits = []
            for m in mem_pat.finditer(mm):
                win_start = max(0, m.start() - 900)
                window = mm[win_start:m.start()]
                if b"disable_graph_fusion" not in window or b"graphOptimizationLevel" not in window:
                    continue    # 말풍선 찾기 모델이 아닌 다른 곳은 손대지 않음
                em = list(re.finditer(rb'executionMode:\s*"sequential"', window))
                if not em:
                    continue
                e = em[-1]
                e_off = win_start + e.start()
                old_e = e.group(0)
                new_e = b"enableCpuMemArena: false"
                old_m = m.group(0)
                new_m = b"enableMemPattern: false"
                if len(new_e) > len(old_e) or len(new_m) > len(old_m):
                    continue
                edits.append((e_off, old_e, new_e.ljust(len(old_e))))
                edits.append((m.start(), old_m, new_m.ljust(len(old_m))))
            if not edits:
                for m in done_pat.finditer(mm):
                    if b"disable_graph_fusion" in mm[max(0, m.start() - 900):m.start() + 900]:
                        LAYOUT_PATCH["state"] = "적용됨 (전에 바꿔 둠)"
                        return
                LAYOUT_PATCH["state"] = "바꿀 곳을 못 찾음 (당근 버전이 달라서 그대로 둠)"
                return
            if len(edits) != 2:
                LAYOUT_PATCH["state"] = "바꿀 곳이 여러 개라 안전하게 그대로 둠"
                return
            rec = os.path.join(DECK_DIR, ".carrot-asar-patch.json")
            with open(rec, "w", encoding="utf-8") as r:
                json.dump({"file": "resources/app.asar", "size": os.path.getsize(asar), "at": time.time(),
                           "edits": [{"offset": o, "original": a.decode("latin-1"), "patched": b.decode("latin-1")} for o, a, b in edits]}, r)
            for o, a, b in edits:
                mm[o:o + len(b)] = b
            mm.flush()
            LAYOUT_PATCH["state"] = "방금 적용함 (같은 모델, 메모리 덜 붙잡게)"
            log("말풍선 찾기 모델 메모리 옵션 적용")
        finally:
            mm.close()


def unpatch_layout_memory():
    """patch_layout_memory 되돌리기"""
    rec = os.path.join(DECK_DIR, ".carrot-asar-patch.json")
    with open(rec, encoding="utf-8") as r:
        info = json.load(r)
    asar = os.path.join(DECK_DIR, info["file"])
    with open(asar, "r+b") as f:
        for e in info["edits"]:
            f.seek(e["offset"])
            cur = f.read(len(e["patched"]))
            if cur == e["patched"].encode("latin-1"):
                f.seek(e["offset"])
                f.write(e["original"].encode("latin-1"))
    os.remove(rec)


def write_diag():
    """폰 저장소에 상태 기록 (당근이나 DroidDeck이 꺼져도 남아서 폰 앱이 보여 줌)"""
    if not DECK_DIR or not os.path.isdir(DECK_DIR):
        return
    m = _meminfo()
    lines = ["%s 기록" % time.strftime("%m-%d %H:%M:%S"),
             "당근: %s / 당근 메모리 %d MB" % (carrot_state(), _carrot_rss_mb()),
             "폰 메모리: 남음 %s MB / 전체 %s MB / 스왑 남음 %s MB" % (m.get("MemAvailable", "?"), m.get("MemTotal", "?"), m.get("SwapFree", "?"))]
    with remote_lock:
        for j in sorted(remote_jobs.values(), key=lambda j: -j["at"])[:3]:
            lines.append("작업 %s: %s %s/%s %s" % (j["title"], j["state"], j.get("done"), j.get("total"), (j.get("error") or "")[:120]))
            if j.get("cfg"):
                lines.append("  설정: " + j["cfg"] + ((" / " + j["saved"]) if j.get("saved") else ""))
    lines.append("말풍선 찾기 메모리 옵션: " + LAYOUT_PATCH["state"])
    try:
        lines.append("메모리 많이 쓰는 것: " + ", ".join("%s %dMB" % (nm, r) for r, nm in _top_procs()))
    except Exception:
        pass
    logs = os.path.join(DATA, "logs") if DATA else ""
    try:
        files = [os.path.join(logs, n) for n in os.listdir(logs)] if logs and os.path.isdir(logs) else []
        files = [f for f in files if os.path.isfile(f)]
        if files:
            newest = max(files, key=os.path.getmtime)
            with open(newest, "rb") as f:
                f.seek(max(0, os.path.getsize(newest) - 60000))
                tail = [t for t in f.read().decode("utf-8", "replace").splitlines() if "[DEBUG]" not in t and "Slow renderer frame" not in t][-15:]
            lines.append("--- 당근 기록 (%s) ---" % os.path.basename(newest))
            lines += [t[:220] for t in tail]
    except Exception as e:
        lines.append("당근 기록 못 읽음: %s" % e)
    p = os.path.join(DECK_DIR, ".carrot-diag.txt")
    try:
        with open(p + ".tmp", "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
        os.replace(p + ".tmp", p)
    except Exception:
        pass


mem_low = {"avail": None, "rss": 0}


def mem_sample():
    """4초마다 메모리 재기: 기록 사이에 잠깐 치솟은 것도 남게 (가장 적게 남았을 때·당근이 가장 많이 쓸 때)"""
    a = _meminfo().get("MemAvailable")
    r = _carrot_rss_mb()
    if a is not None and (mem_low["avail"] is None or a < mem_low["avail"]):
        mem_low["avail"] = a
    mem_low["rss"] = max(mem_low["rss"], r)


def append_memlog():
    """폰 저장소에 메모리 흐름 한 줄씩 (꺼지기 직전까지 어떻게 변했는지 보려고, 최근 120줄만)"""
    if not DECK_DIR or not os.path.isdir(DECK_DIR):
        return
    with remote_lock:
        live = [j for j in remote_jobs.values() if j["state"] in ("queued", "import", "translate")]
        what = ("%s %s/%s 작업%s" % (live[0]["state"], live[0].get("done"), live[0].get("total"), live[0].get("working") or 0)) if live else "쉬는 중"
    line = "%s 최저남음 %sMB 당근최대 %sMB %s" % (time.strftime("%H:%M:%S"), mem_low["avail"], mem_low["rss"], what)
    mem_low["avail"], mem_low["rss"] = None, 0
    p = os.path.join(DECK_DIR, ".carrot-memlog.txt")
    try:
        try:
            with open(p, encoding="utf-8") as f:
                old = f.read().splitlines()[-119:]
        except Exception:
            old = []
        with open(p + ".tmp", "w", encoding="utf-8") as f:
            f.write("\n".join(old + [line]) + "\n")
        os.replace(p + ".tmp", p)
    except Exception:
        pass


def results_watch():
    last_diag = 0.0
    last_mem = 0.0
    while True:
        try:
            mem_sample()
        except Exception:
            pass
        if time.time() - last_mem > 10:
            last_mem = time.time()
            try:
                append_memlog()
            except Exception:
                pass
        try:
            mirror_results()
            remote_refresh()
            auto_resume()
            remote_mailbox()
        except Exception as e:
            log("완성본 확인 오류: %s" % e)
        if time.time() - last_diag > 20:
            last_diag = time.time()
            try:
                write_diag()
            except Exception:
                pass
        time.sleep(4)


# 앱이 연결 안 될 때 남긴 번역 요청: DECK_DIR/carrot-app-jobs.json {"jobs":[{"id","folder","title"}]}
jobs_done_ids = set()
jobs_tries = {}


def remote_mailbox():
    if not DECK_DIR or not cdp_port() or carrot_state() != "running":
        return
    p = os.path.join(DECK_DIR, "carrot-app-jobs.json")
    try:
        with open(p, encoding="utf-8") as f:
            box = json.loads(f.read() or "{}")
    except (OSError, ValueError):
        return
    jobs = [j for j in box.get("jobs", []) if isinstance(j, dict) and j.get("id") and j.get("id") not in jobs_done_ids]
    if not jobs:
        return
    for j in jobs:
        jid = str(j.get("id"))
        title = clean_name(str(j.get("title", "")), "폰 원고")
        try:
            remote_start(str(j.get("folder", "")), title, j.get("fast", True) is not False, j.get("codex") is True)
            jobs_done_ids.add(jid)
        except CarrotNotReady:
            return   # 당근 화면이 뜨는 중 → 실패로 치지 않고 다음에 다시
        except Exception as e:
            jobs_tries[jid] = jobs_tries.get(jid, 0) + 1
            if jobs_tries[jid] >= 5:
                jobs_done_ids.add(jid)
                with remote_lock:
                    remote_jobs[jid] = {"id": jid, "title": title, "folder": str(j.get("folder", "")), "state": "failed", "done": 0, "total": 0,
                                        "error": str(e)[:300], "at": time.time()}
                log("우편함 번역 요청 실패: %s" % e)
            return
    try:
        left = [j for j in box.get("jobs", []) if isinstance(j, dict) and j.get("id") not in jobs_done_ids]
        with open(p, "w", encoding="utf-8") as f:   # 앱이 만든 파일이라 바꿔 끼우지 않고 내용만 고침
            f.write(json.dumps({"jobs": left, "taken": sorted(jobs_done_ids)[-50:], "at": int(time.time())}, ensure_ascii=False))
    except Exception:
        pass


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
                                        "login": login_info(), "remote": remote_why_cached() == "ok", "remote_loading": remote_why_cached().startswith("당근 화면이 뜨는 중") or remote_why_cached().startswith("통로"), "remote_why": remote_why_cached(),
                                        "jobs": remote_status()})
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
        if url.path == "/translate":
            try:
                body = self.read_body_json()
                if body.get("resume"):
                    return self.send_json(200, {"ok": True, "job": remote_resume(str(body.get("resume")))})
                folder = str(body.get("folder", ""))
                title = clean_name(str(body.get("title", "")), "폰 원고")
                if not folder:
                    return self.send_json(400, {"ok": False, "error": "보낼 폴더가 없어요"})
                req_id = str(body.get("id", ""))
                if req_id and req_id in jobs_done_ids:   # 도우미가 우편함에서 이미 시작한 것
                    return self.send_json(200, {"ok": True, "job": None, "already": True})
                job = remote_start(folder, title, body.get("fast", True) is not False, body.get("codex") is True)
                if req_id:
                    jobs_done_ids.add(req_id)
                return self.send_json(200, {"ok": True, "job": job})
            except CarrotNotReady as e:
                return self.send_json(503, {"ok": False, "loading": True, "error": str(e)[:200]})
            except Exception as e:
                return self.send_json(503, {"ok": False, "error": str(e)[:400]})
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
    if SESSION == "game" and os.environ.get("CARROT_NO_LAYOUT_PATCH") != "1":
        try:
            patch_layout_memory()
        except Exception as e:
            LAYOUT_PATCH["state"] = "바꾸기 실패: %s" % str(e)[:120]
    try:
        load_jobs_state()
    except Exception as e:
        log("번역 기록 읽기 실패: %s" % e)
    threading.Thread(target=results_watch, daemon=True).start()
    sys.stderr.write("[inbox] 받은편지함 수신기 시작: 127.0.0.1:%d → %s (%s)\n" % (PORT, INBOX_WIN, INBOX))
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
