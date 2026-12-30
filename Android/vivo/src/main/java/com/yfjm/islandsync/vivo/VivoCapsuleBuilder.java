package com.yfjm.islandsync.vivo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;

/**
 * vivo 通信小包唯一的渲染逻辑：
 * 主包已经算好标题/歌手/进度/颜色/封面，小包只负责以白名单包名发布
 * 标准 Android 16 Live Update（ProgressStyle + requestPromotedOngoing）。
 *
 * 点击和媒体按钮的 PendingIntent 全部指向主包的 VivoActionReceiver，
 * 真正的业务处理仍在主包。
 */
final class VivoCapsuleBuilder {
    static final String CHANNEL_ID = "island_capsule";
    static final int NOTIFICATION_ID = 2001;

    private static final String MAIN_PACKAGE = "com.yfjm.islandsync";
    private static final String ACTION_RECEIVER = "com.yfjm.islandsync.service.VivoActionReceiver";

    private VivoCapsuleBuilder() {}

    static void ensureChannel(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "岛",
                NotificationManager.IMPORTANCE_HIGH
        );
        channel.setDescription("跨设备同步的岛事件");
        channel.setShowBadge(true);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(channel);
    }

    static void post(Context context, Bundle payload) {
        if (payload == null) return;
        String title = payload.getString("title", "岛");
        String artist = payload.getString("artist", "");
        String lyric = payload.getString("lyric", "");
        int progress = Math.max(0, Math.min(100, payload.getInt("progress", 0)));
        boolean playing = payload.getBoolean("playing", true);
        int color = payload.getInt("color", 0xFF7CE0A0);
        byte[] cover = payload.getByteArray("cover");
        Notification n = build(context, title, artist, lyric, progress, playing, color, cover);
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        ensureChannel(context);
        nm.notify(NOTIFICATION_ID, n);
    }

    static void postTest(Context context) {
        Notification n = build(
                context,
                "岛际通 vivo 通信测试",
                "由 vivo 通信组件发出",
                "",
                42,
                true,
                0xFF3F8CFF,
                null
        );
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm == null) return;
        ensureChannel(context);
        nm.notify(NOTIFICATION_ID, n);
    }

    static void cancel(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIFICATION_ID);
    }

    private static Notification build(
            Context context,
            String title,
            String artist,
            String lyric,
            int progress,
            boolean playing,
            int color,
            byte[] coverBytes
    ) {
        PendingIntent tap = actionPendingIntent(context, 100, "tap", null);
        String contentText = (lyric != null && !lyric.isEmpty()) ? lyric : artist;
        Notification.Builder b = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(tap)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setColor(color);
        if (lyric != null && !lyric.isEmpty() && artist != null && !artist.isEmpty()) {
            b.setSubText(artist);
        }

        if (coverBytes != null && coverBytes.length > 0) {
            Bitmap cover = BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.length);
            if (cover != null) b.setLargeIcon(cover);
        }

        if (Build.VERSION.SDK_INT >= 36) {
            b.setStyle(new Notification.ProgressStyle()
                    .setStyledByProgress(true)
                    .setProgress(progress)
                    .addProgressSegment(new Notification.ProgressStyle.Segment(Math.max(1, progress))
                            .setColor(color))
                    .addProgressSegment(new Notification.ProgressStyle.Segment(Math.max(1, 100 - progress))
                            .setColor(0x33FFFFFF)));
            b.setProgress(100, progress, false);
            String chip = title.length() > 14 ? title.substring(0, 14) + "…" : title;
            b.setShortCriticalText(chip);
            b.setRequestPromotedOngoing(true);
        } else {
            b.setProgress(100, progress, false);
        }

        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_previous),
                "上一首",
                actionPendingIntent(context, 11, "media", "prev")
        ).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(context, playing
                        ? android.R.drawable.ic_media_pause
                        : android.R.drawable.ic_media_play),
                playing ? "暂停" : "播放",
                actionPendingIntent(context, 12, "media", "toggle")
        ).build());
        b.addAction(new Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_media_next),
                "下一首",
                actionPendingIntent(context, 13, "media", "next")
        ).build());

        return b.build();
    }

    private static PendingIntent actionPendingIntent(
            Context context,
            int requestCode,
            String kind,
            String mediaAction
    ) {
        Intent intent = new Intent("com.yfjm.islandsync.action.VIVO_ACTION")
                .setClassName(MAIN_PACKAGE, ACTION_RECEIVER)
                .putExtra("kind", kind);
        if (mediaAction != null) intent.putExtra("action", mediaAction);
        return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
    }
}
