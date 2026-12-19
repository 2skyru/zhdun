package ru.test.timer;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;

// Foreground-сервис отсчёта: держит процесс живым, показывает обратный отсчёт
// в уведомлении (и на экране блокировки), а окончание гарантирует точным
// системным будильником AlarmManager.setAlarmClock (будит даже в Doze).
public class TimerService extends Service {

    static final String ACTION_START = "ru.test.timer.action.START";
    static final String ACTION_STOP = "ru.test.timer.action.STOP";
    static final String ACTION_FIRE = "ru.test.timer.action.FIRE";
    static final String EXTRA_DURATION = "duration";
    static final String EXTRA_REMAIN = "remain";

    private static final String CH_RUN = "countdown";
    private static final String CH_FIN = "alarm";
    private static final int NOTIF_ID = 1;
    private static final int REQ_FIRE = 7, REQ_OPEN = 8, REQ_STOP = 9;

    private static volatile TimerService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Sound sound;
    private Vibrator vibrator;
    private AlarmManager am;

    private long durationMs;   // на какое время установлен
    private long endElapsed;   // окончание по elapsedRealtime
    private long endWall;      // окончание по настенным часам (хронометр/AlarmManager)
    private boolean finished;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (finished) return;
            long left = endElapsed - SystemClock.elapsedRealtime();
            if (left <= 0) fire();
            else handler.postDelayed(this, left + 15);
        }
    };

    // --- команды из Activity (тот же процесс) ---
    static void start(Context c, long durationMs, long remainMs) {
        Intent i = new Intent(c, TimerService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_DURATION, durationMs)
                .putExtra(EXTRA_REMAIN, remainMs);
        c.startForegroundService(i);
    }

    static void stop(Context c) {
        TimerService s = instance;
        if (s != null) s.stopAll();
        else c.stopService(new Intent(c, TimerService.class));
    }

    static boolean isAlive() {
        return instance != null;
    }

    // AlarmReceiver: если сервис жив — обрабатываем сразу, без старта
    static boolean handleFire() {
        TimerService s = instance;
        if (s == null) return false;
        s.fire();
        return true;
    }

    static boolean handleStop() {
        TimerService s = instance;
        if (s == null) return false;
        s.stopAll();
        return true;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("timer", MODE_PRIVATE);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        sound = new Sound();
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel run = new NotificationChannel(CH_RUN, "Отсчёт таймера", NotificationManager.IMPORTANCE_LOW);
            run.setSound(null, null);
            run.enableVibration(false);
            run.setShowBadge(false);
            nm.createNotificationChannel(run);
            NotificationChannel fin = new NotificationChannel(CH_FIN, "Сигнал таймера", NotificationManager.IMPORTANCE_HIGH);
            fin.setSound(null, null);
            fin.enableVibration(false); // звук и вибрацию делаем сами
            nm.createNotificationChannel(fin);
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        sound.alarmStop();
        if (vibrator != null) vibrator.cancel();
        instance = null;
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACTION_START.equals(a)) {
            durationMs = intent.getLongExtra(EXTRA_DURATION, 60_000);
            long remain = intent.getLongExtra(EXTRA_REMAIN, durationMs);
            if (remain <= 0) remain = durationMs;
            endElapsed = SystemClock.elapsedRealtime() + remain;
            endWall = System.currentTimeMillis() + remain;
            finished = false;
            handler.removeCallbacks(tick);
            sound.alarmStop();
            if (vibrator != null) vibrator.cancel();
            prefs().edit().putLong("duration", durationMs).apply();
            startForeground(NOTIF_ID, buildRunning());
            scheduleFire();
            handler.post(tick);
        } else if (ACTION_FIRE.equals(a)) {
            if (durationMs == 0) durationMs = prefs().getLong("duration", 0);
            fire();
        } else if (ACTION_STOP.equals(a)) {
            stopAll();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void fire() {
        if (finished) return;
        finished = true;
        handler.removeCallbacks(tick);
        startForeground(NOTIF_ID, buildFinished());
        sound.alarmStart();
        if (vibrator != null) {
            long[] pattern = {0, 600, 300, 600, 300, 600};
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            } else {
                vibrator.vibrate(pattern, -1);
            }
        }
    }

    private void stopAll() {
        finished = true;
        handler.removeCallbacks(tick);
        sound.alarmStop();
        if (vibrator != null) vibrator.cancel();
        cancelFire();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private PendingIntent firePi() {
        Intent i = new Intent(this, AlarmReceiver.class).setAction(ACTION_FIRE);
        return PendingIntent.getBroadcast(this, REQ_FIRE, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent stopPi() {
        Intent i = new Intent(this, AlarmReceiver.class).setAction(ACTION_STOP);
        return PendingIntent.getBroadcast(this, REQ_STOP, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private PendingIntent openPi() {
        Intent i = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(this, REQ_OPEN, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void scheduleFire() {
        // setAlarmClock: точный будильник, будит устройство даже в Doze
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(endWall, openPi()), firePi());
        } catch (SecurityException e) {
            Log.w("timer", "exact alarm not allowed: " + e.getMessage());
        }
    }

    private void cancelFire() {
        am.cancel(firePi());
    }

    private Notification.Builder builder(String ch) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
    }

    private static String mmss(long ms) {
        long s = Math.max(0, (ms + 999) / 1000);
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    // Обратный отсчёт: системный хронометр сам тикает в уведомлении и на локскрине
    private Notification buildRunning() {
        return builder(CH_RUN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Таймер")
                .setContentText("установлен на " + mmss(durationMs))
                .setWhen(endWall)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_STOPWATCH)
                .setContentIntent(openPi())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Стоп", stopPi()).build())
                .build();
    }

    private Notification buildFinished() {
        return builder(CH_FIN)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Время вышло")
                .setContentText("Таймер был установлен на " + mmss(durationMs))
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(openPi())
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat), "Стоп", stopPi()).build())
                .build();
    }
}
