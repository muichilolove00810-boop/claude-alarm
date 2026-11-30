package com.grara.claudealarm;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 설정값 + 받은 알림 기록 저장소 */
final class Prefs {
    static final int MAX_HISTORY = 300;
    private static volatile boolean seeded;

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        SharedPreferences p = c.getApplicationContext().getSharedPreferences("alarm", Context.MODE_PRIVATE);
        if (!seeded) seed(p);
        return p;
    }

    /**
     * 개인용 APK 에 들어 있는 기본값을 폰에 저장해 둔다.
     * 공개 업데이트 APK 에는 이 값들이 비어 있으므로, 저장해 둔 값이 업데이트 후에도 계속 쓰인다.
     */
    private static synchronized void seed(SharedPreferences p) {
        if (seeded) return;
        SharedPreferences.Editor e = p.edit();
        seedOne(p, e, "server", BuildConfig.DEFAULT_SERVER);
        seedOne(p, e, "topic", BuildConfig.DEFAULT_TOPIC);
        seedOne(p, e, "cmd_topic", BuildConfig.DEFAULT_CMD_TOPIC);
        seedOne(p, e, "secret", BuildConfig.DEFAULT_SECRET);
        e.commit();
        seeded = true;
    }

    private static void seedOne(SharedPreferences p, SharedPreferences.Editor e, String key, String def) {
        if (def != null && !def.isEmpty() && p.getString(key, "").trim().isEmpty()) e.putString(key, def);
    }

    static String server(Context c) {
        String s = sp(c).getString("server", BuildConfig.DEFAULT_SERVER).trim();
        if (s.isEmpty()) s = BuildConfig.DEFAULT_SERVER;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String topic(Context c) { return sp(c).getString("topic", "").trim(); }
    static String cmdTopic(Context c) { return sp(c).getString("cmd_topic", "").trim(); }
    static String secret(Context c) { return sp(c).getString("secret", "").trim(); }

    static void setConnection(Context c, String server, String topic, String cmdTopic, String secret) {
        SharedPreferences p = sp(c);
        boolean changed = !topic.trim().equals(topic(c)) || !server.trim().equals(server(c));
        SharedPreferences.Editor e = p.edit().putString("server", server.trim()).putString("topic", topic.trim())
                .putString("cmd_topic", cmdTopic.trim()).putString("secret", secret.trim());
        if (changed) e.remove("lastId").remove("lastSeen");
        e.apply();
    }

    /** 이미 답했거나 닫힌 질문 번호 (최근 100개) */
    static synchronized void markAskDone(Context c, String qid) {
        try {
            JSONArray a = new JSONArray(sp(c).getString("ask_done", "[]"));
            for (int i = 0; i < a.length(); i++) if (qid.equals(a.optString(i))) return;
            JSONArray b = new JSONArray().put(qid);
            for (int i = 0; i < a.length() && i < 99; i++) b.put(a.optString(i));
            sp(c).edit().putString("ask_done", b.toString()).apply();
        } catch (Exception ignored) {}
    }

    static synchronized boolean isAskDone(Context c, String qid) {
        try {
            JSONArray a = new JSONArray(sp(c).getString("ask_done", "[]"));
            for (int i = 0; i < a.length(); i++) if (qid.equals(a.optString(i))) return true;
        } catch (Exception ignored) {}
        return false;
    }

    /** 알림 받기 켜짐/꺼짐 (꺼져 있으면 소리·팝업 없이 기록만 남김) */
    static boolean alertsOn(Context c) { return sp(c).getBoolean("alerts_on", true); }
    static void setAlertsOn(Context c, boolean on) { sp(c).edit().putBoolean("alerts_on", on).commit(); }

    /** PC 에서 지금 열려 있는 클로드 목록 (claude_remote.py 가 보낸 마지막 스냅숏) */
    static void setLiveSessions(Context c, String json) { sp(c).edit().putString("live", json).apply(); }

    static JSONObject liveSessions(Context c) {
        try {
            return new JSONObject(sp(c).getString("live", "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static String lastId(Context c) { return sp(c).getString("lastId", ""); }
    static void setLastId(Context c, String id) { sp(c).edit().putString("lastId", id).apply(); }
    static long lastSeen(Context c) { return sp(c).getLong("lastSeen", 0); }
    static void setLastSeen(Context c, long t) { if (t > 0) sp(c).edit().putLong("lastSeen", t).apply(); }

    /** 기록: 최신이 앞 */
    static synchronized List<JSONObject> history(Context c) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("history", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getJSONObject(i));
        } catch (Exception ignored) {}
        return out;
    }

    /** 새 항목이면 맨 앞에 넣고 true, 이미 받은 id 면 false */
    static synchronized boolean addHistory(Context c, JSONObject e) {
        String id = e.optString("id");
        List<JSONObject> h = history(c);
        for (JSONObject o : h) if (id.equals(o.optString("id"))) return false;
        JSONArray a = new JSONArray();
        a.put(e);
        for (int i = 0; i < h.size() && i < MAX_HISTORY - 1; i++) a.put(h.get(i));
        sp(c).edit().putString("history", a.toString()).apply();
        return true;
    }

    static synchronized void clearHistory(Context c) { sp(c).edit().putString("history", "[]").apply(); }
}
