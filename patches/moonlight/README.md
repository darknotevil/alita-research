# Moonlight Android · задержка MediaCodec

[Патч](0001-livelatency-overlay.patch) для [Moonlight Android c1836b55](https://github.com/moonlight-stream/moonlight-android/tree/c1836b55fabedc68242b3082858ac9ce69cf4176) добавляет передачу показателей в [TV Diagnostics](../../apps/overlay/README.md) и logcat с тегом MoonLatency. Распространяется на условиях [GPLv3](https://github.com/moonlight-stream/moonlight-android/blob/c1836b55fabedc68242b3082858ac9ce69cf4176/LICENSE.txt). Включена только телеметрия, без управления игровым сеансом.

## Сборка

В чистой копии Moonlight на указанной ревизии с настроенным Android SDK и NDK задайте ALITA как абсолютный путь к корню этого репозитория.

```sh
git submodule update --init --recursive
git apply --check "$ALITA/patches/moonlight/0001-livelatency-overlay.patch"
git apply "$ALITA/patches/moonlight/0001-livelatency-overlay.patch"
./gradlew :app:assembleNonRootDebug -Pandroid.injected.build.abi=armeabi-v7a
```

Сборка предназначена для ARMv7. Выберите минимальную задержку в настройках кадров Moonlight Debug. Нужен Android API 23 или выше. При активном потоке и работающем Overlay 0.1.11 появятся показатели ML. Для проверки без Overlay используйте `adb logcat -s MoonLatency:I`. После восстановления декодера при отсутствии данных переподключитесь к сеансу.

## Значения

Этапы одного кадра сопоставляются по PTS. Примерно раз в секунду отправляются медианы в микросекундах и число совпадений n.

| Поле | Интервал |
|---|---|
| dec | Подача в MediaCodec → получение выходного буфера |
| hand | Получение буфера → запрос вывода |
| post | Запрос вывода → отметка рендера Android |
| ready | Получение буфера → отметка рендера |
| total | Подача в MediaCodec → отметка рендера |
| p95 | 95-й процентиль total |

В расчёт входят совпавшие кадры с упорядоченными метками. Отброшенные кадры исключены. [Сравнение кодеков](../../docs/moonlight.md) выполнено с расширенной экспериментальной сборкой. Этот патч даёт текущие показания HUD.
