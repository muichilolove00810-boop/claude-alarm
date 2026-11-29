package com.grara.claudealarm;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * GitHub Releases 의 최신 버전을 확인하고, 새 버전이 있으면 받아서 설치한다.
 * - version.json : {"versionCode":2,"versionName":"1.1"}
 * - claude-alarm.apk
 * UPDATE_PACKAGES_WITHOUT_USER_ACTION 덕분에 Android 12+ 에서는 확인 없이 설치되고,
 * 그 밖의 경우엔 '설치' 확인 알림(또는 화면)을 띄운다. '출처를 알 수 없는 앱' 허용은 처음 한 번 필요.
 */
final class Updater {
    static final String BASE =
            "https://github.com/muichilolove00810-boop/claude-alarm/releases/latest/download/";
    static final String APK_NAME = "claude-alarm.apk";
    static final long BACKGROUND_INTERVAL_MS = 3 * 60 * 60 * 1000L; // 서비스/워치독: 3시간
    static final long OPEN_INTERVAL_MS = 30 * 60 * 1000L;           // 앱 열 때: 30분
    static final int NOTIF_ID = 2;

    static volatile String status = "";
    private static volatile boolean busy;

    private Updater() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("updater", Context.MODE_PRIVATE);
    }

    @SuppressWarnings("deprecation")
    static long vc(PackageInfo p) {
        return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
    }

    static int currentVersionCode(Context c) {
        try {
            return (int) vc(c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
        } catch (Exception e) {
            return 0;
        }
    }

    static String currentVersionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 마지막 확인 뒤 interval 이 지났으면 확인 (0 이면 즉시) */
    static void checkIfDue(Context ctx, long intervalMs) {
        final Context c = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        long last = sp(c).getLong("lastCheck", 0);
        if (busy || (intervalMs > 0 && now - last < intervalMs && now >= last)) return;
        busy = true;
        sp(c).edit().putLong("lastCheck", now).apply();
        new Thread(() -> {
            try {
                checkAndInstall(c, intervalMs == 0);
            } finally {
                busy = false;
            }
        }, "updater").start();
    }

    private static void checkAndInstall(Context c, boolean manual) {
        File apk = new File(c.getCacheDir(), "update.apk");
        try {
            if (manual) status = "업데이트 확인 중…";
            JSONObject v = new JSONObject(new String(get(BASE + "version.json"), "UTF-8"));
            int remote = v.getInt("versionCode");
            String name = v.optString("versionName", String.valueOf(remote));
            if (remote <= currentVersionCode(c)) {
                status = manual ? "최신 버전이에요" : "";
                return;
            }
            status = "v" + name + " 받는 중…";
            byte[] data = get(BASE + APK_NAME);
            File tmp = new File(c.getCacheDir(), "update.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(apk)) {
                apk.delete();
                if (!tmp.renameTo(apk)) throw new Exception("파일 저장 실패");
            }
            // 받은 파일이 정말 이 앱의 더 새 버전인지 확인 (서명은 설치 단계에서 시스템이 확인)
            PackageInfo info = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (info == null || !c.getPackageName().equals(info.packageName)
                    || vc(info) <= currentVersionCode(c)) {
                apk.delete();
                status = manual ? "받은 파일이 올바르지 않아요" : "";
                return;
            }
            status = "v" + name + " 설치 중…";
            install(c, apk, name);
        } catch (Exception e) {
            status = manual ? "업데이트 확인 실패: " + shortErr(e) : "";
        }
    }

    private static String shortErr(Exception e) {
        String m = e.getMessage();
        return m == null ? e.getClass().getSimpleName() : (m.length() > 40 ? m.substring(0, 40) : m);
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Cache-Control", "no-cache");
        c.setRequestProperty("User-Agent", "ClaudeAlarm-Updater");
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return bo.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private static void install(Context c, File apk, String name) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        // 예전에 확인을 안 누르고 남은 설치 세션 정리
        for (PackageInstaller.SessionInfo si : pi.getMySessions()) {
            try { pi.abandonSession(si.getSessionId()); } catch (Exception ignored) {}
        }
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (OutputStream out = s.openWrite("app.apk", 0, apk.length());
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent cb = new Intent(c, InstallReceiver.class).putExtra("versionName", name);
            PendingIntent p = PendingIntent.getBroadcast(c, id, cb,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            s.commit(p.getIntentSender());
        }
    }

    /** 사용자가 설치를 눌러야 할 때 띄우는 알림 */
    static void notifyConfirm(Context c, Intent confirm, String name) {
        PendingIntent pi = PendingIntent.getActivity(c, 3, confirm,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, Notifier.CH_UPDATE)
                .setSmallIcon(R.drawable.ic_notify)
                .setColor(0xFFD97757)
                .setContentTitle("클로드 알람 업데이트 v" + name)
                .setContentText("눌러서 설치하세요")
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        c.getSystemService(NotificationManager.class).notify(NOTIF_ID, n);
    }
}
