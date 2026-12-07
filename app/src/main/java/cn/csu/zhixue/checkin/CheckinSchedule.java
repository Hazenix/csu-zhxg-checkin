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
    private static final ZoneId SCHOOL_ZONE = ZoneId.of("Asia/Shanghai");

    private CheckinSchedule() {}

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static LocalDate today() { return LocalDate.now(SCHOOL_ZONE); }

    static boolean isEnabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static void migrateLegacy(Context context) {
        if (prefs(context).getInt("schemaVersion", 0) >= 3) return;
        alarmManager(context).cancel(pendingIntent(context, DAILY, 1));
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
        prefs(context).edit().putInt("schemaVersion", 3).putBoolean("enabled", false)
                .remove("pendingDay").putString("status", "请先在应用内登录并开启后台打卡")
                .apply();
    }

    static boolean canUseExactAlarms(Context context) {
        return Build.VERSION.SDK_INT < 31 ||
                context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static void enable(Context context) {
        if (!canUseExactAlarms(context)) throw new IllegalStateException("请先允许精确闹钟");
        if (AuthStore.load(context) == null) throw new IllegalStateException("请先登录学校系统");
        prefs(context).edit().putBoolean("enabled", true).remove("stoppedDay")
                .putString("status", "后台定时任务已开启，等待 21:00").apply();
        restore(context);
    }

    static void runNow(Context context) {
        if (AuthStore.load(context) == null) throw new IllegalStateException("请先登录学校系统");
        startCheckin(context, true);
    }

    static boolean isAttemptRunning(Context context) {
        SharedPreferences state = prefs(context);
        long started = state.getLong("attemptStartedAt", 0);
        return state.getBoolean("attemptRunning", false)
                && started > 0 && System.currentTimeMillis() - started < 2 * 60 * 1000;
    }

    static long attemptElapsedSeconds(Context context) {
        long started = prefs(context).getLong("attemptStartedAt", 0);
        return started == 0 ? 0 : Math.max(0, (System.currentTimeMillis() - started) / 1000);
    }

    static void finishAttempt(Context context) {
        prefs(context).edit().putBoolean("attemptRunning", false).apply();
    }

    static void disable(Context context) {
        prefs(context).edit().putBoolean("enabled", false).remove("pendingDay")
                .remove("stoppedDay").apply();
        alarmManager(context).cancel(pendingIntent(context, DAILY, 1));
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
        setStatus(context, "定时任务已关闭");
    }

    static void restore(Context context) {
        migrateLegacy(context);
        if (!isEnabled(context) || !canUseExactAlarms(context)) return;
        scheduleNextDaily(context);
        if (!prefs(context).getString("pendingDay", "").isEmpty()) runPending(context);
        if (!isTodayPending(context) && LocalTime.now(SCHOOL_ZONE).getHour() >= HOUR
                && !today().toString().equals(prefs(context).getString("doneDay", ""))
                && !today().toString().equals(prefs(context).getString("stoppedDay", ""))) {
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
        String today = today().toString();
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
        long midnight = today().plusDays(1).atStartOfDay(SCHOOL_ZONE).toInstant().toEpochMilli();
        if (System.currentTimeMillis() >= midnight) {
            state.edit().remove("pendingDay").apply();
            setStatus(context, "今天未完成打卡，请打开微信核对");
            return;
        }
        long nextTry = Math.min(System.currentTimeMillis() + RETRY_MS, midnight);
        scheduleExact(context, RETRY, 2, nextTry);
        startCheckin(context, false);
    }

    static boolean isTodayPending(Context context) {
        return isEnabled(context) && today().toString().equals(prefs(context).getString("pendingDay", ""));
    }

    static void markDone(Context context, String result) {
        prefs(context).edit().putString("doneDay", today().toString()).remove("pendingDay")
                .putString("status", "今日打卡已确认：" + result).apply();
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
    }

    static void onAttemptResult(Context context, CheckinApi.Result result, boolean manual) {
        if (result.done) {
            markDone(context, result.message);
        } else if (manual) {
            setStatus(context, result.message);
        } else if (result.retry) {
            setStatus(context, result.message + "；5 分钟后后台重试");
        } else {
            stopToday(context, result.message);
        }
    }

    static void onAttemptFailure(Context context, String message, boolean retry, boolean manual) {
        if (manual) setStatus(context, message);
        else if (retry) setStatus(context, message + "；5 分钟后后台重试");
        else stopToday(context, message);
    }

    static void onAuthReady(Context context) {
        prefs(context).edit().remove("stoppedDay").apply();
        if (isEnabled(context)) restore(context);
    }

    private static void stopToday(Context context, String message) {
        prefs(context).edit().remove("pendingDay")
                .putString("stoppedDay", today().toString())
                .putString("status", message).apply();
        alarmManager(context).cancel(pendingIntent(context, RETRY, 2));
    }

    private static void startCheckin(Context context, boolean manual) {
        if (isAttemptRunning(context)) return;
        Intent intent = new Intent(context, BackendCheckinService.class)
                .putExtra("manual", manual);
        prefs(context).edit().putBoolean("attemptRunning", true)
                .putLong("attemptStartedAt", System.currentTimeMillis())
                .putString("status", "正在启动后台任务").apply();
        try {
            context.startForegroundService(intent);
        } catch (Exception error) {
            finishAttempt(context);
            onAttemptFailure(context, "后台任务启动失败：" + error.getClass().getSimpleName(),
                    true, manual);
        }
    }

    static void setStatus(Context context, String status) {
        prefs(context).edit().putString("status", status).apply();
    }

    private static void markTodayPending(Context context) {
        SharedPreferences state = prefs(context);
        String today = today().toString();
        if (!today.equals(state.getString("doneDay", ""))) {
            state.edit().putString("pendingDay", today).apply();
        }
    }

    private static void scheduleNextDaily(Context context) {
        scheduleExact(context, DAILY, 1, nextDailyEpochMillis(LocalDateTime.now(SCHOOL_ZONE), SCHOOL_ZONE));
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
