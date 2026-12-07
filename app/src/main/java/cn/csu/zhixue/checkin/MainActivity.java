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
    private TextView accessibilityGuide;
    private TextView alarmGuide;
    private Button accessibilityButton;
    private Button alarmButton;
    private Button startButton;
    private Button stopButton;
    private Button runButton;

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
        explanation.setText("每天 21:00 自动尝试打卡。首次使用，请按下面两步完成系统授权；从设置返回后，这里的状态会自动更新。");
        explanation.setTextSize(16);
        explanation.setTextColor(Color.rgb(55, 65, 75));
        explanation.setLineSpacing(dp(4), 1);
        content.addView(explanation);

        accessibilityGuide = new TextView(this);
        accessibilityGuide.setTextSize(16);
        accessibilityGuide.setTextColor(Color.rgb(25, 35, 46));
        accessibilityGuide.setLineSpacing(dp(4), 1);
        accessibilityGuide.setPadding(0, dp(24), 0, dp(8));
        content.addView(accessibilityGuide);

        accessibilityButton = new Button(this);
        accessibilityButton.setText("打开无障碍设置");
        accessibilityButton.setMinHeight(dp(48));
        accessibilityButton.setAllCaps(false);
        accessibilityButton.setOnClickListener(view -> openSetting(Settings.ACTION_ACCESSIBILITY_SETTINGS, false));
        content.addView(accessibilityButton);

        alarmGuide = new TextView(this);
        alarmGuide.setTextSize(16);
        alarmGuide.setTextColor(Color.rgb(25, 35, 46));
        alarmGuide.setLineSpacing(dp(4), 1);
        alarmGuide.setPadding(0, dp(24), 0, dp(8));
        content.addView(alarmGuide);

        alarmButton = new Button(this);
        alarmButton.setText("打开闹钟和提醒设置");
        alarmButton.setMinHeight(dp(48));
        alarmButton.setAllCaps(false);
        alarmButton.setOnClickListener(view -> openSetting(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, true));
        content.addView(alarmButton);

        TextView locationGuide = new TextView(this);
        locationGuide.setText("微信定位：首次实际打卡时，如果微信询问位置权限，请选择允许，并保持手机定位开启。");
        locationGuide.setTextSize(15);
        locationGuide.setTextColor(Color.rgb(55, 65, 75));
        locationGuide.setPadding(0, dp(24), 0, 0);
        content.addView(locationGuide);

        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setTextColor(Color.rgb(25, 35, 46));
        statusView.setPadding(0, dp(24), 0, dp(16));
        content.addView(statusView);

        startButton = new Button(this);
        startButton.setText("开启每天 21:00 打卡");
        startButton.setMinHeight(dp(48));
        startButton.setAllCaps(false);
        startButton.setTextColor(Color.WHITE);
        startButton.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(21, 91, 144)));
        startButton.setOnClickListener(view -> {
            if (isAccessibilityEnabled() && CheckinSchedule.canUseExactAlarms(this)) {
                CheckinSchedule.enable(this);
                refresh();
            }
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
    }

    private void openSetting(String action, boolean exactAlarm) {
        Intent intent = new Intent(action);
        if (Build.VERSION.SDK_INT >= 31 && exactAlarm) {
            intent.setData(Uri.parse("package:" + getPackageName()));
        }
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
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
        accessibilityGuide.setText(accessibility
                ? "1. 无障碍服务 · 已开启"
                : "1. 无障碍服务 · 待开启\n用于在打卡时操作微信。进入设置后，找到“已下载的应用”或“已安装的服务” → “智慧学工打卡” → 开启“使用智慧学工打卡”，再点“允许”。");
        accessibilityButton.setVisibility(accessibility ? View.GONE : View.VISIBLE);
        alarmGuide.setText(alarm
                ? "2. 精确闹钟 · 已允许"
                : "2. 精确闹钟 · 待允许\n用于每天 21:00 启动任务。进入设置后，打开“允许设置闹钟和提醒”。");
        alarmButton.setVisibility(alarm ? View.GONE : View.VISIBLE);
        statusView.setText("定时任务：" + (ready ? "已开启" : enabled ? "授权失效，修复后自动恢复" : "未开启")
                + "\n最近结果：" + result);
        startButton.setText(accessibility && alarm ? "开启每天 21:00 打卡" : "完成上方授权后开启定时打卡");
        startButton.setEnabled(accessibility && alarm);
        startButton.setVisibility(enabled ? View.GONE : View.VISIBLE);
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
