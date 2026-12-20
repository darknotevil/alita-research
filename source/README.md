# Исходные репозитории

Подключайте нужное дерево из корня проекта через `git submodule update --init source/ИМЯ`. Полные адреса записаны в [конфигурации](../.gitmodules), ревизии — в Git. Команда `git submodule status --cached` показывает их без загрузки исходников.

| Направление | Подмодули |
|---|---|
| Нейросетевое масштабирование | framelab — модели sr8 и sr16, реализация NNAPI и эталон CPU |
| Оверлей | libGPUCounters нужен для сборки. android-fps-overlay — исходный проект. DebugOverlay-Android, FPS-Meter-Android, FrameX-Android и PerfOverlay — примеры |
| Приложения | Player, JustPlayer, LeanKeyboardF, jed_tv |
| Обработка байткода | vdexExtractor, compact_dex_converter |
| Android TV и Treble | aosp_atv_android11, aosp11_*, phh_v313_* |
| TWRP для телевизоров | [xiaomi_alita_twrp](https://github.com/Nirvana-EVO/android_device_xiaomi_alita/tree/c361cb62f93b9afca1009e96a6ad5fe1a33631f1) — база для [адаптации 6589](../patches/twrp/README.md), tcl_m7642_twrp — дерево TCL для сравнения |
| Ядра и SDK | mitv_*, jocky_*, mt9221, mt9653, amazon_*, firetv_*, tcl_*, oneplus_*, mstar_sdk_mirror, utopia_src, kernel_mstar_4_9_attempt |
| Сравнение платформ | oceanus_tv_middleware, oppo_tv_m7642_root, mt76_reference, tflite_neuron_delegate |

Для AerialViews и SmartTube используйте [подмодули верхнего уровня](../README.md). Справочные деревья других устройств используются для сравнения. Они могут содержать бинарные компоненты и иметь собственные условия распространения.
