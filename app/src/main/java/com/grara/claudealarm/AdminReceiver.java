package com.grara.claudealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONObject;

/** 알림 버튼: 관리자 요청 '거절' / PC 관리자 확인 창 '닫기' (둘 다 PIN 없이 가능 - 아무것도 실행되지 않음) */
public class AdminReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        final Context c = ctx.getApplicationContext();
        final String action = intent.getAction();
        final String id = intent.getStringExtra("id");
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                if ("uac_cancel".equals(action)) {
                    String err = Commander.uacCancel(c);
                    Notifier.replaceWithText(c, Notifier.UAC_NOTIF_ID,
                            err == null ? "📤 PC 관리자 확인 창 닫기 요청을 보냈어요" : "⚠ 보내기 실패", err == null ? "" : err);
                } else if ("deny".equals(action) && id != null) {
                    for (JSONObject e : Prefs.history(c)) {
                        if (!id.equals(e.optString("id"))) continue;
                        JSONObject admin = Commander.parseAdmin(c, e);
                        if (admin == null) break;
                        String err = Commander.adminDecision(c, admin, false, null);
                        Notifier.replaceWithText(c, Notifier.adminNotifId(admin.optString("rid")),
                                err == null ? "📤 관리자 요청을 거절했어요" : "⚠ 거절 보내기 실패", err == null ? "" : err);
                        break;
                    }
                }
            } finally {
                pr.finish();
            }
        }).start();
    }
}
