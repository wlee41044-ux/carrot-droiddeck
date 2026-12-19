package io.github.carrotdroiddeck.send;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * DroidDeck 화면 위에 떠 있는 '지금 이걸 누르세요' 안내 카드.
 * DroidDeck은 다른 앱이 설정을 바꾸거나 버튼을 누를 수 없게 되어 있어서, 누르는 건 사용자가 하고
 * 이 카드는 한 단계씩 무엇을 누를지만 알려 줌. (카드 밖을 누르면 그대로 DroidDeck이 눌림)
 * '다른 앱 위에 표시' 허용이 필요함.
 */
class GuideOverlay {

    interface Done {
        void onDone(boolean finished);
    }

    static GuideOverlay current;

    final Context app;
    final WindowManager wm;
    final String title;
    final String[] steps;
    final Done done;
    int step = 0;
    boolean top = false;
    LinearLayout card;
    TextView stepView, body;
    Button prev, next;

    GuideOverlay(Context ctx, String title, String[] steps, Done done) {
        this.app = ctx.getApplicationContext();
        this.wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        this.title = title;
        this.steps = steps;
        this.done = done;
    }

    static boolean show(Context ctx, String title, String[] steps, Done done) {
        if (current != null) current.close(false);
        GuideOverlay g = new GuideOverlay(ctx, title, steps, done);
        if (!g.attach()) return false;
        current = g;
        return true;
    }

    static void hide() {
        if (current != null) current.close(false);
    }

    int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, app.getResources().getDisplayMetrics());
    }

    Button button(String s, int bg, int fg) {
        Button b = new Button(app);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(10));
        b.setBackground(d);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    boolean attach() {
        card = new LinearLayout(app);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF21D1F22);
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(2), 0xFFE07A4F);
        card.setBackground(bg);

        LinearLayout head = new LinearLayout(app);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = new TextView(app);
        t.setText("🥕 " + title);
        t.setTextColor(0xFFE07A4F);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        stepView = new TextView(app);
        stepView.setTextColor(0xFFB8BCC4);
        stepView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        head.addView(stepView);
        card.addView(head);

        body = new TextView(app);
        body.setTextColor(Color.WHITE);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        body.setTypeface(Typeface.DEFAULT_BOLD);
        body.setPadding(0, dp(6), 0, dp(10));
        card.addView(body);

        LinearLayout row = new LinearLayout(app);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button close = button("✕", 0xFF2A2C30, 0xFFB8BCC4);
        close.setOnClickListener(v -> close(false));
        Button move = button(top ? "↓" : "↑", 0xFF2A2C30, 0xFFB8BCC4);
        move.setOnClickListener(v -> {
            top = !top;
            move.setText(top ? "↓" : "↑");
            try { wm.updateViewLayout(card, params()); } catch (Exception ignored) { }
        });
        prev = button("이전", 0xFF2A2C30, Color.WHITE);
        prev.setOnClickListener(v -> { if (step > 0) { step--; render(); } });
        next = button("다음", 0xFFE07A4F, Color.WHITE);
        next.setOnClickListener(v -> {
            if (step < steps.length - 1) { step++; render(); }
            else close(true);
        });
        row.addView(close, new LinearLayout.LayoutParams(dp(44), dp(42)));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(44), dp(42));
        mp.leftMargin = dp(6);
        row.addView(move, mp);
        View gap = new View(app);
        row.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        row.addView(prev, new LinearLayout.LayoutParams(-2, dp(42)));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, dp(42));
        np.leftMargin = dp(8);
        row.addView(next, np);
        card.addView(row);
        render();
        try {
            wm.addView(card, params());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    WindowManager.LayoutParams params() {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        p.gravity = top ? Gravity.TOP : Gravity.BOTTOM;
        p.x = 0;
        p.y = dp(top ? 40 : 96);
        p.horizontalMargin = 0.03f;
        return p;
    }

    void render() {
        stepView.setText((step + 1) + " / " + steps.length);
        body.setText(steps[step]);
        prev.setVisibility(step == 0 ? View.GONE : View.VISIBLE);
        next.setText(step == steps.length - 1 ? "다 했어요 ✔" : "다음");
    }

    void close(boolean finished) {
        try { wm.removeView(card); } catch (Exception ignored) { }
        if (current == this) current = null;
        if (done != null) done.onDone(finished);
    }
}
