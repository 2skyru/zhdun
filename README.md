# ЖДУН — таймер на Android

Минималистичный таймер обратного отсчёта: **один свайп — и время установлено**, шаг 15 секунд,
автостарт через 3 секунды, звуковой сигнал и гарантированное срабатывание в фоне.
Java, без AndroidX и Kotlin, APK ~29 КБ.

## Как пользоваться

- **Свайп вверх/вниз** — установить время: вся высота экрана = 15 минут, прилипание к сетке 15 с,
  шкала-линейка едет за пальцем с лёгкой вибрацией и тихим кликом на каждой ступени.
- Отпустили — через 3 секунды таймер стартует сам (отсчёт 3 → 2 → 1 на экране, любое касание отменяет).
- **Тап** — запустить сразу, остановить и сбросить, либо выключить сигнал.
- **Свайп во время хода** — отменить и сразу выбрать новое время.
- **Ярлыки на иконке** (долгое нажатие) — 5 / 10 / 15 / 30 минут: стартуют сразу.
- **Уведомление** — обратный отсчёт виден в шторке и на экране блокировки, кнопка «Стоп» прямо там.
- По окончании — звук будильника и вибрация; уведомление меняется на «Время вышло».

## Что под капотом

- `TimerView` (на `View`, Canvas): цифры MM:SS, полоса прогресса, подпись «установлен на MM:SS»,
  интерактивная линейка, подсказки по состояниям. Состояния: IDLE → ARMED (3 с) → RUNNING → FINISHED.
- `Sound`: сигналы синтезируются в PCM и играются через `AudioTrack` (без единого аудиоресурса) —
  тик на ступени (`USAGE_ASSISTANCE_SONIFICATION`) и будильник 1000 Гц (`USAGE_ALARM`).
- `TimerService`: foreground-сервис с уведомлением-хронометром (`setUsesChronometer` +
  `setChronometerCountDown`, `VISIBILITY_PUBLIC`) — держит процесс живым и показывает остаток
  в шторке и на локскрине.
- `AlarmManager.setAlarmClock` + `AlarmReceiver`: точный будильник, будит устройство даже в Doze;
  если процесс убит — поднимает сервис заново. Разрешения: `USE_EXACT_ALARM`, `SCHEDULE_EXACT_ALARM`.
- Иконка — адаптивная векторная (градиентный фон + голубое кольцо, риски, стрелки 10:10).
- `minSdk 26`, `targetSdk 36`, `android.builtInKotlin=false` (иначе AGP тянет kotlin-stdlib).

## Сборка

Нужны JDK 21, Android SDK (platform 36, build-tools 37) и Gradle 9.7 (можно без Android Studio;
путь к SDK — в `local.properties`).

```bash
export JAVA_HOME=/path/to/jdk-21
gradle assembleRelease
apksigner sign --ks ~/.android/debug.keystore --ks-key-alias androiddebugkey \
  --out app/build/outputs/apk/release/app-release-signed.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk
adb install -r app/build/outputs/apk/release/app-release-signed.apk
```

Собранный APK: [Releases → v1.0.0](https://github.com/2skyru/zhdun/releases/tag/v1.0.0) или
[zhdun-30kb.apk](zhdun-30kb.apk) (29.0 КБ).

Лицензия: [MIT](LICENSE).

Запуск предустановки из adb:

```bash
adb shell am start -a ru.test.timer.PRESET -d timer://300 -n ru.test.timer/.MainActivity
```
