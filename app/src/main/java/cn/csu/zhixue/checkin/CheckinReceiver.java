package cn.csu.zhixue.checkin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class CheckinReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        CheckinSchedule.migrateLegacy(context);
        String action = intent.getAction();
        try {
            if (CheckinSchedule.DAILY.equals(action)) CheckinSchedule.onDailyAlarm(context);
            else if (CheckinSchedule.RETRY.equals(action)) CheckinSchedule.onRetryAlarm(context);
            else CheckinSchedule.restore(context);
        } catch (SecurityException error) {
            CheckinSchedule.setStatus(context, "精确闹钟权限已失效，请重新授权");
        }
    }
}
