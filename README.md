# Alita

Проекты для Xiaomi Mi TV ES Pro 86 (alita, M7642/MT5888, Android 9). Сборка и требования описаны отдельно для каждого проекта. [Результаты экспериментов](RESULTS.md).

**[Технический справочник](docs/README.md)** · [Атлас параметров](docs/atlas.html) · [Ограничения](docs/limitations.md)

English overview — Xiaomi Mi TV ES Pro 86 (alita) tools and hardware research. The [guides in Russian](docs/README.md) cover picture controls, frame pacing, decoding, gaming and firmware compatibility. Measurements apply to firmware 7403 unless specified. Download the [offline parameter finder](docs/atlas.html) and open it locally.

| Проект | Назначение | С чего начать |
|---|---|---|
| [AerialViews](https://github.com/darknotevil/AerialViews) | Заставка MIUI TV, фотографии через видеоплоскость MStar | Подмодуль `apps/aerial`, JDK 21, `./gradlew :app:assembleBetaDebug` |
| [SmartTube](https://github.com/darknotevil/SmartTube) | Выбор потока AV1, восстановление воспроизведения, IPv6 | Подмодуль `apps/smarttube`, включая [SharedModules](https://github.com/darknotevil/SharedModules) |
| [Mi Voice](apps/mi_voice/README.md) | Голосовой ввод с дальних микрофонов и локальное распознавание Vosk | APK и нативный демон собираются отдельно. Нужны заголовки Android 9 и библиотеки устройства |
| [Overlay](apps/overlay/README.md) | Диагностика дисплея, CPU, GPU и памяти | SDK, NDK, CMake и подмодуль libGPUCounters |
| [ADB autostart](apps/adb_autostart/README.md) | Запуск собственного сценария загрузки через Projectivy | `bash build.sh`, изучите ограничения root и права на сценарий |
| [Moonlight](patches/moonlight/README.md) | Вывод задержек MediaCodec в Overlay | Патч для отладочной сборки и [результаты](docs/moonlight.md) |
| [TWRP](patches/twrp/README.md) | Recovery для alita 6589 на базе дерева Nirvana-EVO для 6129 | Исходники, патчи и офлайн-проверка образа |
| [VK Видео](patches/vk_video_atv/README.md) | Исправление H.264 для Alita и отдельные патчи интерфейса | Свой APK 2.115, по умолчанию только SPS/VUI |
| [Инструменты](tools/README.md) | AFR, режимы Android, управление картинкой, AV1, каталог OTA | Выберите задачу по таблице инструментов |

## Получение исходников

Обычный `git clone` получает код родительского репозитория и указатели на версии зависимостей. Из корня выберите нужные подмодули. Весь набор включает крупные деревья ядер и Android.

```sh
git submodule update --init apps/aerial
git submodule update --init --recursive apps/smarttube
git submodule update --init source/libGPUCounters
```

[Каталог внешних проектов](source/README.md) включает также справочные исходники Android, SDK, ядра, средства разбора VDEX и исходные проекты оверлеев. Некоторые требуют полного дерева Android или специального окружения сборки. Каждый проект сохраняет свою лицензию.

## Работа с изменениями

Правки в подмодуле коммитят в его собственную ветку. После публикации этой ветки добавьте в родительский коммит новый указатель командой `git add apps/aerial` или `git add apps/smarttube`. Для вложенных зависимостей начните с самого глубокого репозитория. [Справка Git](https://git-scm.com/book/en/v2/Git-Tools-Submodules).

Проверяйте состав коммита через `git diff --cached --stat` и `python3 check_public.py`. Проверка читает индекс родителя. Отдельно проверяйте содержимое и историю репозиториев, на которые он ссылается. Сохраняйте журналы, ключи подписи, исходные APK, декомпиляции и данные устройств вне Git.

## Локальные сборки

Храните результаты сборки в `build/` соответствующего проекта. В каталогах приложений, инструментов и патчей есть собственные .gitignore. У подмодулей свои правила Git, поэтому проверяйте их отдельно. Для создания архива исходников используйте `git archive HEAD` из корня родительского репозитория. Такой архив исключает локальные сборки и содержимое подмодулей.

Внешние проекты перечислены в [каталоге исходников](source/README.md). Условия лицензирования смотрите в соответствующих репозиториях. Подключение подмодуля само по себе не даёт прав на распространение прошивок, подписанных приложений и сторонних ресурсов.
