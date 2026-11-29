package com.grara.claudealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 15분마다 서비스가 죽었으면 다시 살림 (살아 있으면 아무 일 없음) */
public class WatchdogReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        try { c.startForegroundService(new Intent(c, ListenService.class)); } catch (Exception ignored) {}
        Updater.checkIfDue(c, Updater.BACKGROUND_INTERVAL_MS);
    }
}
