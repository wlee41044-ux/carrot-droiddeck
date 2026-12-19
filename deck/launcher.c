/*
 * DroidDeck 게임용 당근망가번역기 실행기 (carrot-droiddeck)
 *
 * DroidDeck은 한 번에 세션 하나만 돌려서, 게임으로 당근을 켜면 데스크톱(다른 Wine 환경)의 당근이 강제로 꺼집니다.
 * 그때 남은 데이터 락(data\.mgt-instance-lock)은 경로 표기가 달라(C:\ vs Z:\) 당근이 스스로 치우지 못하고
 * "데이터 락 오류 (owner-data-root-mismatch)"로 멈춥니다.
 *
 * 이 실행기는:
 *   0) 리눅스 쪽 carrot.sh game 을 불러 폰 앱 도우미를 켜고(앱이 '연결됨'), 대기 중인 설정을 적용
 *      + Wine의 '브라우저 열기'를 carrot.sh 의 도우미로 돌려 Claude·Codex 로그인 창이 폰 브라우저에 뜨게 함
 *   1) 이 환경에서 당근이 이미 실행 중이면 → 그대로 다시 실행 (당근이 기존 창을 앞으로 가져옴)
 *   2) 실행 중이 아니면 → 남은 락을 치우고
 *   3) CarrotMangaTranslator-app.exe 를 필요한 옵션과 함께 실행하고 끝날 때까지 기다림
 *   4) 폰 앱이 '다시 켜기'를 요청했으면(.carrot-restart) 0)부터 다시
 */
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <windows.h>
#include <stdio.h>
#include <stdarg.h>
#include <tlhelp32.h>
#include <wchar.h>
#include <string.h>

#define REAL_EXE L"CarrotMangaTranslator-app.exe"
#define LAUNCHER_VERSION 11
/* 다른 실행기 파일 안에서 버전을 읽을 수 있게 박아 두는 표시 (최신일 때만 넘겨줌) */
volatile const char VERSION_MARK[] = "CARROT-LAUNCHER-VERSION:0011;";
#define LOCK_DIR L".mgt-instance-lock"
static const wchar_t *FLAGS[] = {
    L"--no-sandbox", L"--disable-gpu", L"--disable-gpu-compositing",
    L"--disable-gpu-sandbox", L"--carrot-renderer-recovery", NULL};

/* 진단 기록: Download/CarrotMangaTranslator/launcher-log.txt (내 파일 앱으로 열어 볼 수 있음) */
static FILE *logf;
static void logw(const wchar_t *fmt, ...) {
    if (!logf) return;
    SYSTEMTIME t;
    GetLocalTime(&t);
    wchar_t msg[2048];
    va_list ap;
    va_start(ap, fmt);
    _vsnwprintf(msg, 2047, fmt, ap);
    va_end(ap);
    msg[2047] = 0;
    char out[6144];
    int n = WideCharToMultiByte(CP_UTF8, 0, msg, -1, out, sizeof(out), NULL, NULL);
    if (n > 0) fprintf(logf, "%02d:%02d:%02d %s\n", t.wHour, t.wMinute, t.wSecond, out);
    fflush(logf);
}

/* 폰 앱 도우미(127.0.0.1:38517)가 응답하는지 */
static int helper_up(void) {
    WSADATA w;
    if (WSAStartup(MAKEWORD(2, 2), &w)) return 0;
    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    int ok = 0;
    if (s != INVALID_SOCKET) {
        struct sockaddr_in a;
        ZeroMemory(&a, sizeof(a));
        a.sin_family = AF_INET;
        a.sin_port = htons(38517);
        a.sin_addr.s_addr = htonl(0x7F000001);
        ok = connect(s, (struct sockaddr *)&a, sizeof(a)) == 0;
        closesocket(s);
    }
    WSACleanup();
    return ok;
}

static const wchar_t *g_real_name = REAL_EXE;   /* 진짜 당근 프로세스 이름 */
static int app_running(void) {
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return 1; /* 모르면 안전하게: 실행 중으로 봄 */
    PROCESSENTRY32W pe;
    pe.dwSize = sizeof(pe);
    int found = 0;
    DWORD self = GetCurrentProcessId();
    if (Process32FirstW(snap, &pe)) {
        do {
            if (pe.th32ProcessID != self && _wcsicmp(pe.szExeFile, g_real_name) == 0) { found = 1; break; }
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return found;
}

static void remove_tree(const wchar_t *dir) {
    wchar_t pat[MAX_PATH * 2];
    _snwprintf(pat, MAX_PATH * 2, L"%ls\\*", dir);
    WIN32_FIND_DATAW fd;
    HANDLE h = FindFirstFileW(pat, &fd);
    if (h != INVALID_HANDLE_VALUE) {
        do {
            if (!wcscmp(fd.cFileName, L".") || !wcscmp(fd.cFileName, L"..")) continue;
            wchar_t p[MAX_PATH * 2];
            _snwprintf(p, MAX_PATH * 2, L"%ls\\%ls", dir, fd.cFileName);
            if (fd.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) { RemoveDirectoryW(p); DeleteFileW(p); continue; }
            if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) remove_tree(p);
            else { SetFileAttributesW(p, FILE_ATTRIBUTE_NORMAL); DeleteFileW(p); }
        } while (FindNextFileW(h, &fd));
        FindClose(h);
    }
    RemoveDirectoryW(dir);
}

/* data-root.txt (UTF-8) → 데이터 폴더. 없으면 <실행 폴더>\data */
static void data_root(const wchar_t *base, wchar_t *out, size_t n) {
    wchar_t path[MAX_PATH * 2];
    _snwprintf(path, MAX_PATH * 2, L"%ls\\data-root.txt", base);
    _snwprintf(out, n, L"%ls\\data", base);
    HANDLE f = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (f == INVALID_HANDLE_VALUE) return;
    char buf[4096];
    DWORD got = 0;
    BOOL ok = ReadFile(f, buf, sizeof(buf) - 1, &got, NULL);
    CloseHandle(f);
    if (!ok || got == 0) return;
    buf[got] = 0;
    char *s = buf;
    if ((unsigned char)s[0] == 0xEF && (unsigned char)s[1] == 0xBB && (unsigned char)s[2] == 0xBF) s += 3;
    while (*s == ' ' || *s == '\t' || *s == '\r' || *s == '\n') s++;
    char *e = s + strlen(s);
    while (e > s && (e[-1] == ' ' || e[-1] == '\t' || e[-1] == '\r' || e[-1] == '\n')) *--e = 0;
    if (!*s) return;
    wchar_t w[MAX_PATH * 2];
    if (!MultiByteToWideChar(CP_UTF8, 0, s, -1, w, MAX_PATH * 2)) return;
    if (w[0] && w[1] == L':') _snwprintf(out, n, L"%ls", w);           /* 절대 경로 */
    else _snwprintf(out, n, L"%ls\\%ls", base, w);                       /* 상대 경로 */
}

/* carrot-linux.txt (carrot.sh deck 이 씀): 1줄 carrot.sh 위치, 2줄 HOME, 3줄 브라우저 도우미 */
static int read_lines(const wchar_t *path, wchar_t lines[3][1024]) {
    for (int i = 0; i < 3; i++) lines[i][0] = 0;
    HANDLE f = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (f == INVALID_HANDLE_VALUE) return 0;
    char buf[8192];
    DWORD got = 0;
    BOOL ok = ReadFile(f, buf, sizeof(buf) - 1, &got, NULL);
    CloseHandle(f);
    if (!ok) return 0;
    buf[got] = 0;
    char *p = buf;
    int n = 0;
    while (*p && n < 3) {
        char *e = p;
        while (*e && *e != '\n' && *e != '\r') e++;
        char save = *e;
        *e = 0;
        MultiByteToWideChar(CP_UTF8, 0, p, -1, lines[n], 1024);
        n++;
        if (!save) break;
        p = e + 1;
        while (*p == '\n' || *p == '\r') p++;
    }
    return n;
}

static int safe_unix(const wchar_t *s) {   /* 따옴표 없이 넘길 수 있는 경로만 */
    if (!s[0] || s[0] != L'/') return 0;
    for (; *s; s++) if (*s == L'"' || *s == L' ' || *s == L'\t' || *s == L'\\') return 0;
    return 1;
}

static int file_exists(const wchar_t *p) { return GetFileAttributesW(p) != INVALID_FILE_ATTRIBUTES; }

/* Wine 이 http 주소를 열 때 쓰는 프로그램 목록 → carrot.sh 의 xdg-open 도우미 먼저 */
static void set_browser(const wchar_t *shim) {
    if (!safe_unix(shim)) return;
    wchar_t v[1200];
    _snwprintf(v, 1200, L"%ls,xdg-open,firefox,chromium", shim);
    HKEY k;
    if (RegCreateKeyExW(HKEY_CURRENT_USER, L"Software\\Wine\\WineBrowser", 0, NULL, 0, KEY_SET_VALUE, NULL, &k, NULL) == ERROR_SUCCESS) {
        RegSetValueExW(k, L"Browsers", 0, REG_SZ, (const BYTE *)v, (DWORD)((wcslen(v) + 1) * sizeof(wchar_t)));
        RegCloseKey(k);
    }
}

/* 리눅스 프로그램 실행 시도 (Wine 은 PE 가 아닌 파일을 리눅스 프로그램으로 실행) */
static int spawn(const wchar_t *app, wchar_t *cmdline, const wchar_t *dir, const wchar_t *label) {
    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));
    BOOL ok = CreateProcessW(app, cmdline, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, dir, &si, &pi);
    logw(L"  %ls: %ls (오류 %lu)", label, ok ? L"성공" : L"실패", ok ? 0UL : GetLastError());
    if (pi.hThread) CloseHandle(pi.hThread);
    if (pi.hProcess) CloseHandle(pi.hProcess);
    return ok;
}

static int wait_file(const wchar_t *p, int ms) {
    for (int i = 0; i < ms / 250; i++) { if (file_exists(p)) return 1; Sleep(250); }
    return file_exists(p);
}

/* 리눅스의 carrot.sh game 실행 → 끝 표시 파일 기다림 (도우미 켜기 + 대기 중인 설정 적용) */
static void run_game_prep(const wchar_t *base, wchar_t info[3][1024]) {
    if (!safe_unix(info[0]) || !safe_unix(info[1])) {
        logw(L"carrot-linux.txt 정보가 없거나 이상함 → 도우미를 켤 수 없음 (데스크톱에서 bash ~/carrot.sh deck)");
        return;
    }
    if (helper_up()) { logw(L"도우미가 이미 응답함 (그래도 게임용으로 다시 켬)"); }
    wchar_t done[MAX_PATH * 2];
    _snwprintf(done, MAX_PATH * 2, L"%ls\\.carrot-game-done", base);
    DeleteFileW(done);
    static wchar_t args[2048], c1[4096], c2[4096], c3[4096];
    _snwprintf(args, 2048, L"HOME=%ls PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/bash %ls game", info[1], info[0]);
    logw(L"도우미 켜기: %ls", args);

    _snwprintf(c1, 4096, L"/usr/bin/env %ls", args);
    if (spawn(NULL, c1, base, L"방법1 /usr/bin/env") && wait_file(done, 8000)) { logw(L"  → 준비 완료"); goto check; }

    _snwprintf(c2, 4096, L"Z:\\usr\\bin\\env %ls", args);
    if (spawn(L"Z:\\usr\\bin\\env", c2, base, L"방법2 Z:\\usr\\bin\\env") && wait_file(done, 8000)) { logw(L"  → 준비 완료"); goto check; }

    wchar_t sysdir[MAX_PATH], start[MAX_PATH + 32];
    GetSystemDirectoryW(sysdir, MAX_PATH);
    _snwprintf(start, MAX_PATH + 32, L"%ls\\start.exe", sysdir);
    _snwprintf(c3, 4096, L"\"%ls\" /unix /usr/bin/env %ls", start, args);
    if (spawn(start, c3, base, L"방법3 start.exe /unix") && wait_file(done, 10000)) { logw(L"  → 준비 완료"); goto check; }
    logw(L"  → 준비 표시(.carrot-game-done)가 안 생김");

  check:
    for (int i = 0; i < 12 && !helper_up(); i++) Sleep(500);
    logw(L"도우미 응답: %ls", helper_up() ? L"예 (앱이 연결됨으로 보여야 함)" : L"아니오");
}

/* 당근이 아직 없음 → 리눅스 쪽 carrot.sh setup (터미널 없이 처음 설치). 진행 상황은 base\.carrot-setup.txt (폰 앱이 읽어서 보여 줌)
 * 반환: 1 설치됨, 0 실패 (msg 에 이유) */
static int first_install(const wchar_t *base, wchar_t info[3][1024], wchar_t *msg, int msg_len) {
    _snwprintf(msg, msg_len, L"당근을 설치하지 못했습니다.");
    if (!safe_unix(info[0]) || !safe_unix(info[1])) {
        _snwprintf(msg, msg_len, L"설치 정보(carrot-linux.txt)가 없습니다.\n폰에서 '당근만화번역기' 앱을 한 번 열어 주세요. (모든 파일 접근 허용 스위치 켜기)");
        return 0;
    }
    wchar_t st[MAX_PATH * 2], real[MAX_PATH * 2];
    _snwprintf(st, MAX_PATH * 2, L"%ls\\.carrot-setup.txt", base);
    _snwprintf(real, MAX_PATH * 2, L"%ls\\%ls", base, REAL_EXE);
    DeleteFileW(st);
    static wchar_t args[2048], c1[4096], c2[4096];
    _snwprintf(args, 2048, L"HOME=%ls PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/bash %ls setup", info[1], info[0]);
    logw(L"처음 설치 시작: %ls", args);
    _snwprintf(c1, 4096, L"/usr/bin/env %ls", args);
    int started = spawn(NULL, c1, base, L"설치 방법1 /usr/bin/env") && wait_file(st, 20000);
    if (!started) {
        _snwprintf(c2, 4096, L"Z:\\usr\\bin\\env %ls", args);
        started = spawn(L"Z:\\usr\\bin\\env", c2, base, L"설치 방법2 Z:\\usr\\bin\\env") && wait_file(st, 20000);
    }
    if (!started) {
        _snwprintf(msg, msg_len, L"설치 프로그램(carrot.sh)을 시작하지 못했습니다.\n\n확인해 주세요:\n1) 폰 앱 '당근만화번역기'를 열어 '모든 파일 접근' 켜기\n2) DroidDeck 설정 → 저장소 → 'Linux에서 휴대폰 저장소' 켜기\n그다음 당근을 다시 켜 주세요.");
        return 0;
    }
    /* 최대 3시간. 상태 파일이 20분 넘게 안 바뀌면 멈춘 것으로 봄 */
    DWORD t0 = GetTickCount();
    FILETIME last_ft = {0, 0};
    DWORD last_change = GetTickCount();
    for (;;) {
        Sleep(2000);
        HANDLE f = CreateFileW(st, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL, OPEN_EXISTING, 0, NULL);
        if (f != INVALID_HANDLE_VALUE) {
            static char buf[4096];
            DWORD got = 0;
            FILETIME ft;
            if (GetFileTime(f, NULL, NULL, &ft) && CompareFileTime(&ft, &last_ft) != 0) { last_ft = ft; last_change = GetTickCount(); }
            ReadFile(f, buf, sizeof(buf) - 1, &got, NULL);
            CloseHandle(f);
            buf[got] = 0;
            if (strstr(buf, "state=done")) { logw(L"처음 설치 끝"); return file_exists(real); }
            if (strstr(buf, "state=fail")) {
                char *m = strstr(buf, "msg=");
                if (m) {
                    m += 4;
                    char *e = strchr(m, '\n');
                    if (e) *e = 0;
                    wchar_t wm[1024];
                    MultiByteToWideChar(CP_UTF8, 0, m, -1, wm, 1024);
                    _snwprintf(msg, msg_len, L"당근 설치 실패: %ls\n\n당근을 다시 켜면 이어서 설치해요.", wm);
                }
                logw(L"처음 설치 실패");
                return 0;
            }
        }
        if (file_exists(real) && GetTickCount() - t0 > 5000 && GetTickCount() - last_change > 60000) return 1;
        if (GetTickCount() - last_change > 20UL * 60 * 1000) { _snwprintf(msg, msg_len, L"설치가 20분 넘게 멈춰 있습니다. 당근을 다시 켜면 이어서 해요."); return 0; }
        if (GetTickCount() - t0 > 3UL * 3600 * 1000) { _snwprintf(msg, msg_len, L"설치가 너무 오래 걸립니다. 당근을 다시 켜 주세요."); return 0; }
    }
}

/* 명령줄에서 첫 인자(실행 파일 이름)를 건너뛴 나머지 */
static const wchar_t *rest_args(const wchar_t *cl);

/* 다른 실행기 파일의 버전 (표시가 없으면 0 = 옛날 실행기) */
static int exe_version(const wchar_t *path) {
    HANDLE f = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (f == INVALID_HANDLE_VALUE) return -1;
    static char buf[1 << 20];
    DWORD got = 0;
    BOOL ok = ReadFile(f, buf, sizeof(buf), &got, NULL);
    CloseHandle(f);
    if (!ok) return -1;
    const char *mark = "CARROT-LAUNCHER-VERSION:";
    size_t ml = strlen(mark);
    for (DWORD i = 0; i + ml + 4 < got; i++) {
        if (memcmp(buf + i, mark, ml) == 0) {
            int v = 0;
            for (size_t k = 0; k < 4; k++) {
                char c = buf[i + ml + k];
                if (c < '0' || c > '9') return 0;
                v = v * 10 + (c - '0');
            }
            return v;
        }
    }
    return 0;
}

/* 글 파일 안 "key숫자" 줄의 숫자 (줄 맨 앞에 있어야 함). 파일 없음 -1, 표시 없음 0 */
static int text_version(const wchar_t *path, const char *key) {
    HANDLE f = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (f == INVALID_HANDLE_VALUE) return -1;
    static char buf[1 << 18];
    DWORD got = 0;
    BOOL ok = ReadFile(f, buf, sizeof(buf) - 1, &got, NULL);
    CloseHandle(f);
    if (!ok) return -1;
    buf[got] = 0;
    size_t kl = strlen(key);
    for (char *p = buf; p && *p; p = strchr(p, '\n')) {
        if (*p == '\n') p++;
        if (strncmp(p, key, kl) == 0) {
            int v = 0;
            for (char *q = p + kl; *q >= '0' && *q <= '9'; q++) v = v * 10 + (*q - '0');
            return v;
        }
    }
    return 0;
}

/* 폰 앱이 넣어 둔 최신 파일(.carrot-update\name)이 리눅스 쪽보다 새것이면 바꿔 끼움 (인터넷 없이 업데이트) */
static void sync_linux_file(const wchar_t *base, const wchar_t *name, const wchar_t *dst_unix, const char *key) {
    wchar_t src[MAX_PATH * 2], dst[MAX_PATH * 2], tmp[MAX_PATH * 2 + 8];
    _snwprintf(src, MAX_PATH * 2, L"%ls\\.carrot-update\\%ls", base, name);
    _snwprintf(dst, MAX_PATH * 2, L"Z:%ls", dst_unix);
    for (wchar_t *q = dst; *q; q++) if (*q == L'/') *q = L'\\';
    int vs = text_version(src, key), vd = text_version(dst, key);
    if (vs <= 0) return;
    logw(L"%ls: 폰 앱 v%d / 리눅스 v%d", name, vs, vd);
    if (vs <= vd) return;
    _snwprintf(tmp, MAX_PATH * 2 + 8, L"%ls.new", dst);
    if (CopyFileW(src, tmp, FALSE) && MoveFileExW(tmp, dst, MOVEFILE_REPLACE_EXISTING))
        logw(L"  → 리눅스 쪽 %ls 를 v%d 로 바꿈", name, vs);
    else {
        logw(L"  → 바꾸기 실패 (오류 %lu)", GetLastError());
        DeleteFileW(tmp);
    }
}

/* 로그인 창 열기: BROWSER 환경 변수로 불렸을 때 (CarrotLauncher.exe https://...)
 * 1) 폰 앱 우편함(carrot-app-login.txt)에 주소를 적고  2) 리눅스 쪽 xdg-open 도우미 → DroidDeck → 폰 브라우저 */
static int open_url_mode(const wchar_t *base, const wchar_t *arg) {
    static wchar_t url[8192];
    while (*arg == L' ' || *arg == L'"') arg++;
    _snwprintf(url, 8192, L"%ls", arg);
    wchar_t *e = url + wcslen(url);
    while (e > url && (e[-1] == L' ' || e[-1] == L'"' || e[-1] == L'\r' || e[-1] == L'\n')) *--e = 0;
    for (wchar_t *q = url; *q; q++) if (*q == L'"' || *q < 32) return 1;   /* 이상한 주소는 무시 */
    logw(L"로그인 창 열기 요청");
    wchar_t box[MAX_PATH * 2];
    _snwprintf(box, MAX_PATH * 2, L"%ls\\carrot-app-login.txt", base);
    if (file_exists(box)) {
        static char u8[16384], line[16500];
        WideCharToMultiByte(CP_UTF8, 0, url, -1, u8, sizeof(u8), NULL, NULL);
        FILETIME ft;
        GetSystemTimeAsFileTime(&ft);
        unsigned long long t = (((unsigned long long)ft.dwHighDateTime << 32) | ft.dwLowDateTime) / 10000000ULL - 11644473600ULL;
        int n = snprintf(line, sizeof(line), "%llu %s\n", t, u8);
        HANDLE f = CreateFileW(box, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_ALWAYS, 0, NULL);
        if (f != INVALID_HANDLE_VALUE) { DWORD w; WriteFile(f, line, (DWORD)n, &w, NULL); CloseHandle(f); }
    }
    wchar_t info_path[MAX_PATH * 2];
    _snwprintf(info_path, MAX_PATH * 2, L"%ls\\carrot-linux.txt", base);
    static wchar_t info[3][1024];
    read_lines(info_path, info);
    if (!safe_unix(info[1]) || !safe_unix(info[2])) { logw(L"  carrot-linux.txt 없음 → 앱의 '로그인 창 열기'로"); return 0; }
    static wchar_t c1[16384], c2[16384];
    _snwprintf(c1, 16384, L"/usr/bin/env HOME=%ls PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin %ls \"%ls\"", info[1], info[2], url);
    if (spawn(NULL, c1, base, L"  브라우저 도우미 방법1")) return 0;
    _snwprintf(c2, 16384, L"Z:\\usr\\bin\\env HOME=%ls PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin %ls \"%ls\"", info[1], info[2], url);
    spawn(L"Z:\\usr\\bin\\env", c2, base, L"  브라우저 도우미 방법2");
    return 0;
}

static const wchar_t *rest_args(const wchar_t *cl) {
    const wchar_t *p = cl;
    if (*p == L'"') { p++; while (*p && *p != L'"') p++; if (*p) p++; }
    else { while (*p && *p != L' ' && *p != L'\t') p++; }
    while (*p == L' ' || *p == L'\t') p++;
    return p;
}

int WINAPI wWinMain(HINSTANCE inst, HINSTANCE prev, PWSTR cmd, int show) {
    (void)inst; (void)prev; (void)cmd; (void)show;
    wchar_t base[MAX_PATH * 2];
    DWORD len = GetModuleFileNameW(NULL, base, MAX_PATH * 2);
    if (!len) return 1;
    wchar_t *slash = wcsrchr(base, L'\\');
    if (slash) *slash = 0;
    wchar_t self_path[MAX_PATH * 2];
    GetModuleFileNameW(NULL, self_path, MAX_PATH * 2);
    /* 최신 실행기(리눅스 쪽 ~/carrot/bin)로 넘겨받은 경우: 폰 저장소 폴더를 기준으로 동작 */
    wchar_t env_base[MAX_PATH * 2];
    int chained = GetEnvironmentVariableW(L"CARROT_DECK_BASE", env_base, MAX_PATH * 2) > 0;
    if (chained) _snwprintf(base, MAX_PATH * 2, L"%ls", env_base);

    wchar_t logp[MAX_PATH * 2];
    _snwprintf(logp, MAX_PATH * 2, L"%ls\\launcher-log.txt", base);
    {   /* CarrotLauncher.exe https://... → 로그인 창 열기만 하고 끝 */
        const wchar_t *ra = rest_args(GetCommandLineW());
        const wchar_t *u = ra;
        while (*u == L'"') u++;
        if (!_wcsnicmp(u, L"https://", 8) || !_wcsnicmp(u, L"http://", 7)) {
            logf = _wfopen(logp, L"a");
            int r = open_url_mode(base, ra);
            if (logf) fclose(logf);
            return r;
        }
    }
    logf = _wfopen(logp, L"w");
    logw(L"당근 실행기 v%d 시작: %ls%ls", LAUNCHER_VERSION, self_path, chained ? L" (최신 실행기로 넘겨받음)" : L"");

    wchar_t info_path[MAX_PATH * 2];
    _snwprintf(info_path, MAX_PATH * 2, L"%ls\\carrot-linux.txt", base);
    static wchar_t info[3][1024];
    int nl = read_lines(info_path, info);
    logw(L"carrot-linux.txt: %d줄 / %ls / %ls / %ls", nl, info[0], info[1], info[2]);

    /* 폰 저장소의 실행기는 업데이트가 어려우므로, 리눅스 쪽에 최신 실행기가 있으면 그쪽에 맡김 */
    if (!chained && safe_unix(info[1])) {
        wchar_t newer[MAX_PATH * 2];
        _snwprintf(newer, MAX_PATH * 2, L"Z:%ls/carrot/bin/CarrotLauncher.exe", info[1]);
        for (wchar_t *q = newer; *q; q++) if (*q == L'/') *q = L'\\';
        int other = exe_version(newer);
        logw(L"리눅스 쪽 실행기 버전: %d (이 실행기 %d)", other, LAUNCHER_VERSION);
        if (file_exists(newer) && _wcsicmp(newer, self_path) != 0 && other > LAUNCHER_VERSION) {
            SetEnvironmentVariableW(L"CARROT_DECK_BASE", base);
            static wchar_t cl[32768];
            _snwprintf(cl, 32768, L"\"%ls\" %ls", newer, rest_args(GetCommandLineW()));
            STARTUPINFOW si0;
            PROCESS_INFORMATION pi0;
            ZeroMemory(&si0, sizeof(si0));
            si0.cb = sizeof(si0);
            ZeroMemory(&pi0, sizeof(pi0));
            if (CreateProcessW(newer, cl, NULL, NULL, FALSE, 0, NULL, base, &si0, &pi0)) {
                logw(L"최신 실행기로 넘김: %ls", newer);
                if (logf) { fclose(logf); logf = NULL; }
                CloseHandle(pi0.hThread);
                WaitForSingleObject(pi0.hProcess, INFINITE);
                DWORD c0 = 0;
                GetExitCodeProcess(pi0.hProcess, &c0);
                CloseHandle(pi0.hProcess);
                return (int)c0;
            }
            logw(L"최신 실행기 실행 실패 (오류 %lu) → 이 실행기로 계속", GetLastError());
            SetEnvironmentVariableW(L"CARROT_DECK_BASE", NULL);
        }
    }

    if (safe_unix(info[0]) && safe_unix(info[1])) {
        wchar_t helper_dst[1100], d1[1100];
        _snwprintf(d1, 1100, L"Z:%ls/carrot", info[1]);
        for (wchar_t *q = d1; *q; q++) if (*q == L'/') *q = L'\\';
        CreateDirectoryW(d1, NULL);
        wcsncat(d1, L"\\bin", 1099 - wcslen(d1));
        CreateDirectoryW(d1, NULL);
        _snwprintf(helper_dst, 1100, L"%ls/carrot/bin/inbox_server.py", info[1]);
        sync_linux_file(base, L"carrot.sh", info[0], "SCRIPT_VERSION=");
        sync_linux_file(base, L"inbox_server.py", helper_dst, "VERSION = ");
    }

    /* 진짜 당근: 같은 폴더의 -app.exe, 없으면 리눅스 안에 설치된 당근(데이터 폴더의 상위 폴더)을 바로 실행 */
    wchar_t real[MAX_PATH * 2], run_dir[MAX_PATH * 2];
    _snwprintf(real, MAX_PATH * 2, L"%ls\\%ls", base, REAL_EXE);
    _snwprintf(run_dir, MAX_PATH * 2, L"%ls", base);
    if (GetFileAttributesW(real) == INVALID_FILE_ATTRIBUTES) {
        wchar_t root[MAX_PATH * 2];
        data_root(base, root, MAX_PATH * 2);
        wchar_t inst[MAX_PATH * 2];
        _snwprintf(inst, MAX_PATH * 2, L"%ls", root);
        wchar_t *sl = wcsrchr(inst, L'\\');
        if (sl) *sl = 0;
        _snwprintf(real, MAX_PATH * 2, L"%ls\\CarrotMangaTranslator.exe", inst);
        _snwprintf(run_dir, MAX_PATH * 2, L"%ls", inst);
        g_real_name = L"CarrotMangaTranslator.exe";
        SetEnvironmentVariableW(L"MANGA_TRANSLATOR_DATA_ROOT", root);   /* 그 폴더의 data-root.txt(C:\\…)는 이 환경에서 안 맞음 */
        logw(L"-app.exe 없음 → 설치된 당근 사용: %ls (데이터 %ls)", real, root);
        if (GetFileAttributesW(real) == INVALID_FILE_ATTRIBUTES) {
            logw(L"설치된 당근도 없음 → 처음 설치");
            static wchar_t why[1400];
            if (!first_install(base, info, why, 1400)) {
                MessageBoxW(NULL, why, L"당근망가번역기", MB_ICONERROR);
                return 1;
            }
            /* 설치가 폰 저장소 사본(-app.exe)까지 만들어 둠 → 그걸로 실행 */
            _snwprintf(real, MAX_PATH * 2, L"%ls\%ls", base, REAL_EXE);
            _snwprintf(run_dir, MAX_PATH * 2, L"%ls", base);
            g_real_name = REAL_EXE;
            SetEnvironmentVariableW(L"MANGA_TRANSLATOR_DATA_ROOT", NULL);
        }
    }

    set_browser(info[2]);
    /* Claude·Codex 로그인: 브라우저를 열 때 BROWSER 를 보는 프로그램은 이 실행기로 → 폰 브라우저 */
    SetEnvironmentVariableW(L"BROWSER", self_path);
    wchar_t restart_flag[MAX_PATH * 2];
    _snwprintf(restart_flag, MAX_PATH * 2, L"%ls\\.carrot-restart", base);
    DeleteFileW(restart_flag);
    DWORD code = 0;

  again:
    run_game_prep(base, info);

    if (!app_running()) {
        wchar_t root[MAX_PATH * 2], lock[MAX_PATH * 2];
        data_root(base, root, MAX_PATH * 2);
        _snwprintf(lock, MAX_PATH * 2, L"%ls\\%ls", root, LOCK_DIR);
        if (GetFileAttributesW(lock) != INVALID_FILE_ATTRIBUTES) remove_tree(lock);
    }

    const wchar_t *extra = rest_args(GetCommandLineW());
    static wchar_t line[32768];
    _snwprintf(line, 32768, L"\"%ls\"", real);
    for (int i = 0; FLAGS[i]; i++) {   /* 실행 옵션에 같은 값이 또 있어도 Chromium은 문제없음 */
        wcsncat(line, L" ", 32767 - wcslen(line));
        wcsncat(line, FLAGS[i], 32767 - wcslen(line));
    }
    /* 폰 앱에서 번역 시작: 무작위 번호로 당근 화면 조종 통로를 열고, 번호는 리눅스 쪽(다른 앱이 못 읽는 곳)에만 적음 */
    if (safe_unix(info[1])) {
        unsigned port = 40000 + (unsigned)((GetTickCount() ^ (GetCurrentProcessId() << 7)) % 20000);
        wchar_t portf[MAX_PATH * 2];
        _snwprintf(portf, MAX_PATH * 2, L"Z:%ls/carrot/cdp-port.txt", info[1]);
        for (wchar_t *q = portf; *q; q++) if (*q == L'/') *q = L'\\';
        HANDLE pf = CreateFileW(portf, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_ALWAYS, 0, NULL);
        if (pf != INVALID_HANDLE_VALUE) {
            char pb[16];
            int pn = snprintf(pb, sizeof(pb), "%u\n", port);
            DWORD w;
            WriteFile(pf, pb, (DWORD)pn, &w, NULL);
            CloseHandle(pf);
            wchar_t sw[64];
            _snwprintf(sw, 64, L" --remote-debugging-port=%u", port);
            wcsncat(line, sw, 32767 - wcslen(line));
            logw(L"폰 조종 통로 열기 (번호는 리눅스 쪽에만 기록)");
        }
    }
    if (*extra) { wcsncat(line, L" ", 32767 - wcslen(line)); wcsncat(line, extra, 32767 - wcslen(line)); }

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));
    logw(L"당근 실행 (이미 실행 중: %ls)", app_running() ? L"예" : L"아니오");
    if (!CreateProcessW(real, line, NULL, NULL, FALSE, 0, NULL, run_dir, &si, &pi)) {
        logw(L"당근 실행 실패 (오류 %lu)", GetLastError());
        MessageBoxW(NULL, L"당근망가번역기를 시작하지 못했습니다.", L"당근망가번역기", MB_ICONERROR);
        return 1;
    }
    CloseHandle(pi.hThread);
    WaitForSingleObject(pi.hProcess, INFINITE);
    GetExitCodeProcess(pi.hProcess, &code);
    CloseHandle(pi.hProcess);
    logw(L"당근 종료 (코드 %lu)", code);
    if (file_exists(restart_flag)) {   /* 폰 앱에서 '다시 켜기' → 설정 적용 후 다시 */
        DeleteFileW(restart_flag);
        for (int i = 0; i < 20 && app_running(); i++) Sleep(500);
        goto again;
    }
    return (int)code;
}
