# Rug Burn для Android (неофициальный порт)

Порт https://github.com/hold-my-keyboard/rug-burn (коммит 0081d01) под arm64, Android 12+.
Rug Burn © 2026 Mannsion/HMKGames, PolyForm Noncommercial 1.0.0: только некоммерческое использование.
Required Notice: Copyright 2026 Mannsion/HMKGames (https://github.com/mannsion)

**Статус: APK ещё ни разу не собирался и не запускался.**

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
* Свободное место справа поворачивает прицел; кнопка «ОГОНЬ» тоже, если её тянуть.
* Палец с «ГАЗ» вверх: буст.
* Ручник + руль на Mecanum/Hover: движение боком.
* В меню палец работает как мышь, два пальца прокручивают, ⌨ вводит текст.
* Bluetooth/USB-геймпад: раскладка как в игре (RT/LT газ и тормоз, RB огонь, LB предмет, A буст, X ручник).
