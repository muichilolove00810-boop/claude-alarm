package com.grara.claudealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

/** 질문 알림의 선택지 버튼을 누르면 그 답을 PC 로 보낸다 */
public class AnswerReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        final String qid = intent.getStringExtra("qid");
        final String question = intent.getStringExtra("question");
        final String label = intent.getStringExtra("label");
        final int notifId = intent.getIntExtra("notif_id", 0);
        if (qid == null || question == null || label == null) return;
        final Context c = ctx.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                JSONArray answers = new JSONArray().put(new JSONObject()
                        .put("q", question).put("sel", new JSONArray().put(label)));
                String err = Commander.answer(c, qid, answers);
                Notifier.replaceWithText(c, notifId,
                        err == null ? "📤 답을 보냈어요" : "⚠ 답 보내기 실패",
                        err == null ? label : err);
                Runnable cb = ListenService.onNewMessage;
                if (cb != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(cb);
            } catch (Exception ignored) {
            } finally {
                pr.finish();
            }
        }).start();
    }
}
