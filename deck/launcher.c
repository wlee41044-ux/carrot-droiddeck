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
#include <windows.h>
#include <tlhelp32.h>
#include <wchar.h>
#include <string.h>

#define REAL_EXE L"CarrotMangaTranslator-app.exe"
#define LOCK_DIR L".mgt-instance-lock"
static const wchar_t *FLAGS[] = {
    L"--no-sandbox", L"--disable-gpu", L"--disable-gpu-compositing",
    L"--disable-gpu-sandbox", L"--carrot-renderer-recovery", NULL};

static int app_running(void) {
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return 1; /* 모르면 안전하게: 실행 중으로 봄 */
    PROCESSENTRY32W pe;
    pe.dwSize = sizeof(pe);
    int found = 0;
    DWORD self = GetCurrentProcessId();
    if (Process32FirstW(snap, &pe)) {
        do {
            if (pe.th32ProcessID != self && _wcsicmp(pe.szExeFile, REAL_EXE) == 0) { found = 1; break; }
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

/* 리눅스의 carrot.sh game 실행 (Wine 은 PE 가 아닌 리눅스 프로그램을 그대로 실행해 줌) → 끝 표시 파일 기다림 */
static void run_game_prep(const wchar_t *base, wchar_t info[3][1024]) {
    if (!safe_unix(info[0]) || !safe_unix(info[1])) return;
    wchar_t done[MAX_PATH * 2];
    _snwprintf(done, MAX_PATH * 2, L"%ls\\.carrot-game-done", base);
    DeleteFileW(done);
    static wchar_t cmdline[4096];
    _snwprintf(cmdline, 4096,
               L"/usr/bin/env HOME=%ls PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/bash %ls game",
               info[1], info[0]);
    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));
    if (!CreateProcessW(NULL, cmdline, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, base, &si, &pi)) return;
    if (pi.hThread) CloseHandle(pi.hThread);
    if (pi.hProcess) CloseHandle(pi.hProcess);
    for (int i = 0; i < 30 && !file_exists(done); i++) Sleep(500);   /* 최대 15초 */
}

/* 명령줄에서 첫 인자(실행 파일 이름)를 건너뛴 나머지 */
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

    wchar_t real[MAX_PATH * 2];
    _snwprintf(real, MAX_PATH * 2, L"%ls\\%ls", base, REAL_EXE);
    if (GetFileAttributesW(real) == INVALID_FILE_ATTRIBUTES) {
        MessageBoxW(NULL, L"CarrotMangaTranslator-app.exe 가 없습니다.\nDroidDeck 데스크톱 터미널에서 bash ~/carrot.sh deck 을 실행해 주세요.",
                    L"당근망가번역기", MB_ICONERROR);
        return 1;
    }

    wchar_t info_path[MAX_PATH * 2];
    _snwprintf(info_path, MAX_PATH * 2, L"%ls\\carrot-linux.txt", base);
    static wchar_t info[3][1024];
    read_lines(info_path, info);
    set_browser(info[2]);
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
    if (*extra) { wcsncat(line, L" ", 32767 - wcslen(line)); wcsncat(line, extra, 32767 - wcslen(line)); }

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    ZeroMemory(&pi, sizeof(pi));
    if (!CreateProcessW(real, line, NULL, NULL, FALSE, 0, NULL, base, &si, &pi)) {
        MessageBoxW(NULL, L"당근망가번역기를 시작하지 못했습니다.", L"당근망가번역기", MB_ICONERROR);
        return 1;
    }
    CloseHandle(pi.hThread);
    WaitForSingleObject(pi.hProcess, INFINITE);
    GetExitCodeProcess(pi.hProcess, &code);
    CloseHandle(pi.hProcess);
    if (file_exists(restart_flag)) {   /* 폰 앱에서 '다시 켜기' → 설정 적용 후 다시 */
        DeleteFileW(restart_flag);
        for (int i = 0; i < 20 && app_running(); i++) Sleep(500);
        goto again;
    }
    return (int)code;
}
