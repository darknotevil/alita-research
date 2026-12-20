# Штатное обновление alita с USB

**Файл параметров включает `--wipe_data`. При установке он запрашивает сброс пользовательских данных.** Перед обновлением сохраните нужные данные. Автор исходного сообщения сообщил об успешном переходе с 6589 на 6718. Вариант пакета в сообщении не указан. Откат и установка на других версиях этим способом в проекте не проверялись.

### Файлы для флешки

| Имя в корне FAT32 | Откуда взять |
|---|---|
| `xiaomi_update-alita` | [Скачать оригинальный файл параметров](https://raw.githubusercontent.com/darknotevil/alita-research/main/tools/ota_updater/xiaomi_update-alita) из форумного вложения `unpack_me.zip`. Сохраните без расширения. |
| `update-alita.zip` | Полный ZIP Xiaomi для вашей платы и варианта прошивки. Для 6718 доступны [user](https://ota-mitv.cdn.pandora.xiaomi.com/translator/full/package-alita-6718-user.zip) и [userdebug](https://ota-mitv.cdn.pandora.xiaomi.com/translator/full/package-alita-6718-userdebug.zip). |

### Порядок обновления из исходного сообщения

1. Скопируйте оба файла в корень FAT32-флешки. Переименуйте ZIP прошивки в `update-alita.zip`, сохранив его упакованным.
2. Вставьте флешку в верхний USB-порт телевизора.
3. Войдите в штатный recovery, удерживая **OK + Назад** на пульте при включении, либо выполните `adb reboot recovery` с уже подключённого компьютера.
4. Ход установки отображается на экране телевизора.

[Файл параметров в Git](xiaomi_update-alita) извлечён из вложения без редактирования. Размер 53 байта, SHA-256 `34fc706c1787037fa16fc0966e59569336fb9e974187167824a4ee2263de7be3`.

### Инструменты каталога

- [download.sh](download.sh) скачивает полный OTA по номеру сборки и типу. Например, `bash download.sh 6718 user` сохраняет ZIP в `~/Downloads/ota/`.
- [board_check.py](board_check.py) ищет идентификатор платы в конфигурации пакета; [metadata.py](metadata.py) читает метаданные.
- [pull_entry.py](pull_entry.py) извлекает отдельный файл из удалённого ZIP, [sweep.py](sweep.py) проверяет наличие сборок на CDN.
