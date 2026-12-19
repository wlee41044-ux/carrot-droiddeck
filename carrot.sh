#!/usr/bin/env bash
# =====================================================================
#  carrot.sh - DroidDeck(안드로이드)에서 당근망가번역기(Windows판) 실행
#
#  사용법 (DroidDeck 터미널):
#    bash carrot.sh            설치가 안 돼 있으면 설치하고, 실행
#    bash carrot.sh doctor     설치/실행 없이 환경만 점검
#    bash carrot.sh reinstall  최신 버전으로 다시 설치 (작업 데이터는 유지)
#    bash carrot.sh debug      자세한 Proton 로그를 남기며 실행
#    bash carrot.sh download   설치 파일만 받기 (~/carrot/CarrotSetup.exe, 방법 B용)
#    bash carrot.sh login      Claude 로그인 주소를 직접 받아 보여 주기 (앱 로그인 창이 안 뜰 때)
#    bash carrot.sh shortcut   바탕화면/앱 메뉴에 '당근망가번역기' 아이콘 만들기
#    bash carrot.sh inbox      '당근 for DroidDeck' 앱 도우미를 이 창에서 켜기 (끄기: Ctrl+C)
#    bash carrot.sh helper     앱 도우미를 백그라운드로 켜기 (DroidDeck 시작 때 자동으로 실행됨)
#    bash carrot.sh deck       DroidDeck '게임'으로 바로 실행할 수 있게 폰 저장소에 사본 만들기
#    bash carrot.sh stop       남아 있거나 멈춘(일시정지) 당근·Wine 프로그램을 모두 끄기
#    bash carrot.sh mobile 1 maximized     화면 배율(1~3)·창 모양(maximized/fullscreen/normal) 설정, 'mobile off'로 끄기
#    bash carrot.sh autostart on|off      DroidDeck을 켜면 당근 자동 실행 켜기/끄기
#    bash carrot.sh url        Claude 로그인 주소 다시 보기
#    bash carrot.sh log        마지막 로그 파일 끝부분 보기
#
#  모든 파일은 ~/carrot 아래에 만들어집니다.
# =====================================================================

set -u

REPO="ucx0204/CarrotMangaTranslator"
APP_DIR_WIN='C:\CarrotMangaTranslator'      # 설치 위치(짧은 영문 경로)
APP_EXE_NAME="CarrotMangaTranslator.exe"

BASE="$HOME/carrot"
COMPAT="$BASE/compat"                         # Proton 데이터(안에 pfx 생성)
PFX="$COMPAT/pfx"
APP_DIR="$PFX/drive_c/CarrotMangaTranslator"
APP_EXE="$APP_DIR/$APP_EXE_NAME"
SETUP="$BASE/CarrotSetup.exe"
LOGDIR="$BASE/logs"
BIN="$BASE/bin"
URLFILE="$BASE/login-url.txt"
SELF_REPO="wlee41044-ux/carrot-droiddeck"     # 이 스크립트가 있는 저장소
INBOX_PORT=38517
INBOX_DIR="$PFX/drive_c/CarrotInbox"           # 당근에서 보이는 경로: C:\CarrotInbox
INBOX_WIN='C:\CarrotInbox'
INBOX_PID=""
# DroidDeck '게임'으로 바로 실행하는 사본 (bash carrot.sh deck): 폰 저장소 Download/CarrotMangaTranslator
DECK_DIR="$HOME/Storage/Download/CarrotMangaTranslator"
winpath() { printf 'Z:%s' "$1" | tr '/' '\\'; }   # 리눅스 경로 → Wine Z: 경로 (어느 Windows 환경에서나 같은 폴더)
if [ -f "$DECK_DIR/$APP_EXE_NAME" ]; then
  # 사본이 있으면 원고 받는 곳을 하나로: 폰 저장소 Download/CarrotMangaTranslator/Inbox
  INBOX_DIR="$DECK_DIR/Inbox"
  INBOX_WIN=$(winpath "$INBOX_DIR")
fi
SELF_PATH=$(readlink -f "$0" 2>/dev/null || echo "$HOME/carrot.sh")
PENDING_SETTINGS="$BASE/pending-settings.json"  # 폰 앱에서 바꾼 당근 설정 (당근을 켤 때 적용)

MODE="${1:-run}"
CONF="$BASE/config"
STEP=0

# ---------------------------------------------------------------- 출력
mkdir -p "$BASE" "$LOGDIR" "$BIN"
LOG="$LOGDIR/carrot-$(date +%Y%m%d-%H%M%S).log"

say()  { printf '%s\n' "$*"; }
step() { STEP=$((STEP+1)); say ""; say "=========================================="; say " [$STEP단계] $*"; say "=========================================="; }
ok()   { say "   ✔ $*"; }
warn() { say "   ⚠ $*"; }
info() { say "   · $*"; }
fail() {
  say ""
  say "##########################################"
  say " ✘ [$STEP단계]에서 멈췄습니다"
  say "   이유: $1"
  [ -n "${2:-}" ] && say "   해결: $2"
  say ""
  say "   로그 파일: $LOG"
  say "   (이 로그 파일 내용을 질문할 때 같이 보내 주세요."
  say "    끝부분 보기: bash ~/carrot.sh log )"
  say "##########################################"
  exit 1
}


# ---------------------------------------------------------------- 바로가기
# 바탕화면과 앱 메뉴에 .desktop 바로가기를 만듭니다. 누르면 터미널이 열리고 앱이 실행됩니다
# (터미널을 같이 띄우는 이유: Claude 로그인 주소·오류 메시지를 보기 위해).
make_shortcut() {
  local self desk icon exec_line term="false" f
  self="$SELF_PATH"
  icon="$BASE/icon.ico"
  if [ ! -s "$icon" ]; then
    curl -fsSL -o "$icon" "https://raw.githubusercontent.com/$REPO/HEAD/build/icon.ico" 2>/dev/null || rm -f "$icon"
  fi
  # ICO 안의 가장 큰 PNG 이미지를 꺼내 icon.png로 사용 (KDE에서 확실히 보이도록)
  if [ -s "$icon" ] && [ ! -s "$BASE/icon.png" ]; then
    python3 -I - "$icon" "$BASE/icon.png" <<'PY' 2>/dev/null
import struct, sys
d = open(sys.argv[1], "rb").read()
n = struct.unpack_from("<H", d, 4)[0]
best = None
for i in range(n):
    w, h, _, _, _, _, size, off = struct.unpack_from("<BBBBHHII", d, 6 + 16 * i)
    img = d[off:off + size]
    if img[:8] == b"\x89PNG\r\n\x1a\n" and (best is None or size > len(best)):
        best = img
if best:
    open(sys.argv[2], "wb").write(best)
PY
  fi
  if [ -s "$BASE/icon.png" ]; then icon="$BASE/icon.png"
  elif [ ! -s "$icon" ]; then icon="applications-graphics"; fi
  if command -v konsole >/dev/null 2>&1; then
    exec_line="konsole -p tabtitle=당근망가번역기 -e bash $self"
  else
    exec_line="bash $self"; term="true"
  fi
  desk=""
  command -v xdg-user-dir >/dev/null 2>&1 && desk=$(xdg-user-dir DESKTOP 2>/dev/null)
  [ -n "$desk" ] && [ "$desk" != "$HOME" ] || desk="$HOME/Desktop"
  [ -d "$HOME/바탕화면" ] && [ ! -d "$desk" ] && desk="$HOME/바탕화면"
  mkdir -p "$desk" "$HOME/.local/share/applications"
  for f in "$desk/carrot-manga-translator.desktop" "$HOME/.local/share/applications/carrot-manga-translator.desktop"; do
    cat > "$f" <<DESK
[Desktop Entry]
Type=Application
Version=1.0
Name=당근망가번역기
Comment=DroidDeck에서 당근망가번역기 실행 (carrot.sh)
Exec=$exec_line
Icon=$icon
Terminal=$term
Categories=Graphics;
StartupNotify=true
DESK
    chmod +x "$f"
    command -v gio >/dev/null 2>&1 && gio set "$f" metadata::trusted true 2>/dev/null
  done
  command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$HOME/.local/share/applications" 2>/dev/null
  SHORTCUT_PATH="$desk/carrot-manga-translator.desktop"
  apply_autostart
}


# ---------------------------------------------------------------- 사진 받은편지함
# '당근 보내기' 안드로이드 앱이 127.0.0.1:38517 로 보낸 사진을 C:\CarrotInbox\<화 이름>\ 에 저장
inbox_running() { curl -fsS -m 2 "http://127.0.0.1:$INBOX_PORT/ping" 2>/dev/null | grep -q carrot-droiddeck-inbox; }
inbox_version() { curl -fsS -m 2 "http://127.0.0.1:$INBOX_PORT/ping" 2>/dev/null | sed -n 's/.*"version": *\([0-9]*\).*/\1/p'; }
inbox_env() {  # 도우미(inbox_server.py)에 넘기는 값
  env CARROT_CONFIG="$CONF" CARROT_INBOX_WIN="$INBOX_WIN" CARROT_SCRIPT="$SELF_PATH" \
      CARROT_DATA="$APP_DIR/data" CARROT_APP_EXE="$APP_EXE" CARROT_PENDING="$PENDING_SETTINGS" CARROT_LOGDIR="$LOGDIR" \
      CARROT_DECK_DIR="$DECK_DIR" CARROT_SESSION="${CARROT_SESSION:-desktop}" CARROT_LOGIN_FILE="$URLFILE" "$@"
}
HELPER_VERSION=21
SCRIPT_VERSION=22   # carrot.sh 를 바꾸면 올림 (폰 앱 → 실행기가 이 번호로 리눅스 쪽 carrot.sh 를 바꿔 끼움)
# 이 스크립트 자동 업데이트: 새 파일로 바꿔치기(mv)만 하므로 지금 실행 중인 것은 그대로, 다음 실행부터 새 버전
self_update() {
  local tmp="$SELF_PATH.new"
  curl -fsSL -m 20 -o "$tmp" "https://raw.githubusercontent.com/$SELF_REPO/main/carrot.sh" 2>/dev/null || { rm -f "$tmp"; return 1; }
  if head -n1 "$tmp" | grep -q '^#!/usr/bin/env bash' && grep -q 'SELF_REPO=' "$tmp" && bash -n "$tmp" 2>/dev/null \
     && ! cmp -s "$tmp" "$SELF_PATH"; then
    chmod +x "$tmp"; mv -f "$tmp" "$SELF_PATH"; return 0
  fi
  rm -f "$tmp"; return 1
}
get_inbox_server() {
  local f="$BIN/inbox_server.py"
  curl -fsSL -m 20 -o "$f.new" "https://raw.githubusercontent.com/$SELF_REPO/main/inbox/inbox_server.py" 2>/dev/null \
    && head -n1 "$f.new" | grep -q python3 && mv -f "$f.new" "$f"
  rm -f "$f.new"
  [ -s "$f" ]
}
start_inbox() {
  if inbox_running; then
    if [ "$(inbox_version)" -ge "$HELPER_VERSION" ] 2>/dev/null; then ok "앱 도우미가 이미 켜져 있습니다 (C:\\CarrotInbox)"; return 0; fi
    # 예전 버전 도우미 → 새 버전으로 교체
    pkill -f 'inbox_server\.py' 2>/dev/null; sleep 1
  fi
  get_inbox_server || { warn "앱 도우미 프로그램을 받지 못했습니다. ('당근 for DroidDeck' 앱 연동 없이 계속)"; return 1; }
  mkdir -p "$INBOX_DIR"
  # 당근을 닫아도 계속 켜져 있어야 앱에서 당근을 다시 켤 수 있음 (setsid + nohup)
  if command -v setsid >/dev/null 2>&1; then
    inbox_env setsid nohup python3 -I "$BIN/inbox_server.py" "$INBOX_DIR" "$INBOX_PORT" >>"$LOGDIR/inbox.log" 2>&1 < /dev/null &
  else
    inbox_env nohup python3 -I "$BIN/inbox_server.py" "$INBOX_DIR" "$INBOX_PORT" >>"$LOGDIR/inbox.log" 2>&1 < /dev/null &
  fi
  INBOX_PID=$!
  for i in 1 2 3 4 5; do inbox_running && break; sleep 1; done
  if inbox_running; then ok "앱 도우미 켜짐: '당근 for DroidDeck' 앱에서 당근 켜기·설정·사진 보내기 가능"
  else warn "앱 도우미를 켜지 못했습니다 (로그: $LOGDIR/inbox.log)"; INBOX_PID=""; fi
}
# 폰 앱에서 바꾼 당근 설정(대기 중)을 settings.json 에 적용 — 당근이 꺼져 있을 때만
apply_pending_settings() {
  # 폰 앱 우편함(carrot-app-settings.json)에 적힌 변경도 함께 적용
  { [ -s "$PENDING_SETTINGS" ] || grep -q '"changes": *{ *"' "$DECK_DIR/carrot-app-settings.json" 2>/dev/null; } && [ -s "$BIN/inbox_server.py" ] || return 0
  local r; r=$(inbox_env python3 -I "$BIN/inbox_server.py" --apply-pending 2>&1) && info "폰 앱 설정: $r" || warn "폰 앱 설정 적용 실패: $r"
}


# Claude·Codex 로그인 등에서 '브라우저 열기'를 요청하면 폰 브라우저로 넘기는 도우미
# (DroidDeck 자체 기능 droiddeck-open-url 사용 + 주소를 파일에 남겨 폰 앱에도 표시)
write_open_shim() {
cat > "$BIN/xdg-open" <<'SHIM'
#!/usr/bin/env bash
url="$1"
# 폰 앱 우편함: 앱이 만든 파일에 적어 두면, DroidDeck이 일시 중지돼 있어도 앱이 읽어서 '로그인 창 열기'를 띄움
# 세 번째 칸 dd = DroidDeck에 브라우저 열기를 맡김 (앱이 또 열지 않게)
box="$HOME/Storage/Download/CarrotMangaTranslator/carrot-app-login.txt"
note() {
  printf '%s\n%s\n' "$url" "$1" > "$HOME/carrot/login-url.txt"
  [ -f "$box" ] && printf '%s %s %s\n' "$(date +%s)" "$url" "$1" > "$box" 2>/dev/null
}
note -
case "$url" in http://*|https://*)
  if [ -x /usr/local/bin/droiddeck-open-url ] && /usr/local/bin/droiddeck-open-url "$url" >/dev/null 2>&1; then note dd; exit 0; fi ;;
esac
msg="
************************************************************
 브라우저 열기 요청이 왔습니다. 당근만화번역기 앱의 '로그인 창 열기'를 누르거나
 아래 주소를 폰 브라우저(크롬 등)에 붙여넣어 로그인하세요. (다시 보기: bash ~/carrot.sh url)

 $url
************************************************************"
{ printf '%s\n' "$msg" > /dev/tty; } 2>/dev/null || printf '%s\n' "$msg" >&2
self_dir=$(cd "$(dirname "$0")" && pwd)
real=$(PATH=$(printf '%s' "$PATH" | tr ':' '\n' | grep -vx "$self_dir" | paste -sd:) command -v xdg-open)
[ -n "$real" ] && "$real" "$url" >/dev/null 2>&1 &
command -v termux-open-url >/dev/null 2>&1 && termux-open-url "$url" >/dev/null 2>&1 &
exit 0
SHIM
chmod +x "$BIN/xdg-open"
}

# ---------------------------------------------------------------- 남은 프로그램 정리
# Ctrl+Z 등으로 일시정지된 이전 실행이 있으면 Wine(wineserver)이 얼어서 새 실행이 끝없이 기다립니다.
WINE_PAT='wineserver|wine64|wine-preloader|/wine |/wine$|\.exe|/proton |steam\.exe|winedevice|services\.exe|explorer\.exe'
list_wine_procs() {  # "pid stat args"
  ps -eo pid=,stat=,args= 2>/dev/null | awk -v me="$$" -v pat="$WINE_PAT" '{n=split($3,a,"/"); c=a[n]} c ~ /^(grep|awk|ps|sed|sort|cut|tee|timeout|bash|sh)$/ {next} $1!=me && $0 ~ pat'
}
list_stopped_carrot() {
  ps -eo pid=,stat=,args= 2>/dev/null | awk -v me="$$" '$1!=me && $2 ~ /^T/ && $0 ~ /carrot\.sh/'
}
kill_all_carrot() {
  local pids
  pids=$( { list_stopped_carrot; list_wine_procs; } | awk '{print $1}' | sort -u)
  [ -z "$pids" ] && return 1
  kill -CONT $pids 2>/dev/null
  kill -TERM $pids 2>/dev/null; sleep 2
  kill -KILL $pids 2>/dev/null
  rm -f /tmp/.wine-*/server-*/lock 2>/dev/null
  return 0
}


# ---------------------------------------------------------------- DroidDeck 게임으로 바로 실행
# DroidDeck은 '게임 추가'로 고른 .exe를 자체 Proton으로 데스크톱 없이 실행하고, droiddeck://game/<번호> 링크로 바깥 앱에서도 켤 수 있음.
# DroidDeck의 exe 선택 창은 폰 저장소만 보여 주므로, 앱 프로그램만 폰 저장소에 복사하고 데이터는 리눅스 안 그대로 Z: 경로로 가리킴.
DECK_OPTIONS="--no-sandbox --disable-gpu --disable-gpu-compositing --disable-gpu-sandbox --carrot-renderer-recovery"
DECK_LAUNCHER_VERSION=11   # deck/launcher.c 를 바꾸면 올림 (사본 다시 만듦)
deck_stamp() { stat -c '%s.%Y' "$APP_DIR/$APP_EXE_NAME" "$APP_DIR/resources/app.asar" 2>/dev/null | tr '\n' ' '; }
# 실행기: 남은 데이터 락을 치우고 당근(CarrotMangaTranslator-app.exe)을 옵션과 함께 실행 (deck/launcher.c)
get_deck_launcher() {
  local f="$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe"
  [ -s "$f" ] && return 0
  curl -fsSL -m 30 -o "$f.new" "https://raw.githubusercontent.com/$SELF_REPO/main/deck/CarrotLauncher.exe" 2>/dev/null \
    && [ "$(head -c2 "$f.new")" = MZ ] && mv -f "$f.new" "$f"
  rm -f "$f.new"
  [ -s "$f" ]
}
# 파일 바꿔치기 (실행 중인 exe 를 덮어쓰면 그 프로그램이 죽을 수 있어서, 새 파일로 만든 뒤 이름만 바꿈)
swap_in() { cmp -s "$1" "$2" && return 0; cp -f "$1" "$2.new" && mv -f "$2.new" "$2"; }
# 폰 저장소의 실행기는 리눅스 쪽 ~/carrot/bin/CarrotLauncher.exe(최신)에 일을 넘김 → 이 파일만 바꾸면 업데이트됨
install_bin_launcher() { get_deck_launcher && swap_in "$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe" "$BIN/CarrotLauncher.exe"; }
deck_sync() {  # 반환: 0 성공, 1 실패(이유 출력)
  [ -f "$APP_EXE" ] || { say "당근이 아직 설치되지 않았습니다. 먼저 bash ~/carrot.sh 로 설치하세요."; return 1; }
  if [ ! -d "$HOME/Storage/Download" ] || ! touch "$HOME/Storage/Download/.carrot-write-test" 2>/dev/null; then
    say "폰 저장소(~/Storage)가 보이지 않거나 쓸 수 없습니다."
    say "  ① DroidDeck 설정 → 저장소 → 'Linux에서 휴대폰 저장소' 켜기"
    say "  ② 안드로이드 설정 → 애플리케이션 → DroidDeck → 권한 → 파일 및 미디어 → '모든 파일 관리 허용'"
    say "  ③ DroidDeck 데스크톱을 닫았다가 다시 열고, 이 명령을 다시 실행"
    return 1
  fi
  rm -f "$HOME/Storage/Download/.carrot-write-test"
  mkdir -p "$DECK_DIR/Inbox" || return 1
  get_deck_launcher || { say "실행기(CarrotLauncher.exe)를 받지 못했습니다. 인터넷 연결을 확인하세요."; return 1; }
  get_inbox_server >/dev/null 2>&1   # 게임 방식에서 쓸 앱 도우미도 최신으로
  if [ "$(sed 's/^L[0-9]* //' "$DECK_DIR/.carrot-sync" 2>/dev/null)" != "$(deck_stamp)" ] || [ ! -f "$DECK_DIR/CarrotMangaTranslator-app.exe" ]; then
    say "당근 프로그램을 폰 저장소로 복사합니다 (처음엔 몇 분 걸려요)…"
    local item
    for item in "$APP_DIR"/* "$APP_DIR"/.[!.]*; do
      [ -e "$item" ] || continue
      case "$(basename "$item")" in data|data-root.txt) continue ;; esac
      if [ "$(basename "$item")" = "$APP_EXE_NAME" ]; then
        # 진짜 당근은 -app.exe 로, DroidDeck에 등록하는 이름(CarrotMangaTranslator.exe)은 실행기로
        cp -f "$item" "$DECK_DIR/CarrotMangaTranslator-app.exe" 2>/dev/null || { say "복사 실패: $item (저장 공간을 확인하세요)"; return 1; }
        continue
      fi
      cp -rf "$item" "$DECK_DIR/" 2>/dev/null || { say "복사 실패: $item (저장 공간을 확인하세요)"; return 1; }
    done

    deck_stamp > "$DECK_DIR/.carrot-sync"
  fi
  # 실행기는 따로 확인해서 바뀌었을 때만 교체 (당근 전체를 다시 복사하지 않음)
  if ! cmp -s "$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe" "$DECK_DIR/$APP_EXE_NAME"; then
    swap_in "$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe" "$DECK_DIR/$APP_EXE_NAME" || { say "실행기 복사 실패"; return 1; }
    say "실행기를 v$DECK_LAUNCHER_VERSION 으로 바꿨습니다."
  fi
  install_bin_launcher >/dev/null 2>&1
  # 데이터는 리눅스 안의 원래 폴더를 그대로 사용 (작품·모델·설정 공유)
  printf '%s' "$(winpath "$APP_DIR/data")" > "$DECK_DIR/data-root.txt"
  printf '%s\n' "$DECK_OPTIONS" > "$DECK_DIR/실행옵션.txt"
  # 실행기(게임 방식)가 쓰는 리눅스 쪽 정보: carrot.sh 위치 / HOME / 브라우저 도우미
  write_open_shim
  printf '%s\n%s\n%s\n' "$SELF_PATH" "$HOME" "$BIN/xdg-open" > "$DECK_DIR/carrot-linux.txt"
  return 0
}

# ---------------------------------------------------------------- 설정 (~/carrot/config)
# SCALE=화면 배율(1.0~3.0), WINDOW=maximized|fullscreen|normal, AUTOSTART=on|off
conf_get() { local v; v=$(grep -m1 "^$1=" "$CONF" 2>/dev/null | cut -d= -f2-); printf '%s' "${v:-$2}"; }
conf_set() {
  mkdir -p "$BASE"; touch "$CONF"
  grep -v "^$1=" "$CONF" > "$CONF.tmp" 2>/dev/null; printf '%s=%s\n' "$1" "$2" >> "$CONF.tmp"; mv -f "$CONF.tmp" "$CONF"
}
load_config() {
  SCALE=$(conf_get SCALE 1); WINDOW=$(conf_get WINDOW maximized); AUTOSTART=$(conf_get AUTOSTART on)
  printf '%s' "$SCALE" | grep -Eq '^[1-3](\.[0-9]{1,2})?$' || SCALE=1
  case "$WINDOW" in maximized|fullscreen|normal) ;; *) WINDOW=maximized ;; esac
  case "$AUTOSTART" in on|off) ;; *) AUTOSTART=on ;; esac
}
load_config

# DroidDeck(데스크톱)이 켜질 때 당근을 자동 실행하는 항목
autostart_file() { printf '%s' "$HOME/.config/autostart/carrot-manga-translator.desktop"; }
# 항상 등록: 앱 도우미를 켜 두고, AUTOSTART=on 이면 당근도 켬 (판단은 autorun 모드에서)
apply_autostart() {
  local f; f=$(autostart_file)
  mkdir -p "$(dirname "$f")"
  cat > "$f" <<DESK
[Desktop Entry]
Type=Application
Name=당근망가번역기 도우미 (자동 실행)
Comment='당근 for DroidDeck' 앱 연동 + 당근 자동 실행
Exec=bash $SELF_PATH autorun
Terminal=false
NoDisplay=true
X-GNOME-Autostart-enabled=true
X-KDE-autostart-after=panel
DESK
  chmod +x "$f"
  # DroidDeck 데스크톱이 위 자동 실행 항목을 안 읽는 경우 대비: Plasma 시작 스크립트 + 터미널 열 때
  mkdir -p "$HOME/.config/plasma-workspace/env"
  printf '#!/bin/sh\n# 당근만화번역기 앱 도우미 (carrot.sh)\n( sleep 8; bash "%s" helper >/dev/null 2>&1 ) &\n' "$SELF_PATH" > "$HOME/.config/plasma-workspace/env/carrot-helper.sh"
  chmod +x "$HOME/.config/plasma-workspace/env/carrot-helper.sh"
  if ! grep -q 'carrot.sh helper' "$HOME/.bashrc" 2>/dev/null; then
    printf '\n# 당근만화번역기 앱 도우미가 꺼져 있으면 켜기 (carrot.sh)\n( curl -fsS -m 1 http://127.0.0.1:%s/ping >/dev/null 2>&1 || bash "%s" helper >/dev/null 2>&1 & )\n' "$INBOX_PORT" "$SELF_PATH" >> "$HOME/.bashrc"
  fi
}
# 당근을 터미널 창과 함께 새로 실행 (화면이 있으면 konsole)
launch_visible() {
  if command -v konsole >/dev/null 2>&1 && [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ]; then
    setsid konsole -p tabtitle=당근망가번역기 -e bash "$SELF_PATH" >/dev/null 2>&1 < /dev/null &
  else
    setsid bash "$SELF_PATH" >/dev/null 2>&1 < /dev/null &
  fi
}

# 당근 창을 화면에 꽉 차게 (wmctrl 사용, 없으면 설치 시도)
fit_window_bg() {
  [ "$WINDOW" = normal ] && return 0
  if ! command -v wmctrl >/dev/null 2>&1; then
    command -v apt-get >/dev/null 2>&1 && apt-get install -y wmctrl >/dev/null 2>&1
  fi
  command -v wmctrl >/dev/null 2>&1 || { warn "wmctrl이 없어 창 크기 자동 맞춤을 건너뜁니다."; return 0; }
  (
    found=0
    for i in $(seq 1 120); do
      ids=$(wmctrl -lx 2>/dev/null | awk 'tolower($3) ~ /carrotmangatranslator/ {print $1}')
      if [ -n "$ids" ]; then
        for id in $ids; do
          if [ "$WINDOW" = fullscreen ]; then wmctrl -i -r "$id" -b add,fullscreen
          else wmctrl -i -r "$id" -b add,maximized_vert,maximized_horz; fi
        done
        found=$((found+1)); [ "$found" -ge 4 ] && exit 0   # 창이 다시 작아지는 경우 대비 몇 번 반복
      fi
      sleep 3
    done
  ) >/dev/null 2>&1 &
}

# 폰 저장소 사본(DroidDeck 게임용)을 알아서 만들고 최신으로 유지 (백그라운드, 데스크톱 없이 켜기용)
auto_deck() {
  # 게임 방식으로 당근이 켜져 있으면(파일 사용 중) 사본을 건드리지 않음
  ps -eo args= 2>/dev/null | grep -qi 'carrotmangatranslator-app\.exe' && return 0
  [ -f "$APP_DIR/$APP_EXE_NAME" ] && [ -d "$HOME/Storage/Download" ] && [ -w "$HOME/Storage/Download" ] || return 0
  [ "$(sed 's/^L[0-9]* //' "$DECK_DIR/.carrot-sync" 2>/dev/null)" = "$(deck_stamp)" ] && [ -f "$DECK_DIR/data-root.txt" ] \
    && [ -f "$DECK_DIR/carrot-linux.txt" ] && [ -f "$DECK_DIR/CarrotMangaTranslator-app.exe" ] && [ -s "$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe" ] \
    && cmp -s "$BIN/CarrotLauncher-$DECK_LAUNCHER_VERSION.exe" "$DECK_DIR/$APP_EXE_NAME" && return 0
  [ "$(cat "$LOGDIR/deck.status" 2>/dev/null)" = running ] && [ -n "$(find "$LOGDIR/deck.status" -mmin -30 2>/dev/null)" ] && return 0
  setsid nohup bash "$SELF_PATH" deck >"$LOGDIR/deck.log" 2>&1 </dev/null &
}

# ---------------------------------------------------------------- 터미널 없이 처음 설치 (setup)
# 폰 앱이 Download/CarrotMangaTranslator 에 실행기를 넣고, 사용자가 DroidDeck에 그걸 게임으로 추가해서 켜면
# 실행기가 "당근이 아직 없네" → bash carrot.sh setup 을 뒤에서 돌림. 진행 상황은 폰 앱이 읽는 파일에 적음.
SETUP_STATUS="$DECK_DIR/.carrot-setup.txt"
setup_status() {  # 상태 퍼센트 메시지
  mkdir -p "$DECK_DIR" 2>/dev/null
  printf 'state=%s\npct=%s\nmsg=%s\nat=%s\n' "$1" "$2" "$3" "$(date +%s)" > "$SETUP_STATUS.tmp" 2>/dev/null \
    && mv -f "$SETUP_STATUS.tmp" "$SETUP_STATUS" 2>/dev/null
  say "[$1 $2%] $3"
}
setup_fail() { setup_status fail "${2:-0}" "$1"; rm -rf "$BASE/setup.lock"; exit 1; }
# 설치 파일 주소 (GitHub Releases 최신)
release_setup_url() {
  local PATTERN='CarrotMangaTranslator-Setup-v[0-9][0-9A-Za-z.+-]*\.exe' u="" api tag
  for api in "https://api.github.com/repos/$REPO/releases/latest" "https://api.github.com/repos/$REPO/releases?per_page=20"; do
    u=$(curl -fsSL -m 30 -H 'Accept: application/vnd.github+json' "$api" 2>/dev/null \
      | grep -o "\"browser_download_url\": *\"[^\"]*/$PATTERN\"" | head -n1 | sed 's/.*"\(https[^"]*\)"$/\1/')
    [ -n "$u" ] && break
  done
  if [ -z "$u" ]; then
    tag=$(curl -fsSIL -m 30 -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest" 2>/dev/null | sed -n 's#.*/tag/\(v[0-9][^/]*\)$#\1#p')
    [ -n "$tag" ] && u="https://github.com/$REPO/releases/download/$tag/CarrotMangaTranslator-Setup-$tag.exe"
  fi
  printf '%s' "$u"
}
headless_install() {
  # 한 번에 하나만
  if ! mkdir "$BASE/setup.lock" 2>/dev/null; then
    local op; op=$(cat "$BASE/setup.lock/pid" 2>/dev/null)
    if [ -n "$op" ] && kill -0 "$op" 2>/dev/null; then say "이미 설치 중 (pid $op)"; return 0; fi
    rm -rf "$BASE/setup.lock"; mkdir "$BASE/setup.lock" 2>/dev/null || return 1
  fi
  echo $$ > "$BASE/setup.lock/pid"
  trap 'rm -rf "$BASE/setup.lock"' EXIT
  # 폰 저장소가 안 보이면 진행 상황도 폰 앱에 못 알림 → 실행기가 설정 안내를 띄움
  [ -d "$HOME/Storage/Download" ] || { say "폰 저장소(~/Storage/Download)가 안 보입니다. DroidDeck 설정 → 저장소 → 'Linux에서 휴대폰 저장소' 켜기"; exit 1; }
  setup_status installing 1 "설치 준비 중"
  if [ -f "$APP_EXE" ] && [ -f "$DECK_DIR/CarrotMangaTranslator-app.exe" ]; then
    setup_status done 100 "이미 설치되어 있어요"; return 0
  fi
  if [ ! -f "$APP_EXE" ]; then
    # 필요한 도구 (DroidDeck 리눅스에 없으면 설치)
    local need=""
    command -v curl >/dev/null 2>&1 || need="$need curl"
    command -v python3 >/dev/null 2>&1 || need="$need python3"
    { command -v 7z || command -v 7zz || command -v 7za; } >/dev/null 2>&1 || need="$need p7zip-full"
    if [ -n "$need" ]; then
      setup_status installing 2 "필요한 도구 설치 중:$need (몇 분 걸려요)"
      command -v apt-get >/dev/null 2>&1 || setup_fail "도구를 설치할 수 없어요(apt 없음):$need"
      DEBIAN_FRONTEND=noninteractive apt-get update -y >"$LOGDIR/setup-apt.txt" 2>&1
      # shellcheck disable=SC2086
      DEBIAN_FRONTEND=noninteractive apt-get install -y $need >>"$LOGDIR/setup-apt.txt" 2>&1 \
        || { [ "${need# p7zip-full}" != "$need" ] && DEBIAN_FRONTEND=noninteractive apt-get install -y 7zip >>"$LOGDIR/setup-apt.txt" 2>&1; }
    fi
    command -v curl >/dev/null 2>&1 || setup_fail "curl 설치 실패 (인터넷 연결을 확인하세요)"
    local SEVENZ="" c
    for c in 7z 7zz 7za; do command -v "$c" >/dev/null 2>&1 && { SEVENZ=$c; break; }; done
    [ -n "$SEVENZ" ] || setup_fail "압축 해제 도구(7-Zip) 설치 실패 (인터넷 연결을 확인하세요)"

    setup_status installing 4 "최신 당근 찾는 중"
    local url; url=$(release_setup_url)
    [ -n "$url" ] || setup_fail "당근 설치 파일 주소를 찾지 못했어요 (인터넷 연결을 확인하세요)" 4
    local total; total=$(curl -fsSIL -m 30 "$url" 2>/dev/null | tr -d '\r' | sed -n 's/^[Cc]ontent-[Ll]ength: *//p' | tail -n1)
    if [ -f "$SETUP" ] && [ "$(cat "$SETUP.url" 2>/dev/null)" != "$url" ]; then rm -f "$SETUP"; fi
    printf '%s' "$url" > "$SETUP.url"
    local ok_dl=0 i
    for i in 1 2 3 4 5; do
      curl -fsL --retry 3 -C - -o "$SETUP" "$url" >>"$LOGDIR/setup-download.txt" 2>&1 &
      local cp=$!
      while kill -0 "$cp" 2>/dev/null; do
        local have; have=$(stat -c %s "$SETUP" 2>/dev/null || echo 0)
        if [ -n "$total" ] && [ "$total" -gt 0 ] 2>/dev/null; then
          setup_status installing $((5 + have * 60 / total)) "당근 내려받는 중 $((have / 1048576))/$((total / 1048576)) MB (와이파이 추천)"
        else
          setup_status installing 10 "당근 내려받는 중 $((have / 1048576)) MB"
        fi
        sleep 3
      done
      wait "$cp" && { ok_dl=1; break; }
      setup_status installing 5 "다운로드가 끊겨서 이어받는 중 ($i/5)"
      sleep $((i * 3))
    done
    [ "$ok_dl" = 1 ] || setup_fail "당근을 내려받지 못했어요. 와이파이를 확인하고 다시 시도하면 이어서 받아요." 5
    [ "$(head -c2 "$SETUP")" = "MZ" ] || { rm -f "$SETUP"; setup_fail "받은 파일이 손상됐어요. 다시 시도해 주세요." 5; }

    setup_status installing 66 "설치 파일 여는 중 (몇 분 걸려요)"
    local X="$BASE/extract"; rm -rf "$X"; mkdir -p "$X/setup" "$X/app"
    { "$SEVENZ" x -y -o"$X/setup" "$SETUP" >"$LOGDIR/7z-setup.txt" 2>&1; [ $? -le 1 ]; } || { rm -rf "$X"; setup_fail "설치 파일을 열지 못했어요 (저장 공간을 확인하세요)" 66; }
    local PKG; PKG=$(find "$X/setup" -type f \( -iname 'app-64.zip' -o -iname 'app-64.7z' -o -iname 'app-*.zip' -o -iname 'app-*.7z' \) 2>/dev/null | head -n1)
    setup_status installing 72 "당근 프로그램 풀어 놓는 중"
    if [ -n "$PKG" ]; then "$SEVENZ" x -y -o"$X/app" "$PKG" >"$LOGDIR/7z-app.txt" 2>&1
    else cp -a "$X/setup/." "$X/app/" 2>/dev/null; fi
    local SRC_EXE; SRC_EXE=$(find "$X/app" -type f -iname "$APP_EXE_NAME" 2>/dev/null | head -n1)
    [ -n "$SRC_EXE" ] || { rm -rf "$X"; setup_fail "설치 파일 안에서 당근을 찾지 못했어요" 72; }
    mkdir -p "$APP_DIR"
    find "$APP_DIR" -mindepth 1 -maxdepth 1 ! -name data ! -name data-root.txt -exec rm -rf {} + 2>/dev/null
    cp -a "$(dirname "$SRC_EXE")/." "$APP_DIR/" || { rm -rf "$X"; setup_fail "당근 파일 복사 실패 (저장 공간을 확인하세요)" 72; }
    rm -rf "$X"
    mkdir -p "$APP_DIR/data"
    [ -f "$APP_DIR/data/.manga-gemma-translator-data" ] || printf 'manga-gemma-translator data root\r\n' > "$APP_DIR/data/.manga-gemma-translator-data"
    [ -f "$APP_DIR/data-root.txt" ] || printf '%s' "$APP_DIR_WIN\\data" > "$APP_DIR/data-root.txt"
    rm -f "$SETUP" "$SETUP.url"
  fi

  setup_status installing 80 "폰 저장소로 옮기는 중 (몇 분 걸려요)"
  ( src=$(du -sm "$APP_DIR" 2>/dev/null | cut -f1)
    while sleep 4; do
      [ -d "$BASE/setup.lock" ] || break
      d=$(du -sm "$DECK_DIR" 2>/dev/null | cut -f1)
      [ -n "$src" ] && [ "$src" -gt 0 ] && [ "$(sed -n 's/^state=//p' "$SETUP_STATUS")" = installing ] \
        && [ "$(sed -n 's/^pct=//p' "$SETUP_STATUS")" -ge 80 ] 2>/dev/null \
        && setup_status installing $((80 + (d > src ? src : d) * 18 / src)) "폰 저장소로 옮기는 중 ${d}/${src} MB" >/dev/null
    done ) &
  local mon=$!
  local out; out=$(deck_sync 2>&1); local rc=$?
  kill "$mon" 2>/dev/null
  [ "$rc" = 0 ] || setup_fail "폰 저장소로 옮기지 못했어요: $(printf '%s' "$out" | head -n3 | tr '\n' ' ')" 80
  setup_status installing 99 "마무리 중"
  get_inbox_server >/dev/null 2>&1
  setup_status done 100 "설치 끝! 당근을 켜는 중이에요"
  return 0
}
if [ "$MODE" = setup ]; then
  headless_install
  exit $?
fi

# DroidDeck 게임 방식: 실행기(CarrotMangaTranslator.exe)가 당근을 켜기 직전에 부름
#   대기 중인 설정 적용 + 폰 앱 도우미 켜기 (데스크톱이 없어도 앱이 '연결됨'이 되도록)
if [ "$MODE" = game ]; then
  write_open_shim
  apply_pending_settings >/dev/null 2>&1
  CARROT_SESSION=game
  # 빨리 끝내야 당근이 늦게 뜨지 않음: 이미 받아 둔 도우미가 있으면 다시 받지 않음 (새 버전은 데스크톱/deck 때 받음)
  [ -s "$BIN/inbox_server.py" ] && get_inbox_server() { :; }
  pkill -f 'inbox_server\.py' 2>/dev/null   # 데스크톱용으로 켜져 있던 도우미가 남아 있으면 게임용으로 새로
  command -v python3 >/dev/null 2>&1 && command -v curl >/dev/null 2>&1 && start_inbox >>"$LOGDIR/inbox.log" 2>&1
  : > "$DECK_DIR/.carrot-game-done"
  # 데스크톱을 안 열어도 고쳐지도록: 뒤에서 carrot.sh·실행기·도우미를 최신으로, 빠진 당근 파일 채우기 (다음 실행부터 적용)
  setsid nohup bash -c 'bash "$0" selfupdate; bash "$0" gamefix' "$SELF_PATH" >>"$LOGDIR/gamefix.log" 2>&1 </dev/null &
  exit 0
fi
if [ "$MODE" = selfupdate ]; then self_update && echo "carrot.sh 업데이트됨"; exit 0; fi
if [ "$MODE" = gamefix ]; then
  date
  install_bin_launcher && echo "실행기 v$DECK_LAUNCHER_VERSION 준비"
  get_inbox_server >/dev/null 2>&1
  # 켜져 있는 도우미가 옛 버전이면 바로 새것으로 (다음 실행까지 기다리지 않게)
  v=$(inbox_version)
  if [ -n "$v" ] && [ "$v" -lt "$HELPER_VERSION" ] 2>/dev/null; then
    CARROT_SESSION=game start_inbox && echo "도우미 v$v → v$HELPER_VERSION"
  fi
  if [ -f "$APP_EXE" ] && [ -d "$DECK_DIR" ] && [ ! -f "$DECK_DIR/CarrotMangaTranslator-app.exe" ]; then
    swap_in "$APP_EXE" "$DECK_DIR/CarrotMangaTranslator-app.exe" && echo "빠진 CarrotMangaTranslator-app.exe 채움"
  fi
  [ -d "$DECK_DIR" ] && write_open_shim && printf '%s\n%s\n%s\n' "$SELF_PATH" "$HOME" "$BIN/xdg-open" > "$DECK_DIR/carrot-linux.txt"
  exit 0
fi

# 자동 실행으로 켜진 경우: 설정에서 꺼져 있으면 바로 종료
if [ "$MODE" = autorun ] || [ "$MODE" = helper ]; then
  if [ -z "${CARROT_UPDATED:-}" ] && self_update >/dev/null 2>&1; then
    CARROT_UPDATED=1 exec bash "$SELF_PATH" "$MODE"   # 새 버전으로 바로 다시 실행
  fi
  apply_autostart >/dev/null 2>&1
  command -v python3 >/dev/null 2>&1 && command -v curl >/dev/null 2>&1 && start_inbox >>"$LOGDIR/inbox.log" 2>&1
  auto_deck
  if [ "$MODE" = helper ]; then
    inbox_running && say "앱 도우미 켜짐 (127.0.0.1:$INBOX_PORT)" || say "앱 도우미를 켜지 못했습니다. 로그: $LOGDIR/inbox.log"
    exit 0
  fi
  [ "$AUTOSTART" = on ] && launch_visible
  exit 0
fi

case "$MODE" in
  url)
    if [ -s "$URLFILE" ]; then say "Claude 로그인 주소:"; say ""; cat "$URLFILE"; say ""
    else say "아직 저장된 로그인 주소가 없습니다. 앱에서 Claude 로그인을 먼저 눌러 주세요."; fi
    exit 0 ;;
  log)
    if [ -e "$LOGDIR/latest.log" ]; then
      say "== $(readlink "$LOGDIR/latest.log") (마지막 60줄) =="; tail -n 60 "$LOGDIR/latest.log"
    else say "아직 로그가 없습니다."; fi
    exit 0 ;;
  mobile)
    a="${2:-}"; b="${3:-}"
    if [ "$a" = off ]; then conf_set SCALE 1; conf_set WINDOW normal
    else
      if [ -n "$a" ]; then
        printf '%s' "$a" | grep -Eq '^[1-3](\.[0-9]{1,2})?$' || { say "배율은 1 ~ 3 사이 숫자로 (예: 1.5)"; exit 1; }
        conf_set SCALE "$a"
      fi
      if [ -n "$b" ]; then
        case "$b" in maximized|fullscreen|normal) conf_set WINDOW "$b" ;; *) say "창 모양: maximized / fullscreen / normal"; exit 1 ;; esac
      fi
    fi
    load_config
    say "화면 설정: 배율 $SCALE, 창 $WINDOW  (당근을 다시 켜면 적용)"
    say "  예) bash ~/carrot.sh mobile 1.75 fullscreen   /   bash ~/carrot.sh mobile off"
    exit 0 ;;
  autostart)
    case "${2:-}" in on|off) conf_set AUTOSTART "$2"; load_config; apply_autostart ;; "") ;; *) say "on 또는 off"; exit 1 ;; esac
    if [ "$AUTOSTART" = on ]; then say "자동 실행: 켜짐 (DroidDeck을 켜면 당근이 자동으로 실행됩니다)"
    else say "자동 실행: 꺼짐  (켜기: bash ~/carrot.sh autostart on, 폰 앱 연동 도우미는 계속 자동으로 켜짐)"; fi
    exit 0 ;;
  shortcut)
    make_shortcut
    say "바로가기를 만들었습니다:"
    say "  바탕화면: $SHORTCUT_PATH"
    say "  앱 메뉴:  $HOME/.local/share/applications/carrot-manga-translator.desktop"
    say ""
    say "바탕화면의 '당근망가번역기' 아이콘을 누르면 실행됩니다."
    say "(처음 누를 때 '실행할까요?/신뢰' 질문이 나오면 '실행' 또는 '신뢰'를 고르세요.)"
    exit 0 ;;
  inbox)
    command -v python3 >/dev/null 2>&1 || { say "python3가 없습니다: apt-get install -y python3"; exit 1; }
    get_inbox_server || { say "받은편지함 프로그램을 내려받지 못했습니다. 인터넷 연결을 확인하세요."; exit 1; }
    mkdir -p "$INBOX_DIR"
    if inbox_running; then say "이미 켜져 있습니다. ('당근 for DroidDeck' 앱에서 쓰면 됩니다)"; exit 0; fi
    say "앱 도우미를 켭니다. 이 창을 닫으면 꺼집니다. (끄기: Ctrl+C, 백그라운드로 켜기: bash ~/carrot.sh helper)"
    say "받은 사진 위치: C:\CarrotInbox\<화 이름>   (리눅스: $INBOX_DIR)"
    exec env CARROT_CONFIG="$CONF" CARROT_INBOX_WIN="$INBOX_WIN" CARROT_SCRIPT="$SELF_PATH" CARROT_DATA="$APP_DIR/data" \
      CARROT_APP_EXE="$APP_EXE" CARROT_PENDING="$PENDING_SETTINGS" CARROT_LOGDIR="$LOGDIR" CARROT_DECK_DIR="$DECK_DIR" python3 -I "$BIN/inbox_server.py" "$INBOX_DIR" "$INBOX_PORT" ;;
  stop)
    say "남은 당근·Wine 프로그램:"
    { list_stopped_carrot; list_wine_procs; } | sort -u | cut -c1-150 | sed 's/^/  /'
    if kill_all_carrot; then say "모두 껐습니다. 이제 'bash ~/carrot.sh' 로 다시 실행하세요."
    else say "  (없음) 정리할 것이 없습니다."; fi
    exit 0 ;;
  deck)
    echo running > "$LOGDIR/deck.status"
    if deck_sync; then
      INBOX_DIR="$DECK_DIR/Inbox"; INBOX_WIN=$(winpath "$INBOX_DIR")
      pkill -f 'inbox_server\.py' 2>/dev/null; sleep 1; start_inbox >/dev/null 2>&1   # 도우미도 새 원고 폴더로
      say ""
      say "준비 완료: 폰 저장소 Download/CarrotMangaTranslator"
      say ""
      say "이제 DroidDeck에서 (한 번만):"
      say "  1) 게임 화면 → '게임 추가' → 내부 저장소 → Download → CarrotMangaTranslator → CarrotMangaTranslator.exe"
      say "  (실행 옵션은 실행기가 알아서 넣으므로 비워 둬도 됩니다)"
      say "  그다음부터는 당근만화번역기 앱만 켜면 DroidDeck이 당근을 바로 엽니다."
      say ""
      say "원고 폴더(당근에서 보이는 위치): $INBOX_WIN"
      echo ok > "$LOGDIR/deck.status"
      exit 0
    fi
    echo fail > "$LOGDIR/deck.status"
    exit 1 ;;
  run|doctor|reinstall|debug|download|login) ;;
  *) say "알 수 없는 명령: $MODE  (run / doctor / reinstall / debug / download / login / shortcut / inbox / helper / deck / stop / mobile / autostart / url / log)"; exit 1 ;;
esac

# 이후 모든 출력은 화면 + 로그 파일에 동시에 기록
ln -sf "$LOG" "$LOGDIR/latest.log"
exec > >(tee -a "$LOG") 2>&1

say "당근망가번역기 for DroidDeck  ($(date '+%Y-%m-%d %H:%M:%S'), 모드: $MODE)"
say "로그 파일: $LOG"
self_update && info "carrot.sh 를 최신 버전으로 업데이트했습니다 (다음 실행부터 적용)"

# =====================================================================
step "기본 환경 확인"
# =====================================================================
ARCH=$(uname -m)
info "CPU 종류: $ARCH"
[ "$ARCH" = "aarch64" ] || warn "aarch64가 아닙니다. 이 스크립트는 ARM64 DroidDeck용입니다."

command -v curl >/dev/null 2>&1 || fail "curl이 없습니다." "DroidDeck 터미널에서: apt-get install -y curl"
ok "curl 있음"

if ! command -v python3 >/dev/null 2>&1; then
  warn "python3가 없습니다. Proton 실행에 필요해서 설치를 시도합니다."
  if command -v apt-get >/dev/null 2>&1; then
    apt-get update -y && apt-get install -y python3 || true
  fi
  command -v python3 >/dev/null 2>&1 || fail "python3를 설치하지 못했습니다." \
    "터미널에서 직접: apt-get update && apt-get install -y python3  (그 뒤 다시 실행)"
fi
ok "python3: $(python3 --version 2>&1)"

FREE_MB=$(df -Pm "$HOME" 2>/dev/null | awk 'NR==2{print $4}')
if [ -n "$FREE_MB" ]; then
  info "남은 저장 공간: 약 $((FREE_MB/1024)) GB"
  [ "$FREE_MB" -lt 4096 ] 2>/dev/null && warn "4GB보다 적습니다. 설치 + OCR 모델 다운로드에 공간이 부족할 수 있습니다."
fi

# 화면(디스플레이) 확인
if [ -n "${DISPLAY:-}" ]; then
  ok "화면 연결(DISPLAY=$DISPLAY)"
elif [ -n "${WAYLAND_DISPLAY:-}" ]; then
  export PROTON_ENABLE_WAYLAND=1
  ok "화면 연결(Wayland=$WAYLAND_DISPLAY) → Proton Wayland 모드 사용"
else
  export DISPLAY=:0
  warn "화면 연결 정보가 없어 DISPLAY=:0 으로 시도합니다. (창이 안 뜨면 DroidDeck 데스크톱 안의 터미널에서 실행하세요)"
fi

# =====================================================================
step "Proton (ARM64) 찾기"
# =====================================================================
STEAM_ROOT=""
for d in "$HOME/.steam/steam" "$HOME/.local/share/Steam" "$HOME/.steam/root"; do
  [ -d "$d/steamapps" ] && { STEAM_ROOT=$(cd "$d" && pwd -P); break; }
done
[ -n "$STEAM_ROOT" ] || fail "Steam 폴더(~/.steam/steam)를 찾지 못했습니다." \
  "DroidDeck에서 Steam을 한 번 실행하고, 'Proton Experimental (ARM64)'를 설치한 뒤 다시 실행하세요."
ok "Steam 폴더: $STEAM_ROOT"

PROTON_DIR=""
# 1순위: Proton Experimental (ARM64), 2순위: 이름에 ARM64가 들어간 다른 Proton
for cand in \
  "$STEAM_ROOT/steamapps/common/Proton Experimental (ARM64)" \
  "$STEAM_ROOT"/steamapps/common/Proton*ARM64* \
  "$STEAM_ROOT"/steamapps/common/Proton*arm64* \
  "$STEAM_ROOT"/compatibilitytools.d/*ARM64* \
  "$STEAM_ROOT"/compatibilitytools.d/*arm64*; do
  [ -f "$cand/proton" ] && { PROTON_DIR="$cand"; break; }
done
[ -n "$PROTON_DIR" ] || fail "ARM64용 Proton을 찾지 못했습니다." \
  "Steam 라이브러리 > 도구에서 'Proton Experimental (ARM64)'를 설치하세요."
ok "Proton: $PROTON_DIR"
info "버전: $(head -n1 "$PROTON_DIR/version" 2>/dev/null || echo '알 수 없음')"

# x86/x64 번역기(FEX)가 Proton 안에 있는지 확인 → 있으면 명시적으로 지정
FEX32=$(find "$PROTON_DIR" -iname 'libwow64fex.dll' 2>/dev/null | head -n1)
FEX64=$(find "$PROTON_DIR" -iname 'libarm64ecfex.dll' 2>/dev/null | head -n1)
if [ -n "$FEX32$FEX64" ]; then
  ok "x86 에뮬레이터(FEX) 내장 확인"
  [ -n "$FEX32" ] && export HODLL=libwow64fex.dll
  [ -n "$FEX64" ] && export HODLL64=libarm64ecfex.dll
else
  warn "Proton 안에서 FEX 파일을 못 찾았습니다. Proton 자체 설정에 맡깁니다."
fi

export STEAM_COMPAT_CLIENT_INSTALL_PATH="$STEAM_ROOT"
export STEAM_COMPAT_DATA_PATH="$COMPAT"
export SteamAppId=0 SteamGameId=0
export PROTON_LOG_DIR="$LOGDIR"
export WINEDEBUG="${WINEDEBUG:-fixme-all}"
mkdir -p "$COMPAT"

if [ "$MODE" = "debug" ]; then
  export PROTON_LOG=1
  info "debug 모드: 자세한 로그를 $LOGDIR/steam-0.log 에 남깁니다."
fi

write_open_shim
export PATH="$BIN:$PATH"

# Proton 실행 함수
# (Steam Runtime/pressure-vessel 경유는 proot에서 /proc/self/root 권한 문제로 동작하지 않아 직접 실행만 사용)
proton_run() { python3 "$PROTON_DIR/proton" run "$@"; }

# ---------------------------------------------------------------------
# login 모드: 앱이 숨겨서 실행하는 'claude.exe auth login'을 직접 실행하고
# 출력(로그인 주소)을 파일로 받아 터미널에 보여 줍니다. 로그인 정보는
# 같은 가상 Windows의 사용자 폴더(.claude)에 저장되어 앱이 그대로 사용합니다.
# ---------------------------------------------------------------------
if [ "$MODE" = "login" ]; then
  step "Claude 로그인 (앱 대신 터미널에서)"
  CL=$(find "$PFX/drive_c" -type f -iname 'claude.exe' -path '*cli-runtimes*' 2>/dev/null | head -n1)
  [ -n "$CL" ] || CL=$(find "$PFX/drive_c" -type f -iname 'claude.exe' -not -path '*/windows/*' 2>/dev/null | head -n1)
  [ -n "$CL" ] || fail "claude.exe를 찾지 못했습니다." \
    "앱의 설정 → 번역 → Claude Code에서 '로그인'을 한 번 눌러 Claude 프로그램을 먼저 내려받게 한 뒤 다시 실행하세요."
  CL_WIN="C:\\$(printf '%s' "${CL#"$PFX/drive_c/"}" | sed 's#/#\\#g')"
  ok "Claude 프로그램: $CL_WIN"
  OUT="$PFX/drive_c/carrot_login.txt"; rm -f "$OUT" "$URLFILE"
  info "앱에 '브라우저 로그인을 기다리는 중'이 떠 있으면 '현재 작업 취소'를 먼저 눌러 두세요."
  info "로그인 주소를 받는 중… (최대 2분)"
  proton_run 'C:\windows\system32\cmd.exe' /c "\"$CL_WIN\" auth login > C:\\carrot_login.txt 2>&1" >>"$LOGDIR/claude-login-proton.txt" 2>&1 &
  LPID=$!
  URL=""
  for i in $(seq 1 120); do
    # 브라우저 자동 열기용 주소(localhost로 돌아오는 방식)를 우선 사용: 코드 붙여넣기가 필요 없음
    ALL=$(grep -haoE 'https://[^[:space:]"]+' "$URLFILE" "$OUT" 2>/dev/null | grep -E 'claude\.(ai|com)|anthropic\.com')
    URL=$(printf '%s\n' "$ALL" | grep -i 'localhost' | head -n1)
    [ -n "$URL" ] && break
    # 자동 열기 주소가 아직 없으면 몇 초 더 기다린 뒤 출력된 주소 사용
    [ "$i" -ge 15 ] && URL=$(printf '%s\n' "$ALL" | grep -v '^$' | head -n1)
    [ -n "$URL" ] && break
    kill -0 "$LPID" 2>/dev/null || break
    sleep 1
  done
  [ -z "$URL" ] && URL=$(grep -haoE 'https://[^[:space:]"]+' "$URLFILE" "$OUT" 2>/dev/null | grep -E 'claude\.(ai|com)|anthropic\.com' | head -n1)
  if [ -z "$URL" ]; then
    say "   --- claude 출력 ---"; tr -d '\r' < "$OUT" 2>/dev/null | tail -n 15
    fail "로그인 주소를 받지 못했습니다." \
      "잠시 후 'bash ~/carrot.sh login'을 다시 실행하거나, 앱에서 'API 계정 연결'(Anthropic API 키)을 사용하세요."
  fi
  printf '%s\n' "$URL" > "$URLFILE"
  say ""
  say "************************************************************"
  say " 아래 주소를 길게 눌러 복사 → 폰 브라우저(크롬/삼성 인터넷)에 붙여넣기"
  say " → Claude 계정으로 로그인 → '승인(Authorize)'을 누르세요."
  say ""
  say " $URL"
  say "************************************************************"
  say ""
  info "브라우저에서 승인을 마칠 때까지 기다립니다… (최대 10분)"
  for i in $(seq 1 600); do kill -0 "$LPID" 2>/dev/null || break; sleep 1; done
  if kill -0 "$LPID" 2>/dev/null; then
    say "   --- claude 출력 ---"; tr -d '\r' < "$OUT" 2>/dev/null | tail -n 10
    warn "10분이 지나도 로그인이 끝나지 않았습니다."
    info "브라우저에 '코드'가 표시됐다면, 그 코드를 이 방식으로는 입력할 수 없습니다. 앱의 'API 계정 연결'을 사용하세요."
    kill "$LPID" 2>/dev/null; exit 1
  fi
  say "   --- claude 출력 ---"; tr -d '\r' < "$OUT" 2>/dev/null | tail -n 5
  rm -f "$OUT"
  ok "로그인 과정이 끝났습니다. 앱의 설정 → 번역 → Claude Code에서 '새로고침'을 눌러 계정이 보이는지 확인하세요."
  exit 0
fi

if [ "$MODE" != "download" ]; then
# 이전 실행 상태 확인: 일시정지된 것이 있으면 정리, 당근이 이미 켜져 있으면 중복 실행 안 함
if [ -n "$(list_stopped_carrot)" ] || list_wine_procs | awk '$2 ~ /^T/' | grep -q .; then
  warn "일시정지(Stopped)된 이전 실행이 남아 있어 모두 정리합니다. (터미널에서 Ctrl+Z는 누르지 마세요)"
  kill_all_carrot && ok "정리 완료"
elif list_wine_procs | grep -q 'CarrotMangaTranslator\.exe' && [ "$MODE" = "run" ]; then
  warn "당근망가번역기가 이미 실행 중입니다. 화면 아래 작업 표시줄에서 당근 창을 찾아 보세요."
  info "안 보이거나 응답이 없으면: bash ~/carrot.sh stop  → 그 다음 bash ~/carrot.sh"
  apply_autostart >/dev/null 2>&1
  start_inbox   # 폰 앱 도우미가 꺼져 있거나 예전 버전이면 새로 켬
  exit 0
fi
# 당근이 안 켜져 있는데 데이터 락이 남아 있으면 치움.
# (DroidDeck은 세션을 하나만 돌려서, 게임 방식으로 켰던 당근이 강제로 꺼지면 다른 경로 표기의 락이 남고
#  당근이 "데이터 락 오류 (owner-data-root-mismatch)"로 멈춤)
if [ "$MODE" != download ] && ! list_wine_procs | grep -qi 'CarrotMangaTranslator'; then
  [ -d "$APP_DIR/data/.mgt-instance-lock" ] && rm -rf "$APP_DIR/data/.mgt-instance-lock" && info "남아 있던 당근 데이터 락을 정리했습니다."
fi
# =====================================================================
step "Proton 동작 시험 (처음엔 가상 Windows를 만드느라 2~5분 걸립니다)"
# =====================================================================
# DroidDeck은 프로그램 실행을 droiddeck-spawn으로 감싸서 Windows 프로그램의 화면 출력이
# 터미널로 안 넘어올 수 있습니다. 그래서 '파일을 만들게 해서' 동작 여부를 확인합니다.
MARK="$PFX/drive_c/carrot_proton_test.txt"
rm -f "$MARK"
# 최대 10분 (멈춰 있으면 끊고 안내)
timeout 600 python3 "$PROTON_DIR/proton" run 'C:\windows\system32\cmd.exe' /c 'echo CARROT_PROTON_OK>C:\carrot_proton_test.txt' > "$LOGDIR/proton-test.txt" 2>&1
rc=$?
[ "$rc" = 124 ] && fail "Proton 시험이 10분 동안 끝나지 않았습니다." "bash ~/carrot.sh stop 으로 남은 프로그램을 정리한 뒤 다시 실행하세요."
tail -n 8 "$LOGDIR/proton-test.txt"
info "Proton 종료 코드: $rc"
for i in $(seq 1 12); do [ -f "$MARK" ] && break; sleep 5; done   # 최대 1분 대기

if grep -q CARROT_PROTON_OK "$MARK" 2>/dev/null || grep -q CARROT_PROTON_OK "$LOGDIR/proton-test.txt"; then
  ok "Proton이 스팀 밖에서도 Windows 프로그램을 실행합니다. (위의 'Failed to connect to Steam', 'Bad file descriptor'는 무시해도 됩니다)"
elif [ -d "$PFX/drive_c/windows/system32" ]; then
  warn "시험 파일은 안 생겼지만 가상 Windows는 만들어졌습니다. 설치를 계속 시도합니다."
else
  fail "Proton이 가상 Windows를 만들지 못했습니다." \
    "bash ~/carrot.sh debug 로 다시 실행해 보고, 그래도 안 되면 README의 '방법 B'(설치 파일만 받기: bash ~/carrot.sh download)를 따라 해 주세요."
fi
ok "가상 Windows 준비 완료: $PFX"

if [ "$MODE" = "doctor" ]; then
  step "점검 결과"
  if [ -f "$APP_EXE" ]; then ok "앱 설치됨: $APP_EXE"; else info "앱은 아직 설치 전입니다."; fi
  ok "점검 끝. 'bash ~/carrot.sh' 로 설치/실행할 수 있습니다."
  exit 0
fi
fi  # download 모드가 아닐 때만 Proton 시험

# =====================================================================
if [ -f "$APP_EXE" ] && [ "$MODE" != "reinstall" ] && [ "$MODE" != "download" ]; then
  step "설치 확인"
  ok "이미 설치되어 있어 설치를 건너뜁니다. (최신으로 다시 설치: bash ~/carrot.sh reinstall)"
else
# =====================================================================
  step "최신 설치 파일 주소 찾기 (GitHub Releases)"
  # 에셋 이름 규칙: CarrotMangaTranslator-Setup-v<버전>.exe (electron-builder 설정 기준)
  PATTERN='CarrotMangaTranslator-Setup-v[0-9][0-9A-Za-z.+-]*\.exe'
  EXE_URL=""
  # 1) Releases API: 최신 정식 릴리스 → 실패 시 전체 목록에서 가장 최근 것
  for api in "https://api.github.com/repos/$REPO/releases/latest" "https://api.github.com/repos/$REPO/releases?per_page=20"; do
    EXE_URL=$(curl -fsSL -H 'Accept: application/vnd.github+json' "$api" 2>/dev/null \
      | grep -o "\"browser_download_url\": *\"[^\"]*/$PATTERN\"" | head -n1 | sed 's/.*"\(https[^"]*\)"$/\1/')
    [ -n "$EXE_URL" ] && break
  done
  # 2) API가 막혔을 때(요청 한도 등): /releases/latest 리다이렉트로 버전 알아내기
  if [ -z "$EXE_URL" ]; then
    warn "GitHub API 응답이 없어 다른 방법으로 찾습니다."
    TAG=$(curl -fsSIL -o /dev/null -w '%{url_effective}' "https://github.com/$REPO/releases/latest" 2>/dev/null | sed -n 's#.*/tag/\(v[0-9][^/]*\)$#\1#p')
    [ -n "$TAG" ] && EXE_URL="https://github.com/$REPO/releases/download/$TAG/CarrotMangaTranslator-Setup-$TAG.exe"
  fi
  [ -n "$EXE_URL" ] || fail "설치 파일 주소를 찾지 못했습니다." "인터넷 연결을 확인하고 잠시 후 다시 실행하세요."
  ok "설치 파일: $(basename "$EXE_URL")"
  TAG=$(printf '%s' "$EXE_URL" | sed -n 's#.*/download/\([^/]*\)/.*#\1#p')
  info "버전: $TAG"

# =====================================================================
  step "설치 파일 내려받기 (수백 MB, 이어받기 지원)"
# =====================================================================
  # 다른 버전 파일이 남아 있으면 지우고 새로 받기
  if [ -f "$SETUP" ] && [ "$(cat "$SETUP.url" 2>/dev/null)" != "$EXE_URL" ]; then rm -f "$SETUP"; fi
  printf '%s' "$EXE_URL" > "$SETUP.url"
  ok_dl=0
  for i in 1 2 3 4; do
    if curl -fL --retry 3 -C - -o "$SETUP" "$EXE_URL"; then ok_dl=1; break; fi
    warn "다운로드가 끊겼습니다. 이어받기 재시도 ($i/4)…"; sleep $((i*3))
  done
  [ "$ok_dl" = 1 ] || fail "설치 파일을 내려받지 못했습니다." "와이파이 상태를 확인하고 다시 실행하면 이어서 받습니다."
  [ "$(head -c2 "$SETUP")" = "MZ" ] || { rm -f "$SETUP"; fail "받은 파일이 Windows 실행 파일이 아닙니다(손상)." "다시 실행하세요."; }
  ok "다운로드 완료: $(du -h "$SETUP" | cut -f1)"

  # 무결성 확인 (릴리스의 latest.yml sha512와 비교, 도구가 있을 때만)
  if command -v openssl >/dev/null 2>&1 && command -v base64 >/dev/null 2>&1 && [ -n "$TAG" ]; then
    WANT=$(curl -fsSL "https://github.com/$REPO/releases/download/$TAG/latest.yml" 2>/dev/null | sed -n 's/^sha512: *//p' | head -n1)
    if [ -n "$WANT" ]; then
      HAVE=$(openssl dgst -sha512 -binary "$SETUP" | base64 | tr -d '\n')
      if [ "$HAVE" = "$WANT" ]; then ok "파일 검증(sha512) 통과"
      else rm -f "$SETUP"; fail "파일 검증(sha512)이 맞지 않습니다(손상된 다운로드)." "다시 실행하면 새로 받습니다."; fi
    else info "검증 정보(latest.yml)가 없어 검증을 건너뜁니다."; fi
  fi
  if [ "$MODE" = "download" ]; then
    step "다운로드 완료"
    ok "설치 파일 위치: $SETUP"
    info "README의 '방법 B'에서 이 파일을 Steam에 추가하세요."
    exit 0
  fi

# =====================================================================
  step "앱 파일 풀어 놓기 (설치 프로그램 없이 직접 설치, 1~5분)"
# =====================================================================
  # NSIS 설치 프로그램을 Proton으로 돌리면 설치 스크립트의 권한/경로 검사에서
  # 종료 코드 2로 취소되는 경우가 있어, 7-Zip으로 설치 파일 안의 앱 압축(app-64.zip)을
  # 직접 꺼내 C:\CarrotMangaTranslator 에 풉니다. (데이터 폴더: 그 안의 data)
  SEVENZ=""
  find_7z() { for c in 7z 7zz 7za; do command -v "$c" >/dev/null 2>&1 && { SEVENZ=$c; return 0; }; done; return 1; }
  if ! find_7z && command -v apt-get >/dev/null 2>&1; then
    info "압축 해제 도구(7-Zip)를 설치합니다…"
    apt-get update -y >/dev/null 2>&1
    apt-get install -y p7zip-full >/dev/null 2>&1 || apt-get install -y 7zip >/dev/null 2>&1
    find_7z
  fi

  INSTALLED_BY=""
  if [ -n "$SEVENZ" ]; then
    ok "7-Zip: $SEVENZ"
    X="$BASE/extract"; rm -rf "$X"; mkdir -p "$X/setup" "$X/app"
    info "설치 파일 열기…"
    if "$SEVENZ" x -y -o"$X/setup" "$SETUP" >"$LOGDIR/7z-setup.txt" 2>&1; then
      PKG=$(find "$X/setup" -type f \( -iname 'app-64.zip' -o -iname 'app-64.7z' -o -iname 'app-*.zip' -o -iname 'app-*.7z' \) 2>/dev/null | head -n1)
      if [ -n "$PKG" ]; then
        info "앱 압축 발견: $(basename "$PKG") ($(du -h "$PKG" | cut -f1))"
        "$SEVENZ" x -y -o"$X/app" "$PKG" >"$LOGDIR/7z-app.txt" 2>&1 || warn "앱 압축 해제 중 오류 (로그: $LOGDIR/7z-app.txt)"
      else
        # 압축 없이 파일이 바로 들어 있는 형식이면 그대로 사용
        cp -a "$X/setup/." "$X/app/" 2>/dev/null
      fi
      SRC_EXE=$(find "$X/app" -type f -iname "$APP_EXE_NAME" 2>/dev/null | head -n1)
      if [ -n "$SRC_EXE" ]; then
        SRC_DIR=$(dirname "$SRC_EXE")
        mkdir -p "$APP_DIR"
        # 예전 프로그램 파일은 지우되 data(작업 데이터)는 보존
        find "$APP_DIR" -mindepth 1 -maxdepth 1 ! -name data ! -name data-root.txt -exec rm -rf {} + 2>/dev/null
        cp -a "$SRC_DIR/." "$APP_DIR/" && INSTALLED_BY="7z"
      else
        warn "설치 파일 안에서 $APP_EXE_NAME 을 찾지 못했습니다. (목록: $LOGDIR/7z-setup.txt)"
      fi
    else
      warn "7-Zip이 설치 파일을 열지 못했습니다. (로그: $LOGDIR/7z-setup.txt)"
    fi
    rm -rf "$X"
  else
    warn "7-Zip을 설치하지 못해 Windows 설치 프로그램으로 시도합니다."
  fi

  if [ -z "$INSTALLED_BY" ]; then
    # 대안: NSIS 조용한 설치 (/S, /D=는 마지막·따옴표 없이)
    info "Windows 설치 프로그램으로 조용히 설치 (화면 없이 1~10분)…"
    proton_run "$SETUP" /S "/D=$APP_DIR_WIN"
    rc=$?
    info "설치 프로그램 종료 코드: $rc  (2 = 설치 스크립트가 취소함)"
    for i in $(seq 1 12); do [ -f "$APP_EXE" ] && break; sleep 5; done
    [ -f "$APP_EXE" ] && INSTALLED_BY="nsis"
  fi

  [ -f "$APP_EXE" ] || fail "앱 파일을 설치하지 못했습니다." \
    "터미널에서 'apt-get install -y p7zip-full' 을 실행한 뒤 다시 시도하거나, README의 '방법 B'를 사용하세요."

  # 데이터 폴더 지정 (앱은 data-root.txt를 UTF-8로 읽음)
  mkdir -p "$APP_DIR/data"
  [ -f "$APP_DIR/data/.manga-gemma-translator-data" ] || printf 'manga-gemma-translator data root\r\n' > "$APP_DIR/data/.manga-gemma-translator-data"
  [ -f "$APP_DIR/data-root.txt" ] || printf '%s' "$APP_DIR_WIN\\data" > "$APP_DIR/data-root.txt"
  ok "설치 완료 ($INSTALLED_BY): $APP_EXE"
  info "데이터 폴더: $APP_DIR_WIN\\data"
  rm -f "$SETUP" "$SETUP.url"   # 공간 절약
fi

# =====================================================================
step "당근망가번역기 실행 (첫 실행은 1~3분 걸릴 수 있어요)"
# 바탕화면 바로가기가 없으면 한 번 만들어 둠
if [ ! -e "$HOME/.local/share/applications/carrot-manga-translator.desktop" ]; then
  make_shortcut >/dev/null 2>&1 && ok "바탕화면에 '당근망가번역기' 아이콘을 만들었습니다. 다음부터는 아이콘을 눌러 실행하세요."
  [ "$AUTOSTART" = on ] && ok "DroidDeck을 켜면 당근이 자동으로 실행됩니다. (끄기: bash ~/carrot.sh autostart off)"
else
  apply_autostart
fi
# =====================================================================
# Electron(크롬 기반) 앱을 Wine/Proton에서 띄우기 위한 옵션
#  --no-sandbox                Wine에는 크롬 샌드박스가 없음
#  --disable-gpu ...           폰에는 Windows용 GPU 가속 없음 → 소프트웨어 그리기
#  --carrot-renderer-recovery  앱 자체의 '하드웨어 가속 끄기' 복구 모드
APP_ARGS=(--no-sandbox --disable-gpu --disable-gpu-compositing --disable-gpu-sandbox --carrot-renderer-recovery)
# 폰 앱에서 번역 시작: 무작위 번호로 당근 화면 조종 통로 (번호는 이 리눅스 안에만 기록, 다른 앱은 못 읽음)
CDP_PORT=$((40000 + RANDOM % 20000))
printf '%s\n' "$CDP_PORT" > "$BASE/cdp-port.txt" && APP_ARGS+=("--remote-debugging-port=$CDP_PORT")
# 폰 화면용: 글자·버튼 확대 (당근의 좁은 화면용 배치도 함께 적용됨)
[ "$SCALE" != 1 ] && [ "$SCALE" != 1.0 ] && APP_ARGS+=("--force-device-scale-factor=$SCALE")
info "화면: 배율 $SCALE, 창 $WINDOW  (바꾸기: bash ~/carrot.sh mobile 1.75 fullscreen, '당근 for DroidDeck' 앱의 화면 설정)"
info "실행 파일: $APP_EXE"
info "옵션: ${APP_ARGS[*]}"
say ""
say "   ▶ 앱 창이 뜰 때까지 기다려 주세요. 이 터미널은 닫지 마세요."
say "   ▶ 앱을 닫으면 이 터미널도 원래대로 돌아옵니다."
say "   ▶ Claude 로그인 시 주소가 이 터미널에 표시됩니다."
say ""
start_inbox
apply_pending_settings
auto_deck; info "DroidDeck 게임용 사본(폰 Download/CarrotMangaTranslator)은 뒤에서 자동으로 맞춥니다."
info "원고 넣기: 당근만화번역기 앱 → 원고 보내기 후, 당근에서 '새 원본 추가' → $INBOX_WIN 안의 폴더 선택"
# 당근의 '새 원본 추가' 파일 창이 처음부터 C:\CarrotInbox(당근 보내기 앱으로 받은 사진)에서 열리게
DATA_DIR="$APP_DIR/data"
CARROT_INBOX_WIN="$INBOX_WIN" python3 -I - "$DATA_DIR/recent-dialog-paths.json" <<'PY' 2>/dev/null && info "'새 원본 추가' 파일 창이 $INBOX_WIN 에서 열리도록 설정했습니다."
import json, os, sys
p = sys.argv[1]
try:
    d = json.load(open(p, encoding="utf-8"))
    if not isinstance(d, dict): d = {}
except Exception:
    d = {}
for k in ("imageImport", "imageFolderImport", "archiveImport", "pdfImport", "archiveFolderImport"):
    d[k] = os.environ.get("CARROT_INBOX_WIN", "C:\\CarrotInbox")
os.makedirs(os.path.dirname(p), exist_ok=True)
open(p, "w", encoding="utf-8").write(json.dumps(d, indent=2, ensure_ascii=False) + "\n")
PY
mkdir -p "$INBOX_DIR"
fit_window_bg
START=$(date +%s)
proton_run "$APP_EXE" "${APP_ARGS[@]}"
rc=$?
DUR=$(( $(date +%s) - START ))
if [ "$DUR" -lt 20 ]; then
  fail "앱이 ${DUR}초 만에 종료됐습니다 (종료 코드 $rc). 창이 뜨기 전에 꺼진 것 같습니다." \
    "bash ~/carrot.sh debug 로 다시 실행한 뒤, 로그 파일과 $LOGDIR/steam-0.log 를 확인/공유해 주세요."
fi
ok "앱이 종료되었습니다 (사용 시간 약 $((DUR/60))분, 종료 코드 $rc)."
