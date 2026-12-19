package ru.test.timer;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

public class MainActivity extends Activity {

    private TimerView view;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        view = new TimerView(this);
        setContentView(view);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    // Ярлыки: ru.test.timer.PRESET + timer://<секунды>
    private void handleIntent(Intent it) {
        if (it == null || it.getData() == null) return;
        if (!"ru.test.timer.PRESET".equals(it.getAction())) return;
        try {
            view.preset(Long.parseLong(it.getData().getHost()));
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        view.resumeAll(); // таймер продолжает идти в фоне (см. pauseAll)
    }
}

class TimerView extends View {

    private static final String TAG = "timer";

    private static final int IDLE = 0, ARMED = 1, RUNNING = 2, FINISHED = 3;
    private static final long STEP_MS = 15_000L;            // шаг установки — 15 секунд
    private static final long MAX_MS = 60L * 60 * 1000;     // максимум (ярлыки/клипы)
    private static final long SWIPE_MS = 15L * 60 * 1000;   // вся высота экрана = 15 минут
    private static final long ARM_DELAY = 3000L;            // автостарт через 3 с бездействия
    private static final int ACCENT = Color.rgb(80, 200, 255);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tri = new Path();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Vibrator vibrator;
    private final Sound sound;
    private final float slop;
    private final float density;

    private int state = IDLE;
    private long durationMs = 60_000;
    private long remainMs = 60_000;
    private long endAt;
    private long finishedAt;
    private long armAt;

    private float downY;
    private boolean dragging;
    private boolean changed;
    private long baseMs;
    private long dragRaw; // плавное (не округлённое) положение шкалы во время свайпа
    private int stepOffset;
    private long bumpAt = -10_000;
    private long hapticAt = -10_000;
    private long runStartedAt;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (state == RUNNING && now >= endAt) finish();
            else if (state == ARMED && now >= armAt) start(now);
            invalidate();
            if (state == RUNNING || state == ARMED || state == FINISHED) handler.postDelayed(this, 50);
        }
    };

    TimerView(Context ctx) {
        super(ctx);
        setKeepScreenOn(true);
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        density = getResources().getDisplayMetrics().density;
        vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        sound = new Sound();
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        paint.setTextAlign(Paint.Align.CENTER);
    }

    void resumeAll() {
        // таймер могли остановить из уведомления, пока приложение было свёрнуто
        if (!TimerService.isAlive()
                && (state == FINISHED || (state == RUNNING && SystemClock.elapsedRealtime() - runStartedAt > 500))) {
            remainMs = durationMs;
            setState(IDLE);
        }
        if (state == RUNNING || state == ARMED || state == FINISHED) {
            handler.removeCallbacks(tick);
            handler.post(tick);
        }
        invalidate();
    }

    private void setState(int s) {
        if (state != s) {
            state = s;
            Log.d(TAG, "state=" + s + " duration=" + durationMs + " remain=" + remainMs);
        }
    }

    private void start(long now) {
        endAt = now + remainMs;
        runStartedAt = now;
        setState(RUNNING);
        handler.removeCallbacks(tick);
        handler.post(tick);
        TimerService.start(getContext(), durationMs, remainMs); // отсчёт в уведомлении + будильник
    }

    // Предустановка из ярлыка: задать время и сразу запустить
    void preset(long sec) {
        long d = Math.max(STEP_MS, Math.min(MAX_MS, Math.round(sec / 15.0) * STEP_MS));
        durationMs = d;
        remainMs = d;
        bumpAt = SystemClock.elapsedRealtime();
        Log.d(TAG, "preset " + sec + "s");
        start(SystemClock.elapsedRealtime());
        invalidate();
    }

    private void finish() {
        setState(FINISHED);
        remainMs = 0;
        finishedAt = SystemClock.elapsedRealtime();
        Log.d(TAG, "finished"); // звук, вибрацию и уведомление «Время вышло» делает сервис
    }

    private void haptic() {
        long now = SystemClock.elapsedRealtime();
        if (now - hapticAt < 35 || vibrator == null) return;
        hapticAt = now;
        sound.tick();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(8, 120));
        } else {
            vibrator.vibrate(8);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                dragging = false;
                changed = false;
                stepOffset = 0;
                baseMs = durationMs;
                dragRaw = durationMs;
                if (state == ARMED) setState(IDLE); // касание отменяет автостарт
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dy = downY - e.getY(); // вверх — больше времени
                if (!dragging && Math.abs(dy) > slop) {
                    dragging = true;
                    if (state == RUNNING || state == FINISHED) {
                        TimerService.stop(getContext()); // свайп на ходу — новое время
                        setState(IDLE);
                    }
                }
                if (dragging) {
                    long msPerPx = SWIPE_MS / Math.max(1, getHeight());
                    long raw = baseMs + Math.round(dy * (double) msPerPx);
                    raw = Math.max(STEP_MS, Math.min(MAX_MS, raw));
                    dragRaw = raw; // шкала едет плавно, 1:1 с пальцем
                    // прилипание с гистерезисом: шаг вперёд — после ухода на 3/4 шага (≈39 px),
                    // назад — только спустя 1/4 шага от середины (≈13 px)
                    double c = (raw - baseMs) / (double) STEP_MS;
                    while (c > stepOffset + 0.75) stepOffset++;
                    while (c < stepOffset - 0.75) stepOffset--;
                    long d = baseMs + stepOffset * STEP_MS;
                    d = Math.max(STEP_MS, Math.min(MAX_MS, d));
                    if (d != durationMs) {
                        durationMs = d;
                        remainMs = d;
                        changed = true;
                        if (state != IDLE) setState(IDLE);
                        bumpAt = SystemClock.elapsedRealtime();
                        haptic();
                    }
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                if (dragging) {
                    dragging = false;
                    if (changed) {
                        armAt = SystemClock.elapsedRealtime() + ARM_DELAY;
                        setState(ARMED);
                        handler.removeCallbacks(tick);
                        handler.post(tick);
                    }
                } else {
                    onTap();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void onTap() {
        long now = SystemClock.elapsedRealtime();
        switch (state) {
            case IDLE:
                start(now);
                break;
            case RUNNING:
                TimerService.stop(getContext());
                remainMs = durationMs; // паузы нет: тап — стоп и сброс
                setState(IDLE);
                break;
            case FINISHED:
                TimerService.stop(getContext());
                remainMs = durationMs;
                setState(IDLE);
                break;
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        long now = SystemClock.elapsedRealtime();

        boolean flash = state == FINISHED && ((now - finishedAt) / 400) % 2 == 1;
        c.drawColor(flash ? Color.rgb(220, 30, 30) : Color.BLACK);

        long ms = state == RUNNING ? Math.max(0, endAt - now)
                : state == FINISHED ? 0 : remainMs;
        String text = mmss(ms); // вверх: на старте видно полное время

        // полоса прогресса: тёмный трек во всю ширину + яркое заполнение
        // (при работе — остаток, при установке — выбранное время на шкале 0…60 мин)
        float barH = 12f * density;
        paint.setColor(Color.rgb(45, 45, 52));
        c.drawRect(0, 0, w, barH, paint);
        float frac;
        if (state == RUNNING) frac = durationMs > 0 ? (float) ms / durationMs : 0;
        else frac = (float) durationMs / MAX_MS;
        paint.setColor(flash ? Color.WHITE : ACCENT);
        c.drawRect(0, 0, w * frac, barH, paint);

        // во время свайпа — линейка справа, цифры сдвигаются в оставшуюся ширину
        float rulerW = dragging ? 48f * density : 0f;
        float uw = w - rulerW;
        if (dragging) drawRuler(c, w, h);

        // «толчок» цифр при смене шага
        float bump = 1f;
        long bt = now - bumpAt;
        if (bt >= 0 && bt < 350) bump = 1f + 0.08f * (float) Math.exp(-bt / 70.0);

        paint.setColor(state == RUNNING ? Color.WHITE
                : state == FINISHED ? (flash ? Color.WHITE : Color.rgb(255, 120, 120))
                : ACCENT);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));

        float size = Math.min(h * 0.34f, uw * 0.45f) * bump;
        paint.setTextSize(size);
        float tw = paint.measureText("00:00");
        if (tw > uw * 0.92f) paint.setTextSize(size * (uw * 0.92f / tw));
        Paint.FontMetrics fm = paint.getFontMetrics();
        float cy = h / 2f - (fm.ascent + fm.descent) / 2f;
        c.drawText(text, uw / 2f, cy, paint);

        // под цифрами — на какое время установлен таймер
        paint.setColor(Color.rgb(150, 150, 150));
        paint.setTextSize(17f * density);
        c.drawText("установлен на " + mmss(durationMs), uw / 2f, cy + 62f * density, paint);

        // строка статуса (автостарт / шаг) — ещё ниже, акцентом
        String sub = null;
        if (state == ARMED) sub = "автостарт через " + Math.max(1, (armAt - now + 999) / 1000) + " с";
        else if (dragging) sub = "шаг 15 с";
        if (sub != null) {
            paint.setColor(ACCENT);
            paint.setTextSize(Math.min(22f * density, h * 0.06f));
            c.drawText(sub, uw / 2f, cy + 98f * density, paint);
        }

        // подсказка внизу
        String hint;
        switch (state) {
            case ARMED: hint = "тап — старт сразу · свайп — изменить"; break;
            case RUNNING: hint = "тап — стоп · свайп — новое время"; break;
            case FINISHED: hint = "тап — сброс"; break;
            default: hint = dragging ? "отпустите — старт через 3 с"
                    : "свайп ↕ — время (шаг 15 с) · тап — старт";
        }
        paint.setColor(Color.rgb(130, 130, 130));
        paint.setTextSize(13f * density);
        c.drawText(hint, uw / 2f, h - 28f * density, paint);

        if (now - bumpAt < 420) postInvalidateDelayed(16); // доиграть «толчок»
    }

    private static String mmss(long ms) {
        long s = (ms + 999) / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    // Вертикальная линейка, движется 1:1 с пальцем: одна ступень = 15 с = stepPx,
    // каждая минута — длинная метка с подписью, текущая ступень — цветная с указателем.
    private void drawRuler(Canvas c, int w, int h) {
        final float pxPerMs = (float) h / SWIPE_MS;
        final float stepPx = pxPerMs * STEP_MS;
        final long cur = durationMs / STEP_MS;      // прилипшая ступень
        final float posMs = dragRaw;                // плавное положение шкалы
        final long maxStep = MAX_MS / STEP_MS;
        final float right = w - 5f * density;
        final float textX = right - 22f * density;
        final float cy = h / 2f;

        long first = Math.max(1, (long) Math.floor((posMs - h / 2f / pxPerMs) / STEP_MS) - 1);
        long last = Math.min(maxStep, (long) Math.ceil((posMs + h / 2f / pxPerMs) / STEP_MS) + 1);

        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));

        for (long k = first; k <= last; k++) {
            float y = cy + (float) ((k * STEP_MS - posMs) * pxPerMs);
            float fade = 1f - Math.abs(y - cy) / (h * 0.46f);
            if (fade <= 0) continue;
            boolean major = k % 4 == 0;
            boolean sel = k == cur;
            float len = (sel ? 18f : major ? 13f : 7f) * density;
            paint.setStrokeWidth((sel ? 3f : 1.5f) * density);
            paint.setColor(sel ? ACCENT : Color.WHITE);
            paint.setAlpha(sel ? 255 : (int) (Math.min(1f, fade * 1.7f) * (major ? 190 : 100)));
            c.drawLine(right - len, y, right, y, paint);
            if (major || sel) {
                paint.setTextSize((sel ? 15f : 12f) * density);
                paint.setAlpha(sel ? 255 : (int) (Math.min(1f, fade * 1.7f) * 200));
                long sec = k * STEP_MS / 1000;
                c.drawText(String.format("%d:%02d", sec / 60, sec % 60), textX, y + 4.5f * density, paint);
            }
        }

        // метка центра: куда сейчас указывает палец
        paint.setColor(Color.WHITE);
        paint.setAlpha(90);
        paint.setStrokeWidth(1.5f * density);
        c.drawLine(right - 24f * density, cy, right - 10f * density, cy, paint);

        // указатель едет за прилипшей ступенью и слегка отстаёт от центра — видно натяжение прилипания
        float sy = cy + (float) ((durationMs - posMs) * pxPerMs);
        float lim = stepPx * 1.1f;
        if (sy > cy + lim) sy = cy + lim;
        if (sy < cy - lim) sy = cy - lim;
        tri.reset();
        tri.moveTo(right, sy - 8f * density);
        tri.lineTo(right, sy + 8f * density);
        tri.lineTo(right - 10f * density, sy);
        tri.close();
        paint.setColor(ACCENT);
        paint.setAlpha(255);
        c.drawPath(tri, paint);
    }
}

// Звук синтезируется в PCM — без ресурсов и зависимостей.
class Sound {

    private static final int RATE = 44100;

    private final AudioTrack tickTrack;
    private final short[] tickBuf;
    private final short[] alarmBuf;

    private AudioTrack alarmTrack;
    private volatile boolean alarmOn;
    private Thread alarmThread;

    Sound() {
        tickBuf = click(2200, 6, 0.10f); // тихий щелчок на смене шага 15 с
        tickTrack = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(tickBuf.length * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build();
        tickTrack.write(tickBuf, 0, tickBuf.length);

        // будильник: 4 гудка 1000 Гц по 120 мс, пауза между 120 мс, затем тишина 900 мс
        short[] beep = sine(1000, 120, 0.9f);
        short[] gap = new short[RATE * 120 / 1000];
        short[] rest = new short[RATE * 900 / 1000];
        int n = 4;
        alarmBuf = new short[n * beep.length + (n - 1) * gap.length + rest.length];
        int p = 0;
        for (int k = 0; k < n; k++) {
            System.arraycopy(beep, 0, alarmBuf, p, beep.length);
            p += beep.length;
            if (k < n - 1) {
                System.arraycopy(gap, 0, alarmBuf, p, gap.length);
                p += gap.length;
            }
        }
        System.arraycopy(rest, 0, alarmBuf, p, rest.length);
    }

    // щелчок: короткий тон с быстрым экспоненциальным спадом
    private static short[] click(double freq, int ms, float amp) {
        int len = RATE * ms / 1000;
        short[] b = new short[len];
        for (int i = 0; i < len; i++) {
            double env = Math.exp(-6.0 * i / len);
            if (i < 8) env *= (double) i / 8; // без ступеньки на старте
            b[i] = (short) (Math.sin(2 * Math.PI * freq * i / RATE) * amp * env * 32767.0);
        }
        return b;
    }

    private static short[] sine(double freq, int ms, float amp) {
        int len = RATE * ms / 1000;
        short[] b = new short[len];
        int fade = Math.min(len / 4, RATE * 5 / 1000); // фронт/спад 5 мс против щелчков
        for (int i = 0; i < len; i++) {
            double v = Math.sin(2 * Math.PI * freq * i / RATE) * amp;
            if (i < fade) v *= (double) i / fade;
            if (i >= len - fade) v *= (double) (len - 1 - i) / fade;
            b[i] = (short) (v * 32767.0);
        }
        return b;
    }

    void tick() {
        try {
            tickTrack.stop();
            tickTrack.reloadStaticData();
            tickTrack.play();
        } catch (Exception ignored) {
        }
    }

    void alarmStart() {
        if (alarmOn) return;
        alarmOn = true;
        final AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(8192)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        alarmTrack = t;
        t.play();
        alarmThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (alarmOn) {
                    int off = 0;
                    while (off < alarmBuf.length && alarmOn) {
                        int w = t.write(alarmBuf, off, Math.min(4096, alarmBuf.length - off));
                        if (w <= 0) break;
                        off += w;
                    }
                }
                try {
                    t.stop();
                    t.release();
                } catch (Exception ignored) {
                }
                Log.d("timer", "alarm sound released");
            }
        }, "alarm");
        alarmThread.start();
    }

    void alarmStop() {
        if (!alarmOn) return;
        alarmOn = false;
        AudioTrack t = alarmTrack;
        if (t != null) {
            try {
                t.pause();
                t.flush();
            } catch (Exception ignored) {
            }
        }
    }
}
