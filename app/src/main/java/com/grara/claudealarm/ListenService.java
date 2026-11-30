package com.grara.claudealarm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** ntfy 토픽에 계속 연결해 두고, 메시지가 오면 알림을 띄우는 상시 서비스 */
public class ListenService extends Service {
    static volatile String status = "꺼짐";
    static volatile Runnable onNewMessage; // MainActivity 가 화면 갱신용으로 등록
    static volatile Runnable onSessions;   // 명령 창이 열린 세션 목록 갱신용으로 등록

    private volatile boolean running;
    private volatile HttpURLConnection conn;
    private final Object lock = new Object();
    private Thread worker;
    private boolean fgFailed;
    private ConnectivityManager.NetworkCallback netCb;
    private final Handler main = new Handler(Looper.getMainLooper());

    static void start(Context c) {
        try {
            c.startForegroundService(new Intent(c, ListenService.class));
        } catch (Exception ignored) {
            // 백그라운드 시작 제한에 걸리면 다음 기회(앱 실행/부팅/워치독)에 다시 시도
        }
        scheduleWatchdog(c);
    }

    static void reconnect(Context c) {
        try {
            c.startForegroundService(new Intent(c, ListenService.class).setAction("reconnect"));
        } catch (Exception ignored) {}
    }

    static void scheduleWatchdog(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 7, new Intent(c, WatchdogReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + AlarmManager.INTERVAL_FIFTEEN_MINUTES,
                AlarmManager.INTERVAL_FIFTEEN_MINUTES, pi);
    }

    @Override public void onCreate() {
        super.onCreate();
        Notifier.ensureChannels(this);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(Notifier.SERVICE_ID, Notifier.serviceNotif(this, "연결 중…"),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(Notifier.SERVICE_ID, Notifier.serviceNotif(this, "연결 중…"));
            }
        } catch (Exception e) {
            // 백그라운드 시작 제한 등: 이번엔 포기하고 앱 실행/부팅/워치독 때 다시 시도
            fgFailed = true;
            status = "백그라운드 시작 제한 · 앱을 한 번 열어 주세요";
            stopSelf();
            return;
        }
        netCb = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { kick(); }
        };
        try {
            getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(netCb);
        } catch (Exception ignored) {}
        main.postDelayed(updateTick, 60_000);
    }

    /** 앱을 열지 않아도 3시간마다 새 버전 확인 */
    private final Runnable updateTick = new Runnable() {
        @Override public void run() {
            Updater.checkIfDue(ListenService.this, Updater.BACKGROUND_INTERVAL_MS);
            main.postDelayed(this, 30 * 60_000);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (fgFailed) return START_NOT_STICKY;
        if (worker == null || !worker.isAlive()) {
            running = true;
            worker = new Thread(this::loop, "ntfy-listen");
            worker.start();
        } else if (intent != null && "reconnect".equals(intent.getAction())) {
            kick();
        }
        return START_STICKY;
    }

    /** 현재 연결을 끊고, 기다리는 중이면 바로 재접속 */
    private void kick() {
        HttpURLConnection c = conn;
        if (c != null) new Thread(c::disconnect).start();
        synchronized (lock) { lock.notifyAll(); }
    }

    private void setStatus(String s) {
        status = s;
        Notifier.updateService(this, s);
    }

    private void loop() {
        long backoff = 3000;
        while (running) {
            String topic = Prefs.topic(this);
            if (topic.isEmpty()) {
                setStatus("토픽이 설정되지 않음");
                waitMs(60000);
                continue;
            }
            try {
                String since = Prefs.lastId(this);
                if (since.isEmpty()) {
                    long seen = Prefs.lastSeen(this);
                    since = seen > 0 ? String.valueOf(seen - 5) : "";
                }
                String url = Prefs.server(this) + "/" + URLEncoder.encode(topic, "UTF-8") + "/json"
                        + (since.isEmpty() ? "" : "?since=" + URLEncoder.encode(since, "UTF-8"));
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                conn = c;
                c.setConnectTimeout(15000);
                c.setReadTimeout(120000); // ntfy 는 45초마다 keepalive 를 보냄
                c.setRequestProperty("User-Agent", "ClaudeAlarm/1.0");
                int code = c.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code);
                setStatus("연결됨 · 알림 대기 중");
                backoff = 3000;
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                String line;
                while (running && (line = r.readLine()) != null) {
                    if (line.trim().isEmpty()) continue;
                    JSONObject o = new JSONObject(line);
                    Prefs.setLastSeen(this, o.optLong("time"));
                    if ("message".equals(o.optString("event"))) handle(o);
                }
                if (running) setStatus("연결 끊김 · 다시 연결 중");
            } catch (Exception e) {
                if (!running) break;
                setStatus("재연결 대기 (" + (backoff / 1000) + "초) · " + shortErr(e));
            } finally {
                HttpURLConnection c = conn;
                conn = null;
                if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
            }
            if (!running) break;
            waitMs(backoff);
            backoff = Math.min(backoff * 2, 60000);
        }
    }

    private static String shortErr(Exception e) {
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : (m.length() > 40 ? m.substring(0, 40) : m);
    }

    private void waitMs(long ms) {
        synchronized (lock) {
            try { lock.wait(ms); } catch (InterruptedException ignored) {}
        }
    }

    private void handle(JSONObject o) {
        try {
            JSONObject e = new JSONObject();
            e.put("id", o.optString("id"));
            e.put("time", o.optLong("time", System.currentTimeMillis() / 1000));
            e.put("title", o.optString("title", "클로드"));
            e.put("message", o.optString("message", ""));
            if (o.has("tags")) e.put("tags", o.getJSONArray("tags"));
            Prefs.setLastId(this, o.optString("id"));
            // 관리자 요청이 끝났다는 표시가 붙은 결과 알림 → 그 요청 알림 닫기 (결과 알림은 그대로 보여 줌)
            String doneRid = Commander.tag(e, "r");
            if (!doneRid.isEmpty() && Notifier.hasTag(e, "admindone") && Commander.verifyNotification(this, e)) {
                Prefs.markAskDone(this, "adm:" + doneRid);
                getSystemService(android.app.NotificationManager.class).cancel(Notifier.adminNotifId(doneRid));
            }
            // 알림으로 보이지 않는 PC 신호들 (서명이 맞을 때만 따름)
            String sys = Notifier.systemKind(e);
            if (sys != null) {
                if (Commander.verifyNotification(this, e)) {
                    if (sys.equals("screen")) {
                        // 밖에서 받은 PC 화면: 첨부를 내려받아 복호화
                        JSONObject att = o.optJSONObject("attachment");
                        final String url = att == null ? "" : att.optString("url");
                        final JSONObject info = new JSONObject(e.optString("message", "{}"));
                        if (!url.isEmpty() && RemoteActivity.current != null) {
                            new Thread(() -> {
                                try {
                                    java.net.HttpURLConnection hc = (java.net.HttpURLConnection) new URL(url).openConnection();
                                    hc.setConnectTimeout(15000);
                                    hc.setReadTimeout(30000);
                                    byte[] blob;
                                    try (java.io.InputStream in = hc.getInputStream()) { blob = RemoteActivity.readAll(in); }
                                    hc.disconnect();
                                    RemoteActivity.onNtfyFrame(this, RemoteCrypto.decrypt(Prefs.secret(this), blob), info);
                                } catch (Exception ignored) {}
                            }).start();
                        }
                    } else if (sys.equals("sessions")) {
                        Prefs.setLiveSessions(this, e.optString("message"));
                        Runnable cb = onSessions;
                        if (cb != null) main.post(cb);
                        RemoteActivity ra = RemoteActivity.current;
                        if (ra != null) main.post(ra::onLanInfo);
                    } else if (sys.equals("update")) {
                        Updater.checkIfDue(this, 0);
                    } else if (sys.equals("askdone")) {
                        // PC 에서 답했거나 폰 답이 전달됨 → 질문 알림 닫기
                        String qid = Commander.tag(e, "q");
                        if (!qid.isEmpty()) {
                            Prefs.markAskDone(this, qid);
                            getSystemService(android.app.NotificationManager.class).cancel(Notifier.askNotifId(qid));
                            Runnable cb = onNewMessage;
                            if (cb != null) main.post(cb);
                        }
                    }
                }
                return;
            }
            if (Prefs.addHistory(this, e)) {
                if (Prefs.alertsOn(this)) Notifier.show(this, e);
                Runnable cb = onNewMessage;
                if (cb != null) main.post(cb);
            }
        } catch (Exception ignored) {}
    }

    @Override public void onDestroy() {
        running = false;
        status = "꺼짐";
        main.removeCallbacks(updateTick);
        kick();
        if (netCb != null) try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(netCb); } catch (Exception ignored) {}
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
