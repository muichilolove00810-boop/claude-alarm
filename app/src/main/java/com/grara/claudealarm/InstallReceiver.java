package com.grara.claudealarm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** PackageInstaller 결과 콜백. 사용자 확인이 필요하면 확인 화면(또는 알림)을 띄운다. */
public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        int st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String name = intent.getStringExtra("versionName");
        if (name == null) name = "";
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @SuppressWarnings("deprecation")
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Updater.status = "v" + name + " 설치 확인을 눌러 주세요";
            if (MainActivity.visible) {
                try {
                    ctx.startActivity(confirm);
                    return;
                } catch (Exception ignored) {}
            }
            // 백그라운드에서는 화면을 직접 띄울 수 없어서 알림으로 알림
            Updater.notifyConfirm(ctx, confirm, name);
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            Updater.status = "";
        } else {
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Updater.status = st == PackageInstaller.STATUS_FAILURE_ABORTED ? ""
                    : "업데이트 실패" + (msg == null ? "" : ": " + msg);
        }
    }
}
