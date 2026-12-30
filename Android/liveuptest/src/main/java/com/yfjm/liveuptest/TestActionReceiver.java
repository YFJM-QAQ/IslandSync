package com.yfjm.liveuptest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class TestActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action != null) TestNotifier.handle(context.getApplicationContext(), action);
    }
}
