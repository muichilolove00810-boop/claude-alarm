package com.grara.claudealarm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.app.RemoteInput;
import android.graphics.drawable.Icon;
import android.media.RingtoneManager;

import org.json.JSONArray;
import org.json.JSONObject;

final class Notifier {
    static final String CH_DONE = "done";
    static final String CH_WAIT = "wait";
    static final String CH_SERVICE = "service";
    static final String CH_UPDATE = "update";
    static final String KEY_REPLY = "reply_text";
    static final int SERVICE_ID = 1;

    private Notifier() {}

    static void ensureChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();

        NotificationChannel done = new NotificationChannel(CH_DONE, "작업 결과", NotificationManager.IMPORTANCE_HIGH);
        done.setDescription("클로드 작업이 끝났을 때 결과 알림");
        done.enableVibration(true);
        done.setVibrationPattern(new long[]{0, 250, 120, 250});
        done.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), aa);
        nm.createNotificationChannel(done);

        NotificationChannel wait = new NotificationChannel(CH_WAIT, "확인 필요", NotificationManager.IMPORTANCE_HIGH);
        wait.setDescription("클로드가 승인/답변을 기다릴 때");
        wait.enableVibration(true);
        wait.setVibrationPattern(new long[]{0, 500, 200, 500});
        nm.createNotificationChannel(wait);

        NotificationChannel svc = new NotificationChannel(CH_SERVICE, "연결 유지", NotificationManager.IMPORTANCE_MIN);
        svc.setDescription("알림을 받기 위해 상시 표시되는 알림 (숨겨도 됨)");
        svc.setShowBadge(false);
        nm.createNotificationChannel(svc);

        NotificationChannel upd = new NotificationChannel(CH_UPDATE, "앱 업데이트", NotificationManager.IMPORTANCE_DEFAULT);
        upd.setDescription("새 버전 설치 확인");
        nm.createNotificationChannel(upd);
    }

    static PendingIntent openApp(Context c, String id) {
        Intent i = new Intent(c, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_id", id);
        return PendingIntent.getActivity(c, id == null ? 0 : id.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static volatile String lastServiceText = "연결 중…";

    static Notification serviceNotif(Context c, String text) {
        lastServiceText = text;
        boolean on = Prefs.alertsOn(c);
        PendingIntent toggle = PendingIntent.getBroadcast(c, 9, new Intent(c, ToggleReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(on ? "클로드 알람 대기 중 · 🔔 알림 켜짐" : "클로드 알람 · 🔕 알림 꺼짐 (기록만 남김)")
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(openApp(c, null))
                .addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify),
                        on ? "알림 끄기" : "알림 켜기", toggle).build())
                .build();
    }

    static void updateService(Context c, String text) {
        c.getSystemService(NotificationManager.class).notify(SERVICE_ID, serviceNotif(c, text));
    }

    /** 알림 켜기/끄기 후 상시 알림 문구만 새로 그림 */
    static void refreshService(Context c) {
        updateService(c, lastServiceText);
    }

    static String kind(JSONObject e) {
        JSONArray t = e.optJSONArray("tags");
        if (t != null) for (int i = 0; i < t.length(); i++) {
            String s = t.optString(i);
            if (s.equals("fail") || s.equals("wait") || s.equals("test") || s.equals("done") || s.equals("ack")
                    || s.equals("ask")) return s;
        }
        return "done";
    }

    /** 질문 알림 뒤에 붙은 앱용 데이터(⟦ASK⟧ JSON)를 뺀, 사람이 읽는 부분 */
    static String displayText(String msg) {
        int k = msg == null ? -1 : msg.indexOf(Commander.ASK_MARK);
        return k >= 0 ? msg.substring(0, k) : (msg == null ? "" : msg);
    }

    static int askNotifId(String qid) { return ("ask:" + qid).hashCode(); }

    /** 알림/기록에 넣지 않는 시스템 메시지 종류 (없으면 null) */
    static String systemKind(JSONObject e) {
        JSONArray t = e.optJSONArray("tags");
        if (t != null) for (int i = 0; i < t.length(); i++) {
            String s = t.optString(i);
            if (s.equals("sessions") || s.equals("update") || s.equals("askdone") || s.equals("screen")) return s;
        }
        return null;
    }

    static String emoji(String kind) {
        switch (kind) {
            case "fail": return "❌";
            case "wait": return "⏳";
            case "test": return "🔔";
            case "ack": return "📨";
            case "ask": return "❓";
            default: return "✅";
        }
    }

    /** 접힌 알림에 보일 줄: 결과 부분 우선 */
    static String preview(String msg) {
        int k = msg.indexOf("💬 결과");
        String s = k >= 0 ? msg.substring(k).replaceFirst("^💬 결과[:\s]*", "") : msg;
        s = s.trim().replace('\n', ' ');
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    static void show(Context c, JSONObject e) {
        String kind = kind(e);
        if (kind.equals("ask")) {
            JSONObject ask = Commander.parseAsk(c, e);
            if (ask != null) { showAsk(c, e, ask); return; }
        }
        String title = emoji(kind) + " " + e.optString("title", "클로드");
        String msg = displayText(e.optString("message", ""));
        Notification.Builder b = new Notification.Builder(c, kind.equals("wait") ? CH_WAIT : CH_DONE)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(0xFFD97757)
                .setContentTitle(title)
                .setContentText(preview(msg))
                .setStyle(new Notification.BigTextStyle().bigText(msg).setBigContentTitle(title))
                .setWhen(e.optLong("time", System.currentTimeMillis() / 1000) * 1000)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(openApp(c, e.optString("id")));
        Commander.Target t = Commander.target(c, e);
        if (t != null && Commander.ready(c) && !kind.equals("ack")) b.addAction(replyAction(c, e, t));
        c.getSystemService(NotificationManager.class).notify(e.optString("id").hashCode(), b.build());
    }

    /**
     * 클로드 질문 알림. 질문 1개·한 개만 고르기·선택지 3개 이하면 알림에서 바로 고를 수 있게 버튼을 달고,
     * 아니면 "답하기" 버튼으로 앱의 답변 창을 연다.
     */
    private static void showAsk(Context c, JSONObject e, JSONObject ask) {
        String qid = ask.optString("qid");
        JSONArray qs = ask.optJSONArray("qs");
        if (qs == null || qs.length() == 0) return;
        JSONObject q0 = qs.optJSONObject(0);
        String title = "❓ " + e.optString("title", "클로드 질문");
        String body = displayText(e.optString("message", ""));
        String first = q0 == null ? "" : q0.optString("q");
        Notification.Builder b = new Notification.Builder(c, CH_WAIT)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(0xFFD97757)
                .setContentTitle(title)
                .setContentText(first)
                .setStyle(new Notification.BigTextStyle().bigText(body).setBigContentTitle(title))
                .setWhen(e.optLong("time", System.currentTimeMillis() / 1000) * 1000)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(openApp(c, e.optString("id")));
        JSONArray opts = q0 == null ? null : q0.optJSONArray("o");
        boolean quick = qs.length() == 1 && q0 != null && !q0.optBoolean("m") && opts != null
                && opts.length() > 0 && opts.length() <= 3;
        int nid = askNotifId(qid);
        if (quick) {
            for (int i = 0; i < opts.length(); i++) {
                String label = opts.optJSONObject(i).optString("l");
                Intent it = new Intent(c, AnswerReceiver.class)
                        .putExtra("qid", qid).putExtra("question", first).putExtra("label", label)
                        .putExtra("notif_id", nid);
                PendingIntent pi = PendingIntent.getBroadcast(c, (qid + i).hashCode(), it,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify),
                        label.length() > 20 ? label.substring(0, 20) + "…" : label, pi).build());
            }
        } else {
            b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify),
                    "답하기", openApp(c, e.optString("id"))).build());
        }
        c.getSystemService(NotificationManager.class).notify(nid, b.build());
    }

    /** 알림에서 바로 "이어서 명령" 입력 */
    private static Notification.Action replyAction(Context c, JSONObject e, Commander.Target t) {
        String id = e.optString("id");
        Intent i = new Intent(c, ReplyReceiver.class)
                .putExtra("cwd", t.cwd).putExtra("sid", t.sid).putExtra("notif_id", id.hashCode());
        PendingIntent pi = PendingIntent.getBroadcast(c, id.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        RemoteInput ri = new RemoteInput.Builder(KEY_REPLY).setLabel(t.project + " 에 이어서 명령").build();
        return new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_notify), "이어서 명령", pi)
                .addRemoteInput(ri).setAllowGeneratedReplies(false).build();
    }

    /** 답장 처리 후 알림을 짧은 확인 문구로 교체 */
    static void replaceWithText(Context c, int notifId, String title, String text) {
        Notification n = new Notification.Builder(c, CH_DONE)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(0xFFD97757)
                .setContentTitle(title)
                .setContentText(text)
                .setTimeoutAfter(15000)
                .setOnlyAlertOnce(true)
                .build();
        c.getSystemService(NotificationManager.class).notify(notifId, n);
    }
}
