package com.yfjm.liveuptest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;

import java.lang.reflect.Method;

/** Live Updates 测试通知：三个按键 + 进度 + 四个可输入文本槽。 */
public final class TestNotifier {

    public static final String CHANNEL_ID = "liveup_test_channel";
    public static final int NOTIFY_ID = 9101;
    public static final int MAX = 1000;

    public static final String ACTION_PREV = "com.yfjm.liveuptest.action.PREV";
    public static final String ACTION_TOGGLE = "com.yfjm.liveuptest.action.TOGGLE";
    public static final String ACTION_NEXT = "com.yfjm.liveuptest.action.NEXT";

    /** 四行内容：0 contentTitle / 1 contentText / 2 subText / 3 shortCriticalText */
    public static final String[] lines = {
            "测试歌曲",
            "第一行歌词",
            "歌手 / 翻译",
            "右侧短文本",
    };
    public static int progress = 420;
    public static boolean playing = true;

    private TestNotifier() {}

    private static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "LiveUp 测试", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("测试 Live Updates 四个文本槽、三个按键和一个进度条");
        ch.setShowBadge(true);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    private static PendingIntent actionPi(Context context, String action, int code) {
        Intent i = new Intent(context, TestActionReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(context, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static Notification build(Context context) {
        ensureChannel(context);
        String l0 = lines[0] == null ? "" : lines[0];
        String l1 = lines[1] == null ? "" : lines[1];
        String l2 = lines[2] == null ? "" : lines[2];
        String l3 = lines[3] == null ? "" : lines[3];

        Notification.Builder b = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play)
                .setContentTitle(l0)
                .setContentText(l1)
                .setSubText(l2.isEmpty() ? null : l2)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setColor(0xFF3F8CFF);

        // Android 16+：setShortCriticalText（右侧短文本 / 胶囊右侧槽位）
        if (!l3.isEmpty()) {
            try {
                Method m = Notification.Builder.class.getMethod(
                        "setShortCriticalText", String.class);
                m.invoke(b, l3);
            } catch (Throwable ignored) {
            }
        }

        int p = Math.max(0, Math.min(MAX, progress));
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                Notification.ProgressStyle ps = new Notification.ProgressStyle()
                        .setStyledByProgress(true)
                        .setProgress(p)
                        .addProgressSegment(new Notification.ProgressStyle.Segment(
                                Math.max(1, p)).setColor(0xFF3F8CFF))
                        .addProgressSegment(new Notification.ProgressStyle.Segment(
                                Math.max(1, MAX - p)).setColor(0x33FFFFFF));
                b.setStyle(ps);
            } catch (Throwable ignored) {
            }
        }
        b.setProgress(MAX, p, false);

        Notification.Action prev = new Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_previous),
                "上一首",
                actionPi(context, ACTION_PREV, 11)).build();
        Notification.Action toggle = new Notification.Action.Builder(
                Icon.createWithResource(context, playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play),
                playing ? "暂停" : "播放",
                actionPi(context, ACTION_TOGGLE, 12)).build();
        Notification.Action next = new Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_next),
                "下一首",
                actionPi(context, ACTION_NEXT, 13)).build();
        b.addAction(prev);
        b.addAction(toggle);
        b.addAction(next);

        // 申请提升为 Live Updates（与正式 App 同一个反射调用）
        try {
            Method m = Notification.Builder.class.getMethod(
                    "setRequestPromotedOngoing", boolean.class);
            m.invoke(b, true);
        } catch (Throwable ignored) {
        }

        Notification n = b.build();
        // 与正式 App 相同的 promote 兼容通道（OS3 的 framework 没有 setter 方法）
        try {
            if (n.extras != null) n.extras.putBoolean("android.requestPromotedOngoing", true);
        } catch (Throwable ignored) {
        }
        try {
            int flag = Notification.class.getField("FLAG_PROMOTED_ONGOING").getInt(null);
            if (flag != 0) n.flags = n.flags | flag;
        } catch (Throwable ignored) {
        }
        return n;
    }

    public static void show(Context context) {
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFY_ID, build(context));
        } catch (Throwable ignored) {
        }
    }

    public static void clear(Context context) {
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(NOTIFY_ID);
        } catch (Throwable ignored) {
        }
    }

    public static void handle(Context context, String action) {
        if (ACTION_PREV.equals(action)) {
            progress = Math.max(0, progress - 100);
        } else if (ACTION_NEXT.equals(action)) {
            progress = Math.min(MAX, progress + 100);
        } else if (ACTION_TOGGLE.equals(action)) {
            playing = !playing;
        }
        show(context);
    }
}
