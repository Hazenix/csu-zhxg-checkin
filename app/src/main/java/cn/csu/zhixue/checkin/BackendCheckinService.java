package cn.csu.zhixue.checkin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Exact alarm starts a short foreground location task; it never opens WeChat or touches the screen. */
public final class BackendCheckinService extends Service {
    private static final String CHANNEL = "background_checkin";
    private static final int NOTIFICATION = 21;
    private volatile boolean running;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_NOT_STICKY;
        running = true;
        createChannel();
        Notification notification = notification("正在获取位置并提交打卡");
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(NOTIFICATION, notification);
            }
        } catch (Exception error) {
            CheckinSchedule.setStatus(this, "后台定位任务未能启动，请检查位置和通知权限");
            CheckinSchedule.finishAttempt(this);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean manual = intent != null && intent.getBooleanExtra("manual", false);
        new Thread(() -> {
            try {
                CheckinSchedule.setStatus(this, "正在获取当前定位（最多等待 10 秒）");
                double[] point = LocationSource.currentGcj02(this);
                if (!manual && !CheckinSchedule.isEnabled(this)) return;
                CheckinSchedule.setStatus(this, "定位完成，正在检查登录和打卡状态");
                CheckinApi.Result result = CheckinApi.checkIn(this, point[0], point[1]);
                CheckinSchedule.onAttemptResult(this, result, manual);
                showResult(result.message);
            } catch (CheckinApi.NeedLogin error) {
                CheckinSchedule.onAttemptFailure(this, error.getMessage(), false, manual);
                showResult(error.getMessage());
            } catch (SecurityException error) {
                CheckinSchedule.onAttemptFailure(this, error.getMessage(), false, manual);
                showResult(error.getMessage());
            } catch (Exception error) {
                CheckinSchedule.onAttemptFailure(this,
                        "后台请求失败：" + error.getClass().getSimpleName() + " " + error.getMessage(),
                        true, manual);
                showResult("后台打卡失败，请打开应用查看");
            } finally {
                CheckinSchedule.finishAttempt(this);
                running = false;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf(startId);
            }
        }, "zhxg-background-checkin").start();
        return START_NOT_STICKY;
    }

    private void showResult(String message) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        try {
            if (manager != null) manager.notify(NOTIFICATION + 1, notification(message));
        } catch (SecurityException ignored) {
            // The in-app result remains available if notifications were revoked.
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                "智慧学工后台打卡", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private Notification notification(String text) {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("智慧学工平安打卡")
                .setContentText(text)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
