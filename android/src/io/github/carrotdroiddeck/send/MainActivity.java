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

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(16), dp(20), dp(16), dp(16));
        root.setFitsSystemWindows(true);

        // 제목 + 연결 상태
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("당근 보내기", 24, TEXT, true);
        header.addView(title, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status = text("확인 중…", 13, SUB, true);
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setBackground(round(CARD, 20, LINE));
        header.addView(status);
        root.addView(header);

        TextView sub = text("원고 사진을 골라 DroidDeck의 당근망가번역기로 보냅니다.", 14, SUB, false);
        sub.setPadding(0, dp(6), 0, dp(14));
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

        setContentView(root);
        refresh();
        handleShareIntent(getIntent());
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
        connected = ok;
        status.setText(ok ? "● DroidDeck 연결됨" : "● DroidDeck 꺼짐");
        status.setTextColor(ok ? OK : ERR);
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
            Toast.makeText(this, "DroidDeck 앱을 찾지 못했어요.", Toast.LENGTH_LONG).show();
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
