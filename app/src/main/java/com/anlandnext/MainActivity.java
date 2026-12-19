package com.anlandnext;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.anlandnext.awl.Awl;

import java.util.List;

/**
 * Launcher and foreground host for the overlay taskbar.  The taskbar itself
 * lives in {@link TaskbarService}; this Activity exists to request the
 * overlay permission, start the service and provide a full-screen, immersive
 * base for Android 10–16 while the taskbar is up.
 */
public class MainActivity extends Activity {
    private TextView status;
    private TextView detail;
    private Button grant;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.app_name);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 28), Ui.dp(this, 72), Ui.dp(this, 28), Ui.dp(this, 28));
        root.setBackgroundColor(0xff11161c);

        TextView title = Ui.text(this, "ANLAND", 32, Ui.TEXT, true);
        title.setLetterSpacing(0.14f);
        root.addView(title);
        TextView sub = Ui.text(this, "Linux GUI 活动 · 悬浮任务栏", 14, Ui.ACCENT, false);
        sub.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 26));
        root.addView(sub);

        status = Ui.text(this, "", 15, Ui.TEXT, true);
        root.addView(status);
        detail = Ui.text(this, "", 12, Ui.MUTED, false);
        detail.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 18));
        root.addView(detail);

        grant = new Button(this);
        grant.setText("授予悬浮窗权限");
        grant.setOnClickListener(v -> requestOverlayPermission());
        root.addView(grant, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button start = new Button(this);
        start.setText("启动悬浮任务栏");
        start.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) { requestOverlayPermission(); return; }
            startTaskbar();
            SystemBars.enter(this);
            Toast.makeText(this, "任务栏已启动。长按开始菜单按钮可收起任务栏。",
                    Toast.LENGTH_LONG).show();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, 10);
        root.addView(start, lp);

        Button settings = new Button(this);
        settings.setText(R.string.settings_title);
        settings.setOnClickListener(v -> startActivity(new Intent(this, WlSettingsActivity.class)));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = Ui.dp(this, 10);
        root.addView(settings, lp2);

        TextView hint = Ui.text(this,
                "• 任务栏左侧：开始菜单 / 终端模拟器 / Linux 活动\n" +
                "• 点击活动按钮：打开或收入任务栏；长按：恢复、最小化、窗口信息、删除\n" +
                "• 终端按钮：选择 Droidspaces 容器，启动后按指定命令连接\n" +
                "• 长按开始菜单：把任务栏缩成半透明黑条；向右拖动可重新展开",
                12, Ui.MUTED, false);
        hint.setLineSpacing(Ui.dpf(this, 4), 1f);
        hint.setPadding(0, Ui.dp(this, 30), 0, Ui.dp(this, 12));
        root.addView(hint);

        ScrollView sc = new ScrollView(this);
        sc.addView(root);
        setContentView(sc);
    }

    @Override protected void onResume() {
        super.onResume();
        SystemBars.enter(this);
        boolean can = Settings.canDrawOverlays(this);
        grant.setVisibility(can ? ViewGroup.GONE : ViewGroup.VISIBLE);
        if (can) {
            startTaskbar();
            status.setText("悬浮任务栏运行中");
            detail.setText("Android 全屏沉浸模式已开启；任务栏会保持在其他应用之上。");
        } else {
            status.setText("需要悬浮窗权限");
            detail.setText("Android 10–16 要求显式授予“显示在其他应用上层”，任务栏和 Linux 窗口才能悬浮。");
        }
        final String baseDetail = detail.getText().toString();
        new Thread(() -> {
            List<Awl.WlWindow> wins = Awl.getWindows();
            // The taskbar service performs the start-up prune in the normal
            // case (it owns the window files and Recents tasks).  When the
            // overlay permission is missing the service never starts, so do
            // the file cleanup here; a real snapshot is required (null =
            // daemon unreachable, never prune).
            if (wins != null && !Settings.canDrawOverlays(this)) {
                java.util.Set<Long> alive = new java.util.HashSet<>();
                for (Awl.WlWindow w : wins) alive.add(w.id);
                WindowStore.prune(this, alive);
            }
            runOnUiThread(() -> {
                if (wins == null) {
                    detail.setText(baseDetail + "\n\nanland.host 未连接：请先刷入并启动 anland-awl 模块。");
                } else {
                    detail.setText(baseDetail + "\n\n当前 Linux 活动：" + wins.size());
                }
            });
        }, "anland-launcher-status").start();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) SystemBars.refresh(this);
    }

    private void requestOverlayPermission() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            Toast.makeText(this, "无法打开悬浮窗权限设置", Toast.LENGTH_LONG).show();
        }
    }

    private void startTaskbar() {
        Intent i = new Intent(this, TaskbarService.class);
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    @Override public void onBackPressed() {
        // Keep the overlay alive; back simply returns to the previous app.
        moveTaskToBack(true);
    }
}
