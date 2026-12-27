package com.example.liveupdatetest;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * vivo OriginOS 白名单包名探针（仅用于验证）。
 *
 * 它故意使用 liveupdate_whitelist_pkgs 中已有的测试包名
 * com.example.liveupdatetest，发送一条带：
 *   - Android 16+ Notification.ProgressStyle
 *   - promoted ongoing（反射置位）
 *   - vivo SuperX extras
 * 的通知，观察 OriginOS 7 国行是否按包名放行原子岛。
 */
public class MainActivity extends Activity {
    private static final String TAG = "VivoProbe";
    private static final String CHANNEL_ID = "vivo_probe";
    private static final int NOTIFY_ID = 1001;
    private static final int REQ_NOTIF = 100;

    private TextView infoView;
    private TextView statusView;
    private NotificationManager nm;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        nm = getSystemService(NotificationManager.class);
        setContentView(buildContent());
        refreshInfo();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshInfo();
    }

    private ViewGroup buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(24));

        TextView title = new TextView(this);
        title.setText("vivo 原子岛白名单测试");
        title.setTextSize(24);
        title.setTextColor(0xFF111111);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("这个测试 APK 故意使用白名单里的包名：\ncom.example.liveupdatetest\n\n只验证“白名单是否只认包名”，不是岛际通正式版本。");
        desc.setTextSize(14);
        desc.setTextColor(0xFF555555);
        desc.setPadding(0, dp(10), 0, dp(16));
        root.addView(desc);

        infoView = new TextView(this);
        infoView.setTextSize(13);
        infoView.setTextColor(0xFF222222);
        infoView.setPadding(0, 0, 0, dp(12));
        root.addView(infoView);

        Button send = new Button(this);
        send.setText("发送测试通知（Live Update / 原子岛）");
        send.setAllCaps(false);
        send.setOnClickListener(v -> {
            ensureNotificationPermission();
            sendProbeNotification();
        });
        root.addView(send);

        Button cancel = new Button(this);
        cancel.setText("关闭通知");
        cancel.setAllCaps(false);
        cancel.setOnClickListener(v -> {
            nm.cancel(NOTIFY_ID);
            statusView.setText("已关闭通知");
        });
        root.addView(cancel);

        Button refresh = new Button(this);
        refresh.setText("刷新状态");
        refresh.setAllCaps(false);
        refresh.setOnClickListener(v -> refreshInfo());
        root.addView(refresh);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setTextColor(0xFF0A59F7);
        statusView.setPadding(0, dp(12), 0, 0);
        root.addView(statusView);

        TextView hint = new TextView(this);
        hint.setText("\n测试步骤：\n1. 授权通知权限\n2. 点“发送测试通知”\n3. 看顶部是否出现原子岛\n4. 用 adb 看通知 flags / island_state_json\n\n若 canPostPromotedNotifications 为 false，可先执行：\nadb shell cmd appops set com.example.liveupdatetest POST_PROMOTED_NOTIFICATIONS allow");
        hint.setTextSize(12);
        hint.setTextColor(0xFF777777);
        hint.setPadding(0, dp(8), 0, 0);
        root.addView(hint);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        scroll.addView(root);
        return scroll;
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
    }

    private void refreshInfo() {
        boolean notifGranted = Build.VERSION.SDK_INT < 33
                || checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED;
        boolean canPromote = false;
        if (Build.VERSION.SDK_INT >= 36 && nm != null) {
            try {
                canPromote = nm.canPostPromotedNotifications();
            } catch (Throwable t) {
                Log.w(TAG, "canPostPromotedNotifications failed", t);
            }
        }
        String text = "package: " + getPackageName() + "\n"
                + "device: " + Build.MANUFACTURER + " " + Build.MODEL
                + " / Android " + Build.VERSION.SDK_INT + "\n"
                + "POST_NOTIFICATIONS granted: " + notifGranted + "\n"
                + "canPostPromotedNotifications(): " + canPromote;
        infoView.setText(text);
    }

    private void ensureChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Vivo Probe", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("vivo 白名单包名原子岛探针");
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    private void sendProbeNotification() {
        ensureChannel();
        int progress = 42;
        int color = 0xFF3F8CFF;
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("白名单元宇宙测试")
                .setContentText("com.example.liveupdatetest · 实时进度")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setColor(color)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setProgress(100, progress, false);

        if (Build.VERSION.SDK_INT >= 36) {
            try {
                Notification.ProgressStyle style = new Notification.ProgressStyle()
                        .setStyledByProgress(true)
                        .setProgress(progress);
                style.addProgressSegment(
                        new Notification.ProgressStyle.Segment(progress).setColor(color));
                style.addProgressSegment(
                        new Notification.ProgressStyle.Segment(100 - progress).setColor(0x33FFFFFF));
                b.setStyle(style);
                Log.i(TAG, "ProgressStyle applied");
            } catch (Throwable t) {
                Log.w(TAG, "ProgressStyle failed", t);
            }
        }

        // 这些方法在不同 OS 版本上可能不存在，统一反射调用。
        invokeBuilder(b, "setRequestPromotedOngoing", new Class[]{boolean.class}, new Object[]{true});
        invokeBuilder(b, "setShortCriticalText", new Class[]{String.class}, new Object[]{"42%"});

        Notification n = b.build();
        int promotedFlag = 0;
        try {
            promotedFlag = Notification.class.getField("FLAG_PROMOTED_ONGOING").getInt(null);
        } catch (Throwable t) {
            Log.w(TAG, "FLAG_PROMOTED_ONGOING unavailable", t);
        }
        try {
            Field flagsField = Notification.class.getField("flags");
            flagsField.setInt(n, n.flags | (promotedFlag != 0 ? promotedFlag : 0x40000));
        } catch (Throwable t) {
            Log.w(TAG, "set promoted flag failed", t);
        }

        try {
            n.extras.putBoolean("android.requestPromotedOngoing", true);
            // vivo OriginOS SuperX 私有 extras（参考 App 逆向字段）
            n.extras.putBoolean("notification.superx.islandNotify", true);
            n.extras.putBoolean("notification.superx.customSuperx", true);
            n.extras.putString("notification.superx.baseInfos.title", "白名单元宇宙测试");
            n.extras.putString("notification.superx.infos.leftMain", "白名单元宇宙测试");
            n.extras.putString("notification.superx.infos.rightMain", "42%");
            n.extras.putInt("notification.superx.infos.progress", progress);
            n.extras.putLong("notification.superx.keepDuration", 10_000L);
        } catch (Throwable t) {
            Log.w(TAG, "extras failed", t);
        }

        int finalFlags = n.flags;
        long finalWhen = n.when;
        Log.i(TAG, "notify finalFlags=0x" + Integer.toHexString(finalFlags)
                + " when=" + finalWhen);
        nm.notify(NOTIFY_ID, n);
        refreshInfo();
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        statusView.setText("已发送测试通知 " + ts + " · flags=0x"
                + Integer.toHexString(finalFlags) + "\nmagic="
                + (n.extras.getBoolean("notification.superx.islandNotify")));
    }

    private static void invokeBuilder(Notification.Builder b, String method,
                                      Class<?>[] types, Object[] args) {
        try {
            Method m = Notification.Builder.class.getMethod(method, types);
            m.invoke(b, args);
            Log.i(TAG, method + " invoked");
        } catch (Throwable t) {
            Log.w(TAG, method + " unavailable: " + t.getClass().getSimpleName());
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
