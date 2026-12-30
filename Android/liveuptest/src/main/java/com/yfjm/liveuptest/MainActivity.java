package com.yfjm.liveuptest;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Live Updates 布局测试：四个可输入文本槽 + 三个通知按键 + 一条进度。 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFY = 701;
    private final EditText[] fields = new EditText[4];
    private final Handler handler = new Handler(Looper.getMainLooper());
    private CheckBox autoAdvance;
    private TextView status;
    private boolean posted = false;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("LiveUp 测试");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.rgb(20, 20, 24));
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("四个输入框分别写入通知的四个文本槽，发送后看系统实况通知/超级岛如何显示。\n"
                + "通知自带：上一首、播放/暂停、下一首三个按键，以及一条可自动推进的进度条。");
        hint.setTextSize(13);
        hint.setTextColor(Color.rgb(90, 90, 100));
        hint.setPadding(0, dp(8), 0, dp(14));
        root.addView(hint);

        String[] labels = {
                "第1行 · 标题 contentTitle",
                "第2行 · 正文 contentText",
                "第3行 · 副文本 subText",
                "第4行 · 右侧短文本 shortCriticalText",
        };
        for (int i = 0; i < 4; i++) {
            TextView label = new TextView(this);
            label.setText(labels[i]);
            label.setTextSize(13);
            label.setTextColor(Color.rgb(50, 50, 60));
            label.setPadding(0, dp(8), 0, dp(2));
            root.addView(label);

            EditText et = new EditText(this);
            et.setText(TestNotifier.lines[i]);
            et.setHint(labels[i]);
            et.setSingleLine(i == 3);
            et.setTextSize(16);
            if (i != 3) {
                et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                et.setMinLines(1);
                et.setMaxLines(3);
            } else {
                et.setInputType(InputType.TYPE_CLASS_TEXT);
            }
            root.addView(et, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            fields[i] = et;
        }

        autoAdvance = new CheckBox(this);
        autoAdvance.setText("打开页面时自动推进进度（每 0.5 秒 +0.2%）");
        autoAdvance.setChecked(true);
        autoAdvance.setPadding(0, dp(12), 0, dp(4));
        root.addView(autoAdvance);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(4));
        root.addView(row);

        Button send = new Button(this);
        send.setText("发送 / 更新实况");
        row.addView(send, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f));

        Button clear = new Button(this);
        clear.setText("清除通知");
        row.addView(clear, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.75f));

        Button reset = new Button(this);
        reset.setText("重置进度");
        root.addView(reset, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(Color.rgb(90, 90, 100));
        status.setPadding(0, dp(12), 0, 0);
        root.addView(status);

        send.setOnClickListener(v -> applyAndSend());
        clear.setOnClickListener(v -> {
            posted = false;
            TestNotifier.clear(this);
            refreshStatus();
        });
        reset.setOnClickListener(v -> {
            TestNotifier.progress = 0;
            if (posted) postNotification();
            refreshStatus();
        });

        setContentView(scroll);
        refreshStatus();
        handler.post(ticker);
    }

    private void applyAndSend() {
        for (int i = 0; i < 4; i++) {
            TestNotifier.lines[i] = fields[i].getText() == null
                    ? "" : fields[i].getText().toString();
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            return;
        }
        posted = true;
        postNotification();
        refreshStatus();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFY && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            posted = true;
            postNotification();
            refreshStatus();
        } else {
            status.setText("没有通知权限：请到系统设置里允许通知后再试");
        }
    }

    private void postNotification() {
        TestNotifier.show(getApplicationContext());
    }

    private void refreshStatus() {
        if (status == null) return;
        String state = TestNotifier.playing ? "播放中" : "已暂停";
        status.setText("进度 " + TestNotifier.progress + " / " + TestNotifier.MAX
                + " · " + state + " · " + (posted ? "通知已发送" : "尚未发送"));
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (autoAdvance != null && autoAdvance.isChecked() && TestNotifier.playing) {
                TestNotifier.progress += 2;
                if (TestNotifier.progress > TestNotifier.MAX) TestNotifier.progress = 0;
                if (posted) postNotification();
            }
            refreshStatus();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        super.onDestroy();
    }
}
