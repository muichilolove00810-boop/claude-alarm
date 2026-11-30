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

    /** PC 에서 지금 열려 있는 클로드 창 */
    static final class Live {
        final String sid, name, cwd, project, status;
        Live(JSONObject o) {
            sid = o.optString("sid");
            name = o.optString("name");
            cwd = o.optString("cwd");
            project = o.optString("project");
            status = o.optString("status");
        }
        String statusKo() {
            switch (status) {
                case "busy": return "작업 중";
                case "idle": return "대기 중";
                default: return status;
            }
        }
    }

    static List<Live> liveSessions(Context c) {
        List<Live> out = new ArrayList<>();
        JSONArray a = Prefs.liveSessions(c).optJSONArray("sessions");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optString("sid").isEmpty()) out.add(new Live(o));
        }
        return out;
    }

    /** 목록을 받은 시각 (초, 없으면 0) */
    static long liveTime(Context c) { return Prefs.liveSessions(c).optLong("time", 0); }

    /** 질문 알림 메시지에서 앱용 데이터가 시작되는 표시 (claude_alarm.py 의 ASK_MARK 와 같아야 함) */
    static final String ASK_MARK = "\n\n⟦ASK⟧";

    /** PC 가 보낸(서명 맞는) 질문 알림이면 {"qid", "qs":[{q,h,m,o:[{l,d}]}]}, 아니면 null */
    static JSONObject parseAsk(Context c, JSONObject e) {
        String msg = e.optString("message");
        int k = msg.indexOf(ASK_MARK);
        if (k < 0 || !verifyNotification(c, e)) return null;
        try {
            JSONObject a = new JSONObject(msg.substring(k + ASK_MARK.length()));
            return a.optString("qid").matches("[0-9a-f]{16}") ? a : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 질문 답 보내기 (백그라운드 스레드에서). answers = [{"q": 질문, "sel": [라벨...], "other": "직접 입력"}]
     * 성공하면 null
     */
    static String answer(Context c, String qid, JSONArray answers) {
        try {
            JSONObject p = new JSONObject();
            p.put("type", "answer");
            p.put("q", qid);
            p.put("answers", answers);
            String err = publish(c, p);
            if (err == null) Prefs.markAskDone(c, qid);
            return err;
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /** 관리자 권한 요청 알림의 앱용 데이터 표시 (claude_admin_req.py 의 MARK 와 같아야 함) */
    static final String ADMIN_MARK = "\n\n⟦ADMIN⟧";

    /** PC 가 보낸(서명 맞는) 관리자 요청이면 {"rid","sha","salt","reason","cwd","cmd"}, 아니면 null */
    static JSONObject parseAdmin(Context c, JSONObject e) {
        String msg = e.optString("message");
        int k = msg.indexOf(ADMIN_MARK);
        if (k < 0 || !verifyNotification(c, e)) return null;
        try {
            JSONObject a = new JSONObject(msg.substring(k + ADMIN_MARK.length()));
            return a.optString("rid").matches("[0-9a-f]{16}") && a.optString("sha").matches("[0-9a-f]{64}") ? a : null;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * PIN 증명 = HMAC(PBKDF2(PIN, salt+서명키, 150000), rid|명령해시|approve).
     * PC 관리자 도우미(admin_helper.ps1)가 같은 계산으로 확인. PIN 자체는 보내지 않음.
     */
    static String adminProof(Context c, String rid, String sha, String salt, String pin) throws Exception {
        javax.crypto.SecretKeyFactory f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        byte[] saltB = (salt + Prefs.secret(c)).getBytes(StandardCharsets.UTF_8);
        byte[] key = f.generateSecret(new javax.crypto.spec.PBEKeySpec(pin.toCharArray(), saltB, 150000, 256)).getEncoded();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return hex(mac.doFinal((rid + "|" + sha + "|approve").getBytes(StandardCharsets.UTF_8)));
    }

    /** 관리자 요청 승인(PIN 필요)/거절 (백그라운드 스레드에서). 성공하면 null */
    static String adminDecision(Context c, JSONObject admin, boolean approve, String pin) {
        try {
            JSONObject p = new JSONObject();
            p.put("type", "admin");
            p.put("r", admin.optString("rid"));
            p.put("d", approve ? "approve" : "deny");
            p.put("proof", approve ? adminProof(c, admin.optString("rid"), admin.optString("sha"),
                    admin.optString("salt"), pin) : "");
            return publish(c, p);
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /** PC 에 떠 있는 관리자 확인 창(UAC) 닫기(=거절). 성공하면 null */
    static String uacCancel(Context c) {
        try {
            JSONObject p = new JSONObject();
            p.put("type", "uac_cancel");
            return publish(c, p);
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /** PC 전원: op = sleep(every 분마다 확인, 0=안 함) / wake / screen_off / screen_on. 성공하면 null */
    static String power(Context c, String op, int every) {
        try {
            JSONObject p = new JSONObject();
            p.put("type", "power");
            p.put("op", op);
            p.put("every", every);
            return publish(c, p);
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /**
     * 깨우기 신호(Wake-on-LAN 매직 패킷)를 같은 네트워크에 보냄. 백그라운드 스레드에서.
     * PC 주소(MAC)는 마지막으로 받은 목록에 들어 있음. 보낸 MAC 개수를 돌려줌.
     */
    static int wakeOnLan(Context c) {
        JSONObject info = Prefs.liveSessions(c);
        JSONArray macs = info.optJSONArray("mac");
        if (macs == null) return 0;
        List<String> targets = new ArrayList<>();
        targets.add("255.255.255.255");
        JSONArray lan = info.optJSONArray("lan");
        if (lan != null && lan.length() > 0) {
            String ip = lan.optString(0).split(":")[0];
            int k = ip.lastIndexOf('.');
            if (k > 0) {
                targets.add(ip.substring(0, k) + ".255");
                targets.add(ip);
            }
        }
        int sent = 0;
        try (java.net.DatagramSocket s = new java.net.DatagramSocket()) {
            s.setBroadcast(true);
            for (int i = 0; i < macs.length(); i++) {
                String[] parts = macs.optString(i).split("[-:]");
                if (parts.length != 6) continue;
                byte[] packet = new byte[102];
                for (int j = 0; j < 6; j++) packet[j] = (byte) 0xFF;
                for (int j = 6; j < 102; j++) packet[j] = (byte) Integer.parseInt(parts[(j - 6) % 6], 16);
                boolean ok = false;
                for (int round = 0; round < 3; round++) {
                    for (String host : targets) {
                        for (int port : new int[]{9, 7}) {
                            try {
                                s.send(new java.net.DatagramPacket(packet, packet.length,
                                        java.net.InetAddress.getByName(host), port));
                                ok = true;
                            } catch (Exception ignored) {}
                        }
                    }
                }
                if (ok) sent++;
            }
        } catch (Exception ignored) {}
        return sent;
    }

    /** 열려 있는 모든 클로드 창에 공지 (백그라운드 스레드에서). 성공하면 null */
    static String broadcast(Context c, String text) {
        try {
            text = text == null ? "" : text.trim();
            if (text.isEmpty()) return "공지 내용을 입력해 주세요";
            if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
            JSONObject p = new JSONObject();
            p.put("type", "broadcast");
            p.put("text", text);
            return publish(c, p);
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /** PC 에 열린 세션 목록을 다시 보내 달라고 요청 (백그라운드 스레드에서) */
    static String requestList(Context c) {
        try {
            JSONObject p = new JSONObject();
            p.put("type", "list");
            return publish(c, p);
        } catch (Exception ex) {
            return "요청 실패: " + ex.getMessage();
        }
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
            JSONObject p = new JSONObject();
            p.put("type", "run");
            p.put("cwd", cwd);
            p.put("sid", sid == null ? "" : sid);
            p.put("text", text);
            return publish(c, p);
        } catch (Exception ex) {
            return "보내기 실패: " + ex.getMessage();
        }
    }

    /** v/ts/nonce 를 붙이고 서명한 {"p": payload, "sig": hex} 문자열 (ntfy 명령과 같은 와이파이 요청 공용) */
    static String envelope(Context c, JSONObject p) throws Exception {
        byte[] nb = new byte[12];
        new SecureRandom().nextBytes(nb);
        p.put("v", 1);
        p.put("ts", System.currentTimeMillis() / 1000);
        p.put("nonce", hex(nb));
        String payload = p.toString();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Prefs.secret(c).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = hex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        JSONObject env = new JSONObject();
        env.put("p", payload);
        env.put("sig", sig);
        return env.toString();
    }

    /** 밖에서 원격 화면: ntfy 로 화면 한 장 요청 / 입력 후 한 장 (무료 한도 사용) */
    static String remoteViaNtfy(Context c, JSONObject p) { return publish(c, p); }

    /** v/ts/nonce 를 붙여 서명하고 명령 토픽에 올림. 성공하면 null */
    private static String publish(Context c, JSONObject p) {
        try {
            if (!ready(c)) return "명령 토픽/키가 설정되지 않았어요 ('연결 설정')";
            String envStr = envelope(c, p);

            JSONObject o = new JSONObject();
            o.put("topic", Prefs.cmdTopic(c));
            o.put("message", envStr);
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
