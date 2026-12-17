package com.daxiaamu.bambumonitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Checkable;
import android.widget.TextView;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Optional convenience prompt in the visible Android Developer Options screen.
 * Only the native, enabled wireless debugging switch can be used. Network
 * approval and pairing remain entirely with the OS. No shell or exported IPC.
 */
public final class WirelessSettingsModule extends XposedModule {
    private static final String APP = "com.daxiaamu.bambumonitor";
    private static final String REQUEST = APP + ".WIRELESS_REQUEST";
    private static final String TARGET = APP + ".WIRELESS_TARGET";

    @Override public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (Build.VERSION.SDK_INT < 30 || !"com.android.settings".equals(param.getPackageName())) return;
        try {
            hook(Activity.class.getDeclaredMethod("onPostResume"))
                .setId("bambu-panel.wireless-settings")
                .intercept(chain -> {
                    Object result = chain.proceed();
                    try { prepare((Activity) chain.getThisObject()); }
                    catch (RuntimeException ignored) { /* native page is still usable */ }
                    return result;
                });
        } catch (Throwable ignored) { /* optional, no changes to other Settings pages */ }
    }

    private static void prepare(Activity a) {
        Intent i = a.getIntent();
        if (i == null || !Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS.equals(i.getAction())
                || !APP.equals(a.getCallingPackage()) || !i.hasExtra(REQUEST) || !i.hasExtra(TARGET)) return;
        long time = i.getLongExtra(REQUEST, -1);
        boolean target = i.getBooleanExtra(TARGET, false);
        i.removeExtra(REQUEST);
        i.removeExtra(TARGET);
        if (!eligible(a, time)) return;
        a.getWindow().getDecorView().postDelayed(() -> {
            if (!eligible(a, time) || !a.hasWindowFocus() || visibleSwitch(a, target) == null) return;
            String action = target ? "开启" : "关闭";
            AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle("拓竹工作台 · " + action + "无线调试？")
                .setMessage(target ? "已配对的电脑可在同一网络上调试这台设备。仅在可信 Wi-Fi 使用，完成后请关闭。"
                        : "关闭后将断开无线 ADB 连接。")
                .setNegativeButton("取消", null)
                .setPositiveButton(action, (d, which) -> {
                    if (!eligible(a, time)) return;
                    View toggle = visibleSwitch(a, target);
                    if (toggle != null) toggle.performClick();
                }).create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        }, 850);
    }

    private static boolean eligible(Activity a, long time) {
        long age = SystemClock.elapsedRealtime() - time;
        return time > 0 && age >= 0 && age < 30000 && !a.isDestroyed() && !a.isFinishing()
                && !a.getSystemService(KeyguardManager.class).isKeyguardLocked()
                && Settings.Global.getInt(a.getContentResolver(),Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,0)==1;
    }

    private static View visibleSwitch(Activity a, boolean target) {
        View label = find(a.getWindow().getDecorView(), true);
        if (label == null || !label.isEnabled()) return null;
        View row = label;
        for (int i=0; i<4 && row.getParent() instanceof ViewGroup; i++) {
            row = (ViewGroup)row.getParent();
            if (row.getHeight() > 140 * row.getResources().getDisplayMetrics().density) return null;
            View toggle = find(row, false);
            if (toggle != null && toggle.isEnabled() && toggle.isClickable()
                    && ((Checkable)toggle).isChecked() != target) return toggle;
        }
        return null;
    }

    private static View find(View v, boolean label) {
        if (!v.isShown() || !v.getGlobalVisibleRect(new android.graphics.Rect())) return null;
        if (label && v instanceof TextView) {
            String title = ((TextView)v).getText().toString().trim();
            if ("无线调试".equals(title) || "Wireless debugging".equalsIgnoreCase(title)) return v;
        }
        if (!label && v instanceof Checkable && v.getClass().getSimpleName().contains("Switch")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)v;
            for (int index=0; index<group.getChildCount(); index++) {
                View result = find(group.getChildAt(index), label);
                if (result!=null) return result;
            }
        }
        return null;
    }
}
