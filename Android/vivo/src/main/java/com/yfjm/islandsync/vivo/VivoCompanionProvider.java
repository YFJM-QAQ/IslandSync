package com.yfjm.islandsync.vivo;

import android.app.NotificationManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

/** 给主包查询本组件的通知权限状态。 */
public class VivoCompanionProvider extends ContentProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        if ("status".equals(method) && getContext() != null) {
            NotificationManager nm = getContext().getSystemService(NotificationManager.class);
            out.putBoolean("installed", true);
            out.putBoolean("notificationsEnabled", nm != null && nm.areNotificationsEnabled());
            out.putBoolean("canPostPromoted", Build.VERSION.SDK_INT >= 36
                    && nm != null && nm.canPostPromotedNotifications());
        }
        return out;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
