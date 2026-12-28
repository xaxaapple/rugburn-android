# Rug Burn для Android (неофициальный порт)

Порт https://github.com/hold-my-keyboard/rug-burn (коммит 0081d01) под arm64, Android 12+.
Rug Burn © 2026 Mannsion/HMKGames, PolyForm Noncommercial 1.0.0: только некоммерческое использование.
Required Notice: Copyright 2026 Mannsion/HMKGames (https://github.com/mannsion)

**Статус:** прошлые сборки доходили на S25 до геймплея. Русский перевод, новые кнопки и перенос HUD
проверены только на компьютере, на телефоне ещё не запускались.

## Язык

Если язык телефона русский, игра, лаунчер и сообщения на русском, иначе на английском.
Словарь игры: `port/ru.txt` (`английский~русский`).

## Сборка (Termux)

```bash
pkg update && pkg install -y git gh unzip
termux-setup-storage
unzip ~/storage/downloads/rugburn-android.zip -d ~ && cd ~/rugburn-android
gh auth login -s workflow
git init -b main && git add -A && git commit -m port
gh repo create rugburn-android --private --source=. --push
gh run watch
gh run download -n rugburn-apk -D ~/storage/downloads
```

Если git просит имя и почту: `git config --global user.name ...` и `user.email ...`.
Если сборка упала: `gh run view --log-failed`.

Чтобы обновления ставились поверх, добавьте секреты репозитория `KEYSTORE_BASE64` (ключ PKCS12, alias `rugburn`)
и `SIGN_PASSWORD`. Без них каждый APK подписан новым одноразовым ключом.

## Turnip

Скачайте ZIP для AdrenoTools с A8xx из https://github.com/The412Banner/Banners-Turnip/releases
(не Wayland и не Linux), в лаунчере: «Импортировать Turnip» → «Проверить драйвер».
Для лучей нужны строки `ray query: есть` и `acceleration structure: есть`.

## Управление

* Левая половина: руль (плавающий стик). Правая: педали и кнопки.
* Значки: высокая педаль — газ, широкая — тормоз, прицел — огонь, молния — буст, (P) — ручник, звезда — умение,
  коробка — предмет, зеркало — взгляд назад, стрелка по кругу — перевернуться, фара — свет, кубок — счёт.
* Свободное место справа поворачивает прицел; кнопка огня тоже, если её тянуть.
* Провести пальцем от педали газа вверх: буст.
* Ручник + руль на Mecanum/Hover: движение боком.
* В меню палец работает как мышь, два пальца прокручивают, ⌨ вводит текст.
* Bluetooth/USB-геймпад: раскладка как в игре (RT/LT газ и тормоз, RB огонь, LB предмет, A буст, X ручник).

## DualSense: адаптивные триггеры и HD-вибрация (по желанию, нужен root)

1. Получите временный root (DFRoot + KernelSU) и подключите DualSense по Bluetooth.
2. В лаунчере: вкладка DUALSENSE → включить → «Проверить геймпад». В KernelSU разрешите Rug Burn root.
3. После перезагрузки телефона root пропадает, геймпад тогда работает как обычный.

Root получает только маленькая программа `libdshelper.so` (`app/src/main/cpp/dshelper.cpp`): она пишет в `/dev/hidraw*`
контроллера и завершается вместе с игрой. На настоящем геймпаде ещё не проверялась.

Форматы команд: [SAxense](https://github.com/egormanga/SAxense), [dualsensectl](https://github.com/nowrep/dualsensectl).

## Если мало FPS

Слева вверху есть счётчик. Меняйте по одному пункту в лаунчере и сравнивайте на одной и той же сцене:

0. Свежий Turnip (A8xx или Banners-AIO) из релизов Banners-Turnip.
1. Turnip → «Без обходов». Самый быстрый режим, на части драйверов может падать.
2. Turnip → «Только sysmem», затем «sysmem + nolrz».
3. «Системный драйвер Qualcomm» вместе с «Без лучей».

Раз в 10 секунд игра пишет в лог строку `perf:` с FPS и временем самых дорогих проходов.

Графика, выбранная в меню самой игры, сохраняется между запусками только при пункте «Как настроено в самой игре».
