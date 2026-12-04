package cn.csu.zhixue.checkin;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.time.LocalDate;
import java.util.List;

public final class CheckinService extends AccessibilityService {
    private static final String WECHAT = "com.tencent.mm";
    private static CheckinService connectedService;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::advance;
    private final BroadcastReceiver unlockReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) CheckinSchedule.runPending(context);
        }
    };

    private enum Phase { RESET, DISCOVER, MINI_PROGRAMS, APP, SERVICES, PAGE, CHECKIN, VERIFY }
    private Phase phase;
    private long phaseDeadline;
    private int backCount;
    private boolean unlockReceiverRegistered;

    static boolean requestCheckin() {
        CheckinService service = connectedService;
        if (service == null) return false;
        service.handler.post(service::startIfReady);
        return true;
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        connectedService = this;
        IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(unlockReceiver, filter);
        unlockReceiverRegistered = true;
        CheckinSchedule.runPending(this);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (phase != null) scheduleTick(200);
    }

    @Override public void onInterrupt() {
        stop("无障碍服务被中断，稍后重试");
    }

    @Override public void onDestroy() {
        connectedService = null;
        handler.removeCallbacks(tick);
        if (unlockReceiverRegistered) unregisterReceiver(unlockReceiver);
        super.onDestroy();
    }

    private void startIfReady() {
        if (phase != null || !CheckinSchedule.isTodayPending(this)) return;
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard == null || keyguard.isKeyguardLocked()) return;
        Intent launch = getPackageManager().getLaunchIntentForPackage(WECHAT);
        if (launch == null) {
            CheckinSchedule.setStatus(this, "找不到微信，请先安装并登录微信");
            return;
        }
        phase = Phase.RESET;
        backCount = 0;
        phaseDeadline = System.currentTimeMillis() + 20_000;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(launch);
            scheduleTick(2_000);
        } catch (RuntimeException error) {
            stop("无法打开微信：" + error.getClass().getSimpleName());
        }
    }

    /** 每一步只在当前微信窗口内查找准确文字；超时后让系统闹钟重新尝试。 */
    private void advance() {
        if (phase == null) return;
        if (!CheckinSchedule.isTodayPending(this)) {
            stop(null);
            return;
        }
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard != null && keyguard.isKeyguardLocked()) {
            stop("手机已锁定，解锁后重试");
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null || !WECHAT.contentEquals(root.getPackageName())) {
            waitOrStop("微信界面被切走");
            return;
        }

        switch (phase) {
            case RESET:
                if (hasText(root, "发现") && hasText(root, "通讯录")) {
                    moveTo(Phase.DISCOVER, 5_000);
                } else if (backCount++ < 8 && performGlobalAction(GLOBAL_ACTION_BACK)) {
                    scheduleTick(750);
                } else {
                    stop("未找到微信主界面");
                }
                return;
            case DISCOVER: tapOrWait(root, "发现", Phase.MINI_PROGRAMS, 8_000); return;
            case MINI_PROGRAMS: tapOrWait(root, "小程序", Phase.APP, 12_000); return;
            case APP: tapOrWait(root, "智慧学工", Phase.SERVICES, 15_000); return;
            case SERVICES: tapOrWait(root, "服务大厅", Phase.PAGE, 15_000); return;
            case PAGE: tapOrWait(root, "平安打卡", Phase.CHECKIN, 20_000); return;
            case CHECKIN:
                if (checkResult(root)) return;
                if (hasText(root, "获取不到定位")) {
                    stop("获取不到定位，请检查微信定位权限和手机定位开关");
                } else if (tapExact(root, "立即打卡")) {
                    moveTo(Phase.VERIFY, 25_000);
                } else {
                    waitOrStop("未加载出平安打卡页面");
                }
                return;
            case VERIFY:
                if (checkResult(root)) return;
                if (hasText(root, "获取不到定位")) stop("获取不到定位，请检查微信定位权限和手机定位开关");
                else waitOrStop("未看到“打卡成功”，请打开微信核对");
        }
    }

    private boolean checkResult(AccessibilityNodeInfo root) {
        for (String result : new String[] { "打卡成功", "今日已打卡", "无需打卡" }) {
            if (hasText(root, result)) {
                if (CheckinSchedule.isTodayPending(this) && LocalDate.now().toString().equals(
                        CheckinSchedule.prefs(this).getString("pendingDay", ""))) {
                    CheckinSchedule.markDone(this, result);
                }
                stop(null);
                return true;
            }
        }
        return false;
    }

    private void tapOrWait(AccessibilityNodeInfo root, String label, Phase next, long timeoutMs) {
        if (tapExact(root, label)) moveTo(next, timeoutMs);
        else waitOrStop("找不到“" + label + "”");
    }

    private boolean hasText(AccessibilityNodeInfo root, String label) {
        return findExact(root, label) != null;
    }

    private AccessibilityNodeInfo findExact(AccessibilityNodeInfo root, String label) {
        List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByText(label);
        for (AccessibilityNodeInfo node : matches) {
            CharSequence nodeText = node.getText();
            if (node.isVisibleToUser() && nodeText != null && label.contentEquals(nodeText)) return node;
        }
        return null;
    }

    private boolean tapExact(AccessibilityNodeInfo root, String label) {
        AccessibilityNodeInfo node = findExact(root, label);
        if (node == null) return false;
        for (AccessibilityNodeInfo target = node; target != null; target = target.getParent()) {
            if (target.isClickable() && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (bounds.isEmpty()) return false;
        Path path = new Path();
        path.moveTo(bounds.centerX(), bounds.centerY());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 100)).build();
        return dispatchGesture(gesture, null, null);
    }

    private void moveTo(Phase next, long timeoutMs) {
        phase = next;
        phaseDeadline = System.currentTimeMillis() + timeoutMs;
        scheduleTick(700);
    }

    private void waitOrStop(String reason) {
        if (System.currentTimeMillis() >= phaseDeadline) stop(reason + "；5 分钟后重试");
        else scheduleTick(700);
    }

    private void scheduleTick(long delayMs) {
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, delayMs);
    }

    private void stop(String status) {
        phase = null;
        handler.removeCallbacks(tick);
        if (status != null) CheckinSchedule.setStatus(this, status);
    }
}
