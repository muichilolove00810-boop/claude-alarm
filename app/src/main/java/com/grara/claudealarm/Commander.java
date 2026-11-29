package com.grara.claudealarm;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 폰 → PC 클로드 명령 보내기.
 * 명령 토픽에 {"p": payload, "sig": HMAC-SHA256(secret, payload)} 를 올리면
 * PC 의 claude_remote.py 가 서명을 확인하고 해당 폴더에서 클로드를 실행한다.
 */
final class Commander {
    static final int MAX_TEXT = 1000;

    private Commander() {}

    /** 알림 기록 항목에서 꺼낸 세션 정보 */
    static final class Target {
        final String cwd, sid, project;
        Target(String cwd, String sid) {
            this.cwd = cwd;
            this.sid = sid == null ? "" : sid;
            String p = cwd.replace('\\', '/');
            while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            int k = p.lastIndexOf('/');
            this.project = k >= 0 ? p.substring(k + 1) : p;
        }
    }

    static String tag(JSONObject e, String key) {
        JSONArray t = e.optJSONArray("tags");
        if (t == null) return "";
        String pre = key + "=";
        for (int i = 0; i < t.length(); i++) {
            String s = t.optString(i);
            if (s.startsWith(pre)) return s.substring(pre.length());
        }
        return "";
    }

    /**
     * PC 가 보낸 진짜 알림인지 확인: tag s = HMAC(secret, title \n message \n 정렬한 태그들).
     * 결과 토픽은 누구나 글을 올릴 수 있으므로, 서명이 맞는 알림만 명령 대상(폴더/세션)으로 믿는다.
     */
    static boolean verifyNotification(Context c, JSONObject e) {
        String sig = tag(e, "s");
        String secret = Prefs.secret(c);
        if (sig.isEmpty() || secret.isEmpty()) return false;
        try {
            List<String> tags = new ArrayList<>();
            JSONArray t = e.optJSONArray("tags");
            if (t != null) for (int i = 0; i < t.length(); i++) {
                String s = t.optString(i);
                if (!s.startsWith("s=")) tags.add(s);
            }
            java.util.Collections.sort(tags);
            StringBuilder sb = new StringBuilder();
            sb.append(e.optString("title")).append('\n').append(e.optString("message")).append('\n');
            for (int i = 0; i < tags.size(); i++) {
                if (i > 0) sb.append('\n');
                sb.append(tags.get(i));
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = hex(mac.doFinal(sb.toString().getBytes(StandardCharsets.UTF_8)));
            return java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    sig.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
        } catch (Exception ex) {
            return false;
        }
    }

    /** 기록 항목의 작업 폴더/세션 (서명이 없거나 틀리면 null) */
    static Target target(Context c, JSONObject e) {
        if (!verifyNotification(c, e)) return null;
        String cwdB64 = tag(e, "cwd");
        if (cwdB64.isEmpty()) return null;
        try {
            String cwd = new String(Base64.decode(cwdB64, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP),
                    StandardCharsets.UTF_8);
            return cwd.isEmpty() ? null : new Target(cwd, tag(e, "sid"));
        } catch (Exception ex) {
            return null;
        }
    }

    /** 최근 작업 폴더 목록 (폴더마다 가장 최근 세션) */
    static List<Target> recentTargets(Context c) {
        Map<String, Target> m = new LinkedHashMap<>();
        for (JSONObject e : Prefs.history(c)) {
            Target t = target(c, e);
            if (t != null && !m.containsKey(t.cwd.toLowerCase())) m.put(t.cwd.toLowerCase(), t);
        }
        return new ArrayList<>(m.values());
    }

    static boolean ready(Context c) {
        return !Prefs.cmdTopic(c).isEmpty() && !Prefs.secret(c).isEmpty();
    }

    /** 네트워크 작업이므로 백그라운드 스레드에서 호출. 성공하면 null, 실패하면 이유 */
    static String send(Context c, String cwd, String sid, String text) {
        try {
            if (!ready(c)) return "명령 토픽/키가 설정되지 않았어요 ('연결 설정')";
            text = text.trim();
            if (text.isEmpty()) return "명령을 입력해 주세요";
            if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
            byte[] nb = new byte[12];
            new SecureRandom().nextBytes(nb);
            JSONObject p = new JSONObject();
            p.put("v", 1);
            p.put("ts", System.currentTimeMillis() / 1000);
            p.put("nonce", hex(nb));
            p.put("cwd", cwd);
            p.put("sid", sid == null ? "" : sid);
            p.put("text", text);
            String payload = p.toString();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Prefs.secret(c).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String sig = hex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
            JSONObject env = new JSONObject();
            env.put("p", payload);
            env.put("sig", sig);

            JSONObject o = new JSONObject();
            o.put("topic", Prefs.cmdTopic(c));
            o.put("message", env.toString());
            HttpURLConnection h = (HttpURLConnection) new URL(Prefs.server(c) + "/").openConnection();
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setConnectTimeout(15000);
            h.setReadTimeout(15000);
            h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            h.setRequestProperty("User-Agent", "ClaudeAlarm/1.1");
            try (OutputStream os = h.getOutputStream()) {
                os.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = h.getResponseCode();
            h.disconnect();
            return code == 200 ? null : "보내기 실패: HTTP " + code;
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
