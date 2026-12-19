package io.github.carrotdroiddeck.send;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 당근망가번역기 for DroidDeck
 *
 * 1) 시작 화면: DroidDeck 안의 도우미(carrot.sh가 띄운 127.0.0.1:38517)에게 당근을 켜 달라고 하고
 *    당근 창이 실제로 뜬 것을 확인한 뒤에 본 화면을 보여 준다.
 * 2) 본 화면: 당근 첫 화면·설정 화면을 폰 크기로 옮긴 것. 원고는 갤러리/내 파일에서 골라
 *    C:\CarrotInbox\<화 이름>\ 로 보내고, 설정은 당근 settings.json 에 반영한다.
 */
public class MainActivity extends Activity {

    static final String SERVER = "http://127.0.0.1:38517";
    static final String DROIDDECK_PACKAGE = "com.droiddeck.launcher";
    static final int REQ_GALLERY = 1;
    static final int REQ_FILES = 2;
    static final int REQ_DECK_TREE = 3;
    static final int HELPER_MIN_VERSION = 4;

    // 당근 앱과 같은 색 (src/renderer 의 palette)
    static final int BG = 0xFF101113;        // neutral-950
    static final int RAIL = 0xFF17181B;      // neutral-900
    static final int CARD = 0xFF1D1F22;      // neutral-850
    static final int ELEV = 0xFF25272B;      // neutral-800
    static final int LINE = 0xFF303237;      // neutral-750
    static final int TEXT = 0xFFE8E9EB;      // neutral-100
    static final int DIM = 0xFFBFC1C5;       // neutral-300
    static final int SUB = 0xFF9DA0A6;       // neutral-400
    static final int ACCENT = 0xFFA64E36;    // accent-600
    static final int ACCENT_BD = 0xFFCF7152; // accent-500
    static final int ACCENT_SOFT = 0x2BA64E36;
    static final int OK = 0xFF5DBB74;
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
    final ExecutorService poll = Executors.newSingleThreadExecutor();

    TextView status, countText, emptyText, resultText;
    EditText chapterInput;
    Button sendButton, sortButton, clearButton, openDeckButton;
    ProgressBar progress;
    GridView grid;
    ItemAdapter adapter;
    boolean connected = false;   // 도우미 응답 있음
    String carrot = "unknown";  // off / preparing / starting / running
    boolean installed = false;
    int helperVersion = 0;
    String progressText = "";
    boolean sending = false;
    boolean sortByName = true;
    boolean resumed = false;
    boolean autoSendAfterPick = false;

    // ------------------------------------------------------------------ 화면 도구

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
        t.setLineSpacing(0, 1.15f);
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
        b.setBackground(round(bg, 10, bg == ACCENT ? ACCENT_BD : (bg == BG || bg == RAIL ? 0 : LINE)));
        b.setStateListAnimator(null);
        b.setMinHeight(dp(heightDp));
        b.setPadding(dp(12), 0, dp(12), 0);
        return b;
    }

    LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    void addFull(LinearLayout parent, View v, int heightDp, int topDp) {
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp), 0);
        p.topMargin = dp(topDp);
        parent.addView(v, p);
    }

    LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 12, LINE));
        c.setPadding(dp(16), dp(14), dp(16), dp(16));
        if (title != null) {
            TextView t = text(title, 16, TEXT, true);
            t.setPadding(0, 0, 0, dp(8));
            c.addView(t);
        }
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        p.bottomMargin = dp(12);
        parent.addView(c, p);
        return c;
    }

    View scrollPage(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(20));
        sv.addView(content);
        return sv;
    }

    TextView sectionLabel(LinearLayout parent, String s) {
        TextView t = text(s, 13, SUB, true);
        t.setPadding(dp(4), dp(14), 0, dp(8));
        parent.addView(t);
        return t;
    }

    // ------------------------------------------------------------------ 명령 (터미널용)

    static final String INSTALL_CMD =
            "curl -fsSLo ~/carrot.sh https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/carrot.sh && bash ~/carrot.sh";
    static final String FIX_CMD = "bash ~/carrot.sh stop && bash ~/carrot.sh";
    static final String LOGIN_CMD = "bash ~/carrot.sh login";

    // ------------------------------------------------------------------ 뼈대: 시작 화면 ↔ 본 화면

    FrameLayout rootFrame;
    View gateView, appView;
    boolean inApp = false;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(BG);
        rootFrame.setFitsSystemWindows(true);
        ensureMailboxes();
        gateView = buildGate();
        appView = buildApp();
        rootFrame.addView(appView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        rootFrame.addView(gateView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootFrame);
        showGate();
        refresh();
        if (!handleWatchIntent(getIntent()) && !handleInstallStatus(getIntent())) handleShareIntent(getIntent());
    }

    void showGate() {
        inApp = false;
        gateLaunchAt = 0;
        gateView.setVisibility(View.VISIBLE);
        appView.setVisibility(View.GONE);
        updateGate();
    }

    void enterApp() {
        if (inApp) return;
        inApp = true;
        gateView.setVisibility(View.GONE);
        appView.setVisibility(View.VISIBLE);
        if (!items.isEmpty() && currentTab != 1) showTab(1);
        else showTab(currentTab);
    }

    // ------------------------------------------------------------------ 시작 화면 (당근 실행 확인)

    TextView gateTitle, gateDetail, gateStep1, gateStep2, gateStep3;
    ProgressBar gateSpinner;
    TextView gateBattery;
    Button gatePrimary, gateSecondary;
    Runnable gatePrimaryAction, gateSecondaryAction;
    long gateLaunchAt = 0;          // 마지막으로 '당근 켜기'를 요청한 시각
    boolean deckOpenedOnce = false; // DroidDeck 자동 열기는 한 번만

    View buildGate() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(28), dp(56), dp(28), dp(24));
        c.setBackgroundColor(BG);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        c.addView(logo, new LinearLayout.LayoutParams(dp(88), dp(88)));
        TextView name = text("당근망가번역기", 26, TEXT, true);
        name.setPadding(0, dp(14), 0, 0);
        c.addView(name);
        TextView sub = text("for DroidDeck", 14, SUB, false);
        c.addView(sub);

        gateSpinner = new ProgressBar(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(44), dp(44));
        sp.topMargin = dp(36);
        c.addView(gateSpinner, sp);

        gateTitle = text("", 19, TEXT, true);
        gateTitle.setGravity(Gravity.CENTER);
        gateTitle.setPadding(0, dp(18), 0, dp(6));
        c.addView(gateTitle);
        gateDetail = text("", 14, DIM, false);
        gateDetail.setGravity(Gravity.CENTER);
        c.addView(gateDetail);

        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.VERTICAL);
        steps.setBackground(round(CARD, 12, LINE));
        steps.setPadding(dp(16), dp(12), dp(16), dp(12));
        gateStep1 = text("", 15, SUB, false);
        gateStep2 = text("", 15, SUB, false);
        gateStep3 = text("", 15, SUB, false);
        gateStep2.setPadding(0, dp(8), 0, dp(8));
        steps.addView(gateStep1);
        steps.addView(gateStep2);
        steps.addView(gateStep3);
        LinearLayout.LayoutParams stp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        stp.topMargin = dp(24);
        c.addView(steps, stp);

        gatePrimary = button("", ACCENT, Color.WHITE, 56);
        gatePrimary.setOnClickListener(v -> { if (gatePrimaryAction != null) gatePrimaryAction.run(); });
        addFull(c, gatePrimary, 56, 20);
        gateSecondary = button("", CARD, TEXT, 50);
        gateSecondary.setOnClickListener(v -> { if (gateSecondaryAction != null) gateSecondaryAction.run(); });
        addFull(c, gateSecondary, 50, 10);

        gateBattery = text("DroidDeck이 자꾸 꺼지면: 계속 켜 두기 설정", 14, ACCENT_BD, true);
        gateBattery.setPadding(dp(12), dp(18), dp(12), 0);
        gateBattery.setOnClickListener(v -> openDeckBatterySettings());
        c.addView(gateBattery);
        TextView skip = text("기다리지 않고 들어가기", 14, SUB, false);
        skip.setPadding(dp(12), dp(18), dp(12), dp(8));
        skip.setOnClickListener(v -> enterApp());
        c.addView(skip);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(BG);
        sv.addView(c);
        return sv;
    }

    void stepLine(TextView t, int state, String label) {
        // state: 0 대기, 1 진행 중, 2 완료, 3 문제
        String mark = state == 2 ? "✔  " : state == 1 ? "●  " : state == 3 ? "✘  " : "○  ";
        t.setText(mark + label);
        t.setTextColor(state == 2 ? OK : state == 1 ? TEXT : state == 3 ? ERR : SUB);
    }

    void gateButtons(String primary, Runnable pa, String secondary, Runnable sa) {
        gatePrimary.setVisibility(primary == null ? View.GONE : View.VISIBLE);
        gatePrimary.setText(primary == null ? "" : primary);
        gatePrimaryAction = pa;
        gateSecondary.setVisibility(secondary == null ? View.GONE : View.VISIBLE);
        gateSecondary.setText(secondary == null ? "" : secondary);
        gateSecondaryAction = sa;
    }

    void updateGate() {
        if (inApp || gateTitle == null) return;
        boolean deck = droidDeckInstalled();
        gateSpinner.setVisibility(View.VISIBLE);
        if (!deck) {
            gateSpinner.setVisibility(View.GONE);
            stepLine(gateStep1, 3, "DroidDeck 앱");
            stepLine(gateStep2, 0, "당근 도우미 연결");
            stepLine(gateStep3, 0, "당근망가번역기 실행");
            gateTitle.setText("DroidDeck 앱이 필요해요");
            gateDetail.setText("당근망가번역기는 DroidDeck 안에서 실행돼요.\n먼저 DroidDeck을 설치해 주세요.");
            gateButtons("DroidDeck 설치하러 가기", this::openDroidDeck, null, null);
            return;
        }
        stepLine(gateStep1, 2, "DroidDeck 앱");
        if (!connected && Build.VERSION.SDK_INT >= 30 && (!carrotOnPhone() || setupRunning(setupStatus()))) {
            JSONObject st = allFiles() ? setupStatus() : null;
            if (!allFiles()) {
                gateSpinner.setVisibility(View.GONE);
                stepLine(gateStep2, 1, "당근 설치 (터미널 필요 없음)");
                stepLine(gateStep3, 0, "당근망가번역기 실행");
                gateTitle.setText("처음 설치: 스위치 하나만 켜 주세요");
                gateDetail.setText("앱이 당근 설치 파일을 폰 저장소(Download/CarrotMangaTranslator)에 넣어 둘 수 있게 '모든 파일 접근'을 켜 주세요.\n켜고 뒤로 가기를 누르면 돼요.");
                gateButtons("모든 파일 접근 켜기", () -> { afterDeckTree = null; openAllFilesSettings(); }, null, null);
                return;
            }
            if (setupRunning(st)) {
                stepLine(gateStep2, 1, "당근 설치 중 " + st.optInt("pct", 0) + "%");
                stepLine(gateStep3, 0, "당근망가번역기 실행");
                gateTitle.setText("당근을 설치하고 있어요 · " + st.optInt("pct", 0) + "%");
                gateDetail.setText(st.optString("msg", "") + "\n\n처음 한 번만 해요. 수백 MB를 받아서 10~30분쯤 걸려요 (와이파이 추천).\n"
                        + (bgOk() ? "이 앱에서 기다려도 돼요." : "DroidDeck이 쉬면 설치도 멈춰요. 'DroidDeck이 쉬지 않게'를 먼저 해 두세요."));
                if (bgOk()) gateButtons(null, null, null, null);
                else gateButtons("DroidDeck이 쉬지 않게 (같이 하기)", this::startBgGuide, null, null);
                return;
            }
            gateSpinner.setVisibility(View.GONE);
            stepLine(gateStep3, 0, "당근망가번역기 실행");
            if (st != null && "fail".equals(st.optString("state"))) {
                stepLine(gateStep2, 3, "당근 설치 실패");
                gateTitle.setText("당근 설치가 멈췄어요");
                gateDetail.setText(st.optString("msg", "") + "\n\n'다시 시도'를 누르면 받던 데서 이어서 해요.");
                gateButtons("다시 시도", () -> { noReturnOnce = true; openDeckLink(); }, "게임 추가 안내 다시 보기", this::startAddGameGuide);
                return;
            }
            stepLine(gateStep2, 1, "당근 설치 (터미널 필요 없음)");
            if (gameOk() || (st != null && "done".equals(st.optString("state")))) {
                gateTitle.setText("당근을 켜 주세요");
                gateDetail.setText("DroidDeck에 추가한 당근을 켜면 설치가 자동으로 시작돼요.");
                gateButtons("당근 열기", () -> { noReturnOnce = true; openDeckLink(); }, "게임 추가 안내 다시 보기", this::startAddGameGuide);
            } else {
                gateTitle.setText("처음 설치 (터미널 필요 없음)");
                gateDetail.setText("1) DroidDeck에 당근을 게임으로 추가해요. 안내 카드가 누를 곳을 하나씩 알려 줘요.\n2) 추가한 당근을 켜면 당근 설치가 자동으로 시작돼요.\n\n설치 진행 상황은 이 앱에 보여요.");
                gateButtons("같이 하기 (게임 추가)", this::startAddGameGuide, "DroidDeck 열기", this::openDroidDeckHome);
            }
            return;
        }
        if (!connected && deckDirect()) {
            // DroidDeck 게임 방식: 링크로 당근을 바로 띄움 (데스크톱·도우미 없이)
            stepLine(gateStep2, 2, "DroidDeck 게임으로 연결됨");
            stepLine(gateStep3, 1, "당근망가번역기 바로 실행");
            gateTitle.setText("DroidDeck에서 당근을 여는 중");
            gateDetail.setText("DroidDeck이 당근을 바로 띄워요. 당근 창이 뜨면 이 앱으로 언제든 돌아와 원고를 보낼 수 있어요.\n\nDroidDeck 첫 화면만 보이면 아직 당근을 '게임 추가'하지 않은 거예요 → 설정 → DroidDeck 게임으로 바로 실행 (2·3번).");
            gateButtons("당근 열기", this::resumeDroidDeck, "게임 추가 방법 보기", () -> { enterApp(); openSection("deckgame", "DroidDeck 게임으로 바로 실행"); });
            if (!deckOpenedOnce && resumed) {
                deckOpenedOnce = true;
                main.postDelayed(() -> { if (!connected && !inApp && resumed) resumeDroidDeck(); }, 800);
            }
            return;
        }
        if (!connected) {
            stepLine(gateStep2, 1, "당근 도우미 연결 (DroidDeck 켜는 중)");
            stepLine(gateStep3, 0, "당근망가번역기 실행");
            gateTitle.setText("DroidDeck을 켜고 있어요");
            gateDetail.setText("DroidDeck 바탕화면이 뜨면 당근이 자동으로 켜져요.\n바탕화면이 보이면 이 앱으로 돌아와 주세요.");
            gateButtons("DroidDeck 열기", this::openDroidDeck, "당근 열기 (게임으로)", () -> { noReturnOnce = true; openDeckLink(); });
            if (!deckOpenedOnce && resumed) {
                deckOpenedOnce = true;
                main.postDelayed(() -> { if (!connected && !inApp && resumed) openDroidDeck(); }, 1500);
            }
            return;
        }
        stepLine(gateStep2, 2, "당근 도우미 연결");
        if (helperVersion < HELPER_MIN_VERSION) {
            gateSpinner.setVisibility(View.GONE);
            stepLine(gateStep3, 3, "당근망가번역기 실행 (업데이트 필요)");
            gateTitle.setText("DroidDeck 쪽 업데이트가 필요해요");
            gateDetail.setText("당근 실행 확인을 고친 새 carrot.sh 가 필요해요.\n당근을 닫고, 버튼을 누른 뒤 DroidDeck 터미널에 붙여넣어 주세요.\n이번이 마지막이에요. 다음부터는 carrot.sh 가 스스로 업데이트해요.");
            gateButtons("업데이트 명령 복사 + DroidDeck 열기", () -> copyAndOpen(INSTALL_CMD, "업데이트 명령을 복사했어요. 터미널에 붙여넣고 Enter."), null, null);
            return;
        }
        switch (carrot) {
            case "running":
                stepLine(gateStep3, 2, "당근망가번역기 실행");
                gateTitle.setText("당근이 켜졌어요");
                gateDetail.setText("");
                gateButtons(null, null, null, null);
                enterApp();
                return;
            case "starting":
                stepLine(gateStep3, 1, "당근망가번역기 실행 (창 여는 중)");
                gateTitle.setText("당근 창을 여는 중…");
                gateDetail.setText("보통 30초~1분 걸려요. 창이 뜨면 자동으로 넘어가요.");
                break;
            case "preparing":
                stepLine(gateStep3, 1, installed ? "당근망가번역기 실행 (준비 중)" : "당근망가번역기 설치 중");
                gateTitle.setText(installed ? "당근을 준비하고 있어요" : "당근을 설치하고 있어요");
                gateDetail.setText(installed ? "Proton(Windows 실행기)을 준비하는 중이에요. 1~3분 걸릴 수 있어요."
                        : "처음 한 번은 내려받기·설치로 10~20분 걸려요.");
                if (!progressText.isEmpty()) gateDetail.append("\n\n지금: " + progressText);
                break;
            default: { // off: 켜기 요청
                stepLine(gateStep3, 1, "당근망가번역기 실행 요청");
                gateTitle.setText("당근을 켜는 중…");
                gateDetail.setText("");
                long now = System.currentTimeMillis();
                if (now - gateLaunchAt > 25000) {
                    gateLaunchAt = now;
                    requestLaunch();
                }
            }
        }
        gateButtons(null, null, "DroidDeck 화면 보기", this::openDroidDeck);
    }

    void requestLaunch() {
        if ("game".equals(helperSession)) { openDeckLink(); return; }   // 게임 방식: DroidDeck이 실행기를 켬
        net.execute(() -> {
            try {
                JSONObject j = postJson("/launch", null);
                main.post(() -> {
                    if (!j.optBoolean("ok")) Toast.makeText(this, j.optString("error", "당근을 켜지 못했어요"), Toast.LENGTH_LONG).show();
                    else { carrot = j.optString("carrot", carrot); updateGate(); }
                });
            } catch (Exception e) {
                main.post(() -> Toast.makeText(this, "당근 켜기 요청 실패: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    void restartCarrot() {
        new AlertDialog.Builder(this)
                .setTitle("당근 다시 켜기")
                .setMessage("바꾼 설정을 적용하려고 당근을 껐다 켭니다.\n작업 중이던 내용이 있으면 당근에서 먼저 저장해 주세요.")
                .setPositiveButton("다시 켜기", (d, w) -> net.execute(() -> {
                    try {
                        if (!connected) throw new Exception("not connected");
                        postJson("/restart", null);
                        main.post(() -> { carrot = "preparing"; showGate(); gateLaunchAt = System.currentTimeMillis(); updateGate(); });
                    } catch (Exception e) {
                        // DroidDeck이 쉬는 중: 우편함에 '다시 켜기'를 남기고 DroidDeck을 열면, 깨어나자마자 도우미가 처리
                        boolean ok = false;
                        try {
                            Uri u = mailbox(BOX_SETTINGS, "{\"changes\":{}}");
                            if (u != null) {
                                String t = readUri(u);
                                JSONObject box;
                                try { box = new JSONObject(t == null || t.trim().isEmpty() ? "{}" : t); } catch (Exception e2) { box = new JSONObject(); }
                                box.put("restart", System.currentTimeMillis());
                                ok = writeUri(u, box.toString());
                            }
                        } catch (Exception ignored) {
                        }
                        final boolean fok = ok;
                        main.post(() -> {
                            Toast.makeText(this, fok ? "DroidDeck을 열면 당근이 설정을 적용해 다시 켜져요." : "다시 켜기 요청을 남기지 못했어요.", Toast.LENGTH_LONG).show();
                            if (fok) resumeDroidDeck();
                        });
                    }
                }))
                .setNegativeButton("나중에", null)
                .show();
    }

    // ------------------------------------------------------------------ 본 화면 (아래 탭 3개)

    FrameLayout pages;
    View[] pageViews = new View[3];
    Button[] tabs = new Button[3];
    int currentTab = 0;
    TextView homeBanner, loginBanner;
    String helperSession = "desktop"; // desktop: 데스크톱에서 켠 당근 / game: DroidDeck 게임 방식
    String loginUrl = null;            // 당근이 최근 연 로그인 주소 (Claude·Codex)
    long loginAt = 0;
    AlertDialog loginDialog;

    View buildApp() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        // 머리글 (당근 상단 막대처럼)
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(RAIL);
        header.setPadding(dp(14), dp(12), dp(14), dp(12));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        header.addView(logo, new LinearLayout.LayoutParams(dp(30), dp(30)));
        TextView title = text("당근망가번역기", 18, TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        header.addView(title, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status = text("확인 중…", 12, SUB, true);
        status.setPadding(dp(10), dp(5), dp(10), dp(5));
        status.setBackground(round(CARD, 20, LINE));
        status.setOnClickListener(v -> {
            if (!connected && deckDirect()) resumeDroidDeck();
            else if (!"running".equals(carrot)) showGate();
            else openDroidDeck();
        });
        header.addView(status);
        root.addView(header);
        View hl = new View(this);
        hl.setBackgroundColor(LINE);
        root.addView(hl, lp(ViewGroup.LayoutParams.MATCH_PARENT, 1, 0));

        pages = new FrameLayout(this);
        pageViews[0] = buildHomePage();
        pageViews[1] = buildSendPage();
        pageViews[2] = buildSettingsPage();
        for (View v : pageViews) pages.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(pages, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        View nl = new View(this);
        nl.setBackgroundColor(LINE);
        root.addView(nl, lp(ViewGroup.LayoutParams.MATCH_PARENT, 1, 0));
        LinearLayout nav = new LinearLayout(this);
        nav.setBackgroundColor(RAIL);
        nav.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] names = {"홈", "원고", "설정"};
        for (int k = 0; k < 3; k++) {
            final int idx = k;
            Button b = button(names[k], RAIL, SUB, 50);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setOnClickListener(v -> showTab(idx));
            tabs[k] = b;
            nav.addView(b, lp(0, dp(50), 1));
        }
        root.addView(nav);
        return root;
    }

    void showTab(int idx) {
        currentTab = idx;
        for (int k = 0; k < 3; k++) {
            pageViews[k].setVisibility(k == idx ? View.VISIBLE : View.GONE);
            tabs[k].setTextColor(k == idx ? Color.WHITE : SUB);
            tabs[k].setBackground(round(k == idx ? ELEV : RAIL, 10, 0));
        }
        if (idx == 0) updateHome();
        if (idx == 2) { showSettingsList(); loadSettings(); }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (inApp && currentTab == 2 && settingsDetail != null && settingsDetail.getVisibility() == View.VISIBLE) { showSettingsList(); return; }
        if (inApp && currentTab != 0) { showTab(0); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ 홈 (당근 첫 화면과 같은 구성)

    View buildHomePage() {
        LinearLayout c = new LinearLayout(this);

        homeBanner = text("", 14, TEXT, false);
        homeBanner.setBackground(round(0xFF2A1C1C, 10, 0xFF5A2F2F));
        homeBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        homeBanner.setVisibility(View.GONE);
        homeBanner.setOnClickListener(v -> showGate());
        LinearLayout.LayoutParams bp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        bp.bottomMargin = dp(12);
        c.addView(homeBanner, bp);
        loginBanner = text("", 14, TEXT, true);
        loginBanner.setBackground(round(ACCENT_SOFT, 10, ACCENT_BD));
        loginBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        loginBanner.setVisibility(View.GONE);
        loginBanner.setOnClickListener(v -> openLoginUrl());
        LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(-1, -2);
        lbp.topMargin = dp(8);
        c.addView(loginBanner, lbp);
        setupBox = new LinearLayout(this);
        setupBox.setOrientation(LinearLayout.VERTICAL);
        setupBox.setBackground(round(CARD, 12, ACCENT_BD));
        setupBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        setupBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-1, -2);
        sbp.topMargin = dp(8);
        c.addView(setupBox, sbp);
        jobsBox = new LinearLayout(this);
        jobsBox.setOrientation(LinearLayout.VERTICAL);
        jobsBox.setBackground(round(CARD, 12, 0xFF2F5A35));
        jobsBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        jobsBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams jbp = new LinearLayout.LayoutParams(-1, -2);
        jbp.topMargin = dp(8);
        c.addView(jobsBox, jbp);

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(8), dp(28), dp(8), dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        hero.addView(logo, new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView t = text("망가 번역을 시작해요", 24, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(16), 0, dp(8));
        hero.addView(t);
        TextView d = text("이미지·폴더·ZIP을 가져와 작품과 화 단위로 저장하고, 페이지별로 번역·인페인팅·편집할 수 있어요.", 15, DIM, false);
        d.setGravity(Gravity.CENTER);
        hero.addView(d);
        c.addView(hero);

        Button add = button("＋  새 원본 추가", ACCENT, Color.WHITE, 58);
        add.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        add.setOnClickListener(v -> startNewOriginal(false));
        addFull(c, add, 58, 24);

        LinearLayout row = new LinearLayout(this);
        Button multi = button("여러 화 추가", CARD, TEXT, 52);
        multi.setOnClickListener(v -> startNewOriginal(true));
        LinearLayout.LayoutParams h1 = lp(0, dp(52), 1);
        h1.rightMargin = dp(5);
        row.addView(multi, h1);
        Button imp = button("작업 가져오기", CARD, TEXT, 52);
        imp.setOnClickListener(v -> importWork());
        LinearLayout.LayoutParams h2 = lp(0, dp(52), 1);
        h2.leftMargin = dp(5);
        row.addView(imp, h2);
        LinearLayout.LayoutParams rp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        rp.topMargin = dp(10);
        c.addView(row, rp);
        Button set = button("설정 열기", CARD, TEXT, 52);
        set.setOnClickListener(v -> showTab(2));
        addFull(c, set, 52, 10);

        sectionLabel(c, "이렇게 진행돼요");
        homeStep(c, "1", "번역 엔진 설정", "모델·OCR·하드웨어를 먼저 확인하세요.", () -> showTab(2));
        homeStep(c, "2", "원본 가져오기", "갤러리나 내 파일에서 페이지를 골라 당근으로 보냅니다.", () -> startNewOriginal(false));
        homeStep(c, "3", "번역 & 편집", "당근 화면에서 '새 원본 추가' → C:\\CarrotInbox 폴더를 고르고 번역하세요.", this::openDroidDeck);

        sectionLabel(c, "도움말");
        LinearLayout help = card(c, null);
        Button open = button("당근 화면 보기 (DroidDeck 열기)", CARD, TEXT, 50);
        open.setOnClickListener(v -> openDroidDeck());
        addFull(help, open, 50, 0);
        Button fix = button("당근이 멈췄을 때: 다시 시작 명령 복사", CARD, TEXT, 50);
        fix.setOnClickListener(v -> copyAndOpen(FIX_CMD, "다시 시작 명령을 복사했어요. 터미널에 붙여넣으세요."));
        addFull(help, fix, 50, 8);
        Button login = button("Claude 로그인 창이 안 뜰 때: 명령 복사", CARD, TEXT, 50);
        login.setOnClickListener(v -> copyAndOpen(LOGIN_CMD, "로그인 명령을 복사했어요. 새 터미널에 붙여넣으세요."));
        addFull(help, login, 50, 8);
        return scrollPage(c);
    }

    void homeStep(LinearLayout parent, String num, String title, String desc, Runnable onClick) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(round(CARD, 12, LINE));
        r.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView n = text(num, 15, ACCENT_BD, true);
        n.setGravity(Gravity.CENTER);
        n.setBackground(round(ACCENT_SOFT, 16, 0));
        r.addView(n, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, 0, 0);
        tx.addView(text(title, 15, TEXT, true));
        tx.addView(text(desc, 13, SUB, false));
        r.addView(tx, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(text("›", 22, SUB, false));
        r.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        p.bottomMargin = dp(8);
        parent.addView(r, p);
    }

    /** 새 원본 추가: 화 이름 → 갤러리/내 파일 → 고르면 바로 당근으로 보냄 */
    void startNewOriginal(boolean multiChapter) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView l = text(multiChapter ? "여러 화는 화마다 ZIP/CBZ 파일로 고르면 각각 들어가요. 묶음 이름:" : "화 이름 (당근에서 보일 폴더 이름)", 14, SUB, false);
        box.addView(l);
        EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setText(chapterInput.getText().toString().trim().isEmpty() ? defaultChapterName() : chapterInput.getText().toString());
        in.setSelectAllOnFocus(true);
        box.addView(in);
        new AlertDialog.Builder(this)
                .setTitle(multiChapter ? "여러 화 추가" : "새 원본 추가")
                .setView(box)
                .setPositiveButton(multiChapter ? "내 파일에서 고르기" : "갤러리", (dlg, w) -> {
                    chapterInput.setText(in.getText().toString().trim());
                    autoSendAfterPick = true;
                    showTab(1);
                    if (multiChapter) pickFromFiles(); else pickFromGallery();
                })
                .setNeutralButton(multiChapter ? null : "내 파일", (dlg, w) -> {
                    chapterInput.setText(in.getText().toString().trim());
                    autoSendAfterPick = true;
                    showTab(1);
                    pickFromFiles();
                })
                .setNegativeButton("취소", null)
                .show();
    }

    void importWork() {
        new AlertDialog.Builder(this)
                .setTitle("작업 가져오기")
                .setMessage("다른 사람이 공유한 작업 파일(ZIP 등)을 고르면 C:\\CarrotInbox 로 보내요.\n그다음 당근 화면의 '작업 가져오기'에서 그 파일을 고르세요.")
                .setPositiveButton("내 파일에서 고르기", (d, w) -> {
                    chapterInput.setText("가져온작업_" + new SimpleDateFormat("MMdd_HHmm", Locale.KOREA).format(new Date()));
                    autoSendAfterPick = true;
                    showTab(1);
                    pickFromFiles();
                })
                .setNegativeButton("취소", null)
                .show();
    }

    boolean droidDeckInstalled() {
        try {
            getPackageManager().getPackageInfo(DROIDDECK_PACKAGE, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Claude·Codex 로그인 창: 당근이 '브라우저 열기'를 하면 DroidDeck이 폰 브라우저로 열어 주고, 안 열렸을 때 여기서 열기 */
    void openLoginUrl() {
        if (loginUrl == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(loginUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            getSharedPreferences("app", MODE_PRIVATE).edit().putLong("login_seen", loginAt).apply();
        } catch (Exception e) {
            Toast.makeText(this, "브라우저를 열지 못했어요: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    static final String BG_TIP =
            "DroidDeck은 다른 앱으로 넘어가면 세션을 '일시 중지'해요. 그러면 당근 도우미도 멈춰서 이 앱이 '연결 안 됨'·'timeout'이 돼요.\n\n"
            + "한 번만 바꿔 주세요 (DroidDeck 첫 화면):\n"
            + "① Steam 탭(게임패드 아이콘) → 'Steam 실행' 아래 '옵션 ^' → 세션 → 백그라운드 동작 → '안 함'\n"
            + "② 데스크톱 탭(모니터 아이콘) → '데스크톱 열기' 아래 '옵션 ^' → 세션 → 백그라운드 동작 → '안 함'\n\n"
            + "당근을 게임 방식으로 켜면 ①(Steam), 데스크톱으로 켜면 ②가 쓰여요. 둘 다 바꾸는 걸 추천해요.\n"
            + "(세션이 실행 중이면 그 화면 안의 메뉴 → 세션에서도 바꿀 수 있어요)";

    void showBgTip() {
        if (bgOk() || !gameOk()) return;   // 이미 됐거나, 아직 게임 추가 전이면 안 물어봄 (홈의 '한 번만 할 일'이 순서대로 안내)
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("bg_tip_shown", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("DroidDeck이 쉬어서 연결이 끊겼어요")
                .setMessage("DroidDeck 설정 하나(백그라운드 동작 → 안 함)만 바꾸면 다른 앱에 가도 안 끊겨요.\n안내 카드가 누를 곳을 하나씩 알려 줘요. (4번 누르기)")
                .setPositiveButton("같이 하기", (d, w) -> startBgGuide())
                .setNegativeButton("나중에", null)
                .show();
    }

    void saveFailed(String msg) {
        Toast.makeText(this, "저장 실패: " + msg, Toast.LENGTH_LONG).show();
        if (msg != null && msg.toLowerCase(Locale.ROOT).contains("timeout")) showBgTip();
    }

    // ------------------------------------------------------------------ 폰 저장소 우편함
    // DroidDeck은 다른 앱으로 넘어가면 세션을 일시 중지해서 도우미가 응답하지 않음.
    // 그래도 주고받을 수 있게, 이 앱이 Download/CarrotMangaTranslator 에 파일을 만들어 두고 (이 앱 소유라 읽고 쓸 수 있음)
    // DroidDeck 안의 carrot.sh 가 그 파일에 쓰거나 읽어 감.
    static final String BOX_DIR = "Download/CarrotMangaTranslator/";
    static final String BOX_SETTINGS = "carrot-app-settings.json";
    static final String BOX_LOGIN = "carrot-app-login.txt";
    volatile JSONObject mailboxLogin;
    final Object boxLock = new Object();

    Uri mailbox(String name, String initial) {
        if (Build.VERSION.SDK_INT < 29) return null;
        synchronized (boxLock) {
            ContentResolver cr = getContentResolver();
            Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            try (Cursor cur = cr.query(col, new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{BOX_DIR, name}, null)) {
                if (cur != null && cur.moveToFirst()) return android.content.ContentUris.withAppendedId(col, cur.getLong(0));
            } catch (Exception ignored) {
            }
            if (initial == null) return null;
            try {
                android.content.ContentValues v = new android.content.ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, BOX_DIR);
                v.put(MediaStore.MediaColumns.MIME_TYPE, name.endsWith(".json") ? "application/json" : "text/plain");
                Uri u = cr.insert(col, v);
                if (u != null) writeUri(u, initial);
                return u;
            } catch (Exception e) {
                return null;
            }
        }
    }

    String readUri(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            return in == null ? "" : readAll(in);
        } catch (Exception e) {
            return null;
        }
    }

    boolean writeUri(Uri u, String text) {
        try (OutputStream os = getContentResolver().openOutputStream(u, "wt")) {
            if (os == null) return false;
            os.write(text.getBytes("UTF-8"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }


    // ------------------------------------------------------------------ 폰 저장소의 당근 폴더 자동 고침
    // Download/CarrotMangaTranslator 의 파일들은 DroidDeck(리눅스)이 만든 것이라, 보통 앱은 고칠 수 없음.
    // 사용자가 그 폴더 하나만 '허용'해 주면(한 번), 실행기(CarrotMangaTranslator.exe)·설정 파일을 앱이 알아서
    // 최신으로 바꿈 → "CarrotMangaTranslator-app.exe 가 없습니다" 같은 오류에 터미널이 필요 없음.

    static final String EXT_AUTH = "com.android.externalstorage.documents";
    static final String DECK_DOC = "primary:Download/CarrotMangaTranslator";
    static final String DECK_EXE = "CarrotMangaTranslator.exe";
    static final String DECK_APP_EXE = "CarrotMangaTranslator-app.exe";
    Runnable afterDeckTree;
    byte[] launcherBytes;

    Uri deckTree() {
        String t = getSharedPreferences("app", MODE_PRIVATE).getString("deck_tree", null);
        if (t == null) return null;
        Uri u = Uri.parse(t);
        for (android.content.UriPermission perm : getContentResolver().getPersistedUriPermissions())
            if (perm.getUri().equals(u) && perm.isWritePermission()) return u;
        return null;
    }

    /** '모든 파일 접근' 허용됨? (폴더 선택 방식은 폰이 '개인정보 보호' 로 막는 경우가 있어서 이쪽이 기본) */
    boolean allFiles() {
        return Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager();
    }

    boolean canFixDeck() {
        return allFiles() || deckTree() != null;
    }

    boolean waitingAllFiles = false;

    void openAllFilesSettings() {
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_files_asked", true).apply();
        waitingAllFiles = true;
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "'모든 파일 접근 허용' 을 켜고 뒤로 가기를 누르세요", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                Toast.makeText(this, "목록에서 '당근만화번역기' 를 찾아 켜고 뒤로 가기를 누르세요", Toast.LENGTH_LONG).show();
            } catch (Exception e2) {
                waitingAllFiles = false;
                Toast.makeText(this, "설정 화면을 열 수 없어요.", Toast.LENGTH_LONG).show();
                runAfterDeckTree();
            }
        }
    }

    /** '다른 앱 위에 표시': 당근이 켜지면 이 앱으로 자동 복귀·로그인 창 자동 열기에 필요 (안드로이드 규칙) */
    boolean canOverlay() {
        return Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this);
    }

    boolean waitingOverlay = false;

    void openOverlaySettings() {
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("overlay_asked", true).apply();
        waitingOverlay = true;
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
            Toast.makeText(this, "'다른 앱 위에 표시' 를 켜고 뒤로 가기를 누르세요", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            waitingOverlay = false;
            runAfterDeckTree();
        }
    }

    void onOverlayReturn() {
        waitingOverlay = false;
        Toast.makeText(this, canOverlay() ? "좋아요! 이제 당근이 켜지면 이 앱으로 알아서 돌아와요." : "괜찮아요. 당근이 켜지면 홈 버튼으로 이 앱에 돌아오면 돼요.", Toast.LENGTH_LONG).show();
        runAfterDeckTree();
    }

    /** 처음 한 번만: 필요한 허용 두 가지를 차례로 (이미 했거나 물어본 건 건너뜀) */
    boolean needPermAsk() {
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        return needDeckFolderAsk() || (!canOverlay() && !p.getBoolean("overlay_asked", false));
    }

    void askPerms(Runnable after) {
        if (needDeckFolderAsk()) { askDeckFolder(after); return; }
        afterDeckTree = after;
        new AlertDialog.Builder(this)
                .setTitle("한 가지만 켜 주세요")
                .setMessage("'다른 앱 위에 표시' 를 켜 두면, 당근이 켜진 게 확인되는 순간 이 앱으로 자동으로 돌아오고, "
                        + "Claude·Codex 로그인 창도 알아서 열어 줘요.\n\n다음 화면에서 스위치를 켜고 뒤로 가기만 누르세요.")
                .setPositiveButton("켜러 가기", (d, w) -> openOverlaySettings())
                .setNegativeButton("나중에", (d, w) -> {
                    getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("overlay_asked", true).apply();
                    runAfterDeckTree();
                })
                .setCancelable(false)
                .show();
    }

    /** 허용 화면에서 돌아왔을 때 (onResume) */
    void onAllFilesReturn() {
        waitingAllFiles = false;
        // 이어서 '다른 앱 위에 표시' 도 (설명 창 없이 바로 — 첫 창에서 같이 설명함)
        Runnable next = afterDeckTree;
        if (!canOverlay() && !getSharedPreferences("app", MODE_PRIVATE).getBoolean("overlay_asked", false)) {
            if (allFiles()) net.execute(this::repairDeckFolder);
            afterDeckTree = next;
            openOverlaySettings();
            return;
        }
        if (!allFiles()) {
            Toast.makeText(this, "허용이 안 됐어요. 나중에 설정 → DroidDeck 게임으로 바로 실행 → 폴더 허용하기 에서 할 수 있어요.", Toast.LENGTH_LONG).show();
            runAfterDeckTree();
            return;
        }
        net.execute(() -> {
            String fixed = repairDeckFolder();
            main.post(() -> {
                Toast.makeText(this, fixed != null ? fixed : "허용됐어요. 이제 당근 폴더는 앱이 알아서 챙겨요.", Toast.LENGTH_LONG).show();
                if ("deckgame".equals(currentSection)) renderSection();
                runAfterDeckTree();
            });
        });
    }

    /** 게임 방식인데 폴더 권한이 없고 아직 안 물어봤으면 true */
    boolean needDeckFolderAsk() {
        return Build.VERSION.SDK_INT >= 30 && !canFixDeck()
                && !getSharedPreferences("app", MODE_PRIVATE).getBoolean("deck_files_asked", false);
    }

    void askDeckFolder(Runnable after) {
        afterDeckTree = after;
        new AlertDialog.Builder(this)
                .setTitle("한 번만 허용해 주세요")
                .setMessage("이 앱이 폰 저장소의 당근 폴더(Download › CarrotMangaTranslator)를 고칠 수 있게 허용하면, "
                        + "앞으로 'exe 가 없습니다' 같은 오류를 앱이 알아서 고쳐요. 터미널이 필요 없어요.\n\n"
                        + "다음 화면에서 [모든 파일 접근 허용] 스위치를 켜고 뒤로 가기.\n"
                        + (canOverlay() ? "" : "이어서 [다른 앱 위에 표시] 도 켜고 뒤로 가기 → 당근이 켜지면 이 앱으로 자동으로 돌아와요.\n")
                        + "(이 앱은 당근 폴더만 고쳐요. 다른 파일은 건드리지 않아요.)")
                .setPositiveButton("허용하러 가기", (d, w) -> openAllFilesSettings())
                .setNegativeButton("나중에", (d, w) -> {
                    getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_files_asked", true).apply();
                    runAfterDeckTree();
                })
                .setCancelable(false)
                .show();
    }

    void runAfterDeckTree() {
        Runnable r = afterDeckTree;
        afterDeckTree = null;
        if (r != null) r.run();
    }

    void openDeckTreePicker() {
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_files_asked", true).apply();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (Build.VERSION.SDK_INT >= 26)
            i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    android.provider.DocumentsContract.buildDocumentUri(EXT_AUTH, DECK_DOC));
        try {
            startActivityForResult(i, REQ_DECK_TREE);
        } catch (Exception e) {
            Toast.makeText(this, "폴더 선택 화면을 열 수 없어요.", Toast.LENGTH_LONG).show();
            runAfterDeckTree();
        }
    }

    void onDeckTreeResult(int res, Intent data) {
        Uri tree = res == RESULT_OK && data != null ? data.getData() : null;
        if (tree == null) { runAfterDeckTree(); return; }
        String id = android.provider.DocumentsContract.getTreeDocumentId(tree);
        if (!DECK_DOC.equalsIgnoreCase(id)) {
            new AlertDialog.Builder(this)
                    .setTitle("다른 폴더를 골랐어요")
                    .setMessage("Download 안의 CarrotMangaTranslator 폴더에서 [이 폴더 사용]을 눌러 주세요.\n(고른 폴더: " + id + ")")
                    .setPositiveButton("다시 고르기", (d, w) -> openDeckTreePicker())
                    .setNegativeButton("나중에", (d, w) -> runAfterDeckTree())
                    .show();
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception e) {
            Toast.makeText(this, "권한을 저장하지 못했어요: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            runAfterDeckTree();
            return;
        }
        getSharedPreferences("app", MODE_PRIVATE).edit().putString("deck_tree", tree.toString()).apply();
        net.execute(() -> {
            String fixed = repairDeckFolder();
            main.post(() -> {
                Toast.makeText(this, fixed != null ? fixed : "허용됐어요. 이제 당근 폴더는 앱이 알아서 챙겨요.", Toast.LENGTH_LONG).show();
                if (currentSection != null && "deckgame".equals(currentSection)) renderSection();
                runAfterDeckTree();
            });
        });
    }

    byte[] assetBytes(String name) {
        try (InputStream in = getAssets().open(name)) { return readAllBytes(in); } catch (Exception e) { return null; }
    }

    byte[] bundledLauncher() {
        if (launcherBytes == null) {
            try (InputStream in = getAssets().open("CarrotLauncher.exe")) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                launcherBytes = bo.toByteArray();
            } catch (Exception e) {
                return null;
            }
        }
        return launcherBytes;
    }

    /** 폴더 안 파일 이름 → [문서 id, 크기] */
    HashMap<String, String[]> deckChildren(Uri tree) {
        HashMap<String, String[]> m = new HashMap<>();
        Uri kids = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = getContentResolver().query(kids, new String[]{
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                android.provider.DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            while (c != null && c.moveToNext()) m.put(c.getString(1), new String[]{c.getString(0), String.valueOf(c.getLong(2))});
        } catch (Exception ignored) {
        }
        return m;
    }

    boolean sameBytes(Uri doc, byte[] want) {
        try (InputStream in = getContentResolver().openInputStream(doc)) {
            if (in == null) return false;
            byte[] have = readAllBytes(in);
            return java.util.Arrays.equals(have, want);
        } catch (Exception e) {
            return false;
        }
    }

    static byte[] readAllBytes(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        return bo.toByteArray();
    }

    /** 새 파일에 다 쓴 다음 바꿔 끼움 (실행 중인 파일도 안전) */
    boolean putDeckFile(Uri tree, HashMap<String, String[]> kids, String name, byte[] data, String mime) {
        ContentResolver cr = getContentResolver();
        Uri dir = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree));
        String tmpName = name + ".new";
        try {
            String[] oldTmp = kids.get(tmpName);
            if (oldTmp != null) android.provider.DocumentsContract.deleteDocument(cr, android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, oldTmp[0]));
            Uri tmp = android.provider.DocumentsContract.createDocument(cr, dir, mime, tmpName);
            if (tmp == null) return false;
            try (OutputStream os = cr.openOutputStream(tmp, "wt")) {
                if (os == null) return false;
                os.write(data);
            }
            String[] old = kids.get(name);
            if (old != null) android.provider.DocumentsContract.deleteDocument(cr, android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, old[0]));
            Uri done = android.provider.DocumentsContract.renameDocument(cr, tmp, name);
            return done != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 당근 폴더 점검·고침. 고친 게 있으면 한 줄 설명, 없으면 null. (백그라운드 스레드에서 부름)
     * - CarrotMangaTranslator.exe 가 진짜 당근(큰 파일)이고 -app.exe 가 없으면 → 이름을 -app.exe 로 바꿈
     * - CarrotMangaTranslator.exe 를 앱에 든 최신 실행기로 (다를 때만)
     * - carrot-linux.txt / data-root.txt 가 없으면 기본값으로 만듦
     */
    synchronized String repairDeckFolder() {
        if (allFiles()) return repairDeckFolderFiles();
        Uri tree = deckTree();
        byte[] launcher = bundledLauncher();
        if (tree == null || launcher == null) return null;
        ContentResolver cr = getContentResolver();
        List<String> done = new ArrayList<>();
        try {
            HashMap<String, String[]> kids = deckChildren(tree);
            String[] exe = kids.get(DECK_EXE);
            if (exe != null && kids.get(DECK_APP_EXE) == null && Long.parseLong(exe[1]) > 5_000_000L) {
                Uri moved = android.provider.DocumentsContract.renameDocument(cr,
                        android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, exe[0]), DECK_APP_EXE);
                if (moved != null) { done.add("당근 본체 정리"); kids = deckChildren(tree); exe = kids.get(DECK_EXE); }
            }
            boolean same = exe != null && Long.parseLong(exe[1]) == launcher.length
                    && sameBytes(android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, exe[0]), launcher);
            if (!same && putDeckFile(tree, kids, DECK_EXE, launcher, "application/octet-stream")) done.add("실행기 최신으로");
            if (kids.get("carrot-linux.txt") == null
                    && putDeckFile(tree, kids, "carrot-linux.txt", "/root/carrot.sh\n/root\n/root/carrot/bin/xdg-open\n".getBytes("UTF-8"), "text/plain"))
                done.add("연결 정보");
            if (kids.get("data-root.txt") == null
                    && putDeckFile(tree, kids, "data-root.txt", "Z:\\root\\carrot\\compat\\pfx\\drive_c\\CarrotMangaTranslator\\data\n".getBytes("UTF-8"), "text/plain"))
                done.add("데이터 위치");
        } catch (Exception ignored) {
        }
        return done.isEmpty() ? null : "당근 폴더를 고쳤어요: " + String.join(", ", done);
    }


    /** '모든 파일 접근' 으로 직접 파일을 고침 (repairDeckFolder 와 같은 일) */
    String repairDeckFolderFiles() {
        byte[] launcher = bundledLauncher();
        java.io.File dir = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/CarrotMangaTranslator");
        if (launcher != null && !dir.isDirectory()) dir.mkdirs();   // 처음: 폴더부터 만들어 둠 (DroidDeck '게임 추가'에서 고를 수 있게)
        if (launcher == null || !dir.isDirectory()) return null;
        List<String> done = new ArrayList<>();
        try {
            java.io.File exe = new java.io.File(dir, DECK_EXE), app = new java.io.File(dir, DECK_APP_EXE);
            if (exe.isFile() && !app.exists() && exe.length() > 5_000_000L && exe.renameTo(app)) done.add("당근 본체 정리");
            boolean same = false;
            if (exe.isFile() && exe.length() == launcher.length) {
                try (InputStream in = new java.io.FileInputStream(exe)) { same = java.util.Arrays.equals(readAllBytes(in), launcher); }
            }
            if (!same && putFile(dir, DECK_EXE, launcher)) done.add("실행기 최신으로");
            // 리눅스 쪽 carrot.sh·도우미 최신본 (실행기가 당근을 켜기 전에 버전을 보고 바꿔 끼움 → 인터넷 없이도 업데이트)
            java.io.File up = new java.io.File(dir, ".carrot-update");
            if (up.isDirectory() || up.mkdirs()) {
                for (String n : new String[]{"carrot.sh", "inbox_server.py"}) {
                    byte[] b = assetBytes(n);
                    if (b == null) continue;
                    java.io.File f = new java.io.File(up, n);
                    boolean eq = false;
                    if (f.isFile() && f.length() == b.length) {
                        try (InputStream in = new java.io.FileInputStream(f)) { eq = java.util.Arrays.equals(readAllBytes(in), b); }
                    }
                    if (!eq && putFile(up, n, b)) done.add("도우미 최신본");
                }
            }
            if (!new java.io.File(dir, "carrot-linux.txt").exists()
                    && putFile(dir, "carrot-linux.txt", "/root/carrot.sh\n/root\n/root/carrot/bin/xdg-open\n".getBytes("UTF-8")))
                done.add("연결 정보");
            if (!new java.io.File(dir, "data-root.txt").exists()
                    && putFile(dir, "data-root.txt", "Z:\\root\\carrot\\compat\\pfx\\drive_c\\CarrotMangaTranslator\\data\n".getBytes("UTF-8")))
                done.add("데이터 위치");
        } catch (Exception ignored) {
        }
        return done.isEmpty() ? null : "당근 폴더를 고쳤어요: " + String.join(", ", done);
    }

    /** 새 파일에 다 쓴 다음 바꿔 끼움 (실행 중인 파일도 안전) */
    static boolean putFile(java.io.File dir, String name, byte[] data) {
        java.io.File tmp = new java.io.File(dir, name + ".new"), dst = new java.io.File(dir, name);
        try {
            try (OutputStream os = new java.io.FileOutputStream(tmp)) { os.write(data); }
            if (tmp.renameTo(dst)) return true;
            dst.delete();
            return tmp.renameTo(dst);
        } catch (Exception e) {
            tmp.delete();
            return false;
        }
    }


    // ------------------------------------------------------------------ 이 앱이 뒤에 있을 때 지켜보기
    // DroidDeck(당근)이 앞에 있을 때도 도우미에게 물어봐서
    //  ① 당근이 켜진 게 확인되면 → 이 앱을 앞으로 (자동 복귀)
    //  ② 당근이 로그인 창을 열었는데 DroidDeck이 못 열었으면 → 폰 브라우저로 바로 열기
    // (뒤에 있는 앱이 화면을 띄우는 건 '다른 앱 위에 표시' 허용이 있을 때만 됨)
    volatile long watchUntil = 0;
    volatile boolean returnWhenRunning = false;
    boolean noReturnOnce = false;
    Thread watcher;

    void startBgWatch(boolean returnWhenUp) {
        returnWhenRunning = returnWhenUp;
        watchUntil = System.currentTimeMillis() + 45 * 60 * 1000L;
        if (watcher != null && watcher.isAlive()) return;
        watcher = new Thread(() -> {
            while (System.currentTimeMillis() < watchUntil && !isFinishing()) {
                try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
                if (resumed) continue;
                try { bgTick(); } catch (Exception ignored) { }
            }
        }, "bg-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    JSONObject pingOnce() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/ping").openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(4000);
            JSONObject r = readJson(c);
            return "carrot-droiddeck-inbox".equals(r.optString("app")) ? r : null;
        } catch (Exception e) {
            return null;
        }
    }

    void bgTick() {
        JSONObject j = pingOnce();
        JSONObject login = j != null ? j.optJSONObject("login") : null;
        if (login == null) login = readLoginMailbox();
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        if (login != null && canOverlay()) {
            long at = login.optLong("at", 0);
            String url = login.optString("url", null);
            if (url != null && at > p.getLong("login_auto", 0) && at > p.getLong("login_seen", 0)) {
                // DroidDeck에 맡긴 경우엔 조금 기다렸다가도 앞에 브라우저가 없을 수 있지만, 두 번 열지 않게 맡긴 건 건너뜀
                p.edit().putLong("login_auto", at).apply();
                if (!login.optBoolean("handed", false)) {
                    main.post(() -> {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                            p.edit().putLong("login_seen", at).apply();
                        } catch (Exception ignored) { }
                    });
                    return;
                }
            }
        }
        if (j == null && !bgOk() && canOverlay() && Build.VERSION.SDK_INT >= 30 && allFiles()) {
            JSONObject st = setupStatus();
            if (setupRunning(st) && p.getLong("setup_bg_guided", 0) != st.optLong("at", 0) / 3600) {
                p.edit().putLong("setup_bg_guided", st.optLong("at", 0) / 3600).apply();
                main.post(() -> showGuide("설치하는 동안 이것만 해 두세요", new String[]{
                        "당근 설치가 시작됐어요! DroidDeck이 쉬면 설치도 멈춰요.\n폰의 뒤로 가기(◁)를 한 번 누르세요. 옆에 메뉴가 열려요.",
                        "옆 메뉴에서 톱니바퀴(⚙) 아이콘을 누르세요.",
                        "설정에서 '세션 동작' 을 누르세요.",
                        "'백그라운드 동작' 에서 '안 함' 을 누르세요.",
                        "뒤로 가기로 메뉴를 닫고 '다 했어요'.\n이 앱에서 설치 진행 상황(%)을 볼 수 있어요."},
                        () -> { },
                        () -> prefs().edit().putBoolean("bg_ok", true).apply()));
                return;
            }
        }
        if (returnWhenRunning && j != null && "running".equals(j.optString("carrot"))) {
            returnWhenRunning = false;
            // 당근 창이 뜰 시간을 조금 주고 복귀
            try { Thread.sleep(2500); } catch (InterruptedException ignored) { }
            main.post(() -> {
                if (resumed) return;
                try {
                    startActivity(new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                } catch (Exception ignored) { }
            });
        }
    }


    // ------------------------------------------------------------------ 한 번만 할 일 (안 된 것만 보여 주고, 같이 하기)
    LinearLayout setupBox;
    long resumedAt = 0;

    android.content.SharedPreferences prefs() { return getSharedPreferences("app", MODE_PRIVATE); }

    boolean gameOk() { return prefs().getBoolean("game_ok", false); }
    boolean bgOk() { return prefs().getBoolean("bg_ok", false); }

    /** 연결 상태로 '된 것'을 알아서 체크 (사용자가 따로 표시할 필요 없음) */
    void learnSetup(JSONObject j) {
        android.content.SharedPreferences.Editor e = prefs().edit();
        if (j != null && "game".equals(j.optString("session"))) {
            e.putBoolean("game_ok", true);   // 게임 방식으로 당근이 켜졌음 = DroidDeck에 게임 추가됨
            // 이 앱이 앞에 있는 동안(DroidDeck은 뒤) 20초 넘게 계속 대답함 = '백그라운드 동작: 안 함' 이 된 것
            if (resumed && System.currentTimeMillis() - resumedAt > 20000) e.putBoolean("bg_ok", true);
        }
        e.apply();
    }

    // 한 번 '안 함'으로 확인되면 계속 유지 (DroidDeck을 닫거나 당근을 다시 켤 때 끊기는 건 정상이라 되돌리지 않음)

    void updateSetupBox() {
        if (setupBox == null) return;
        setupBox.removeAllViews();
        List<Object[]> todo = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 30 && !allFiles())
            todo.add(new Object[]{"폴더 자동 고침 켜기", "스위치 하나 → 뒤로", (Runnable) () -> { afterDeckTree = null; openAllFilesSettings(); }});
        if (!canOverlay())
            todo.add(new Object[]{"자동으로 돌아오기 켜기", "스위치 하나 → 뒤로 (안내 카드에도 필요)", (Runnable) () -> { afterDeckTree = null; openOverlaySettings(); }});
        if (!gameOk())
            todo.add(new Object[]{"당근을 DroidDeck 게임으로 추가", "안내 카드가 누를 곳을 알려 줘요", (Runnable) this::startAddGameGuide});
        else if (!bgOk())
            todo.add(new Object[]{"DroidDeck이 쉬지 않게 (연결 끊김 해결)", "안내 카드를 따라 4번 누르기", (Runnable) this::startBgGuide});
        if (todo.isEmpty()) { setupBox.setVisibility(View.GONE); return; }
        setupBox.setVisibility(View.VISIBLE);
        setupBox.addView(text("한 번만 할 일 · " + todo.size() + "개 남음", 14, ACCENT_BD, true));
        for (Object[] t : todo) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, 0);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(text("○ " + t[0], 15, TEXT, true));
            col.addView(text(String.valueOf(t[1]), 12, SUB, false));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            Button b = button("같이 하기", ACCENT, Color.WHITE, 40);
            Runnable r = (Runnable) t[2];
            b.setOnClickListener(v -> r.run());
            row.addView(b, new LinearLayout.LayoutParams(-2, dp(40)));
            setupBox.addView(row);
        }
    }

    /** 안내 카드 띄우기 (허용이 없으면 먼저 허용 받기) */
    void showGuide(String title, String[] steps, Runnable openTarget, Runnable onFinished) {
        if (!canOverlay()) {
            Toast.makeText(this, "안내 카드를 띄우려면 '다른 앱 위에 표시' 를 먼저 켜 주세요.", Toast.LENGTH_LONG).show();
            afterDeckTree = () -> { if (canOverlay()) showGuide(title, steps, openTarget, onFinished); };
            openOverlaySettings();
            return;
        }
        openTarget.run();
        main.postDelayed(() -> {
            boolean ok = GuideOverlay.show(this, title, steps, finished -> {
                // 카드의 '다 했어요' → 이 앱으로 돌아옴 (카드가 떠 있는 동안이라 안드로이드가 허용함)
                try {
                    startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                } catch (Exception ignored) { }
                if (finished && onFinished != null) main.postDelayed(onFinished, 700);
            });
            if (!ok) Toast.makeText(this, "안내 카드를 띄우지 못했어요.", Toast.LENGTH_LONG).show();
        }, 900);
    }

    void openDroidDeckHome() {
        try { startActivity(getPackageManager().getLaunchIntentForPackage(DROIDDECK_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) { openDroidDeck(); }
    }

    // ------------------------------------------------------------------ 터미널 없이 처음 설치
    // 실행기(CarrotMangaTranslator.exe)가 당근이 없으면 DroidDeck 리눅스에서 carrot.sh setup 을 돌리고
    // Download/CarrotMangaTranslator/.carrot-setup.txt 에 state=installing|done|fail, pct, msg, at 을 적음
    java.io.File deckDirFile() { return new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/CarrotMangaTranslator"); }

    boolean carrotOnPhone() { return new java.io.File(deckDirFile(), DECK_APP_EXE).isFile(); }

    JSONObject setupStatus() {
        java.io.File f = new java.io.File(deckDirFile(), ".carrot-setup.txt");
        if (!f.isFile()) return null;
        try (InputStream in = new java.io.FileInputStream(f)) {
            JSONObject o = new JSONObject();
            for (String line : new String(readAllBytes(in), "UTF-8").split("\n")) {
                int e = line.indexOf('=');
                if (e > 0) o.put(line.substring(0, e).trim(), line.substring(e + 1).trim());
            }
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    /** 설치가 지금 진행 중 (상태 파일이 최근 20분 안에 바뀜) */
    boolean setupRunning(JSONObject st) {
        return st != null && "installing".equals(st.optString("state"))
                && System.currentTimeMillis() / 1000 - st.optLong("at", 0) < 20 * 60;
    }

    void startAddGameGuide() {
        showGuide("당근을 게임으로 추가", new String[]{
                "당근(게임) 화면이 떠 있으면 먼저 닫지 말고 이 단계는 건너뛰세요.\nDroidDeck 첫 화면 아래쪽 메뉴에서 네모 4개 아이콘(게임)을 누르세요.",
                "'게임 추가' 를 누르세요.",
                "파일 고르는 화면에서 Download → CarrotMangaTranslator 폴더로 들어가세요.",
                "CarrotMangaTranslator.exe 를 누르세요.\n추가됐다고 나오면 '다 했어요' → 앱이 바로 당근을 켜 봐요."},
                this::openDroidDeckHome,
                () -> { Toast.makeText(this, "당근을 켜 볼게요. 켜지면 자동으로 체크돼요.", Toast.LENGTH_LONG).show(); openDeckLink(); });
    }

    void startBgGuide() {
        showGuide("DroidDeck이 쉬지 않게", new String[]{
                "당근 화면이 뜨면 폰의 뒤로 가기(◁)를 한 번 누르세요. 옆에 메뉴가 열려요.",
                "옆 메뉴에서 톱니바퀴(⚙) 아이콘을 누르세요. 설정이 열려요.",
                "설정에서 '세션 동작' 을 누르세요.",
                "'백그라운드 동작' 에서 '안 함' 을 누르세요.",
                "뒤로 가기로 메뉴를 닫고 '다 했어요' 를 누르세요.\n앱이 20초 동안 연결이 유지되는지 보고 알아서 체크해요."},
                () -> { noReturnOnce = true; openDeckLink(); },
                () -> Toast.makeText(this, "확인 중이에요. 이 화면에서 20초만 기다려 주세요.", Toast.LENGTH_LONG).show());
    }


    // ------------------------------------------------------------------ 보내면 바로 번역 · 완성본은 갤러리로
    static final String BOX_JOBS = "carrot-app-jobs.json";
    LinearLayout jobsBox;
    boolean remoteReady = false;
    String remoteWhy = "";
    boolean remoteLoading = false;
    JSONArray remoteJobs = new JSONArray();
    JSONArray queuedJobs = new JSONArray();   // 아직 당근에 못 넘긴 것 (화면 표시용)

    boolean autoTranslate() { return prefs().getBoolean("auto_translate", true); }
    boolean fastMode() { return prefs().getBoolean("fast_mode", true); }
    boolean codexErase() { return prefs().getBoolean("codex_erase", false); }

    void startRemoteTranslate(String folder, String title) {
        net.execute(() -> {
            String err = null;
            boolean started = false;
            if (connected && remoteReady) {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/translate").openConnection();
                    c.setConnectTimeout(3000);
                    c.setReadTimeout(40000);
                    c.setDoOutput(true);
                    c.setRequestMethod("POST");
                    c.setRequestProperty("Content-Type", "application/json");
                    byte[] body = new JSONObject().put("folder", folder).put("title", title).put("fast", fastMode()).put("codex", codexErase()).toString().getBytes("UTF-8");
                    c.setFixedLengthStreamingMode(body.length);
                    try (OutputStream os = c.getOutputStream()) { os.write(body); }
                    JSONObject r = readJson(c);
                    started = r.optBoolean("ok");
                    if (!started) err = r.optString("error", null);
                } catch (Exception e) {
                    err = e.getClass().getSimpleName();
                }
            }
            boolean queued = false;
            if (!started) {
                // 당근이 아직 안 켜졌거나 쉬는 중 → 폰에 적어 두면 당근이 켜질 때 도우미가 시작
                try {
                    Uri u = mailbox(BOX_JOBS, "{\"jobs\":[]}");
                    if (u != null) {
                        String t = readUri(u);
                        JSONObject box;
                        try { box = new JSONObject(t == null || t.trim().isEmpty() ? "{}" : t); } catch (Exception e) { box = new JSONObject(); }
                        JSONArray jobs = box.optJSONArray("jobs");
                        if (jobs == null) jobs = new JSONArray();
                        JSONObject job = new JSONObject().put("id", "a" + System.currentTimeMillis()).put("folder", folder).put("title", title).put("fast", fastMode()).put("codex", codexErase());
                        jobs.put(job);
                        box.put("jobs", jobs);
                        queued = writeUri(u, box.toString());
                        if (queued) queuedJobs.put(new JSONObject().put("id", job.optString("id")).put("title", title).put("state", "queued").put("at", System.currentTimeMillis()));
                    }
                } catch (Exception ignored) {
                }
            }
            final boolean fs = started, fq = queued;
            final String fe = err;
            main.post(() -> {
                if (fs) Toast.makeText(this, "🥕 번역을 시작했어요: " + title, Toast.LENGTH_SHORT).show();
                else if (fq) {
                    Toast.makeText(this, "당근이 켜지면 바로 번역을 시작해요" + (fe != null ? " (" + fe + ")" : ""), Toast.LENGTH_LONG).show();
                    if (!(connected && "running".equals(carrot))) resumeDroidDeck();   // 당근 켜기 → 켜지면 앱으로 복귀
                } else Toast.makeText(this, "번역 시작 실패: " + (fe == null ? "연결 안 됨" : fe), Toast.LENGTH_LONG).show();
                updateJobsBox();
            });
        });
    }

    static String jobStateText(JSONObject j) {
        String st = j.optString("state");
        int done = j.optInt("done"), total = j.optInt("total");
        switch (st) {
            case "queued": return "⏳ 대기 중 (당근이 켜지거나 앞 번역이 끝나면 시작)";
            case "import": return "📥 가져오는 중";
            case "translate": {
                StringBuilder t = new StringBuilder("✍ 번역 중 " + (total > 0 ? done + "/" + total + "쪽" : ""));
                if (!j.optString("step").isEmpty()) t.append("\n지금: ").append(j.optString("step"));
                int ps = j.optInt("page_secs");
                if (ps > 0) t.append(" (").append(ps / 60).append("분 ").append(ps % 60).append("초째)");
                int avg = j.optInt("avg_secs");
                if (avg > 0 && total > done) {
                    int left = avg * (total - done) / 60;
                    t.append("\n한 쪽에 약 ").append(Math.max(1, avg / 60)).append("분 · 남은 시간 약 ").append(left >= 60 ? (left / 60) + "시간 " + (left % 60) + "분" : left + "분");
                } else t.append("\n(폰에서는 첫 쪽이 나오기까지 10분 넘게 걸릴 수 있어요)");
                return t.toString();
            }
            case "done": return "✔ 완성! 갤러리에 들어가요";
            case "partial": return "△ 일부만 완성 " + done + "/" + total;
            case "cancelled": return "■ 취소됨";
            case "stopped": return "⏸ 멈춤 " + (total > 0 ? done + "/" + total + "쪽 " : "") + "— 당근을 다시 켜면 끝난 쪽은 건너뛰고 이어서 해요";
            default: return "✘ 실패" + (j.isNull("error") ? "" : ": " + j.optString("error"));
        }
    }

    // 기다리는 원고: 폰의 우편함 파일(carrot-app-jobs.json)이 기준. 당근과 연결되면 앱이 직접 넘김
    // (DroidDeck이 다른 앱이 만든 파일을 못 읽는 폰도 있어서 도우미가 가져가길 기다리지 않음)
    volatile boolean jobSyncBusy = false;
    long jobSyncAt = 0;

    String readJobsBox() {
        if (allFiles()) {
            java.io.File f = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/CarrotMangaTranslator/" + BOX_JOBS);
            if (!f.isFile()) return null;
            try (InputStream in = new java.io.FileInputStream(f)) { return new String(readAllBytes(in), "UTF-8"); } catch (Exception e) { return null; }
        }
        Uri u = mailbox(BOX_JOBS, null);
        return u == null ? null : readUri(u);
    }

    boolean writeJobsBox(String text) {
        if (allFiles()) {
            java.io.File f = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/CarrotMangaTranslator/" + BOX_JOBS);
            if (f.isFile()) {
                try (OutputStream os = new java.io.FileOutputStream(f, false)) { os.write(text.getBytes("UTF-8")); return true; } catch (Exception ignored) { }
            }
        }
        Uri u = mailbox(BOX_JOBS, text);
        return u != null && writeUri(u, text);
    }

    JSONArray boxJobs(String t) {
        try { JSONArray a = new JSONObject(t == null || t.trim().isEmpty() ? "{}" : t).optJSONArray("jobs"); return a == null ? new JSONArray() : a; } catch (Exception e) { return new JSONArray(); }
    }

    boolean postTranslate(JSONObject job) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/translate").openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(40000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            byte[] body = new JSONObject().put("folder", job.optString("folder")).put("title", job.optString("title")).put("id", job.optString("id")).put("fast", job.optBoolean("fast", fastMode())).put("codex", job.optBoolean("codex", codexErase())).toString().getBytes("UTF-8");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream os = c.getOutputStream()) { os.write(body); }
            return readJson(c).optBoolean("ok");
        } catch (Exception e) {
            return false;
        }
    }

    void syncQueuedJobs() {
        long now = System.currentTimeMillis();
        if (jobSyncBusy || now - jobSyncAt < 4000) return;
        jobSyncBusy = true;
        jobSyncAt = now;
        final boolean canSend = connected && remoteReady;
        net.execute(() -> {
            try {
                String t = readJobsBox();
                if (t == null) return;
                JSONArray jobs = boxJobs(t);
                JSONArray left = new JSONArray();
                if (canSend && jobs.length() > 0) {
                    // 먼저 우편함에서 빼고(도우미가 같은 걸 또 시작하지 않게) 넘김 → 실패한 것만 다시 넣음
                    writeJobsBox(new JSONObject().put("jobs", new JSONArray()).toString());
                    for (int i = 0; i < jobs.length(); i++) {
                        JSONObject jb = jobs.optJSONObject(i);
                        if (jb == null) continue;
                        if (!postTranslate(jb)) left.put(jb);
                    }
                    if (left.length() > 0) writeJobsBox(new JSONObject().put("jobs", left).toString());
                } else left = jobs;
                JSONArray q = new JSONArray();
                for (int i = 0; i < left.length(); i++) {
                    JSONObject jb = left.optJSONObject(i);
                    if (jb != null) q.put(new JSONObject().put("id", jb.optString("id")).put("title", jb.optString("title")).put("state", "queued").put("at", System.currentTimeMillis()));
                }
                main.post(() -> { queuedJobs = q; updateJobsBox(); });
            } catch (Exception ignored) {
            } finally {
                jobSyncBusy = false;
            }
        });
    }

    void removeQueuedJob(String id) {
        net.execute(() -> {
            try {
                JSONArray jobs = boxJobs(readJobsBox()), keep = new JSONArray();
                for (int i = 0; i < jobs.length(); i++) { JSONObject jb = jobs.optJSONObject(i); if (jb != null && !id.equals(jb.optString("id"))) keep.put(jb); }
                writeJobsBox(new JSONObject().put("jobs", keep).toString());
            } catch (Exception ignored) { }
            jobSyncAt = 0;
            main.post(() -> {
                JSONArray q = new JSONArray();
                for (int i = 0; i < queuedJobs.length(); i++) { JSONObject o = queuedJobs.optJSONObject(i); if (o != null && !id.equals(o.optString("id"))) q.put(o); }
                queuedJobs = q;
                updateJobsBox();
            });
        });
    }

    void updateJobsBox() {
        if (jobsBox == null) return;
        jobsBox.removeAllViews();
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < remoteJobs.length(); i++) { JSONObject o = remoteJobs.optJSONObject(i); if (o != null) list.add(o); }
        // 도우미가 넘겨받은 뒤에는 대기 표시 지우기
        if (false) {
            JSONArray keep = new JSONArray();
            for (int i = 0; i < queuedJobs.length(); i++) {
                JSONObject q = queuedJobs.optJSONObject(i);
                if (q == null || System.currentTimeMillis() - q.optLong("at") > 30 * 60 * 1000L) continue;
                boolean taken = false;
                for (JSONObject r : list) if (r.optString("title").equals(q.optString("title"))) taken = true;
                if (!taken) keep.put(q);
            }
            queuedJobs = keep;
        }
        for (int i = 0; i < queuedJobs.length(); i++) { JSONObject o = queuedJobs.optJSONObject(i); if (o != null) list.add(0, o); }
        if (list.isEmpty()) { jobsBox.setVisibility(View.GONE); return; }
        jobsBox.setVisibility(View.VISIBLE);
        jobsBox.addView(text("폰에서 보낸 번역", 14, OK, true));
        if (connected && remoteLoading && queuedJobs.length() > 0) {
            TextView w = text("당근 화면이 뜨는 중이에요. 다 뜨면 기다리던 원고를 바로 시작해요. (폰에서는 몇 분 걸릴 수 있어요)", 13, DIM, false);
            w.setPadding(0, dp(6), 0, 0);
            jobsBox.addView(w);
            if (remoteWhy.length() > "당근 화면이 뜨는 중".length() + 2) {
                TextView why = text("자세히: " + remoteWhy, 11, SUB, false);
                why.setTextIsSelectable(true);
                why.setPadding(0, dp(4), 0, 0);
                jobsBox.addView(why);
            }
        } else if (connected && "running".equals(carrot) && !remoteReady && queuedJobs.length() > 0) {
            TextView w = text("지금 켜진 당근은 폰 번역 연결이 없어요. DroidDeck에서 당근을 완전히 끄고(세션 종료) 이 앱의 '당근 열기'로 다시 켜 주세요. 기다리던 원고는 그때 자동으로 시작돼요.", 13, ACCENT_BD, false);
            w.setPadding(0, dp(6), 0, 0);
            jobsBox.addView(w);
            if (!remoteWhy.isEmpty()) {
                TextView why = text("이유: " + remoteWhy, 12, SUB, false);
                why.setPadding(0, dp(4), 0, 0);
                jobsBox.addView(why);
            }
            Button lg = button("실행기 기록 보기 (캡처해서 보내 주세요)", ELEV, TEXT, 40);
            lg.setOnClickListener(v -> showLauncherLog());
            addFull(jobsBox, lg, 40, 8);
        }
        boolean anyDone = false;
        for (JSONObject j : list) {
            if ("done".equals(j.optString("state")) || "partial".equals(j.optString("state"))) anyDone = true;
            TextView t = text(j.optString("title") + "\n" + jobStateText(j), 14, TEXT, false);
            t.setPadding(0, dp(8), 0, 0);
            if ("queued".equals(j.optString("state")) && !j.optString("id").isEmpty()) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
                Button x = button("빼기", ELEV, TEXT, 36);
                final String jid = j.optString("id");
                x.setOnClickListener(v -> removeQueuedJob(jid));
                row.addView(x, new LinearLayout.LayoutParams(-2, dp(36)));
                jobsBox.addView(row);
            } else if ("stopped".equals(j.optString("state")) && !j.optString("id").isEmpty()) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
                Button r = button("이어서", ACCENT, Color.WHITE, 36);
                final String jid = j.optString("id");
                r.setOnClickListener(v -> resumeJob(jid));
                row.addView(r, new LinearLayout.LayoutParams(-2, dp(36)));
                jobsBox.addView(row);
            } else if (("failed".equals(j.optString("state")) || "cancelled".equals(j.optString("state"))) && !j.optString("folder").isEmpty()) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
                Button r = button("다시 시도", ACCENT, Color.WHITE, 36);
                final JSONObject jj = j;
                r.setOnClickListener(v -> {
                    v.setEnabled(false);
                    net.execute(() -> {
                        JSONObject job = new JSONObject();
                        try { job.put("folder", jj.optString("folder")).put("title", jj.optString("title")); } catch (Exception ignored) { }
                        boolean ok = postTranslate(job);
                        main.post(() -> Toast.makeText(this, ok ? "🥕 다시 시작했어요" : "아직 안 돼요. 당근 화면이 다 뜬 뒤에 다시 눌러 주세요.", Toast.LENGTH_LONG).show());
                    });
                });
                row.addView(r, new LinearLayout.LayoutParams(-2, dp(36)));
                jobsBox.addView(row);
            } else jobsBox.addView(t);
            if ("translate".equals(j.optString("state")) && j.optInt("total") > 0) {
                ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
                pb.setMax(j.optInt("total"));
                pb.setProgress(j.optInt("done"));
                jobsBox.addView(pb, new LinearLayout.LayoutParams(-1, dp(10)));
            }
        }
        if (anyDone) {
            Button g = button("갤러리에서 완성본 보기", ACCENT, Color.WHITE, 44);
            g.setOnClickListener(v -> openGalleryApp());
            addFull(jobsBox, g, 44, 10);
        }
        Button lg2 = button("기록 보기 (멈추거나 튕기면 캡처해서 보내 주세요)", ELEV, TEXT, 40);
        lg2.setOnClickListener(v -> showLauncherLog());
        addFull(jobsBox, lg2, 40, 8);
    }

    /** Download/CarrotMangaTranslator/launcher-log.txt + 최신본 폴더 상태 → 창으로 보여 줌 (문제 찾기용) */
    void showLauncherLog() {
        java.io.File dir = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download/CarrotMangaTranslator");
        StringBuilder sb = new StringBuilder();
        sb.append("앱 ").append(myVersionName()).append(" / 도우미 v").append(helperVersion).append(" / ").append(helperSession).append("\n");
        java.io.File diag = new java.io.File(dir, ".carrot-diag.txt");
        if (diag.isFile()) {
            try (InputStream in = new java.io.FileInputStream(diag)) {
                long ago = (System.currentTimeMillis() - diag.lastModified()) / 1000;
                sb.append("── 당근 상태 (").append(ago < 120 ? ago + "초" : (ago / 60) + "분").append(" 전) ──\n").append(new String(readAllBytes(in), "UTF-8").trim()).append("\n\n");
            } catch (Exception ignored) { }
        }
        java.io.File ml = new java.io.File(dir, ".carrot-memlog.txt");
        if (ml.isFile()) {
            try (InputStream in = new java.io.FileInputStream(ml)) {
                String[] ls = new String(readAllBytes(in), "UTF-8").trim().split("\n");
                sb.append("── 메모리 흐름 (10초마다, 맨 끝이 가장 최근) ──\n");
                for (int i = Math.max(0, ls.length - 18); i < ls.length; i++) sb.append(ls[i]).append("\n");
                sb.append("\n");
            } catch (Exception ignored) { }
        }
        java.io.File up = new java.io.File(dir, ".carrot-update");
        for (String n : new String[]{"carrot.sh", "inbox_server.py"}) {
            java.io.File f = new java.io.File(up, n);
            sb.append(n).append(": ").append(f.isFile() ? f.length() + "바이트" : "없음").append("\n");
        }
        java.io.File exe = new java.io.File(dir, DECK_EXE);
        sb.append("실행기 파일: ").append(exe.isFile() ? exe.length() + "바이트, " + new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).format(new java.util.Date(exe.lastModified())) : "없음").append("\n\n");
        java.io.File log = new java.io.File(dir, "launcher-log.txt");
        if (!log.isFile()) sb.append("launcher-log.txt 없음 (모든 파일 접근이 꺼져 있거나 실행기가 아직 안 켜짐)");
        else {
            try (InputStream in = new java.io.FileInputStream(log)) {
                String t = new String(readAllBytes(in), "UTF-8");
                String[] lines = t.split("\n");
                int from = Math.max(0, lines.length - 40);
                sb.append("기록 시각: ").append(new java.text.SimpleDateFormat("MM-dd HH:mm", Locale.KOREA).format(new java.util.Date(log.lastModified()))).append("\n");
                for (int i = from; i < lines.length; i++) sb.append(lines[i].trim()).append("\n");
            } catch (Exception e) {
                sb.append("기록을 못 읽음: ").append(e.getMessage());
            }
        }
        TextView tv = text(sb.toString(), 11, TEXT, false);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(8), dp(16), dp(8));
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("기록 (튕김·멈춤 원인 찾기)").setView(sv).setPositiveButton("닫기", null).show();
    }

    void openGalleryApp() {
        for (String pkg : GALLERY_APPS) {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) continue;
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception ignored) { }
        }
        Toast.makeText(this, "갤러리 앱을 찾지 못했어요. 내 파일 → Download → CarrotMangaTranslator → 완성", Toast.LENGTH_LONG).show();
    }

    /** 우편함 파일들을 미리 만들어 둠 (carrot.sh 는 파일이 있을 때만 씀) */
    void ensureMailboxes() {
        net.execute(() -> {
            mailbox(BOX_LOGIN, "");
            mailbox(BOX_SETTINGS, "{\"changes\":{}}");
            mailbox(BOX_JOBS, "{\"jobs\":[]}");
            mailbox("carrot-app-results.txt", "");
        });
    }

    /** carrot-app-login.txt: "시각 주소" → 15분 안이면 로그인 정보 */
    JSONObject readLoginMailbox() {
        try {
            Uri u = mailbox(BOX_LOGIN, null);
            if (u == null) return null;
            String t = readUri(u);
            if (t == null) return null;
            t = t.trim();
            String[] parts = t.split("\\s+");
            if (parts.length < 2) return null;
            long at = Long.parseLong(parts[0]);
            String url = parts[1];
            if (!url.matches("^https?://\\S+$") || System.currentTimeMillis() / 1000 - at > 15 * 60) return null;
            return new JSONObject().put("url", url).put("at", at).put("handed", parts.length > 2 && "dd".equals(parts[2]));
        } catch (Exception e) {
            return null;
        }
    }

    /** 연결이 안 될 때 바꾼 설정 → 우편함에 적어 둠. 당근이 다음에 켜질 때(또는 도우미가 다시 응답할 때) 적용됨 */
    void queueSetting(String key, Object value) {
        net.execute(() -> {
            boolean ok = false;
            try {
                Uri u = mailbox(BOX_SETTINGS, "{\"changes\":{}}");
                if (u != null) {
                    String t = readUri(u);
                    JSONObject box;
                    try { box = new JSONObject(t == null || t.trim().isEmpty() ? "{}" : t); } catch (Exception e) { box = new JSONObject(); }
                    JSONObject ch = box.optJSONObject("changes");
                    if (ch == null) ch = new JSONObject();
                    ch.put(key, value);
                    box.put("changes", ch).put("id", System.currentTimeMillis());
                    ok = writeUri(u, box.toString());
                }
            } catch (Exception ignored) {
            }
            final boolean fok = ok;
            main.post(() -> {
                pendingKeys.add(key);
                updateSettingsNotes();
                Toast.makeText(this, fok ? "DroidDeck이 쉬는 중이라 폰에 적어 뒀어요. 당근이 다음에 켜질 때 적용돼요."
                        : "저장하지 못했어요. DroidDeck 화면에서 당근이 켜진 상태로 다시 시도해 주세요.", Toast.LENGTH_LONG).show();
                if (!getSharedPreferences("app", MODE_PRIVATE).getBoolean("bg_tip_shown", false)) showBgTip();
            });
        });
    }

    /** 연결되면 우편함에 남은 설정을 도우미에게 바로 보냄 (도우미도 /ping 때 가져가지만 빠르게) */
    long lastFlush = 0;
    void flushSettingsMailbox() {
        long now = System.currentTimeMillis();
        if (now - lastFlush < 10000) return;
        lastFlush = now;
        net.execute(() -> {
            try {
                Uri u = mailbox(BOX_SETTINGS, null);
                if (u == null) return;
                String t = readUri(u);
                if (t == null) return;
                JSONObject box = new JSONObject(t.trim().isEmpty() ? "{}" : t);
                JSONObject ch = box.optJSONObject("changes");
                if (ch == null || ch.length() == 0) return;
                JSONObject j = postJson("/settings", ch);
                if (j.optBoolean("ok")) {
                    writeUri(u, "{\"changes\":{}}");
                    main.post(() -> { applySettingsJson(j); Toast.makeText(this, "폰에 적어 둔 설정을 당근에 보냈어요.", Toast.LENGTH_SHORT).show(); });
                }
            } catch (Exception ignored) {
            }
        });
    }

    void onLoginInfo(JSONObject login) {
        String url = login == null ? null : login.optString("url", null);
        long at = login == null ? 0 : login.optLong("at", 0);
        loginUrl = url;
        loginAt = at;
        if (loginBanner != null) {
            loginBanner.setVisibility(url == null ? View.GONE : View.VISIBLE);
            if (url != null) {
                String host = Uri.parse(url).getHost();
                loginBanner.setText("🔑 로그인 창 열기 (" + (host == null ? "브라우저" : host) + ")\n로그인이 끝나면 당근 화면으로 돌아가세요.");
            }
        }
        long seen = getSharedPreferences("app", MODE_PRIVATE).getLong("login_seen", 0);
        if (url != null && at > seen && resumed && (loginDialog == null || !loginDialog.isShowing())) {
            getSharedPreferences("app", MODE_PRIVATE).edit().putLong("login_seen", at).apply();
            String host = Uri.parse(url).getHost();
            loginDialog = new AlertDialog.Builder(this)
                    .setTitle("로그인 창")
                    .setMessage("당근에서 로그인을 시작했어요. (" + (host == null ? "" : host) + ")\n브라우저에서 로그인한 뒤 당근 화면으로 돌아가세요.")
                    .setPositiveButton("로그인 창 열기", (d, w) -> openLoginUrl())
                    .setNegativeButton("닫기", null)
                    .show();
        }
    }

    void updateHome() {
        if (homeBanner == null) return;
        updateSetupBox();
        updateJobsBox();
        if (!connected && deckDirect()) {
            homeBanner.setText("▶ 당근 열기 (DroidDeck 게임으로 바로 실행)\n당근이 켜져 있는데도 이게 보이면: 설정 → DroidDeck 계속 켜 두기");
            homeBanner.setBackground(round(ACCENT_SOFT, 10, ACCENT_BD));
            homeBanner.setOnClickListener(v -> resumeDroidDeck());
            homeBanner.setVisibility(View.VISIBLE);
        } else if (!connected || !"running".equals(carrot)) {
            homeBanner.setText(!connected ? "● DroidDeck 연결이 끊겼어요. 눌러서 다시 연결하고 당근 켜기\n(자주 끊기면: 설정 → DroidDeck 계속 켜 두기)"
                    : "● 당근이 꺼져 있어요. 눌러서 당근 켜기");
            homeBanner.setBackground(round(0xFF2A1C1C, 10, 0xFF5A2F2F));
            homeBanner.setOnClickListener(v -> showGate());
            homeBanner.setVisibility(View.VISIBLE);
        } else {
            homeBanner.setVisibility(View.GONE);
        }
    }

    void copyAndOpen(String cmd, String toast) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("carrot command", cmd));
        Toast.makeText(this, toast, Toast.LENGTH_LONG).show();
        openDroidDeck();
    }

    // ------------------------------------------------------------------ 설정 (당근 설정 화면과 같은 메뉴)

    static final class Opt {
        final String value, label, desc;
        Opt(String value, String label, String desc) { this.value = value; this.label = label; this.desc = desc; }
    }

    static Opt o(String v, String l, String d) { return new Opt(v, l, d); }

    static final Opt[] LOCALES = {o("ko", "한국어", null), o("ja", "日本語", null), o("en", "English", null), o("zh-Hans", "简体中文", null), o("zh-Hant", "繁體中文", null)};
    static final Opt[] ON_OFF = {o("true", "켜기", null), o("false", "끄기", null)};
    static final Opt[] PROVIDERS = {
            o("gemma", "Gemma 로컬", "PC에서 Gemma 모델을 직접 실행합니다. (폰에서는 매우 느리거나 실행되지 않을 수 있어요)"),
            o("openai-codex", "Codex", "앱에 내장된 공식 Codex App Server와 ChatGPT 계정으로 번역합니다."),
            o("claude-code", "Claude Code", "Claude 계정으로 번역합니다. (폰에서 추천)"),
            o("openai-api", "API", "OpenAI 호환 API 엔드포인트를 사용합니다. (키는 당근 화면에서 입력)")};
    static final Opt[] SOURCE_LANGS = {o("auto", "자동", null), o("ja", "일본어", null), o("en", "영어", null), o("zh-Hans", "중국어 간체", null), o("zh-Hant", "중국어 번체", null), o("ko", "한국어", null)};
    static final Opt[] TARGET_LANGS = {o("ko", "한국어", null), o("en", "영어", null), o("ja", "일본어", null), o("zh-Hans", "중국어 간체", null), o("zh-Hant", "중국어 번체", null)};
    static final Opt[] OCR_PIPELINES = {
            o("hayai", "HayaiOCR", "텍스트 검출기가 일반 텍스트와 효과음 영역을 분리하고 Hayai OCR이 각 영역만 판독합니다. (추천)"),
            o("hunyuan", "HunyuanOCR 1.5", "고정 영역을 하나씩 읽는 다국어 OCR. 폰에서는 무거워요."),
            o("paddle-legacy", "PaddleOCR(레거시)", "기존 Paddle OCR 조각과 Gemma 병합 방식을 그대로 사용합니다.")};
    static final Opt[] OCR_DEVICES = {
            o("cpu", "CPU", "CPU로 OCR을 실행합니다. 폰(DroidDeck)에서는 이것만 동작해요."),
            o("gpu", "GPU", "NVIDIA/AMD/Intel GPU용. 폰에서는 쓸 수 없어요.")};
    static final Opt[] INPAINT_MODELS = {
            o("aot-inpainting", "AOT 최소", "가장 가벼운 Koharu AOT 인페인팅입니다. (폰에서 추천)"),
            o("lama-manga", "LaMa 절약", "망가에 특화된 가볍고 빠른 LaMa 인페인팅입니다."),
            o("qwen-image-2.1", "Qwen Image 2.1", "GPU(CUDA/ROCm/Vulkan/Metal)로 원문을 제거합니다. 폰에서는 동작하지 않아요."),
            o("flux-klein", "Flux 풀로드", "품질 우선의 Flux 인페인팅 모델입니다. 고성능 GPU가 필요해요.")};
    static final Opt[] GRAPHICS_GPU = {o("auto", "자동", "보통은 이것을 쓰세요."), o("high-performance", "고성능 GPU", "그래픽 GPU 변경: 당근 재시작 후 적용")};

    final Map<String, Object> settingValues = new HashMap<>();
    final Set<String> pendingKeys = new HashSet<>();
    String hardwareInfo = "";
    boolean settingsFound = false;

    FrameLayout settingsFrame;
    View settingsListView;
    ScrollView settingsDetail;
    LinearLayout detailContent;
    TextView settingsNote, settingsListNote;
    Button restartButton, listRestartButton;
    String currentSection = null;

    View buildSettingsPage() {
        settingsFrame = new FrameLayout(this);

        LinearLayout c = new LinearLayout(this);
        TextView h = text("설정", 22, TEXT, true);
        h.setPadding(dp(4), dp(6), 0, dp(2));
        c.addView(h);
        settingsListNote = text("", 13, SUB, false);
        settingsListNote.setPadding(dp(4), 0, dp(4), dp(4));
        c.addView(settingsListNote);
        listRestartButton = button("지금 당근 다시 켜서 적용", ACCENT, Color.WHITE, 48);
        listRestartButton.setOnClickListener(v -> restartCarrot());
        addFull(c, listRestartButton, 48, 6);

        sectionLabel(c, "기본");
        settingsRow(c, "일반", "앱 언어 · 시작할 때 업데이트 확인", "general");
        settingsRow(c, "기본 서식", "새 텍스트 블록의 글꼴·크기·정렬", "format");
        settingsRow(c, "단축키", "키보드 단축키", "shortcuts");
        sectionLabel(c, "AI 모델");
        settingsRow(c, "번역", "번역 엔진 · 원문/번역 언어", "translation");
        settingsRow(c, "OCR", "텍스트 영역 검출 방식 · OCR 장치", "ocr");
        settingsRow(c, "이미지 · 원문 제거", "인페인팅 모델", "image");
        settingsRow(c, "인터넷 조사", "Tavily 웹 검색", "research");
        settingsRow(c, "하드웨어", "GPU 정보 · 그래픽 GPU", "hardware");
        sectionLabel(c, "DroidDeck");
        settingsRow(c, "DroidDeck 게임으로 바로 실행 (추천)", "데스크톱 열기 없이 앱에서 바로 당근 켜기", "deckgame");
        settingsRow(c, "DroidDeck 화면", "당근 창 크기 · 배율 · 자동 실행", "droiddeck");
        settingsRow(c, "DroidDeck 계속 켜 두기 (연결 끊김 해결)", "백그라운드 동작 '안 함' · 배터리 제한 없음", "deck");
        sectionLabel(c, "정보");
        settingsRow(c, "앱 업데이트", "지금 버전 " + myVersionName() + " · 최신 버전으로 덮어 설치", "update");
        settingsListView = scrollPage(c);
        settingsFrame.addView(settingsListView);

        detailContent = new LinearLayout(this);
        settingsDetail = (ScrollView) scrollPage(detailContent);
        settingsDetail.setVisibility(View.GONE);
        settingsFrame.addView(settingsDetail);
        return settingsFrame;
    }

    void settingsRow(LinearLayout parent, String title, String desc, String key) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(round(CARD, 12, LINE));
        r.setPadding(dp(16), dp(14), dp(14), dp(14));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(text(title, 16, TEXT, true));
        tx.addView(text(desc, 13, SUB, false));
        r.addView(tx, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(text("›", 22, SUB, false));
        r.setOnClickListener(v -> openSection(key, title));
        LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        p.bottomMargin = dp(8);
        parent.addView(r, p);
    }

    void showSettingsList() {
        currentSection = null;
        if (settingsDetail == null) return;
        settingsDetail.setVisibility(View.GONE);
        settingsListView.setVisibility(View.VISIBLE);
        updateSettingsNotes();
    }

    void openSection(String key, String title) {
        currentSection = key;
        currentSectionTitle = title;
        settingsListView.setVisibility(View.GONE);
        settingsDetail.setVisibility(View.VISIBLE);
        settingsDetail.scrollTo(0, 0);
        renderSection();
        if ("droiddeck".equals(key)) loadConfig();
    }

    String currentSectionTitle = "";

    void renderSection() {
        if (currentSection == null) return;
        LinearLayout c = detailContent;
        c.removeAllViews();
        TextView back = text("‹  설정", 16, ACCENT_BD, true);
        back.setPadding(dp(2), dp(6), dp(12), dp(6));
        back.setOnClickListener(v -> showSettingsList());
        c.addView(back);
        TextView h = text(currentSectionTitle, 22, TEXT, true);
        h.setPadding(dp(4), dp(4), 0, dp(4));
        c.addView(h);
        settingsNote = text("", 13, SUB, false);
        settingsNote.setPadding(dp(4), 0, dp(4), dp(4));
        c.addView(settingsNote);
        restartButton = button("지금 당근 다시 켜서 적용", ACCENT, Color.WHITE, 48);
        restartButton.setOnClickListener(v -> restartCarrot());
        addFull(c, restartButton, 48, 6);

        switch (currentSection) {
            case "general":
                optionGroup(c, "앱 언어", "ui.locale", LOCALES, true);
                optionGroup(c, "시작할 때 업데이트 확인", "ui.checkUpdatesOnStartup", ON_OFF, true);
                break;
            case "translation":
                optionGroup(c, "번역 엔진", "modelProvider", PROVIDERS, false);
                infoCard(c, "로그인", "Claude Code·Codex 로그인은 당근 화면에서 해요.\n① 아래 '당근 화면 열기' → ② 당근 설정의 로그인 버튼 → ③ 폰 브라우저가 열리면 로그인 → ④ 이 앱으로 돌아오기\n브라우저가 안 열리면 이 앱 홈에 '🔑 로그인 창 열기' 가 떠요.", "당근 화면 열기");
                optionGroup(c, "원문 언어", "translation.sourceLanguage", SOURCE_LANGS, true);
                optionGroup(c, "번역 언어", "translation.targetLanguage", TARGET_LANGS, true);
                break;
            case "ocr":
                optionGroup(c, "텍스트 영역 검출 방식", "ocr.pipeline", OCR_PIPELINES, false);
                optionGroup(c, "OCR 장치", "ocr.device", OCR_DEVICES, false);
                break;
            case "image":
                optionGroup(c, "인페인팅 모델", "inpainting.model", INPAINT_MODELS, false);
                infoCard(c, "Codex 이미지 도구", "Codex 이미지 편집·원문 제거 옵션은 당근 화면에서 바꿀 수 있어요.", "당근 화면 열기");
                break;
            case "research":
                infoCard(c, "Tavily API 키", "인터넷 조사에 쓰는 Tavily 키는 암호화되어 저장돼서, 당근 화면의 '인터넷 조사'에서 입력해야 해요.\n남은 크레딧도 그 화면에서 볼 수 있어요.", "당근 화면 열기");
                break;
            case "hardware":
                infoCard(c, "감지된 하드웨어", hardwareInfo.isEmpty() ? "당근을 한 번 켜면 GPU 정보가 여기에 나와요.\n폰(DroidDeck)에서는 Windows용 GPU 가속을 쓸 수 없어서 CPU로 동작해요." : hardwareInfo, null);
                optionGroup(c, "그래픽 GPU", "hardware.graphicsGpuPreference", GRAPHICS_GPU, false);
                infoCard(c, "권장값 적용", "GPU별 권장값 적용은 당근 화면의 '하드웨어'에서 할 수 있어요.\n폰에서는 OCR=CPU, 인페인팅=AOT 최소, 번역=Claude Code 를 추천해요.", null);
                break;
            case "format":
                infoCard(c, "기본 서식", "글꼴·크기·줄 간격·정렬 같은 기본 서식은 미리보기를 보면서 바꿔야 해서 당근 화면에서 바꿔요.", "당근 화면 열기");
                break;
            case "shortcuts":
                infoCard(c, "단축키", "단축키는 키보드용이라 당근 화면에서 바꿔요.\nDroidDeck에 키보드를 연결했다면 Ctrl+K 로 명령 팔레트를 열 수 있어요.", "당근 화면 열기");
                break;
            case "droiddeck":
                buildDroidDeckSection(c);
                break;
            case "deckgame":
                buildDeckGameSection(c);
                break;
            case "deck": {
                LinearLayout k0 = card(c, "① 백그라운드 동작 → '안 함' (꼭 필요)");
                k0.addView(text(BG_TIP, 14, DIM, false));
                Button b0 = button("DroidDeck 열기", ACCENT, Color.WHITE, 48);
                b0.setOnClickListener(v -> {
                    try { startActivity(getPackageManager().getLaunchIntentForPackage(DROIDDECK_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
                    catch (Exception e) { openDroidDeck(); }
                });
                addFull(k0, b0, 48, 10);
                LinearLayout k = card(c, "② 배터리 제한 없음");
                k.addView(text("DroidDeck이 꺼지지 않으면 이 앱만 열어도 당근이 바로 켜져요.\nDroidDeck 배터리를 '제한 없음'으로 하고, 데스크톱을 연 채 홈 버튼으로 나가 두세요.", 14, DIM, false));
                Button b1 = button("DroidDeck 배터리 설정 열기", ACCENT, Color.WHITE, 48);
                b1.setOnClickListener(v -> openDeckBatterySettings());
                addFull(k, b1, 48, 10);
                LinearLayout k2 = card(c, "데스크톱 바로 열기 (실험)");
                String saved = getSharedPreferences("app", MODE_PRIVATE).getString("deck_screen", null);
                k2.addView(text("DroidDeck이 다른 앱에 열어 둔 화면 중에 데스크톱을 바로 여는 것이 있으면, '데스크톱 열기' 버튼을 안 눌러도 돼요. ★ 표시부터 하나씩 눌러 보세요.\n"
                        + (saved == null ? "지금: 기본(DroidDeck 첫 화면)" : "지금: " + saved.replace(DROIDDECK_PACKAGE, "")), 14, DIM, false));
                Button b2 = button("DroidDeck 화면 고르기", CARD, TEXT, 48);
                b2.setOnClickListener(v -> chooseDeckDesktopScreen());
                addFull(k2, b2, 48, 10);
                Button b3 = button("기본으로 되돌리기", CARD, TEXT, 48);
                b3.setOnClickListener(v -> { getSharedPreferences("app", MODE_PRIVATE).edit().remove("deck_screen").apply(); renderSection(); });
                addFull(k2, b3, 48, 8);
                break;
            }
            case "update": {
                LinearLayout k = card(c, "앱 업데이트");
                k.addView(text("지금 버전: " + myVersionName() + "\n앱을 켤 때마다 새 버전이 있는지 확인해요. 있으면 버튼 하나로 지금 앱 위에 덮어 설치돼요. (설정·원고는 그대로)", 14, DIM, false));
                Button b = button("지금 업데이트 확인", ACCENT, Color.WHITE, 48);
                b.setOnClickListener(v -> checkUpdate(false));
                addFull(k, b, 48, 10);
                break;
            }
        }
        updateSettingsNotes();
    }

    void infoCard(LinearLayout parent, String title, String body, String buttonLabel) {
        LinearLayout k = card(parent, title);
        k.addView(text(body, 14, DIM, false));
        if (buttonLabel != null) {
            Button b = button(buttonLabel, CARD, TEXT, 46);
            b.setOnClickListener(v -> openDroidDeck());
            addFull(k, b, 46, 10);
        }
    }

    /** 당근 설정 화면의 라디오 목록처럼: 고르면 바로 저장 */
    void optionGroup(LinearLayout parent, String title, String key, Opt[] opts, boolean compact) {
        sectionLabel(parent, title + (pendingKeys.contains(key) ? "  · 적용 대기" : ""));
        Object cur = settingValues.get(key);
        String curS = cur == null ? null : String.valueOf(cur);
        if (compact) {
            // 짧은 선택지는 칩 모양으로 여러 줄
            LinearLayout row = null;
            for (int k = 0; k < opts.length; k++) {
                if (k % 3 == 0) {
                    row = new LinearLayout(this);
                    LinearLayout.LayoutParams rp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
                    rp.bottomMargin = dp(6);
                    parent.addView(row, rp);
                }
                Opt op = opts[k];
                boolean on = op.value.equals(curS);
                Button b = button(op.label, on ? ACCENT : CARD, on ? Color.WHITE : TEXT, 46);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                b.setOnClickListener(v -> saveSetting(key, op.value));
                LinearLayout.LayoutParams bp = lp(0, dp(46), 1);
                bp.rightMargin = dp(6);
                row.addView(b, bp);
            }
            if (opts.length % 3 != 0) for (int k = opts.length % 3; k < 3; k++) row.addView(new View(this), lp(0, dp(46), 1));
            return;
        }
        for (Opt op : opts) {
            boolean on = op.value.equals(curS);
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setBackground(round(on ? ACCENT_SOFT : CARD, 12, on ? ACCENT_BD : LINE));
            r.setPadding(dp(14), dp(12), dp(14), dp(12));
            TextView radio = text(on ? "◉" : "○", 20, on ? ACCENT_BD : SUB, false);
            r.addView(radio);
            LinearLayout tx = new LinearLayout(this);
            tx.setOrientation(LinearLayout.VERTICAL);
            tx.setPadding(dp(12), 0, 0, 0);
            tx.addView(text(op.label, 15, TEXT, true));
            if (op.desc != null) tx.addView(text(op.desc, 13, SUB, false));
            r.addView(tx, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.setOnClickListener(v -> saveSetting(key, op.value));
            LinearLayout.LayoutParams p = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
            p.bottomMargin = dp(8);
            parent.addView(r, p);
        }
    }

    void updateSettingsNotes() {
        String base;
        if (!connected) base = "DroidDeck이 쉬는 중이에요. 바꾼 설정은 폰에 적어 두었다가 당근이 켜질 때 자동으로 적용돼요.";
        else if (!settingsFound) base = "당근을 한 번 켜서 설정 파일이 생기면, 여기서 고른 값이 그때 적용돼요.";
        else if (!pendingKeys.isEmpty() && "running".equals(carrot)) base = "바꾼 설정 " + pendingKeys.size() + "개가 적용 대기 중이에요. 당근을 다시 켜면 적용돼요.";
        else base = "고르면 바로 저장돼요. 당근에서 바꾼 값도 여기 그대로 보여요.";
        boolean showRestart = connected && !pendingKeys.isEmpty() && "running".equals(carrot);
        if (settingsListNote != null) { settingsListNote.setText(base); listRestartButton.setVisibility(showRestart ? View.VISIBLE : View.GONE); }
        boolean appSection = "droiddeck".equals(currentSection) || "deck".equals(currentSection) || "update".equals(currentSection) || "deckgame".equals(currentSection);
        if (settingsNote != null && appSection) { settingsNote.setText(""); restartButton.setVisibility(View.GONE); }
        else if (settingsNote != null) { settingsNote.setText(base); restartButton.setVisibility(showRestart ? View.VISIBLE : View.GONE); }
        else if (restartButton != null) restartButton.setVisibility(View.GONE);
    }

    void applySettingsJson(JSONObject j) {
        if (j != null && j.optBoolean("ok")) getSharedPreferences("app", MODE_PRIVATE).edit().putString("settings_cache", j.toString()).apply();
        JSONObject v = j.optJSONObject("values");
        if (v != null) {
            settingValues.clear();
            for (java.util.Iterator<String> it = v.keys(); it.hasNext(); ) {
                String k = it.next();
                settingValues.put(k, v.opt(k));
            }
        }
        pendingKeys.clear();
        JSONArray p = j.optJSONArray("pending");
        if (p != null) for (int k = 0; k < p.length(); k++) pendingKeys.add(p.optString(k));
        settingsFound = j.optBoolean("found", false);
        carrot = j.optString("carrot", carrot);
        JSONObject hw = j.optJSONObject("hardware");
        StringBuilder sb = new StringBuilder();
        if (hw != null) {
            String name = hw.optString("gpuName", "");
            if (!name.isEmpty() && !"null".equals(name)) sb.append("GPU: ").append(name).append('\n');
            String vendor = hw.optString("gpuVendor", "");
            if (!vendor.isEmpty() && !"null".equals(vendor)) sb.append("제조사: ").append(vendor).append('\n');
            long mem = hw.optLong("gpuMemoryMb", 0);
            if (mem > 0) sb.append("GPU 메모리: ").append(mem / 1024.0 > 1 ? String.format(Locale.KOREA, "%.1f GB", mem / 1024.0) : mem + " MB").append('\n');
        }
        hardwareInfo = sb.toString().trim();
        if (currentSection != null && !"droiddeck".equals(currentSection)) renderSection();
        updateSettingsNotes();
    }

    void loadSettings() {
        if (!connected) {
            // DroidDeck이 쉬는 중: 마지막으로 받은 설정을 보여 줌 (바꾸면 우편함으로 전달)
            String cache = getSharedPreferences("app", MODE_PRIVATE).getString("settings_cache", null);
            if (cache != null && settingValues.isEmpty()) {
                try { applySettingsJson(new JSONObject(cache)); } catch (Exception ignored) { }
            }
            updateSettingsNotes();
            return;
        }
        net.execute(() -> {
            try {
                JSONObject j = getJson("/settings");
                main.post(() -> applySettingsJson(j));
            } catch (Exception e) {
                main.post(() -> { if (settingsListNote != null) settingsListNote.setText("설정을 불러오지 못했어요: " + e.getMessage()); });
            }
        });
    }

    void saveSetting(String key, String value) {
        Object typed = "true".equals(value) ? Boolean.TRUE : "false".equals(value) ? Boolean.FALSE : value;
        settingValues.put(key, typed);
        renderSection();
        if (!connected) { queueSetting(key, typed); return; }
        net.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put(key, typed);
                JSONObject j = postJson("/settings", body);
                main.post(() -> {
                    if (j.optBoolean("ok")) {
                        applySettingsJson(j);
                        Toast.makeText(this, j.optString("note", "저장했어요"), Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "저장 실패: " + j.optString("error"), Toast.LENGTH_LONG).show();
                        loadSettings();
                    }
                });
            } catch (Exception e) {
                main.post(() -> queueSetting(key, typed));
            }
        });
    }

    // ------------------------------------------------------------------ DroidDeck 화면 (carrot.sh 설정: 배율·창·자동 실행)

    String scaleSel = "1.0", windowSel = "maximized", autoSel = "on";
    final List<Button> scaleButtons = new ArrayList<>(), windowButtons = new ArrayList<>(), autoButtons = new ArrayList<>();
    TextView configNote;

    Button segButton(LinearLayout row, List<Button> group, String label, String value, Runnable onPick) {
        Button b = button(label, CARD, TEXT, 46);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTag(value);
        b.setOnClickListener(v -> onPick.run());
        group.add(b);
        LinearLayout.LayoutParams p = lp(0, dp(46), 1);
        p.rightMargin = dp(6);
        row.addView(b, p);
        return b;
    }

    void paintGroup(List<Button> group, String selected) {
        for (Button b : group) {
            boolean on = selected.equals(b.getTag());
            b.setBackground(round(on ? ACCENT : CARD, 10, on ? ACCENT_BD : LINE));
            b.setTextColor(on ? Color.WHITE : TEXT);
        }
    }

    void buildDroidDeckSection(LinearLayout c) {
        scaleButtons.clear();
        windowButtons.clear();
        autoButtons.clear();
        LinearLayout sc = card(c, "글자·버튼 크기 (화면 배율)");
        sc.addView(text("보통(1배)을 추천해요. 크게 하면 당근 창이 폰 화면보다 커져서 잘릴 수 있어요.", 13, SUB, false));
        LinearLayout r1 = new LinearLayout(this);
        r1.setPadding(0, dp(10), 0, 0);
        for (String v : new String[]{"1.0", "1.25", "1.5"}) segButton(r1, scaleButtons, v.equals("1.0") ? "보통" : v + "배", v, () -> { scaleSel = v; paintAll(); });
        sc.addView(r1);

        LinearLayout wc = card(c, "당근 창 모양");
        LinearLayout r2 = new LinearLayout(this);
        segButton(r2, windowButtons, "꽉 차게", "maximized", () -> { windowSel = "maximized"; paintAll(); });
        segButton(r2, windowButtons, "전체 화면", "fullscreen", () -> { windowSel = "fullscreen"; paintAll(); });
        segButton(r2, windowButtons, "보통 창", "normal", () -> { windowSel = "normal"; paintAll(); });
        wc.addView(r2);

        LinearLayout ac = card(c, "DroidDeck 켤 때 당근 자동 실행");
        LinearLayout r3 = new LinearLayout(this);
        segButton(r3, autoButtons, "켜기", "on", () -> { autoSel = "on"; paintAll(); });
        segButton(r3, autoButtons, "끄기", "off", () -> { autoSel = "off"; paintAll(); });
        ac.addView(r3);
        ac.addView(text("꺼도 이 앱을 열면 당근이 켜져요.", 13, SUB, false));

        configNote = text("", 14, SUB, false);
        configNote.setPadding(dp(4), 0, dp(4), dp(10));
        c.addView(configNote);
        Button save = button("저장", ACCENT, Color.WHITE, 54);
        save.setOnClickListener(v -> saveConfig());
        addFull(c, save, 54, 0);
        paintAll();
    }

    void paintAll() {
        paintGroup(scaleButtons, scaleSel);
        paintGroup(windowButtons, windowSel);
        paintGroup(autoButtons, autoSel);
    }

    void applyConfigJson(JSONObject j) {
        String sc = j.optString("scale", scaleSel);
        for (String v : new String[]{"1.0", "1.25", "1.5"}) if (Math.abs(Double.parseDouble(v) - parseD(sc)) < 0.01) sc = v;
        scaleSel = sc;
        windowSel = j.optString("window", windowSel);
        autoSel = j.optString("autostart", autoSel);
        paintAll();
    }

    static double parseD(String s) {
        try { return Double.parseDouble(s); } catch (Exception e) { return 1.0; }
    }

    void loadConfig() {
        if (configNote == null) return;
        configNote.setTextColor(SUB);
        if (!connected) {
            configNote.setText("DroidDeck에 연결되면 저장할 수 있어요.\n터미널에서는: bash ~/carrot.sh mobile 1 maximized");
            return;
        }
        configNote.setText("현재 설정을 불러오는 중…");
        net.execute(() -> {
            try {
                JSONObject j = getJson("/config");
                main.post(() -> { applyConfigJson(j); configNote.setText("바꾼 뒤 '저장'을 누르세요. 당근을 다시 켜면 적용돼요."); });
            } catch (Exception e) {
                main.post(() -> configNote.setText("설정을 불러오지 못했어요: " + e.getMessage()));
            }
        });
    }

    void saveConfig() {
        if (!connected) {
            Toast.makeText(this, "DroidDeck에 연결되지 않았어요.", Toast.LENGTH_LONG).show();
            return;
        }
        final String q = "/config?scale=" + scaleSel + "&window=" + windowSel + "&autostart=" + autoSel;
        net.execute(() -> {
            try {
                JSONObject j = postJson(q, null);
                main.post(() -> {
                    if (j.optBoolean("ok")) {
                        applyConfigJson(j);
                        configNote.setText("✔ 저장했어요. 당근을 다시 켜면 적용돼요.");
                        configNote.setTextColor(OK);
                        if ("running".equals(carrot)) {
                            pendingKeys.add("droiddeck");
                            updateSettingsNotes();
                            restartButton.setVisibility(View.VISIBLE);
                        }
                    } else {
                        configNote.setText("저장 실패: " + j.optString("error"));
                        configNote.setTextColor(ERR);
                    }
                });
            } catch (Exception e) {
                main.post(() -> { configNote.setText("저장 실패: " + e.getMessage()); configNote.setTextColor(ERR); });
            }
        });
    }

    // ------------------------------------------------------------------ DroidDeck '게임'으로 당근 바로 실행 (데스크톱 없이)

    static final String DECK_OPTIONS = "--no-sandbox --disable-gpu --disable-gpu-compositing --disable-gpu-sandbox --carrot-renderer-recovery";
    static final java.util.regex.Pattern DECK_LINK = java.util.regex.Pattern.compile("droiddeck://game/[1-9][0-9]{0,19}");
    boolean deckReady = false;
    long deckLinkOpenedAt = 0;
    TextView deckPrepLog;

    String deckLink() {
        return getSharedPreferences("app", MODE_PRIVATE).getString("deck_link", null);
    }

    /** 폰 저장소에 당근 사본이 있거나(도우미가 알려 줌) 실행 링크가 있으면 DroidDeck 게임 방식으로 바로 켬 */
    boolean deckDirect() {
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        return !p.getBoolean("deck_off", false) && (deckLink() != null || p.getBoolean("deck_ready", false));
    }

    /** DroidDeck이 '게임 추가'로 등록한 당근 exe를 바로 실행 (exe 경로로 찾음 → 링크 복사 불필요) */
    static final String DECK_EXE_DOC = "primary:Download/CarrotMangaTranslator/CarrotMangaTranslator.exe";

    /** DroidDeck이 당근(추가한 게임)을 바로 실행. 이미 실행 중이면 그 화면으로 돌아감 */
    boolean openDeckLink() {
        // 실행 전에 폰 저장소의 당근 폴더(실행기 등)를 먼저 고침. 권한이 없으면 한 번만 물어봄
        if (needPermAsk()) { askPerms(this::openDeckLinkNow); return true; }
        if (canFixDeck()) {
            net.execute(() -> {
                String fixed = repairDeckFolder();
                main.post(() -> {
                    if (fixed != null) Toast.makeText(this, fixed, Toast.LENGTH_SHORT).show();
                    openDeckLinkNow();
                });
            });
            return true;
        }
        return openDeckLinkNow();
    }

    boolean openDeckLinkNow() {
        String link = deckLink();
        try {
            Intent i;
            if (link != null) {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(DROIDDECK_PACKAGE);
            } else {
                // DroidDeck은 VIEW로 받은 .exe가 '추가한 게임' 폴더 안에 있으면 그 게임을 실행함
                Uri exe = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", DECK_EXE_DOC);
                i = new Intent(Intent.ACTION_VIEW, exe).setClassName(DROIDDECK_PACKAGE, DROIDDECK_PACKAGE + ".FrontEndActivity");
            }
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            deckLinkOpenedAt = System.currentTimeMillis();
            // 당근이 꺼져 있었으면: 켜진 게 확인되는 순간 이 앱으로 자동 복귀
            boolean wasRunning = connected && "running".equals(carrot);
            startBgWatch(!wasRunning && !noReturnOnce);
            noReturnOnce = false;
            return true;
        } catch (Exception e) {
            Toast.makeText(this, "DroidDeck에서 링크를 열지 못했어요: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    void pasteDeckLink() {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        String text = "";
        if (cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            text = t == null ? "" : t.toString();
        }
        java.util.regex.Matcher m = DECK_LINK.matcher(text);
        if (!m.find()) {
            Toast.makeText(this, "복사된 실행 링크가 없어요. DroidDeck에서 당근 게임 → '실행 링크 복사'를 먼저 눌러 주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        getSharedPreferences("app", MODE_PRIVATE).edit().putString("deck_link", m.group()).putBoolean("deck_off", false).apply();
        Toast.makeText(this, "연결했어요: " + m.group(), Toast.LENGTH_SHORT).show();
        renderSection();
        updateHome();
    }

    void prepareDeck() {
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_off", false).apply();
        if (connected && helperVersion >= 5) {
            if (deckPrepLog != null) deckPrepLog.setText("준비 중… (처음엔 당근 프로그램 복사로 몇 분 걸려요)");
            net.execute(() -> {
                try {
                    JSONObject j = postJson("/deck", null);
                    main.post(() -> {
                        if (!j.optBoolean("ok")) Toast.makeText(this, j.optString("error", "준비 실패"), Toast.LENGTH_LONG).show();
                        else main.postDelayed(deckPoll, 2000);
                    });
                } catch (Exception e) {
                    main.post(() -> Toast.makeText(this, "준비 요청 실패: " + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            });
        } else {
            copyAndOpen("bash ~/carrot.sh deck", "준비 명령을 복사했어요. DroidDeck 터미널에 붙여넣고 Enter.");
        }
    }

    final Runnable deckPoll = new Runnable() {
        @Override
        public void run() {
            net.execute(() -> {
                JSONObject j = null;
                try { j = getJson("/deck"); } catch (Exception ignored) { }
                final JSONObject r = j;
                main.post(() -> {
                    String st = r == null ? "running" : r.optString("status");
                    if (deckPrepLog != null && r != null) {
                        String log = r.optString("log").trim();
                        deckPrepLog.setText(("ok".equals(st) ? "✔ 준비 완료\n\n" : "fail".equals(st) ? "✘ 준비 실패\n\n" : "준비 중…\n\n") + log);
                        deckPrepLog.setTextColor("ok".equals(st) ? OK : "fail".equals(st) ? ERR : DIM);
                    }
                    if (r != null) {
                        deckReady = r.optBoolean("ready", deckReady);
                        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_ready", deckReady).apply();
                    }
                    if ("running".equals(st) || r == null) main.postDelayed(this, 2000);
                });
            });
        }
    };

    void buildDeckGameSection(LinearLayout c) {
        String link = deckLink();
        LinearLayout k0 = card(c, null);
        k0.addView(text("DroidDeck의 '추가한 게임'으로 당근을 등록하면, 이 앱에서 누르자마자 DroidDeck이 당근을 바로 띄워요.\n데스크톱 열기·터미널이 필요 없어요. (한 번만 설정)", 14, DIM, false));
        boolean direct = deckDirect();
        TextView st = text(link != null ? "✔ 연결됨: " + link : direct ? "✔ 준비됨 (2·3번을 했다면 바로 열려요)" : "○ 아직 준비 안 됨 (1번부터)", 14, direct ? OK : SUB, true);
        st.setPadding(0, dp(8), 0, 0);
        k0.addView(st);
        if (direct) {
            Button run = button("당근 바로 열기 (시험)", ACCENT, Color.WHITE, 48);
            run.setOnClickListener(v -> openDeckLink());
            addFull(k0, run, 48, 10);
        }

        LinearLayout kf = card(c, "폴더 자동 고침" + (canFixDeck() ? "  ✔ 켜짐" : ""));
        kf.addView(text(canFixDeck()
                ? "당근을 열 때마다 앱이 실행기를 최신으로 맞추고, 'exe 가 없습니다' 같은 오류를 알아서 고쳐요."
                : "한 번만 허용하면 실행기 오류를 앱이 알아서 고쳐요. (모든 파일 접근 허용 스위치 켜기 → 뒤로)", 14, DIM, false));
        boolean fix = canFixDeck();
        Button fb = button(fix ? "지금 점검하기" : "폴더 허용하기", fix ? CARD : ACCENT, fix ? TEXT : Color.WHITE, 48);
        fb.setOnClickListener(v -> {
            if (!canFixDeck()) { afterDeckTree = null; openAllFilesSettings(); return; }
            net.execute(() -> { String f = repairDeckFolder(); main.post(() -> Toast.makeText(this, f != null ? f : "이상 없어요 ✔", Toast.LENGTH_LONG).show()); });
        });
        addFull(kf, fb, 48, 10);

        LinearLayout k1 = card(c, "1. 폰 저장소에 당근 준비" + (direct ? "  ✔" : ""));
        k1.addView(text("당근 프로그램을 폰의 Download/CarrotMangaTranslator 폴더로 복사해요. (작업·모델 데이터는 지금 그대로 같이 써요)\n"
                + (connected && helperVersion >= 5 ? "DroidDeck 데스크톱이 켜져 있으면 버튼만 누르면 돼요." : "DroidDeck 데스크톱 터미널에 명령을 붙여넣어야 해요."), 14, DIM, false));
        Button prep = button(deckReady ? "다시 준비 (당근 업데이트 후)" : "준비하기", deckReady ? CARD : ACCENT, deckReady ? TEXT : Color.WHITE, 48);
        prep.setOnClickListener(v -> prepareDeck());
        addFull(k1, prep, 48, 10);
        deckPrepLog = text("", 12, DIM, false);
        deckPrepLog.setPadding(0, dp(8), 0, 0);
        deckPrepLog.setTextIsSelectable(true);
        k1.addView(deckPrepLog);

        LinearLayout k2 = card(c, "2. DroidDeck에서 게임 추가");
        k2.addView(text("DroidDeck → 게임 화면 → '게임 추가' → 내부 저장소 → Download → CarrotMangaTranslator → CarrotMangaTranslator.exe", 14, DIM, false));
        Button open = button("DroidDeck 열기", CARD, TEXT, 46);
        open.setOnClickListener(v -> openDroidDeck());
        addFull(k2, open, 46, 10);

        LinearLayout k3 = card(c, "3. 실행 옵션 (이제 안 넣어도 돼요)");
        k3.addView(text("새 실행기가 필요한 옵션을 알아서 넣고, '데이터 락 오류'가 나지 않게 남은 락도 정리해요. 이미 넣었다면 그대로 둬도 괜찮아요.\n" + DECK_OPTIONS, 14, DIM, false));
        Button copy = button("실행 옵션 복사", CARD, TEXT, 46);
        copy.setOnClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("carrot options", DECK_OPTIONS));
            Toast.makeText(this, "실행 옵션을 복사했어요. DroidDeck 실행 옵션 칸에 붙여넣으세요.", Toast.LENGTH_LONG).show();
        });
        addFull(k3, copy, 46, 10);

        LinearLayout k4 = card(c, "4. (선택) 실행 링크 연결");
        k4.addView(text("보통은 안 해도 돼요. '당근 바로 열기'를 눌렀는데 DroidDeck이 첫 화면만 보여 주면, DroidDeck에서 당근 게임 메뉴 → '실행 링크 복사' → 여기로 돌아와 아래 버튼.", 14, DIM, false));
        Button paste = button("복사한 링크 붙여넣기", ACCENT, Color.WHITE, 48);
        paste.setOnClickListener(v -> pasteDeckLink());
        addFull(k4, paste, 48, 10);
        if (link != null) {
            Button off = button("연결 해제", CARD, TEXT, 44);
            off.setOnClickListener(v -> { getSharedPreferences("app", MODE_PRIVATE).edit().remove("deck_link").apply(); renderSection(); updateHome(); });
            addFull(k4, off, 44, 8);
        }
        if (direct) {
            Button off2 = button("게임 방식 끄기 (데스크톱 방식으로)", CARD, TEXT, 44);
            off2.setOnClickListener(v -> { getSharedPreferences("app", MODE_PRIVATE).edit().remove("deck_link").putBoolean("deck_off", true).apply(); renderSection(); updateHome(); });
            addFull(k4, off2, 44, 8);
        }

        infoCard(c, "알아 두기", "• 이 방식으로 켠 당근은 DroidDeck 게임 화면에서 꽉 찬 화면으로 떠요.\n"
                + "• 처음 한 번은 Claude·Codex 로그인을 다시 해야 할 수 있어요. (Windows 환경이 새로 만들어져서)\n"
                + "• 원고는 폰 저장소 Download/CarrotMangaTranslator/Inbox 에 들어가고, 당근에서는 Z:\\root\\Storage\\Download\\CarrotMangaTranslator\\Inbox 로 보여요.", null);
    }

    static String cleanChapter(String s) {
        String t = s.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim().replaceAll("^[. ]+|[. ]+$", "");
        if (t.length() > 80) t = t.substring(0, 80);
        return t.isEmpty() ? "원고" : t;
    }

    /** 당근이 못 읽는 그림(HEIC·GIF·BMP·AVIF 등) → JPG 로 바꾼 바이트. 바꿀 필요 없으면 null */
    byte[] convertedJpeg(Item it) {
        String m = it.mime == null ? "" : it.mime.toLowerCase(Locale.ROOT);
        String n = it.name == null ? "" : it.name.toLowerCase(Locale.ROOT);
        boolean okExt = n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp");
        boolean okMime = m.equals("image/jpeg") || m.equals("image/png") || m.equals("image/webp");
        boolean hasExt = n.lastIndexOf('.') > 0 && n.length() - n.lastIndexOf('.') <= 6;
        if (okExt || (!hasExt && okMime)) return null;
        if (!m.startsWith("image/") && !(n.endsWith(".heic") || n.endsWith(".heif") || n.endsWith(".avif") || n.endsWith(".gif") || n.endsWith(".bmp"))) return null;
        try {
            android.graphics.Bitmap bmp;
            if (Build.VERSION.SDK_INT >= 28) {
                bmp = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(getContentResolver(), it.uri),
                        (dec, info, src) -> dec.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE));
            } else {
                try (InputStream in = getContentResolver().openInputStream(it.uri)) { bmp = android.graphics.BitmapFactory.decodeStream(in); }
            }
            if (bmp == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, bo);
            bmp.recycle();
            return bo.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    /** 도우미 없이: 폰 저장소 Download/CarrotMangaTranslator/Inbox/<화 이름>/001.jpg … (DroidDeck 게임 방식용) */
    JSONObject saveToPhoneInbox(Item it, String batch, int index) throws Exception {
        if (Build.VERSION.SDK_INT < 29) throw new Exception("Android 10 이상이 필요해요");
        String ext = "";
        int dot = it.name.lastIndexOf('.');
        if (dot >= 0) ext = it.name.substring(dot).toLowerCase(Locale.ROOT);
        if (ext.isEmpty() || ext.length() > 6) {
            String m = it.mime == null ? "" : it.mime;
            ext = m.contains("png") ? ".png" : m.contains("webp") ? ".webp" : m.contains("zip") ? ".zip" : m.contains("pdf") ? ".pdf" : ".jpg";
        }
        byte[] conv = convertedJpeg(it);
        if (conv != null) ext = ".jpg";
        String chapter = cleanChapter(batch);
        String rel = android.os.Environment.DIRECTORY_DOWNLOADS + "/CarrotMangaTranslator/Inbox/" + chapter + "/";
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, String.format(Locale.ROOT, "%03d%s", index + 1, ext));
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
        if (conv != null) v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        else if (!it.mime.isEmpty()) v.put(MediaStore.MediaColumns.MIME_TYPE, it.mime);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        ContentResolver cr = getContentResolver();
        Uri out = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (out == null) throw new Exception("저장 위치를 만들지 못했어요");
        if (conv != null) {
            try (OutputStream os = cr.openOutputStream(out)) { os.write(conv); }
        } else try (InputStream in = cr.openInputStream(it.uri); OutputStream os = cr.openOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
        android.content.ContentValues done = new android.content.ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(out, done, null, null);
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("folder", "Z:\\root\\Storage\\Download\\CarrotMangaTranslator\\Inbox\\" + chapter);
        return r;
    }

    // ------------------------------------------------------------------ 앱 업데이트 (기존 앱 위에 최신 버전 덮어 설치)

    static final String VERSION_URL = "https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/apk/version.json";
    static final String APK_URL = "https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/apk/CarrotSend.apk";
    static final String ACTION_INSTALL_STATUS = "io.github.carrotdroiddeck.send.INSTALL_STATUS";
    boolean updateChecked = false;
    boolean updating = false;

    int myVersionCode() {
        try {
            return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    String myVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    static final String RAW_BASE = "https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/";
    static final String HEAD_URL = "https://api.github.com/repos/wlee41044-ux/carrot-droiddeck/commits/main";
    volatile String updateRef = "main";   // 최신 커밋 번호 (주소에 넣으면 저장된 옛 사본이 안 옴)

    /** 최신 커밋 번호 (실패하면 main) — raw 주소는 몇 분씩 옛 파일을 주기 때문 */
    String latestRef() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(HEAD_URL).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/vnd.github.sha");
            if (c.getResponseCode() == 200) {
                try (InputStream in = c.getInputStream()) {
                    String sha = new String(readAllBytes(in), "UTF-8").trim();
                    if (sha.matches("[0-9a-f]{40}")) return sha;
                }
            }
        } catch (Exception ignored) {
        }
        return "main";
    }

    /** quiet=true: 새 버전이 있을 때만 알림 */
    void checkUpdate(boolean quiet) {
        if (updating) return;
        net.execute(() -> {
            try {
                String ref = latestRef();
                updateRef = ref;
                HttpURLConnection c = (HttpURLConnection) new URL(RAW_BASE + ref + "/apk/version.json?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(8000);
                c.setUseCaches(false);
                JSONObject j = readJson(c);
                int latest = j.optInt("versionCode", 0);
                String name = j.optString("versionName", "?");
                String notes = j.optString("notes", "");
                main.post(() -> {
                    if (latest > myVersionCode()) {
                        new AlertDialog.Builder(this)
                                .setTitle("새 버전 " + name + " 이 있어요")
                                .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + "지금 버전: " + myVersionName() + "\n받아서 지금 앱 위에 덮어 설치할까요? (설정·원고는 그대로예요)")
                                .setPositiveButton("업데이트", (d, w) -> downloadAndInstall())
                                .setNegativeButton("나중에", null)
                                .show();
                    } else if (!quiet) {
                        Toast.makeText(this, "최신 버전이에요 (" + myVersionName() + ")", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                if (!quiet) main.post(() -> Toast.makeText(this, "업데이트 확인 실패: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    void downloadAndInstall() {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("설치 허용이 필요해요")
                    .setMessage("다음 화면에서 '이 출처 허용'을 켜고, 뒤로 돌아와 다시 '업데이트'를 눌러 주세요. (한 번만)")
                    .setPositiveButton("설정 열기", (d, w) -> {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            Toast.makeText(this, "설정을 열 수 없어요", Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton("취소", null)
                    .show();
            return;
        }
        updating = true;
        Toast.makeText(this, "최신 버전을 받는 중…", Toast.LENGTH_SHORT).show();
        net.execute(() -> {
            java.io.File f = new java.io.File(getCacheDir(), "update.apk");
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(RAW_BASE + updateRef + "/apk/CarrotSend.apk?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(30000);
                c.setUseCaches(false);
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                try (InputStream in = c.getInputStream(); OutputStream out = new java.io.FileOutputStream(f)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                c.disconnect();
                android.content.pm.PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                if (pi == null || !getPackageName().equals(pi.packageName)) throw new Exception("받은 파일이 이 앱이 아니에요");
                if (pi.getLongVersionCode() <= myVersionCode()) throw new Exception("이미 최신 버전이에요");
                android.content.pm.PackageInstaller pkg = getPackageManager().getPackageInstaller();
                android.content.pm.PackageInstaller.SessionParams params =
                        new android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(getPackageName());
                int id = pkg.createSession(params);
                try (android.content.pm.PackageInstaller.Session s = pkg.openSession(id)) {
                    try (InputStream in = new java.io.FileInputStream(f); OutputStream out = s.openWrite("base.apk", 0, f.length())) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        s.fsync(out);
                    }
                    Intent cb = new Intent(this, MainActivity.class).setAction(ACTION_INSTALL_STATUS);
                    int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? android.app.PendingIntent.FLAG_MUTABLE : 0);
                    android.app.PendingIntent pi2 = android.app.PendingIntent.getActivity(this, 7, cb, flags);
                    s.commit(pi2.getIntentSender());
                }
            } catch (Exception e) {
                main.post(() -> { updating = false; Toast.makeText(this, "업데이트 실패: " + e.getMessage(), Toast.LENGTH_LONG).show(); });
            }
        });
    }

    @SuppressWarnings("deprecation")
    /** 알림을 눌렀을 때: 멈춘 번역 이어서 하기 / 완성본 보기 */
    boolean handleWatchIntent(Intent intent) {
        if (intent == null) return false;
        String a = intent.getAction();
        if (WatchService.ACTION_RESUME.equals(a)) {
            intent.setAction(null);
            Toast.makeText(this, "당근을 다시 켜요. 화면이 뜨면 끝난 쪽은 건너뛰고 이어서 해요.", Toast.LENGTH_LONG).show();
            main.postDelayed(this::resumeDroidDeck, 600);
            return true;
        }
        if (WatchService.ACTION_GALLERY.equals(a)) {
            intent.setAction(null);
            main.postDelayed(this::openGalleryApp, 300);
            return true;
        }
        return false;
    }

    /** 번역이 돌고 있으면 알림으로 지켜보기 시작 (게임·유튜브 중에도 멈춤·완성을 알 수 있게) */
    void maybeWatch() {
        boolean any = false;
        for (int i = 0; remoteJobs != null && i < remoteJobs.length(); i++) {
            JSONObject o = remoteJobs.optJSONObject(i);
            if (o != null && (WatchService.live(o.optString("state")) || "stopped".equals(o.optString("state")))) any = true;
        }
        if (!any || WatchService.running) return;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED
                && !prefs().getBoolean("notif_asked", false)) {
            prefs().edit().putBoolean("notif_asked", true).apply();
            try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77); } catch (Exception ignored) { }
        }
        WatchService.start(this);
    }

    /** 멈춘 번역 이어서: 도우미가 살아 있으면 바로, 아니면 당근부터 켬 (켜지면 도우미가 알아서 이어서 함) */
    void resumeJob(String id) {
        if (!(connected && remoteReady)) { resumeDroidDeck(); return; }
        net.execute(() -> {
            boolean ok = false;
            String err = null;
            try {
                JSONObject r = postJson("/translate", new JSONObject().put("resume", id));
                ok = r.optBoolean("ok");
                if (!ok) err = r.optString("error", null);
            } catch (Exception e) { err = e.getClass().getSimpleName(); }
            final boolean fo = ok; final String fe = err;
            main.post(() -> Toast.makeText(this, fo ? "🥕 이어서 번역해요 (끝난 쪽은 건너뜀)" : "아직 안 돼요: " + (fe == null ? "당근 화면이 다 뜬 뒤에 다시 눌러 주세요" : fe), Toast.LENGTH_LONG).show());
        });
    }

    boolean handleInstallStatus(Intent intent) {
        if (intent == null || !ACTION_INSTALL_STATUS.equals(intent.getAction())) return false;
        int st = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -999);
        if (st == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(confirm);
            }
        } else if (st != android.content.pm.PackageInstaller.STATUS_SUCCESS) {
            updating = false;
            String msg = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE);
            Toast.makeText(this, "업데이트 안 됨" + (msg == null ? "" : ": " + msg), Toast.LENGTH_LONG).show();
        }
        intent.setAction(Intent.ACTION_MAIN);
        return true;
    }

    // ------------------------------------------------------------------ DroidDeck 백그라운드 유지 · 데스크톱 바로 열기

    /** DroidDeck 앱 정보 화면 → 배터리 '제한 없음'으로 바꾸게 안내 */
    void openDeckBatterySettings() {
        new AlertDialog.Builder(this)
                .setTitle("DroidDeck 계속 켜 두기")
                .setMessage("안드로이드는 다른 앱을 대신 켜 둘 수 없게 막아 두었어요. 대신 DroidDeck이 꺼지지 않게 설정할 수 있어요.\n\n"
                        + "다음 화면(DroidDeck 앱 정보)에서\n① 배터리 → '제한 없음'\n② (있으면) '사용하지 않을 때 앱 일시정지' 끄기\n\n"
                        + "그리고 DroidDeck은 데스크톱을 연 채로 홈 버튼으로 나가 두세요. (뒤로 가기·최근 앱에서 닫기는 X)")
                .setPositiveButton("DroidDeck 앱 정보 열기", (d, w) -> {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + DROIDDECK_PACKAGE)));
                    } catch (Exception e) {
                        Toast.makeText(this, "설정을 열 수 없어요", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("닫기", null)
                .show();
    }

    /** DroidDeck이 다른 앱에 열어 둔 화면 목록 (데스크톱을 바로 여는 화면이 있는지 찾기) */
    List<String> deckExportedActivities() {
        List<String> out = new ArrayList<>();
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(DROIDDECK_PACKAGE, android.content.pm.PackageManager.GET_ACTIVITIES);
            if (pi.activities != null) for (android.content.pm.ActivityInfo a : pi.activities) if (a.exported && a.enabled) out.add(a.name);
        } catch (Exception ignored) {
        }
        return out;
    }

    void chooseDeckDesktopScreen() {
        List<String> acts = deckExportedActivities();
        if (acts.isEmpty()) {
            Toast.makeText(this, "DroidDeck에서 열 수 있는 화면을 찾지 못했어요.", Toast.LENGTH_LONG).show();
            return;
        }
        // 데스크톱/화면 관련 이름을 위로
        Collections.sort(acts, (a, b) -> Boolean.compare(!looksLikeDesktop(a), !looksLikeDesktop(b)));
        String[] labels = new String[acts.size()];
        for (int k = 0; k < labels.length; k++) {
            String n = acts.get(k);
            labels[k] = (looksLikeDesktop(n) ? "★ " : "") + n.replace(DROIDDECK_PACKAGE, "");
        }
        new AlertDialog.Builder(this)
                .setTitle("DroidDeck 화면 고르기 (실험)")
                .setItems(labels, (d, which) -> tryDeckScreen(acts.get(which)))
                .setNegativeButton("닫기", null)
                .setNeutralButton("목록 복사", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("droiddeck activities", android.text.TextUtils.join("\n", acts)));
                    Toast.makeText(this, "복사했어요. 채팅에 붙여넣어 알려 주세요.", Toast.LENGTH_LONG).show();
                })
                .show();
    }

    static boolean looksLikeDesktop(String n) {
        String l = n.toLowerCase(Locale.ROOT);
        return l.contains("desktop") || l.contains("display") || l.contains("x11") || l.contains("session") || l.contains("vnc") || l.contains("termux");
    }

    void tryDeckScreen(String name) {
        try {
            Intent i = new Intent().setClassName(DROIDDECK_PACKAGE, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            main.postDelayed(() -> new AlertDialog.Builder(this)
                    .setTitle("데스크톱이 바로 열렸나요?")
                    .setMessage(name.replace(DROIDDECK_PACKAGE, "") + "\n\n'예'를 고르면 앞으로 'DroidDeck 열기'가 이 화면으로 바로 갑니다.")
                    .setPositiveButton("예, 이걸로", (d, w) -> {
                        getSharedPreferences("app", MODE_PRIVATE).edit().putString("deck_screen", name).apply();
                        Toast.makeText(this, "기억했어요", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("아니요", null)
                    .show(), 1500);
        } catch (Exception e) {
            Toast.makeText(this, "이 화면은 열 수 없어요: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------ 도우미와 통신

    static JSONObject readJson(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String body = in == null ? "{}" : readAll(in);
        c.disconnect();
        return new JSONObject(body);
    }

    static JSONObject getJson(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(SERVER + path).openConnection();
        c.setConnectTimeout(2000);
        c.setReadTimeout(5000);
        return readJson(c);
    }

    static JSONObject postJson(String path, JSONObject body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(SERVER + path).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(2000);
        c.setReadTimeout(8000);
        byte[] data = body == null ? new byte[0] : body.toString().getBytes("UTF-8");
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        c.setFixedLengthStreamingMode(data.length);
        try (OutputStream out = c.getOutputStream()) { out.write(data); }
        return readJson(c);
    }

    boolean pinging = false;

    final Runnable pingLoop = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            if (!pinging && !sending) {
                pinging = true;
                poll.execute(() -> {
                    JSONObject j = null;
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(SERVER + "/ping").openConnection();
                        c.setConnectTimeout(1200);
                        c.setReadTimeout(4000);
                        JSONObject r = readJson(c);
                        if ("carrot-droiddeck-inbox".equals(r.optString("app"))) j = r;
                    } catch (Exception ignored) {
                    }
                    final JSONObject fin = j;
                    final JSONObject boxLogin = readLoginMailbox();
                    main.post(() -> { pinging = false; mailboxLogin = boxLogin; onPing(fin); });
                });
            }
            main.postDelayed(this, inApp ? 3000 : 1500);
        }
    };

    void onPing(JSONObject j) {
        boolean wasConnected = connected;
        String wasCarrot = carrot;
        connected = j != null;
        learnSetup(j);
        if (j != null) { remoteReady = j.optBoolean("remote", false); remoteWhy = j.optString("remote_why", "도우미가 옛 버전 (v" + j.optInt("version", 0) + ")"); remoteLoading = j.optBoolean("remote_loading", false); JSONArray ja = j.optJSONArray("jobs"); if (ja != null) remoteJobs = ja; }
        syncQueuedJobs();
        maybeWatch();
        if (j != null) {
            helperVersion = j.optInt("version", 0);
            installed = j.optBoolean("installed", false);
            progressText = j.optString("progress", "");
            helperSession = j.optString("session", "desktop");
            getSharedPreferences("app", MODE_PRIVATE).edit().putString("last_session", helperSession)
                    .putLong("last_session_at", System.currentTimeMillis()).apply();
            JSONObject lj = j.optJSONObject("login");
            onLoginInfo(lj != null ? lj : mailboxLogin);
            flushSettingsMailbox();
            deckReady = j.optBoolean("deck", deckReady);
            if (j.has("deck")) getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("deck_ready", deckReady).apply();
            carrot = helperVersion >= HELPER_MIN_VERSION ? j.optString("carrot", "off") : "running";
        } else {
            carrot = "unknown";
            onLoginInfo(mailboxLogin);   // 도우미가 멈춰 있어도 우편함으로 받은 로그인 주소는 보여 줌
        }
        boolean running = connected && "running".equals(carrot);
        boolean viaLink = !connected && deckDirect();
        status.setText(running ? "● 당근 켜짐" : viaLink ? "▶ 당근 열기" : !connected ? "● 연결 안 됨" : "off".equals(carrot) ? "● 당근 꺼짐" : "● 켜는 중");
        status.setTextColor(running ? OK : viaLink ? ACCENT_BD : !connected ? ERR : "off".equals(carrot) ? ERR : ACCENT_BD);
        if (!inApp) updateGate();
        updateHome();
        if (connected && (!wasConnected || !carrot.equals(wasCarrot)) && currentTab == 2 && inApp) loadSettings();
        else updateSettingsNotes();
    }

    static String readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** 마지막으로 쓰던 DroidDeck 세션으로 돌아가기 (데스크톱 세션 위에 게임을 새로 켜서 '세션 중지' 질문이 뜨지 않게) */
    void resumeDroidDeck() {
        android.content.SharedPreferences p = getSharedPreferences("app", MODE_PRIVATE);
        String last = p.getString("last_session", "");
        boolean recent = System.currentTimeMillis() - p.getLong("last_session_at", 0) < 6 * 3600 * 1000L;
        boolean desktopAlive = connected && "desktop".equals(helperSession);
        if (!desktopAlive && deckDirect() && openDeckLink()) return;
        Intent launch = getPackageManager().getLaunchIntentForPackage(DROIDDECK_PACKAGE);
        if (launch != null) {
            try { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception ignored) { }
        }
        openDroidDeck();
    }

    void openDroidDeck() {
        // 게임 방식으로 켜져 있으면 데스크톱 대신 그 당근 화면으로
        // 게임 방식이면(데스크톱 세션이 지금 살아 있는 게 아니면) 당근 게임을 바로 켬 → DroidDeck 첫 화면에서 헤매지 않게
        if (!(connected && "desktop".equals(helperSession)) && deckDirect()) { noReturnOnce = true; if (openDeckLink()) return; }
        String screen = getSharedPreferences("app", MODE_PRIVATE).getString("deck_screen", null);
        if (screen != null) {
            try {
                startActivity(new Intent().setClassName(DROIDDECK_PACKAGE, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception e) {
                getSharedPreferences("app", MODE_PRIVATE).edit().remove("deck_screen").apply();
            }
        }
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

    // ------------------------------------------------------------------ 원고 보내기

    // ------------------------------------------------------------------ 원고 보내기

    View buildSendPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(12));

        TextView head = text("원고", 22, TEXT, true);
        head.setPadding(dp(4), dp(6), 0, dp(2));
        root.addView(head);
        TextView sub = text("고른 페이지가 당근망가번역기의 C:\\CarrotInbox\\<화 이름> 폴더로 들어가요.\n당근 화면에서 '새 원본 추가'를 누르면 그 폴더가 바로 열려요.", 14, SUB, false);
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
        Button gallery = button("갤러리", CARD, TEXT, 54);
        Button files = button("내 파일", CARD, TEXT, 54);
        LinearLayout.LayoutParams half = lp(0, dp(54), 1);
        half.rightMargin = dp(6);
        pickRow.addView(gallery, half);
        LinearLayout.LayoutParams half2 = lp(0, dp(54), 1);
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
        gridBox.setBackground(round(RAIL, 12, LINE));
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
        emptyText = text("아직 고른 페이지가 없어요.\n갤러리·내 파일에서 고르거나,\n갤러리에서 '공유 → DroidDeck 당근으로 보내기'를 누르세요.", 14, SUB, false);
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
        resultText.setBackground(round(0xFF1C2A1E, 10, 0xFF2F5A35));
        resultText.setPadding(dp(14), dp(12), dp(14), dp(12));
        resultText.setVisibility(View.GONE);
        resultText.setTextIsSelectable(true);
        LinearLayout.LayoutParams rp = lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        rp.topMargin = dp(10);
        root.addView(resultText, rp);

        // 보내기 / DroidDeck 열기
        LinearLayout bottom = new LinearLayout(this);
        bottom.setPadding(0, dp(12), 0, 0);
        openDeckButton = button("당근 화면 보기", CARD, TEXT, 60);
        sendButton = button("당근으로 보내기", ACCENT, Color.WHITE, 60);
        sendButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        LinearLayout.LayoutParams ob = lp(0, dp(60), 2);
        ob.rightMargin = dp(8);
        bottom.addView(openDeckButton, ob);
        bottom.addView(sendButton, lp(0, dp(60), 3));
        android.widget.CheckBox auto = new android.widget.CheckBox(this);
        auto.setText("보내면 바로 번역 (완성본은 갤러리로)");
        auto.setTextColor(TEXT);
        auto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        auto.setChecked(autoTranslate());
        auto.setOnCheckedChangeListener((v, on) -> prefs().edit().putBoolean("auto_translate", on).apply());
        root.addView(auto);
        android.widget.CheckBox fast = new android.widget.CheckBox(this);
        fast.setText("폰 빠른 모드 (검수·배치 다듬기 빼고 빠르게)");
        fast.setTextColor(TEXT);
        fast.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        fast.setChecked(fastMode());
        fast.setOnCheckedChangeListener((v, on) -> prefs().edit().putBoolean("fast_mode", on).apply());
        root.addView(fast);
        android.widget.CheckBox cx = new android.widget.CheckBox(this);
        cx.setText("글자 지우기를 Codex에 맡기기 (ChatGPT 로그인한 분만 · 폰 메모리 절약, 그림 위 글자도 깔끔)");
        cx.setTextColor(TEXT);
        cx.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cx.setChecked(codexErase());
        cx.setOnCheckedChangeListener((v, on) -> {
            prefs().edit().putBoolean("codex_erase", on).apply();
            if (on) Toast.makeText(this, "당근에 Codex(ChatGPT)가 로그인되어 있을 때만 맡겨요. 아니면 폰에서 지워요. ChatGPT 사용량을 써요.", Toast.LENGTH_LONG).show();
        });
        root.addView(cx);
        root.addView(bottom);
        openDeckButton.setOnClickListener(v -> openDroidDeck());
        sendButton.setOnClickListener(v -> send());
        return root;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!handleWatchIntent(intent) && !handleInstallStatus(intent)) handleShareIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        resumedAt = System.currentTimeMillis();
        if (!updateChecked) { updateChecked = true; checkUpdate(true); }
        if (deckLinkOpenedAt > 0 && !inApp && System.currentTimeMillis() - deckLinkOpenedAt > 1500) enterApp();
        main.removeCallbacks(pingLoop);
        pingLoop.run();
        if (waitingAllFiles) onAllFilesReturn();
        else if (waitingOverlay) onOverlayReturn();
        else if (canFixDeck()) net.execute(() -> {
            String f = repairDeckFolder();
            if (f != null) main.post(() -> Toast.makeText(this, f, Toast.LENGTH_SHORT).show());
        });
        // 한 번만: DroidDeck 백그라운드 일시 중지 때문에 연결이 끊기는 문제 안내
        if (!getSharedPreferences("app", MODE_PRIVATE).getBoolean("bg_tip_shown", false))
            main.postDelayed(() -> { if (resumed && !isFinishing()) showBgTip(); }, 1200);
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
        poll.shutdownNow();
    }

    String defaultChapterName() {
        return "원고_" + new SimpleDateFormat("MMdd_HHmm", Locale.KOREA).format(new Date());
    }

    // ------------------------------------------------------------------ 고르기

    /** 폰에 깔린 진짜 갤러리 앱(삼성 갤러리 등)으로 고르기. 없으면 안드로이드 사진 선택기 */
    static final String[] GALLERY_APPS = {
            "com.sec.android.gallery3d",          // 삼성 갤러리
            "com.google.android.apps.photos",     // Google 포토
            "com.miui.gallery", "com.coloros.gallery3d", "com.oneplus.gallery", "com.android.gallery3d"};

    void pickFromGallery() {
        for (String pkg : GALLERY_APPS) {
            Intent[] tries = {
                    new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE),
                    new Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).setType("image/*")};
            for (Intent i : tries) {
                i.setPackage(pkg);
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.putExtra("multi-pick", true);                  // 삼성 갤러리 여러 장 고르기
                if (i.resolveActivity(getPackageManager()) == null) continue;
                try {
                    startActivityForResult(i, REQ_GALLERY);
                    return;
                } catch (Exception ignored) {
                }
            }
        }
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
        if (req == REQ_DECK_TREE) { onDeckTreeResult(res, data); return; }
        if (res != RESULT_OK || data == null) { autoSendAfterPick = false; return; }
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
            if (inApp) showTab(1); else currentTab = 1;
            addUris(uris);
        }
    }

    void addUris(List<Uri> uris) {
        if (sending || uris.isEmpty()) return;
        resultText.setVisibility(View.GONE);
        ContentResolver cr = getContentResolver();
        int added = 0, skipped = 0;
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
            if (it.mime.startsWith("text/") || it.name.toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) { skipped++; continue; }   // 텍스트 파일은 무시
            items.add(it);
            loadThumb(it);
            added++;
        }
        applySort();
        if (added > 0 || skipped > 0) Toast.makeText(this, (added > 0 ? added + "장을 추가했어요" : "추가한 사진이 없어요") + (skipped > 0 ? " (텍스트 파일 " + skipped + "개는 빼고)" : ""), Toast.LENGTH_SHORT).show();
        if (autoSendAfterPick && added > 0) {
            autoSendAfterPick = false;
            sortByName = true;
            applySort();
            send();
        }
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

    // ------------------------------------------------------------------ 보내기

    void send() {
        if (sending || items.isEmpty()) return;
        final boolean phoneInbox = !connected && deckDirect();
        if (!connected && !phoneInbox) {
            resultText.setBackground(round(0xFF2A1C1C, 12, 0xFF5A2F2F));
            resultText.setText("DroidDeck에 연결되지 않았어요.\n\n상단의 '연결 안 됨'을 눌러 다시 연결한 뒤\n'당근으로 보내기'를 누르세요. (고른 페이지는 그대로 있어요)");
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
                    JSONObject r = phoneInbox ? saveToPhoneInbox(it, batch, idx) : upload(it, batch, idx);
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
            main.post(() -> { finishSend(fOk, fFail, fFolder, fErr); if (fOk > 0 && fFolder != null && autoTranslate()) startRemoteTranslate(fFolder, batch); });
        });
    }

    JSONObject upload(Item it, String batch, int index) throws Exception {
        ContentResolver cr = getContentResolver();
        byte[] data = convertedJpeg(it);
        long length = data != null ? data.length : it.size;
        String upName = it.name, upMime = it.mime;
        if (data != null) {
            int d = upName.lastIndexOf('.');
            upName = (d > 0 ? upName.substring(0, d) : upName) + ".jpg";
            upMime = "image/jpeg";
        }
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
                + "&file=" + URLEncoder.encode(upName, "UTF-8")
                + "&index=" + index;
        HttpURLConnection c = (HttpURLConnection) new URL(SERVER + q).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(60000);
        c.setDoOutput(true);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type", upMime.isEmpty() ? "application/octet-stream" : upMime);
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
            sb.append(autoTranslate() ? "🥕 당근이 바로 번역을 시작해요. 홈에서 진행 상황을 볼 수 있고,\n다 되면 완성본이 갤러리 '완성' 앨범에 들어가요."
                    : "당근 화면 보기 → '새 원본 추가' → 위 폴더를 고르면\n페이지 순서(001, 002 …)대로 들어가요.");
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
