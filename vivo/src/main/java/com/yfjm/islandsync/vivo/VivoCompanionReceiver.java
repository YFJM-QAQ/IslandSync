package com.yfjm.islandsync.vivo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;

/**
 * 主包 → 小包的通信入口。
 * 小包不采集媒体、不联网、不保存房间密钥；只把主包给的展示数据发成通知。
 */
public class VivoCompanionReceiver extends BroadcastReceiver {
    static final String ACTION_UPDATE = "com.yfjm.islandsync.action.VIVO_COMPANION_UPDATE";
    static final String ACTION_CANCEL = "com.yfjm.islandsync.action.VIVO_COMPANION_CANCEL";
    private static final String TAG = "VivoCompanion";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (ACTION_UPDATE.equals(action)) {
            Bundle payload = intent.getBundleExtra("payload");
            VivoCapsuleBuilder.post(context, payload);
            Log.i(TAG, "update posted");
        } else if (ACTION_CANCEL.equals(action)) {
            VivoCapsuleBuilder.cancel(context);
            Log.i(TAG, "cancelled");
        }
    }
}
