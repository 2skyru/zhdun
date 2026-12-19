package ru.test.timer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Vibrator;

// Принимает срабатывание точного будильника (окончание таймера) и команду
// "Стоп" из уведомления. Если процесс уже убит — поднимает сервис заново.
public class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i == null ? null : i.getAction();
        if (TimerService.ACTION_STOP.equals(a)) {
            if (!TimerService.handleStop()) c.stopService(new Intent(c, TimerService.class));
        } else if (TimerService.ACTION_FIRE.equals(a)) {
            if (TimerService.handleFire()) return;
            try {
                c.startForegroundService(new Intent(c, TimerService.class).setAction(TimerService.ACTION_FIRE));
            } catch (Exception e) {
                // крайний случай: сервис поднять не дали — хотя бы вибрация
                Vibrator v = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null) v.vibrate(new long[]{0, 600, 300, 600, 300, 600}, -1);
            }
        }
    }
}
