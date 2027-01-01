package com.kimyootak.gummy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The notification's Stop button. */
public class GummyStopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        AgentRunner.get().stop();
    }
}
