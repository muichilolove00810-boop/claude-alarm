package com.grara.claudealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 상시 알림의 "알림 끄기/켜기" 버튼 */
public class ToggleReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Prefs.setAlertsOn(c, !Prefs.alertsOn(c));
        Notifier.refreshService(c);
        Runnable cb = ListenService.onNewMessage; // 앱이 열려 있으면 토글 표시도 갱신
        if (cb != null) cb.run();
    }
}
