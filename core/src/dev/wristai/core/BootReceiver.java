package dev.wristai.core;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Brings the core back after a reboot without any user interaction. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            CoreService.start(context);
        }
    }
}
