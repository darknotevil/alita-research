# Инструменты

| Каталог | Назначение и ограничения |
|---|---|
| [pqctl](pqctl/README.md) | Управление MtkTvConfig, factory API и захват кадра. Для сборки нужны JDK, d8 и android.jar API 28. Для push задайте ANDROID_SERIAL |
| [display_afr](display_afr/) | Политика SWFRC, обработка boot hook и анализ cadence. Проверка на компьютере — `python3 -m unittest discover tools/display_afr` из корня. Для тестов с локальными измерениями задайте CADENCE_FIXTURES |
| [display_modes](display_modes/) и [display_modes_sf](display_modes_sf/) | Сборка и проверка изменений HWC и SurfaceFlinger. Укажите собственную библиотеку через `--input`. Нужны ARM GNU binutils, pyelftools, capstone, unicorn |
| [display_modes_validation](display_modes_validation/) | Тестовый APK для чтения отчёта Android Display, `bash build_probe.sh` |
| [display_modes_delivery](display_modes_delivery/) | Подготовка пакета из манифестов. Установка и активация зависят от версии прошивки и требуют отдельной проверки восстановления |
| [av1lab](av1lab/) | Создание тестовых роликов, разбор AV1, сравнение CRC. Для crccheck нужен внешний codectest.dex на устройстве |
| [smarttube_av1guard](smarttube_av1guard/README.md) | Отдельный прототип для APK 32.70. `python3 tools/smarttube_av1guard/tests/run.py` запускает тесты Java |
| [native_av1guard](native_av1guard/) | Эксперимент для конкретной версии OMX. Требует исходный ELF, Zig, keystone-engine, pyelftools и capstone. [Анализатор ARM](av1_driver_research/arm_inspect.py) |
| [ota_updater](ota_updater/) | Поиск пакетов на CDN, метаданные, чтение отдельных записей ZIP, проверка платы. Доступные аргументы перечислены в `python3 sweep.py --help` |

**Операции с ТВ.** Сценарии deploy, activate и push могут изменить состояние устройства. Перед применением проверяйте модель, хеши, резервную копию и возможность восстановления. Для AFR требуются актуальный boot.sh, проверка штатной таблицы XC и свежие измерения DEFAULT/force0, MEMC 0/0. Локальный стенд сбора baseline не входит в поставку. Сценарий prepare проверяет входные данные. Параметр ANDROID_SERIAL выбирает цель для deploy.py в display_afr. Не запускайте Python с `-O`, он отключает проверки assert.
