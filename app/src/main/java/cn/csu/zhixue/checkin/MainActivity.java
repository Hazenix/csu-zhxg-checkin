package cn.csu.zhixue.checkin;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.accessibility.AccessibilityManager;

import java.time.LocalDate;

public final class MainActivity extends Activity {
    private TextView statusView;
    private Button startButton;
    private Button stopButton;
    private Button runButton;
    private String requestedSetting = "";

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(dp(24), bars.top + dp(24), dp(24), bars.bottom + dp(24));
            } else {
                view.setPadding(dp(24), insets.getSystemWindowInsetTop() + dp(24),
                        dp(24), insets.getSystemWindowInsetBottom() + dp(24));
            }
            return insets;
        });
        content.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("智慧学工平安打卡");
        title.setTextSize(26);
        title.setTextColor(Color.rgb(25, 35, 46));
        title.setPadding(0, 0, 0, dp(18));
        content.addView(title);

        TextView explanation = new TextView(this);
        explanation.setText("每天 21:00 自动尝试打卡。锁屏时等待解锁；失败后每 5 分钟重试，当天结束后停止。微信须已登录，首次定位授权须在微信中完成。\n\n应用在打卡时查找微信的导航和打卡文字，不保存账号、令牌或坐标。");
        explanation.setTextSize(16);
        explanation.setTextColor(Color.rgb(55, 65, 75));
        explanation.setLineSpacing(dp(4), 1);
        content.addView(explanation);

        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setTextColor(Color.rgb(25, 35, 46));
        statusView.setPadding(0, dp(28), 0, dp(20));
        content.addView(statusView);

        startButton = new Button(this);
        startButton.setText("开启每天 21:00 打卡");
        startButton.setMinHeight(dp(48));
        startButton.setAllCaps(false);
        startButton.setTextColor(Color.WHITE);
        startButton.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(21, 91, 144)));
        startButton.setOnClickListener(view -> {
            CheckinSchedule.prefs(this).edit().putBoolean("setupRequested", true).apply();
            continueSetup(true);
        });
        content.addView(startButton);

        runButton = new Button(this);
        runButton.setText("现在尝试打卡");
        runButton.setMinHeight(dp(48));
        runButton.setAllCaps(false);
        runButton.setTextColor(Color.WHITE);
        runButton.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(21, 91, 144)));
        runButton.setOnClickListener(view -> {
            CheckinSchedule.runNow(this);
            refresh();
        });
        content.addView(runButton);

        stopButton = new Button(this);
        stopButton.setText("关闭定时打卡");
        stopButton.setMinHeight(dp(48));
        stopButton.setAllCaps(false);
        stopButton.setOnClickListener(view -> {
            CheckinSchedule.prefs(this).edit().remove("setupRequested").apply();
            CheckinSchedule.disable(this);
            refresh();
        });
        content.addView(stopButton);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().getInsetsController().setSystemBarsAppearance(
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (CheckinSchedule.isEnabled(this) && isAccessibilityEnabled()
                && CheckinSchedule.canUseExactAlarms(this)) {
            CheckinSchedule.restore(this);
        }
        refresh();
        if (CheckinSchedule.prefs(this).getBoolean("setupRequested", false)) continueSetup(false);
    }

    private void continueSetup(boolean tapped) {
        if (!isAccessibilityEnabled()) {
            openSetting("accessibility", Settings.ACTION_ACCESSIBILITY_SETTINGS, tapped);
            return;
        }
        if (!CheckinSchedule.canUseExactAlarms(this)) {
            openSetting("alarm", Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, tapped);
            return;
        }
        CheckinSchedule.enable(this);
        CheckinSchedule.prefs(this).edit().remove("setupRequested").apply();
        requestedSetting = "";
        refresh();
    }

    private void openSetting(String step, String action, boolean tapped) {
        if (!tapped && step.equals(requestedSetting)) return;
        requestedSetting = step;
        Intent intent = new Intent(action);
        if (Build.VERSION.SDK_INT >= 31 && "alarm".equals(step)) {
            intent.setData(Uri.parse("package:" + getPackageName()));
        }
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            requestedSetting = "";
            CheckinSchedule.setStatus(this, "系统没有找到授权页面，请在设置中手动开启相关权限");
            refresh();
        }
    }

    private boolean isAccessibilityEnabled() {
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        for (AccessibilityServiceInfo service : manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
            if (getPackageName().equals(service.getResolveInfo().serviceInfo.packageName)
                    && CheckinService.class.getName().equals(service.getResolveInfo().serviceInfo.name)) return true;
        }
        return false;
    }

    private void refresh() {
        boolean accessibility = isAccessibilityEnabled();
        boolean alarm = CheckinSchedule.canUseExactAlarms(this);
        boolean enabled = CheckinSchedule.isEnabled(this);
        String result = CheckinSchedule.prefs(this).getString("status", "尚未执行打卡");
        boolean ready = enabled && accessibility && alarm;
        statusView.setText("无障碍：" + (accessibility ? "已开启" : "待授权")
                + "\n精确闹钟：" + (alarm ? "已允许" : "待授权")
                + "\n定时任务：" + (ready ? "已开启" : enabled ? "待修复授权" : "未开启")
                + "\n最近结果：" + result);
        startButton.setText(enabled ? "修复授权并继续打卡" : "开启每天 21:00 打卡");
        startButton.setVisibility(ready ? View.GONE : View.VISIBLE);
        boolean doneToday = LocalDate.now().toString().equals(
                CheckinSchedule.prefs(this).getString("doneDay", ""));
        runButton.setText(doneToday ? "今日已完成" : "现在尝试打卡");
        runButton.setEnabled(!doneToday);
        runButton.setVisibility(ready ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
