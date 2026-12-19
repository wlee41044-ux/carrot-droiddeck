package io.github.carrotdroiddeck.send;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * 번역 지켜보기: 폰에서 보낸 번역이 도는 동안 알림에 진행 상황을 보여 주고,
 * DroidDeck이 꺼져서 멈추면 "눌러서 이어 하기" 알림, 다 되면 "완성" 알림.
 * (게임·유튜브를 하다가도 알 수 있게. 화면을 빼앗지는 않음)
 */
public class WatchService extends Service {
    static final String CH_RUN = "watch";
    static final String CH_ALERT = "alert";
    static final int ID_RUN = 41, ID_STOP = 42, ID_DONE = 43;
    static final String ACTION_RESUME = "io.github.carrotdroiddeck.send.RESUME";
    static final String ACTION_GALLERY = "io.github.carrotdroiddeck.send.GALLERY";
    static volatile boolean running = false;

    final Map<String, String> lastState = new HashMap<>();
    volatile boolean stop = false;

    static void start(Context c) {
        if (running) return;
        try {
            Intent i = new Intent(c, WatchService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
            running = true;
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(CH_RUN, "번역 진행 상황", NotificationManager.IMPORTANCE_LOW));
            NotificationChannel a = new NotificationChannel(CH_ALERT, "번역 멈춤·완성 알림", NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(a);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        try {
            startForeground(ID_RUN, build(CH_RUN, "🥕 번역 지켜보는 중", "당근 상태를 확인하고 있어요", null, true));
        } catch (Exception e) {
            running = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!loopStarted) {
            loopStarted = true;
            new Thread(this::loop, "watch").start();
        }
        return START_NOT_STICKY;
    }

    boolean loopStarted = false;

    @Override
    public void onDestroy() {
        stop = true;
        running = false;
        super.onDestroy();
    }

    @Override
    public void onTimeout(int startId) {   // Android 15: 오래 돌면 시스템이 끝내라고 함
        stop = true;
        running = false;
        stopSelf();
    }

    PendingIntent openApp(String action, int req) {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (action != null) i.setAction(action);
        return PendingIntent.getActivity(this, req, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    Notification build(String ch, String title, String text, PendingIntent tap, boolean ongoing) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        b.setSmallIcon(ongoing ? android.R.drawable.stat_notify_sync : android.R.drawable.stat_notify_more)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(tap != null ? tap : openApp(null, 1))
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(ongoing);
        return b.build();
    }

    void post(int id, Notification n) {
        try { getSystemService(NotificationManager.class).notify(id, n); } catch (Exception ignored) { }
    }

    void cancel(int id) {
        try { getSystemService(NotificationManager.class).cancel(id); } catch (Exception ignored) { }
    }

    static boolean live(String st) {
        return "queued".equals(st) || "import".equals(st) || "translate".equals(st);
    }

    void loop() {
        long lostSince = 0, idleSince = 0, startedAt = System.currentTimeMillis();
        boolean hadLive = false, alerted = false;
        String lastLiveTitle = "";
        while (!stop) {
            JSONObject j = null;
            try { j = MainActivity.getJson("/ping"); } catch (Exception ignored) { }
            long now = System.currentTimeMillis();
            if (j != null) {
                lostSince = 0;
                if (alerted) { cancel(ID_STOP); alerted = false; }
                JSONArray jobs = j.optJSONArray("jobs");
                JSONObject cur = null;
                int liveCount = 0, stopped = 0;
                for (int i = 0; jobs != null && i < jobs.length(); i++) {
                    JSONObject o = jobs.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id"), st = o.optString("state");
                    String was = lastState.put(id, st);
                    if (was != null && live(was) && ("done".equals(st) || "partial".equals(st))) {
                        String msg = "done".equals(st) ? "완성본이 갤러리 '완성' 앨범에 들어갔어요." : "일부만 완성됐어요 (" + o.optInt("done") + "/" + o.optInt("total") + "쪽). 눌러서 확인";
                        post(ID_DONE, build(CH_ALERT, "✔ 번역 완성: " + o.optString("title"), msg, openApp(ACTION_GALLERY, 3), false));
                    }
                    if (live(st)) { liveCount++; if (cur == null || "translate".equals(st)) cur = o; }
                    if ("stopped".equals(st)) stopped++;
                }
                if (cur != null) {
                    hadLive = true;
                    idleSince = 0;
                    lastLiveTitle = cur.optString("title");
                    String st = cur.optString("state");
                    String text = "translate".equals(st)
                            ? "번역 중 " + cur.optInt("done") + "/" + cur.optInt("total") + "쪽" + (cur.optString("step").isEmpty() ? "" : " · " + cur.optString("step"))
                              + (cur.optInt("avg_secs") > 0 ? " · 남은 시간 약 " + (cur.optInt("avg_secs") * Math.max(0, cur.optInt("total") - cur.optInt("done")) / 60) + "분" : "")
                            : "import".equals(st) ? "원고 가져오는 중" : "차례 기다리는 중";
                    if (liveCount > 1) text += " (뒤에 " + (liveCount - 1) + "개 더)";
                    post(ID_RUN, build(CH_RUN, "🥕 " + lastLiveTitle, text + "\nDroidDeck은 꺼지지 않게 두세요. 게임·유튜브는 해도 돼요.", null, true));
                } else if (stopped > 0) {
                    idleSince = 0;
                    post(ID_RUN, build(CH_RUN, "🥕 멈춘 번역 이어서 하는 중", "당근 화면이 뜨면 끝난 쪽은 건너뛰고 이어서 해요.", null, true));
                } else {
                    if (idleSince == 0) idleSince = now;
                    if (now - idleSince > 30000) break;    // 할 일 없음 → 끝
                }
            } else {
                if (lostSince == 0) lostSince = now;
                if (hadLive && !alerted && now - lostSince > 45000) {
                    alerted = true;
                    post(ID_STOP, build(CH_ALERT, "⏸ 번역이 멈췄어요",
                            (lastLiveTitle.isEmpty() ? "" : lastLiveTitle + ": ") + "DroidDeck이 꺼졌어요. 눌러서 이어 하기 (끝난 쪽은 건너뛰어요)",
                            openApp(ACTION_RESUME, 2), false));
                    post(ID_RUN, build(CH_RUN, "🥕 번역 멈춤", "알림을 누르면 당근을 다시 켜고 이어서 해요.", openApp(ACTION_RESUME, 2), true));
                }
                if (!hadLive && now - lostSince > 120000) break;   // 처음부터 연결이 없음
                if (now - lostSince > 6 * 3600 * 1000L) break;
            }
            if (now - startedAt > 12 * 3600 * 1000L) break;
            try { Thread.sleep(10000); } catch (InterruptedException e) { break; }
        }
        running = false;
        try { stopForeground(true); } catch (Exception ignored) { }
        stopSelf();
    }
}
