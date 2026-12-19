package io.github.carrotdroiddeck.send;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 당근 보내기: 갤러리·내 파일·공유 메뉴에서 받은 원고 이미지를
 * 같은 폰 안의 DroidDeck(carrot.sh가 띄운 수신기, 127.0.0.1:38517)으로 보내
 * 가상 Windows의 C:\CarrotInbox\<화 이름>\ 에 페이지 순서대로 넣는다.
 */
public class MainActivity extends Activity {

    static final String SERVER = "http://127.0.0.1:38517";
    static final String DROIDDECK_PACKAGE = "com.droiddeck.launcher";
    static final int REQ_GALLERY = 1;
    static final int REQ_FILES = 2;

    static final int BG = 0xFF141414;
    static final int CARD = 0xFF1F1F1F;
    static final int LINE = 0xFF333333;
    static final int TEXT = 0xFFEDEDED;
    static final int SUB = 0xFFA0A0A0;
    static final int ACCENT = 0xFFB85A3C;
    static final int OK = 0xFF4CAF50;
    static final int ERR = 0xFFE05252;

    static final class Item {
        final Uri uri;
        String name = "";
        long size = -1;
        String mime = "";
        Bitmap thumb;
        int state; // 0 대기, 1 보내는 중, 2 완료, 3 실패
        Item(Uri uri) { this.uri = uri; }
    }

    final ArrayList<Item> items = new ArrayList<>();
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService thumbs = Executors.newFixedThreadPool(2);
    final ExecutorService net = Executors.newSingleThreadExecutor();

    TextView status, countText, emptyText, resultText;
    EditText chapterInput;
    Button sendButton, sortButton, clearButton, openDeckButton;
    ProgressBar progress;
    GridView grid;
    ItemAdapter adapter;
    boolean connected = false;
    boolean sending = false;
    boolean sortByName = true;
    boolean resumed = false;

    // ------------------------------------------------------------------ 화면

    int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    GradientDrawable round(int color, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(1), strokeColor);
        return g;
    }

    TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    Button button(String s, int bg, int fg, float heightDp) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(round(bg, 14, bg == CARD ? LINE : 0));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(heightDp));
        b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    LinearLayout.LayoutParams lp(int w, int h, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        return p;
    }

    // ------------------------------------------------------------------ 앱 뼈대 (아래 탭 3개)

    static final String INSTALL_CMD =
            "curl -fsSLo ~/carrot.sh https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/carrot.sh && bash ~/carrot.sh";
    static final String FIX_CMD = "bash ~/carrot.sh stop && bash ~/carrot.sh";
    static final String LOGIN_CMD = "bash ~/carrot.sh login";

    FrameLayout pages;
    View[] pageViews = new View[3];
    Button[] tabs = new Button[3];
    int currentTab = 0;
    TextView deckState, carrotState, settingsNote;
    Button installButton, openButton;
    String scaleSel = "1.5", windowSel = "maximized", autoSel = "on";
    final List<Button> scaleButtons = new ArrayList<>(), windowButtons = new ArrayList<>(), autoButtons = new ArrayList<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        // 머리글: 제목 + 당근 켜짐/꺼짐
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(18), dp(16), dp(10));
        header.addView(text("당근 for DroidDeck", 22, TEXT, true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status = text("확인 중…", 13, SUB, true);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setBackground(round(CARD, 20, LINE));
        header.addView(status);
        root.addView(header);

        pages = new FrameLayout(this);
        pageViews[0] = buildHomePage();
        pageViews[1] = buildSendPage();
        pageViews[2] = buildSettingsPage();
        for (View v : pageViews) pages.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(pages, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 아래 탭
        LinearLayout nav = new LinearLayout(this);
        nav.setBackgroundColor(0xFF1A1A1A);
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] names = {"홈", "원고 보내기", "화면 설정"};
        for (int k = 0; k < 3; k++) {
            final int idx = k;
            Button b = button(names[k], 0xFF1A1A1A, SUB, 52);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setOnClickListener(v -> showTab(idx));
            tabs[k] = b;
            nav.addView(b, lp(0, dp(52), 1));
        }
        root.addView(nav);

        setContentView(root);
        refresh();
        showTab(0);
        handleShareIntent(getIntent());
    }

    void showTab(int idx) {
        currentTab = idx;
        for (int k = 0; k < 3; k++) {
            pageViews[k].setVisibility(k == idx ? View.VISIBLE : View.GONE);
            tabs[k].setTextColor(k == idx ? Color.WHITE : SUB);
            tabs[k].setBackground(round(k == idx ? 0xFF2E2E2E : 0xFF1A1A1A, 12, 0));
        }
        if (idx == 0) updateHome();
        if (idx == 2) loadConfig();
    }

    LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 16, LINE));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        if (title != null) {
            TextView t = text(title, 17, TEXT, true);
            t.setPadding(0, 0, 0, dp(8));
            c.addView(t);
        }
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        p.bottomMargin = dp(12);
        parent.addView(c, p);
        return c;
    }

    View scrollPage(LinearLayout content) {
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setFillViewport(true);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(16));
        sv.addView(content);
        return sv;
    }

    void addFull(LinearLayout parent, View v, int heightDp, int topDp) {
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp), 0);
        p.topMargin = dp(topDp);
        parent.addView(v, p);
    }

    // ------------------------------------------------------------------ 홈

    View buildHomePage() {
        LinearLayout c = new LinearLayout(this);

        LinearLayout st = card(c, "지금 상태");
        deckState = text("", 15, TEXT, false);
        carrotState = text("", 15, TEXT, false);
        carrotState.setPadding(0, dp(6), 0, 0);
        st.addView(deckState);
        st.addView(carrotState);

        LinearLayout open = card(c, "당근 열기");
        open.addView(text("DroidDeck이 켜지면 당근망가번역기가 자동으로 실행돼요. (처음 설치를 마친 뒤부터)\n이미 DroidDeck이 켜져 있으면 바탕화면의 당근 아이콘을 누르세요.", 14, SUB, false));
        openButton = button("당근 열기", ACCENT, Color.WHITE, 60);
        openButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        openButton.setOnClickListener(v -> openDroidDeck());
        addFull(open, openButton, 60, 12);

        LinearLayout ins = card(c, "처음 한 번: 당근 설치");
        ins.addView(text("① 아래 버튼을 누르면 설치 명령이 복사되고 DroidDeck이 열려요.\n"
                + "② DroidDeck 바탕화면에서 터미널(Konsole)을 열어요.\n"
                + "③ 터미널 화면을 길게 누르거나 Ctrl+Shift+V 로 붙여넣고 Enter.\n"
                + "④ [7단계]에서 당근 창이 뜰 때까지 기다리면 끝! (처음엔 10~20분)\n"
                + "   이후로는 위의 '당근 열기'만 누르면 돼요.", 14, SUB, false));
        installButton = button("설치 명령 복사 + DroidDeck 열기", CARD, TEXT, 56);
        installButton.setOnClickListener(v -> copyAndOpen(INSTALL_CMD, "설치 명령을 복사했어요. DroidDeck 터미널에 붙여넣으세요."));
        addFull(ins, installButton, 56, 12);

        LinearLayout help = card(c, "문제가 생기면");
        help.addView(text("당근이 안 켜지거나 멈췄을 때", 14, SUB, false));
        Button fix = button("다시 시작 명령 복사", CARD, TEXT, 50);
        fix.setOnClickListener(v -> copyAndOpen(FIX_CMD, "다시 시작 명령을 복사했어요. 터미널에 붙여넣으세요."));
        addFull(help, fix, 50, 8);
        TextView l2 = text("Claude 로그인 창이 안 뜰 때 (당근은 켜 둔 채 새 터미널에)", 14, SUB, false);
        l2.setPadding(0, dp(12), 0, 0);
        help.addView(l2);
        Button login = button("로그인 명령 복사", CARD, TEXT, 50);
        login.setOnClickListener(v -> copyAndOpen(LOGIN_CMD, "로그인 명령을 복사했어요. 새 터미널에 붙여넣으세요."));
        addFull(help, login, 50, 8);
        return scrollPage(c);
    }

    boolean droidDeckInstalled() {
        try {
            getPackageManager().getPackageInfo(DROIDDECK_PACKAGE, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    void updateHome() {
        if (deckState == null) return;
        boolean deck = droidDeckInstalled();
        deckState.setText(deck ? "✔ DroidDeck 앱 설치됨" : "✘ DroidDeck 앱이 없어요 (먼저 설치하세요)");
        deckState.setTextColor(deck ? TEXT : ERR);
        carrotState.setText(connected ? "✔ 당근망가번역기 실행 중 (원고 보내기 가능)" : "○ 당근망가번역기 꺼짐 — '당근 열기'를 누르세요");
        carrotState.setTextColor(connected ? OK : SUB);
        openButton.setText(deck ? "당근 열기" : "DroidDeck 설치하러 가기");
    }

    void copyAndOpen(String cmd, String toast) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("carrot command", cmd));
        Toast.makeText(this, toast, Toast.LENGTH_LONG).show();
        openDroidDeck();
    }

    // ------------------------------------------------------------------ 화면 설정

    Button segButton(LinearLayout row, List<Button> group, String label, String value, Runnable onPick) {
        Button b = button(label, CARD, TEXT, 48);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTag(value);
        b.setOnClickListener(v -> onPick.run());
        group.add(b);
        LinearLayout.LayoutParams p = lp(0, dp(48), 1);
        p.rightMargin = dp(6);
        row.addView(b, p);
        return b;
    }

    void paintGroup(List<Button> group, String selected) {
        for (Button b : group) {
            boolean on = selected.equals(b.getTag());
            b.setBackground(round(on ? ACCENT : CARD, 12, on ? 0 : LINE));
            b.setTextColor(on ? Color.WHITE : TEXT);
        }
    }

    View buildSettingsPage() {
        LinearLayout c = new LinearLayout(this);

        LinearLayout sc = card(c, "글자·버튼 크기 (화면 배율)");
        sc.addView(text("크게 할수록 손가락으로 누르기 쉬워지고, 당근이 좁은 화면용 배치로 바뀌어요.", 14, SUB, false));
        LinearLayout r1 = new LinearLayout(this);
        r1.setPadding(0, dp(10), 0, 0);
        String[] scales = {"1.0", "1.25", "1.5", "1.75", "2.0"};
        for (String v : scales) segButton(r1, scaleButtons, v.equals("1.0") ? "보통" : v + "배", v, () -> { scaleSel = v; paintAll(); });
        sc.addView(r1);

        LinearLayout wc = card(c, "당근 창 모양");
        LinearLayout r2 = new LinearLayout(this);
        segButton(r2, windowButtons, "꽉 차게", "maximized", () -> { windowSel = "maximized"; paintAll(); });
        segButton(r2, windowButtons, "전체 화면", "fullscreen", () -> { windowSel = "fullscreen"; paintAll(); });
        segButton(r2, windowButtons, "보통 창", "normal", () -> { windowSel = "normal"; paintAll(); });
        wc.addView(r2);
        TextView wn = text("전체 화면은 DroidDeck 작업 표시줄까지 가려요. 터미널을 보려면 '꽉 차게'를 추천해요.", 13, SUB, false);
        wn.setPadding(0, dp(8), 0, 0);
        wc.addView(wn);

        LinearLayout ac = card(c, "DroidDeck 켤 때 당근 자동 실행");
        LinearLayout r3 = new LinearLayout(this);
        segButton(r3, autoButtons, "켜기", "on", () -> { autoSel = "on"; paintAll(); });
        segButton(r3, autoButtons, "끄기", "off", () -> { autoSel = "off"; paintAll(); });
        ac.addView(r3);

        settingsNote = text("", 14, SUB, false);
        settingsNote.setPadding(dp(4), 0, dp(4), dp(10));
        c.addView(settingsNote);
        Button save = button("저장", ACCENT, Color.WHITE, 58);
        save.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        save.setOnClickListener(v -> saveConfig());
        addFull(c, save, 58, 0);
        paintAll();
        return scrollPage(c);
    }

    void paintAll() {
        paintGroup(scaleButtons, scaleSel);
        paintGroup(windowButtons, windowSel);
        paintGroup(autoButtons, autoSel);
    }

    void applyConfigJson(JSONObject j) {
        String sc = j.optString("scale", scaleSel);
        for (String v : new String[]{"1.0", "1.25", "1.5", "1.75", "2.0"}) if (Math.abs(Double.parseDouble(v) - parseD(sc)) < 0.01) sc = v;
        scaleSel = sc;
        windowSel = j.optString("window", windowSel);
        autoSel = j.optString("autostart", autoSel);
        paintAll();
    }

    static double parseD(String s) {
        try { return Double.parseDouble(s); } catch (Exception e) { return 1.5; }
    }

    void loadConfig() {
        if (settingsNote == null) return;
        settingsNote.setTextColor(SUB);
        if (!connected) {
            settingsNote.setText("설정은 당근이 켜져 있을 때 저장할 수 있어요. (홈 → 당근 열기)\n터미널에서는: bash ~/carrot.sh mobile 1.5 maximized");
            return;
        }
        settingsNote.setText("현재 설정을 불러오는 중…");
        net.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/config").openConnection();
                c.setConnectTimeout(2000);
                c.setReadTimeout(3000);
                JSONObject j = new JSONObject(readAll(c.getInputStream()));
                c.disconnect();
                main.post(() -> { applyConfigJson(j); settingsNote.setText("바꾼 뒤 '저장'을 누르고, 당근을 껐다 켜면 적용돼요."); });
            } catch (Exception e) {
                main.post(() -> settingsNote.setText("설정을 불러오지 못했어요: " + e.getMessage()));
            }
        });
    }

    void saveConfig() {
        if (!connected) {
            Toast.makeText(this, "당근이 꺼져 있어요. 먼저 '당근 열기'를 눌러 주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        final String q = "/config?scale=" + scaleSel + "&window=" + windowSel + "&autostart=" + autoSel;
        net.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(SERVER + q).openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(0);
                c.setConnectTimeout(2000);
                c.setReadTimeout(3000);
                c.getOutputStream().close();
                int code = c.getResponseCode();
                JSONObject j = new JSONObject(readAll(code < 400 ? c.getInputStream() : c.getErrorStream()));
                c.disconnect();
                main.post(() -> {
                    if (j.optBoolean("ok")) {
                        applyConfigJson(j);
                        settingsNote.setText("✔ 저장했어요. 당근 창을 닫고 '당근 열기'(또는 바탕화면 아이콘)로 다시 켜면 적용돼요.");
                        settingsNote.setTextColor(OK);
                    } else {
                        settingsNote.setText("저장 실패: " + j.optString("error"));
                        settingsNote.setTextColor(ERR);
                    }
                });
            } catch (Exception e) {
                main.post(() -> { settingsNote.setText("저장 실패: " + e.getMessage()); settingsNote.setTextColor(ERR); });
            }
        });
    }

    // ------------------------------------------------------------------ 원고 보내기

    View buildSendPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(12));

        TextView sub = text("원고 사진을 골라 DroidDeck의 당근망가번역기로 보냅니다.\n당근에서 '새 원본 추가'를 누르면 받은 폴더(C:\\CarrotInbox)가 바로 열려요.", 14, SUB, false);
        sub.setPadding(0, 0, 0, dp(12));
        root.addView(sub);

        // 화 이름
        chapterInput = new EditText(this);
        chapterInput.setSingleLine(true);
        chapterInput.setInputType(InputType.TYPE_CLASS_TEXT);
        chapterInput.setHint("화 이름 (예: 원피스 1화)");
        chapterInput.setHintTextColor(0xFF6A6A6A);
        chapterInput.setTextColor(TEXT);
        chapterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        chapterInput.setBackground(round(CARD, 12, LINE));
        chapterInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        chapterInput.setText(defaultChapterName());
        root.addView(chapterInput, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        // 고르기 버튼
        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setPadding(0, dp(12), 0, dp(8));
        Button gallery = button("갤러리에서 고르기", CARD, TEXT, 56);
        Button files = button("내 파일에서 고르기", CARD, TEXT, 56);
        LinearLayout.LayoutParams half = lp(0, dp(56), 1);
        half.rightMargin = dp(6);
        pickRow.addView(gallery, half);
        LinearLayout.LayoutParams half2 = lp(0, dp(56), 1);
        half2.leftMargin = dp(6);
        pickRow.addView(files, half2);
        root.addView(pickRow);
        gallery.setOnClickListener(v -> pickFromGallery());
        files.setOnClickListener(v -> pickFromFiles());

        // 개수 · 정렬 · 지우기
        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setGravity(Gravity.CENTER_VERTICAL);
        toolRow.setPadding(0, dp(4), 0, dp(8));
        countText = text("0장", 15, TEXT, true);
        toolRow.addView(countText, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        sortButton = button("", BG, SUB, 40);
        sortButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sortButton.setOnClickListener(v -> { sortByName = !sortByName; applySort(); });
        toolRow.addView(sortButton);
        clearButton = button("모두 빼기", BG, SUB, 40);
        clearButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clearButton.setOnClickListener(v -> { if (!sending) { items.clear(); resultText.setVisibility(View.GONE); refresh(); } });
        toolRow.addView(clearButton);
        root.addView(toolRow);

        // 미리보기 그리드
        FrameLayout gridBox = new FrameLayout(this);
        gridBox.setBackground(round(0xFF181818, 14, LINE));
        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(6));
        grid.setVerticalSpacing(dp(6));
        grid.setPadding(dp(6), dp(6), dp(6), dp(6));
        grid.setClipToPadding(false);
        grid.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        adapter = new ItemAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemLongClickListener((p, v, pos, id) -> {
            if (sending) return true;
            items.remove(pos);
            refresh();
            Toast.makeText(this, "뺐습니다", Toast.LENGTH_SHORT).show();
            return true;
        });
        gridBox.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        emptyText = text("아직 고른 사진이 없어요.\n위 버튼으로 고르거나,\n갤러리에서 '공유 → 당근 보내기'를 누르세요.", 14, SUB, false);
        emptyText.setGravity(Gravity.CENTER);
        gridBox.addView(emptyText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(gridBox, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 진행 막대
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams pp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(10), 0);
        pp.topMargin = dp(10);
        root.addView(progress, pp);

        // 결과 안내
        resultText = text("", 14, TEXT, false);
        resultText.setBackground(round(0xFF1C2A1E, 12, 0xFF2F5A35));
        resultText.setPadding(dp(14), dp(12), dp(14), dp(12));
        resultText.setVisibility(View.GONE);
        resultText.setTextIsSelectable(true);
        LinearLayout.LayoutParams rp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        rp.topMargin = dp(10);
        root.addView(resultText, rp);

        // 보내기 / DroidDeck 열기
        LinearLayout bottom = new LinearLayout(this);
        bottom.setPadding(0, dp(12), 0, 0);
        openDeckButton = button("DroidDeck 열기", CARD, TEXT, 60);
        sendButton = button("당근으로 보내기", ACCENT, Color.WHITE, 60);
        sendButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams ob = lp(0, dp(60), 2);
        ob.rightMargin = dp(8);
        bottom.addView(openDeckButton, ob);
        bottom.addView(sendButton, lp(0, dp(60), 3));
        root.addView(bottom);
        openDeckButton.setOnClickListener(v -> openDroidDeck());
        sendButton.setOnClickListener(v -> send());
        return root;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        pingLoop.run();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(pingLoop);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        thumbs.shutdownNow();
        net.shutdownNow();
    }

    String defaultChapterName() {
        return "원고_" + new SimpleDateFormat("MMdd_HHmm", Locale.KOREA).format(new Date());
    }

    // ------------------------------------------------------------------ 고르기

    void pickFromGallery() {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
            i.setType("image/*");
            i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(i, REQ_GALLERY);
        } catch (Exception e) {
            pickFromFiles();
        }
    }

    void pickFromFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/zip", "application/x-cbz", "application/vnd.comicbook+zip", "application/pdf"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_FILES);
        } catch (Exception e) {
            Toast.makeText(this, "파일 앱을 열 수 없습니다.", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int k = 0; k < clip.getItemCount(); k++) uris.add(clip.getItemAt(k).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        addUris(uris);
    }

    @SuppressWarnings("deprecation")
    void handleShareIntent(Intent intent) {
        if (intent == null) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        if (!uris.isEmpty()) {
            intent.setAction(Intent.ACTION_MAIN); // 화면 회전 등으로 두 번 추가되지 않게
            if (tabs[0] != null) showTab(1);
            addUris(uris);
        }
    }

    void addUris(List<Uri> uris) {
        if (sending || uris.isEmpty()) return;
        resultText.setVisibility(View.GONE);
        ContentResolver cr = getContentResolver();
        int added = 0;
        for (Uri u : uris) {
            boolean dup = false;
            for (Item it : items) if (it.uri.equals(u)) { dup = true; break; }
            if (dup) continue;
            Item it = new Item(u);
            try (Cursor c = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int si = c.getColumnIndex(OpenableColumns.SIZE);
                    if (ni >= 0 && !c.isNull(ni)) it.name = c.getString(ni);
                    if (si >= 0 && !c.isNull(si)) it.size = c.getLong(si);
                }
            } catch (Exception ignored) {
            }
            String m = cr.getType(u);
            it.mime = m == null ? "" : m;
            if (it.name == null || it.name.isEmpty()) it.name = u.getLastPathSegment() == null ? "image" : u.getLastPathSegment();
            items.add(it);
            loadThumb(it);
            added++;
        }
        applySort();
        if (added > 0) Toast.makeText(this, added + "장을 추가했어요", Toast.LENGTH_SHORT).show();
    }

    void loadThumb(Item it) {
        if (!it.mime.startsWith("image/")) return;
        thumbs.execute(() -> {
            try {
                ContentResolver cr = getContentResolver();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                try (InputStream in = cr.openInputStream(it.uri)) { BitmapFactory.decodeStream(in, null, o); }
                int target = dp(140);
                int sample = 1;
                while (o.outWidth / (sample * 2) >= target && o.outHeight / (sample * 2) >= target) sample *= 2;
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                Bitmap b;
                try (InputStream in = cr.openInputStream(it.uri)) { b = BitmapFactory.decodeStream(in, null, o2); }
                if (b != null) main.post(() -> { it.thumb = b; adapter.notifyDataSetChanged(); });
            } catch (Exception ignored) {
            }
        });
    }

    /** 파일 이름 속 숫자를 숫자로 비교 (page2 < page10) */
    static int naturalCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i, sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (na.length() != nb.length()) return na.length() - nb.length();
                int c = na.compareTo(nb);
                if (c != 0) return c;
            } else {
                int c = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    void applySort() {
        if (sortByName) Collections.sort(items, (x, y) -> naturalCompare(x.name, y.name));
        refresh();
    }

    void refresh() {
        int done = 0;
        for (Item it : items) if (it.state == 2) done++;
        countText.setText(items.size() + "장" + (done > 0 ? "  ·  " + done + "장 보냄" : ""));
        sortButton.setText(sortByName ? "순서: 파일 이름순" : "순서: 고른 순서");
        emptyText.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        sendButton.setEnabled(!sending && !items.isEmpty());
        sendButton.setAlpha(sendButton.isEnabled() ? 1f : 0.45f);
        sendButton.setText(sending ? "보내는 중…" : "당근으로 보내기");
        adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------ 연결

    final Runnable pingLoop = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            if (!sending) net.execute(() -> {
                boolean ok = false;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/ping").openConnection();
                    c.setConnectTimeout(1200);
                    c.setReadTimeout(1500);
                    ok = c.getResponseCode() == 200 && readAll(c.getInputStream()).contains("carrot-droiddeck-inbox");
                    c.disconnect();
                } catch (Exception ignored) {
                }
                boolean fin = ok;
                main.post(() -> setConnected(fin));
            });
            main.postDelayed(this, 3000);
        }
    };

    void setConnected(boolean ok) {
        boolean changed = ok != connected;
        connected = ok;
        status.setText(ok ? "● 당근 켜짐" : "● 당근 꺼짐");
        status.setTextColor(ok ? OK : ERR);
        updateHome();
        if (changed && ok && currentTab == 2) loadConfig();
    }

    static String readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    void openDroidDeck() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(DROIDDECK_PACKAGE);
        if (launch == null) {
            Toast.makeText(this, "DroidDeck 앱을 찾지 못했어요. 설치 페이지를 엽니다.", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + DROIDDECK_PACKAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + DROIDDECK_PACKAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
    }

    // ------------------------------------------------------------------ 보내기

    void send() {
        if (sending || items.isEmpty()) return;
        if (!connected) {
            resultText.setBackground(round(0xFF2A1C1C, 12, 0xFF5A2F2F));
            resultText.setText("DroidDeck이 꺼져 있어요.\n\n1) 'DroidDeck 열기'를 누르고\n2) 터미널에서  bash ~/carrot.sh  로 당근을 실행한 뒤\n3) 다시 '당근으로 보내기'를 누르세요.\n\n(당근 없이 받기만: bash ~/carrot.sh inbox)");
            resultText.setVisibility(View.VISIBLE);
            return;
        }
        String chapter = chapterInput.getText().toString().trim();
        if (chapter.isEmpty()) {
            chapter = defaultChapterName();
            chapterInput.setText(chapter);
        }
        final String batch = chapter;
        sending = true;
        resultText.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        progress.setMax(items.size());
        progress.setProgress(0);
        for (Item it : items) if (it.state != 2) it.state = 0;
        refresh();
        final List<Item> snapshot = new ArrayList<>(items);
        net.execute(() -> {
            int ok = 0, fail = 0;
            String folder = null, lastError = null;
            for (int idx = 0; idx < snapshot.size(); idx++) {
                Item it = snapshot.get(idx);
                final int pos = idx;
                main.post(() -> { it.state = 1; adapter.notifyDataSetChanged(); });
                try {
                    JSONObject r = upload(it, batch, idx);
                    if (r.optBoolean("ok")) {
                        ok++;
                        folder = r.optString("folder", folder);
                        main.post(() -> it.state = 2);
                    } else {
                        fail++;
                        lastError = r.optString("error", "알 수 없는 오류");
                        main.post(() -> it.state = 3);
                    }
                } catch (Exception e) {
                    fail++;
                    lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                    main.post(() -> it.state = 3);
                }
                main.post(() -> { progress.setProgress(pos + 1); refresh(); });
            }
            final int fOk = ok, fFail = fail;
            final String fFolder = folder, fErr = lastError;
            main.post(() -> finishSend(fOk, fFail, fFolder, fErr));
        });
    }

    JSONObject upload(Item it, String batch, int index) throws Exception {
        ContentResolver cr = getContentResolver();
        byte[] data = null;
        long length = it.size;
        if (length <= 0) { // 크기를 모르면 메모리로 읽어서 길이 확인
            try (InputStream in = cr.openInputStream(it.uri)) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                data = bo.toByteArray();
                length = data.length;
            }
        }
        String q = "/upload?batch=" + URLEncoder.encode(batch, "UTF-8")
                + "&file=" + URLEncoder.encode(it.name, "UTF-8")
                + "&index=" + index;
        HttpURLConnection c = (HttpURLConnection) new URL(SERVER + q).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(60000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", it.mime.isEmpty() ? "application/octet-stream" : it.mime);
        c.setFixedLengthStreamingMode(length);
        try (OutputStream out = c.getOutputStream()) {
            if (data != null) {
                out.write(data);
            } else {
                try (InputStream in = cr.openInputStream(it.uri)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
        }
        int code = c.getResponseCode();
        String body = readAll(code < 400 ? c.getInputStream() : c.getErrorStream());
        c.disconnect();
        return new JSONObject(body);
    }

    void finishSend(int ok, int fail, String folder, String err) {
        sending = false;
        progress.setVisibility(View.GONE);
        StringBuilder sb = new StringBuilder();
        if (ok > 0) {
            sb.append("✔ ").append(ok).append("장을 보냈어요.\n\n");
            sb.append("DroidDeck 폴더: ").append(folder == null ? "C:\\CarrotInbox" : folder).append("\n\n");
            sb.append("당근망가번역기에서\n  '새 원본 추가' → 위 폴더를 고르면\n  페이지 순서(001, 002 …)대로 들어갑니다.");
        }
        if (fail > 0) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("✘ ").append(fail).append("장은 실패했어요. (빨간 표시)\n").append(err == null ? "" : err);
        }
        boolean good = fail == 0;
        resultText.setBackground(good ? round(0xFF1C2A1E, 12, 0xFF2F5A35) : round(0xFF2A1C1C, 12, 0xFF5A2F2F));
        resultText.setText(sb.toString());
        resultText.setVisibility(View.VISIBLE);
        if (good) chapterInput.setText(defaultChapterName());
        refresh();
    }

    // ------------------------------------------------------------------ 미리보기 칸

    static final class SquareFrame extends FrameLayout {
        SquareFrame(Context c) { super(c); }
        @Override
        protected void onMeasure(int w, int h) { super.onMeasure(w, w); }
    }

    final class ItemAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int p) { return items.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            SquareFrame cell;
            ImageView img;
            TextView badge, label, mark;
            if (convert == null) {
                cell = new SquareFrame(MainActivity.this);
                cell.setBackground(round(CARD, 10, LINE));
                cell.setClipToOutline(true);
                img = new ImageView(MainActivity.this);
                img.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                label = text("", 12, SUB, false);
                label.setGravity(Gravity.CENTER);
                label.setPadding(dp(6), dp(6), dp(6), dp(6));
                cell.addView(label, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                badge = text("", 12, Color.WHITE, true);
                badge.setBackground(round(0xCC000000, 8, 0));
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
                bp.setMargins(dp(5), dp(5), 0, 0);
                cell.addView(badge, bp);
                mark = text("", 14, Color.WHITE, true);
                mark.setPadding(dp(7), dp(2), dp(7), dp(2));
                FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
                mp.setMargins(0, 0, dp(5), dp(5));
                cell.addView(mark, mp);
                cell.setTag(new View[]{img, label, badge, mark});
            } else {
                cell = (SquareFrame) convert;
            }
            View[] v = (View[]) cell.getTag();
            img = (ImageView) v[0];
            label = (TextView) v[1];
            badge = (TextView) v[2];
            mark = (TextView) v[3];
            Item it = items.get(pos);
            img.setImageBitmap(it.thumb);
            label.setText(it.thumb == null ? it.name : "");
            badge.setText(String.valueOf(pos + 1));
            switch (it.state) {
                case 1: mark.setText("…"); mark.setBackground(round(ACCENT, 8, 0)); mark.setVisibility(View.VISIBLE); break;
                case 2: mark.setText("✓"); mark.setBackground(round(OK, 8, 0)); mark.setVisibility(View.VISIBLE); break;
                case 3: mark.setText("!"); mark.setBackground(round(ERR, 8, 0)); mark.setVisibility(View.VISIBLE); break;
                default: mark.setVisibility(View.GONE);
            }
            img.setAlpha(it.state == 2 ? 0.55f : 1f);
            return cell;
        }
    }
}
