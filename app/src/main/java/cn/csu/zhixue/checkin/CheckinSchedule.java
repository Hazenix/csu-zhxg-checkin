package cn.csu.zhixue.checkin;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

final class CheckinSchedule {
    static final String DAILY = "cn.csu.zhixue.checkin.DAILY";
    static final String RETRY = "cn.csu.zhixue.checkin.RETRY";
    private static final String PREFS = "checkin";
    private static final int HOUR = 21;
    private static final long RETRY_MS = 5 * 60 * 1000L;

    private CheckinSchedule() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static boolean canUseExactAlarms(Context context) {
        return Build.VERSION.SDK_INT < 31 ||
                context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static void enable(Context context) {
        if (!canUseExactAlarms(context)) throw new IllegalStateException("请先允许精确闹钟");
        prefs(context).edit().putBoolean("enabled", true).apply();
        restore(context);
    }

    static void runNow(Context context) {
        if (!isEnabled(context)) throw new IllegalStateException("请先开启定时任务");
        markTodayPending(context);
        runPending(context);
    }

    static void disable(Context context) {
        prefs(context).edit().putBoolean("enabled", false).remove("pendingDay").apply();
        alarmManager(context).cancel(pendingIntent(context, DAILY, 1));
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
        setStatus(context, "定时任务已关闭");
    }

    static void restore(Context context) {
        if (!isEnabled(context) || !canUseExactAlarms(context)) return;
        scheduleNextDaily(context);
        if (!prefs(context).getString("pendingDay", "").isEmpty()) runPending(context);
        if (!isTodayPending(context) && LocalTime.now().getHour() >= HOUR) {
            markTodayPending(context);
            runPending(context);
        }
    }

    static void onDailyAlarm(Context context) {
        if (!isEnabled(context)) return;
        scheduleNextDaily(context);
        markTodayPending(context);
        runPending(context);
    }

    static void onRetryAlarm(Context context) {
        if (isEnabled(context)) runPending(context);
    }

    static void runPending(Context context) {
        SharedPreferences state = prefs(context);
        String today = LocalDate.now().toString();
        if (!isEnabled(context)) return;
        String pendingDay = state.getString("pendingDay", "");
        if (!pendingDay.isEmpty() && !today.equals(pendingDay)) {
            state.edit().remove("pendingDay").apply();
            setStatus(context, "昨天未完成打卡，请打开微信核对");
            return;
        }
        if (!today.equals(pendingDay)) return;
        if (today.equals(state.getString("doneDay", ""))) {
            state.edit().remove("pendingDay").apply();
            return;
        }
        long midnight = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        if (System.currentTimeMillis() >= midnight) {
            state.edit().remove("pendingDay").apply();
            setStatus(context, "今天未完成打卡，请打开微信核对");
            return;
        }
        long nextTry = Math.min(System.currentTimeMillis() + RETRY_MS, midnight);
        scheduleExact(context, RETRY, 2, nextTry);
        if (!CheckinService.requestCheckin()) {
            setStatus(context, "无障碍服务未连接，请在应用中检查授权");
        }
    }

    static boolean isTodayPending(Context context) {
        return isEnabled(context) && LocalDate.now().toString().equals(prefs(context).getString("pendingDay", ""));
    }

    static void markDone(Context context, String result) {
        prefs(context).edit().putString("doneDay", LocalDate.now().toString()).remove("pendingDay")
                .putString("status", "今日打卡已确认：" + result).apply();
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
    }

    static void setStatus(Context context, String status) {
        prefs(context).edit().putString("status", status).apply();
    }

    private static void markTodayPending(Context context) {
        SharedPreferences state = prefs(context);
        String today = LocalDate.now().toString();
        if (!today.equals(state.getString("doneDay", ""))) {
            state.edit().putString("pendingDay", today).apply();
        }
    }

    private static void scheduleNextDaily(Context context) {
        scheduleExact(context, DAILY, 1, nextDailyEpochMillis(LocalDateTime.now(), ZoneId.systemDefault()));
    }

    static long nextDailyEpochMillis(LocalDateTime now, ZoneId zone) {
        LocalDateTime next = now.toLocalDate().atTime(HOUR, 0);
        if (!next.isAfter(now)) next = next.plusDays(1);
        return next.atZone(zone).toInstant().toEpochMilli();
    }

    private static void scheduleExact(Context context, String action, int requestCode, long when) {
        alarmManager(context).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when,
                pendingIntent(context, action, requestCode));
    }

    private static AlarmManager alarmManager(Context context) {
        return context.getSystemService(AlarmManager.class);
    }

    private static PendingIntent pendingIntent(Context context, String action, int requestCode) {
        Intent intent = new Intent(context, CheckinReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
