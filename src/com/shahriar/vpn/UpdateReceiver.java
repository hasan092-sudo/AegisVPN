package com.shahriar.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Daily background update check alarm target. */
public final class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (intent == null
                || !"com.shahriar.vpn.UPDATE_CHECK".equals(intent.getAction()))
            return;
        final PendingResult result = goAsync();
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try { UpdateChecker.backgroundCheck(app); }
            finally { result.finish(); }
        }, "aegis-update-check").start();
    }
}
