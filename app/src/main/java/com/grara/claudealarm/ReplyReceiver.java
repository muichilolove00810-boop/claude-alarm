package com.grara.claudealarm;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** 알림의 "이어서 명령" 입력을 받아 PC 클로드로 보낸다 */
public class ReplyReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        Bundle r = RemoteInput.getResultsFromIntent(intent);
        CharSequence cs = r == null ? null : r.getCharSequence(Notifier.KEY_REPLY);
        final String text = cs == null ? "" : cs.toString();
        final String cwd = intent.getStringExtra("cwd");
        final String sid = intent.getStringExtra("sid");
        final int notifId = intent.getIntExtra("notif_id", 0);
        if (cwd == null || text.trim().isEmpty()) return;
        final Context c = ctx.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                String err = Commander.send(c, cwd, sid, text);
                Notifier.replaceWithText(c, notifId,
                        err == null ? "📤 명령을 보냈어요" : "⚠ 명령 보내기 실패",
                        err == null ? text : err);
            } finally {
                pr.finish();
            }
        }).start();
    }
}
