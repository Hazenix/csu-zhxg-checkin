package cn.csu.zhixue.checkin;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;


public final class MainActivity extends Activity {
    private final Handler statusHandler = new Handler(Looper.getMainLooper());
    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            refresh();
            statusHandler.postDelayed(this, 1000);
        }
    };
    private TextView authGuide;
    private TextView locationGuide;
    private TextView alarmGuide;
    private TextView notificationGuide;
    private TextView statusView;
    private EditText usernameInput;
    private EditText passwordInput;
    private Button locationButton;
    private Button alarmButton;
    private Button notificationButton;
    private Button startButton;
    private Button runButton;
    private Button stopButton;
    private Button clearCredentialsButton;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CheckinSchedule.migrateLegacy(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Color.WHITE);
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
        content.addView(label("智慧学工平安打卡", 26));
        content.addView(label("每天 21:00 用后台请求打卡。不会打开微信或点击屏幕；执行时会短暂显示定位通知。首次设置请完成登录、位置和闹钟授权。", 16));

        authGuide = label("", 16);
        content.addView(authGuide);
        Button loginButton = button("方式 1：打开学校登录页", false);
        loginButton.setOnClickListener(view -> startActivityForResult(
                new Intent(this, LoginActivity.class), 1));
        content.addView(loginButton);
        content.addView(label("方式 2：自愿保存账号密码。校园会话失效时在后台重新登录。密码只加密保存在本机；学校要求验证码或二次验证时，仍需手动登录。", 15));
        usernameInput = new EditText(this);
        usernameInput.setHint("学号 / 工号");
        usernameInput.setSingleLine(true);
        content.addView(usernameInput);
        passwordInput = new EditText(this);
        passwordInput.setHint("统一身份认证密码");
        passwordInput.setSingleLine(true);
        passwordInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        content.addView(passwordInput);
        Button saveCredentialsButton = button("保存账号密码并开启自动续期", false);
        saveCredentialsButton.setOnClickListener(view -> saveCredentials());
        content.addView(saveCredentialsButton);
        Button verifyCredentialsButton = button("验证账号密码能否在后台登录", false);
        verifyCredentialsButton.setOnClickListener(view -> {
            verifyCredentialsButton.setEnabled(false);
            CheckinSchedule.setStatus(this, "正在验证后台账号密码登录");
            refresh();
            new Thread(() -> {
                try {
                    CheckinApi.verifyCredentials(this);
                    CheckinSchedule.setStatus(this, "后台账号密码登录验证成功");
                    CheckinSchedule.onAuthReady(this);
                } catch (Exception error) {
                    CheckinSchedule.setStatus(this, "后台登录验证失败：" + error.getMessage());
                }
                runOnUiThread(() -> {
                    verifyCredentialsButton.setEnabled(true);
                    refresh();
                });
            }, "zhxg-verify-login").start();
        });
        content.addView(verifyCredentialsButton);
        clearCredentialsButton = button("清除本机保存的账号密码", false);
        clearCredentialsButton.setOnClickListener(view -> clearCredentials());
        content.addView(clearCredentialsButton);

        locationGuide = label("", 16);
        content.addView(locationGuide);
        locationButton = button("授权位置", false);
        locationButton.setOnClickListener(view -> requestLocation());
        content.addView(locationButton);
        alarmGuide = label("", 16);
        content.addView(alarmGuide);
        alarmButton = button("允许闹钟和提醒", false);
        alarmButton.setOnClickListener(view -> openSetting(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, true));
        content.addView(alarmButton);
        notificationGuide = label("", 16);
        content.addView(notificationGuide);
        notificationButton = button("允许通知", false);
        notificationButton.setOnClickListener(view -> {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3);
        });
        content.addView(notificationButton);

        statusView = label("", 16);
        content.addView(statusView);
        startButton = button("开启每天 21:00 后台打卡", true);
        startButton.setOnClickListener(view -> {
            try { CheckinSchedule.enable(this); }
            catch (Exception error) { toast(error.getMessage()); }
            refresh();
        });
        content.addView(startButton);
        runButton = button("现在用后台请求测试打卡", true);
        runButton.setOnClickListener(view -> {
            try { CheckinSchedule.runNow(this); }
            catch (Exception error) { toast(error.getMessage()); }
            refresh();
        });
        content.addView(runButton);
        stopButton = button("关闭定时打卡", false);
        stopButton.setOnClickListener(view -> { CheckinSchedule.disable(this); refresh(); });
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
        if (CheckinSchedule.isEnabled(this)) CheckinSchedule.restore(this);
        refresh();
        statusHandler.postDelayed(statusTicker, 1000);
    }

    @Override protected void onPause() {
        statusHandler.removeCallbacks(statusTicker);
        super.onPause();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1 && resultCode == RESULT_OK) {
            CheckinSchedule.onAuthReady(this);
            toast("学校登录成功");
        }
        refresh();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    private void saveCredentials() {
        String username = usernameInput.getText().toString().trim();
        String password = passwordInput.getText().toString();
        if (username.isEmpty() || password.isEmpty()) {
            toast("请填写学号和密码");
            return;
        }
        try {
            AuthStore.Session existing = AuthStore.load(this);
            AuthStore.save(this, new AuthStore.Session(
                    existing == null ? "" : existing.token,
                    existing == null ? "" : existing.casual,
                    existing == null ? "" : existing.casCookie,
                    username, password));
            usernameInput.setText("");
            passwordInput.setText("");
            CheckinSchedule.onAuthReady(this);
            toast("账号密码已加密保存在本机");
        } catch (Exception error) {
            toast("保存失败：" + error.getClass().getSimpleName());
        }
        refresh();
    }

    private void clearCredentials() {
        AuthStore.Session existing = AuthStore.load(this);
        if (existing == null) return;
        try {
            AuthStore.save(this, new AuthStore.Session(existing.token, existing.casual,
                    existing.casCookie));
            toast("已清除账号密码；会话失效后需手动登录");
        } catch (Exception error) {
            toast("清除失败：" + error.getClass().getSimpleName());
        }
        refresh();
    }

    private void requestLocation() {
        if (!hasForegroundLocation()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
        } else if (!hasBackgroundLocation()) {
            if (Build.VERSION.SDK_INT == 29) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 4);
            } else {
                openSetting(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true);
            }
        }
    }

    private void openSetting(String action, boolean packageUri) {
        Intent intent = new Intent(action);
        if (packageUri) intent.setData(Uri.parse("package:" + getPackageName()));
        try { startActivity(intent); }
        catch (ActivityNotFoundException error) { toast("系统没有找到设置页，请手动打开应用权限设置"); }
    }

    private boolean hasForegroundLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasBackgroundLocation() {
        return Build.VERSION.SDK_INT < 29 || checkSelfPermission(
                Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasNotificationPermission() {
        return Build.VERSION.SDK_INT < 33 || checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void refresh() {
        if (statusView == null) return;
        AuthStore.Session session = AuthStore.load(this);
        boolean auth = session != null && ((!session.token.isEmpty() && !session.casual.isEmpty())
                || (!session.username.isEmpty() && !session.password.isEmpty()));
        boolean autoLogin = session != null && !session.username.isEmpty();
        boolean location = hasForegroundLocation() && hasBackgroundLocation();
        boolean alarm = CheckinSchedule.canUseExactAlarms(this);
        boolean notification = hasNotificationPermission();
        boolean enabled = CheckinSchedule.isEnabled(this);
        authGuide.setText("1. 学校登录 · " + (auth ? "已配置" : "待完成")
                + "；失效后：" + (autoLogin ? "后台尝试账号密码续期" : "提醒手动登录"));
        clearCredentialsButton.setVisibility(autoLogin ? View.VISIBLE : View.GONE);
        locationGuide.setText(!hasForegroundLocation()
                ? "2. 精确位置 · 待允许。点击授权位置，系统弹窗请选择“精确”和“使用时允许”。"
                : !hasBackgroundLocation()
                ? "2. 后台位置 · 待允许。点击授权位置，依次进入“权限”→“位置信息”→“始终允许”。"
                : "2. 真实位置 · 已允许后台获取");
        locationButton.setVisibility(location ? View.GONE : View.VISIBLE);
        alarmGuide.setText(alarm ? "3. 精确闹钟 · 已允许"
                : "3. 精确闹钟 · 待允许。用于每天 21:00 启动后台任务。");
        alarmButton.setVisibility(alarm ? View.GONE : View.VISIBLE);
        notificationGuide.setText(notification ? "4. 通知 · 已允许"
                : "4. 通知 · 待允许。用于显示执行状态和登录失效提醒。");
        notificationButton.setVisibility(notification ? View.GONE : View.VISIBLE);
        String result = CheckinSchedule.prefs(this).getString("status", "尚未执行打卡");
        boolean running = CheckinSchedule.isAttemptRunning(this);
        boolean stale = CheckinSchedule.prefs(this).getBoolean("attemptRunning", false) && !running;
        String resultLabel = running ? "当前进度：" + result + "（已 "
                + CheckinSchedule.attemptElapsedSeconds(this) + " 秒）"
                : stale ? "上次任务超过 2 分钟未返回结果，请核对学校记录后再试"
                : "最近结果：" + result;
        statusView.setText("定时任务：" + (enabled ? "已开启" : "未开启") + "\n" + resultLabel);
        boolean ready = auth && location && alarm && notification;
        startButton.setEnabled(ready && !enabled);
        startButton.setVisibility(enabled ? View.GONE : View.VISIBLE);
        boolean doneToday = CheckinSchedule.today().toString().equals(
                CheckinSchedule.prefs(this).getString("doneDay", ""));
        runButton.setEnabled(ready && !doneToday && !running);
        runButton.setText(doneToday ? "今日已完成" : running ? "后台请求正在执行" : "现在用后台请求测试打卡");
        stopButton.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    private TextView label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Color.rgb(25, 35, 46));
        view.setPadding(0, dp(12), 0, dp(8));
        view.setLineSpacing(dp(3), 1);
        return view;
    }

    private Button button(String text, boolean primary) {
        Button button = new Button(this);
        button.setText(text);
        button.setMinHeight(dp(48));
        button.setAllCaps(false);
        if (primary) {
            button.setTextColor(Color.WHITE);
            button.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(21, 91, 144)));
        }
        return button;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
