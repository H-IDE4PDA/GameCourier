# GameCourier

**[Русский](#русский) · [English](#english)**

[![Latest release](https://img.shields.io/github/v/release/H-IDE4PDA/GameCourier?label=release)](https://github.com/H-IDE4PDA/GameCourier/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/H-IDE4PDA/GameCourier/total)](https://github.com/H-IDE4PDA/GameCourier/releases)
[![4PDA](https://img.shields.io/badge/4PDA-topic-blue)](https://4pda.to/forum/index.php?showtopic=1130672)

Download your Steam and Epic Games games to an Android phone — over Wi-Fi in a café, at work or on mobile
data — and move them to a PC that has no internet. Updates for games already on the PC download as changes only.

**[⬇ Download the latest APK](https://github.com/H-IDE4PDA/GameCourier/releases/latest)** · Android 11+ ·
package `com.h_ide4pda.gamecourier` · GPL-3.0 · made for the 4PDA forum by H_IDE

![GameCourier](docs/screenshots/real/collage_en.jpg)

<sub>Real screenshots: vivo X300, Android 16 ([all of them](docs/screenshots/real)). The app follows the
phone's language; mockups of the screens in [Українська](docs/screenshots/uk-collage.png) and
[Polski](docs/screenshots/pl-collage.png) are drawn from the app's layout and texts with demo games
(`tools/mockups/make_mockups.py`).</sub>

---

## Русский

**[⬇ Скачать последнюю версию](https://github.com/H-IDE4PDA/GameCourier/releases/latest)** ·
[тема на 4PDA](https://4pda.to/forum/index.php?showtopic=1130672) · [сайт](https://h-ide4pda.github.io/GameCourier/ru/)

Приложение скачивает ваши игры из Steam и Epic Games на телефон, чтобы потом перенести их на компьютер без
интернета. Подходит, если нужно скачать игру Steam на телефон там, где есть Wi-Fi или мобильный интернет,
перенести её на ПК без интернета или обновить игру на компьютере, к которому интернет не подключён.
Автор — [H_IDE](https://4pda.to/forum/index.php?showuser=4077878), сделано для форума 4PDA.

![GameCourier](docs/screenshots/real/collage.jpg)

<sub>Настоящие скриншоты: vivo X300, Android 16. Все — в [docs/screenshots/real](docs/screenshots/real).</sub>

Чтобы получать новые версии автоматически, добавьте ссылку на этот репозиторий в
[Obtainium](https://github.com/ImranR98/Obtainium).

Язык приложения выбирается по языку телефона: русский, украинский, польский, для остальных — английский.

### Что умеет

- **Steam:** вход по логину и паролю со Steam Guard, библиотека аккаунта, выбор языка и DLC, загрузка с
  официальных серверов Steam. Каждый кусок файла и каждый файл целиком проверяются по контрольным суммам
  из манифеста.
- **Готовая папка SteamLibrary:** игра ложится в `Download/SteamLibrary/steamapps` вместе с
  `appmanifest_<appid>.acf`. После копирования на ПК Steam видит игру установленной.
- **Обновления для игр на ПК:** скопируйте с компьютера `appmanifest_<appid>.acf` в `Download/SteamUpdates`.
  Приложение скачает только изменившиеся части файлов в папку с названием игры, а на ПК их установит
  `Установить обновление.bat`. Компьютеру интернет не нужен, каждый собранный файл проверяется, при любой
  ошибке файлы игры не меняются.
- **Игры на компьютере:** по тем же `appmanifest` видно, какие DLC с аккаунта на ПК нет. Их можно скачать
  отдельно, без игры, или вместе с обновлением: установщик включит их в Steam.
- **Мастерская Steam:** на экране игры кнопка «Мастерская…» — предметы этой игры из ваших подписок, с пометкой,
  что уже есть на ПК. Отмеченные скачиваются в отдельную папку, а `Установить предметы мастерской.bat` кладёт их в
  мастерскую игры на ПК и проверяет каждый файл.
- **Epic Games Store (экспериментально):** вход через официальную страницу Epic, загрузка игр в
  `Download/EpicGames`. Скопируйте папку игры на ПК и запустите в ней `Добавить в Epic Games Launcher.bat`:
  он пропишет игру в лаунчер как установленную (подходит и новый лаунчер 2026 года, и старый). Запасной способ: начать
  установку в лаунчере, отменить на 2–3%, заменить файлы скачанными и снова запустить установку в ту же папку.
- **Очередь:** одна активная загрузка и до 10 в ожидании. Пауза, отмена, порядок; после обрыва загрузка
  продолжается с того же места.
- **Сеть:** только Wi-Fi, любая или только мобильная. При смене сети загрузка встаёт на паузу и продолжается сама.
- **Условия:** качать только на зарядке, пауза при низком заряде, пауза при перегреве.
- **Тёмный экран:** экран не гаснет, но почти не светится — Wi-Fi не уходит в энергосбережение, скорость не падает.
- **Счётчик трафика** по Wi-Fi и мобильной сети.

### Безопасность и данные

- Приложение соединяется только с серверами Steam (Valve) и Epic Games. Своих серверов, рекламы, аналитики
  и сбора статистики нет.
- Пароль Steam уходит только на сервер Steam: перед отправкой он шифруется ключом Steam
  (`Authentication.GetPasswordRSAPublicKey`) и передаётся по защищённому соединению (WSS). Приложение
  пароль не сохраняет.
- Вход в Epic идёт на официальной странице Epic в окне приложения. Приложение не читает эту страницу:
  оно берёт только одноразовый код входа со страницы-ответа Epic после входа.
- На телефоне хранятся только ключи входа — в закрытой папке приложения, резервное копирование выключено
  (`allowBackup=false`). «Выйти» удаляет их.
- Журнал работы лежит только в закрытой папке приложения, паролей и ключей входа в нём нет. Отправить его
  можно только вручную, кнопкой «Поделиться логом».

### Ответственность

Приложение бесплатное и предоставляется «как есть», без каких-либо гарантий. Автор не несёт ответственности
за последствия его использования. Каждый пользуется им на свой страх и риск. GameCourier не является
продуктом Valve или Epic Games и не связан с ними.

---

## English

**[⬇ Download the latest APK](https://github.com/H-IDE4PDA/GameCourier/releases/latest)** ·
[4PDA topic](https://4pda.to/forum/index.php?showtopic=1130672) · [website](https://h-ide4pda.github.io/GameCourier/)

The app downloads your Steam and Epic Games games to the phone, so you can move them to a computer without
internet. Useful when you need to download a Steam game on your phone wherever there is Wi-Fi or mobile data,
install it on a PC without internet, or update a game on a computer that has no connection.
Author: [H_IDE](https://4pda.to/forum/index.php?showuser=4077878), made for the 4PDA forum.

To get new versions automatically, add this repository's link to
[Obtainium](https://github.com/ImranR98/Obtainium).

The app follows the phone's language: Russian, Ukrainian, Polish, and English for every other language.

### Features

- **Steam:** sign-in with login, password and Steam Guard, your library, game language and DLC choice,
  downloads from official Steam servers. Every chunk and every whole file is checked against the manifest
  checksums.
- **Ready SteamLibrary folder:** the game lands in `Download/SteamLibrary/steamapps` together with
  `appmanifest_<appid>.acf`. Copy it to the PC and Steam sees the game as installed.
- **Updates for games on the PC:** copy `appmanifest_<appid>.acf` from the computer to `Download/SteamUpdates`.
  The app downloads only the changed parts of files into a folder named after the game; on the PC,
  `Install update.bat` installs them. The computer needs no internet, every built file is verified, and on
  any error the game files stay unchanged.
- **Games on the computer:** the same `appmanifest` files show which DLC on your account the PC does not have.
  Download them on their own, without the game, or with an update: the installer switches them on in Steam.
- **Steam Workshop:** "Workshop…" on a game's screen lists the game's items from your subscriptions and marks what
  the PC already has. Ticked items download into their own folder; `Install Workshop items.bat` puts them into the
  game's Workshop folder on the PC and checks every file.
- **Epic Games Store (experimental):** sign-in on the official Epic page, game downloads into
  `Download/EpicGames`. Copy the game folder to the PC and run `Add to Epic Games Launcher.bat` in it: it adds
  the game to the launcher as installed (both the new 2026 launcher and the old one). The backup way: start the
  installation in the launcher, cancel at 2–3%, replace the files with the downloaded ones and start the
  installation into the same folder again.
- **Queue:** one active download and up to 10 waiting. Pause, cancel, reorder; an interrupted download
  continues where it stopped.
- **Network:** Wi-Fi only, any, or mobile only. When the network changes, the download pauses and resumes by itself.
- **Conditions:** download only while charging, pause on low battery, pause when overheating.
- **Dark screen:** the screen stays on but almost dark, so Wi-Fi does not drop into power saving and speed stays up.
- **Traffic counter** for Wi-Fi and mobile data.

### Security and data

- The app connects only to Steam (Valve) and Epic Games servers. No own servers, ads, analytics or statistics.
- The Steam password goes only to the Steam server, encrypted with Steam's key
  (`Authentication.GetPasswordRSAPublicKey`) over a secure connection (WSS). The app does not store it.
- Epic sign-in happens on the official Epic page inside the app. The app does not read that page; it only
  takes the one-time sign-in code from Epic's response page.
- Only sign-in keys are stored on the phone, in the app's private folder, with backups off
  (`allowBackup=false`). "Sign out" deletes them.
- The work log stays in the app's private folder and contains no passwords or keys. Only you can send it,
  with the "Share log" button.

### Liability

The app is free and provided "as is", without any warranty. The author is not responsible for the
consequences of its use; everyone uses it at their own risk. GameCourier is not a product of Valve or
Epic Games and is not affiliated with them.

---

## Build

No Gradle: `build.sh` (Linux) does everything.

1. `tools/gen_strings.py` compiles `i18n/strings.txt` (all texts in four languages) into `core/S.java` and the
   string table of the Windows installer.
2. `patchtool/gen_patchtool.py` embeds the update installer (`patchtool/apply.cs`, `install.bat`) into `PatchTool.java`.
3. `javac` compiles `src/` against `android.jar` (API 33+); `lmf/` is a `LambdaMetafactory` stub for lambdas.
4. D8 turns the classes into `classes.dex`; `tools/make_manifest.py` writes the binary manifest,
   `tools/make_icon.py` draws the icon, `tools/make_arsc.py` writes `resources.arsc`.
5. `tools/zipalign.py` aligns the unsigned APK; `uber-apk-signer` signs a debug build.

```
SDK=/path/with/android.jar+uber-apk-signer.jar D8JAR=/path/to/r8-or-jadx-all.jar ./build.sh
# release signing:
GAMECOURIER_KS=/path/release.jks GAMECOURIER_KS_PASS=... ./build.sh
```

`build/GameCourier-unsigned-aligned.apk` can be signed with your own key using `apksigner`
(`APKSIGNER=/path/to/apksigner GAMECOURIER_KS=... GAMECOURIER_KS_ALIAS=... GAMECOURIER_KS_PASS=... ./build.sh`).

Releases are built and signed by GitHub Actions (`.github/workflows/release.yml`) with the release key kept in
the repository secrets: push a tag `v<versionName>` or run the workflow by hand, and the signed APK appears in
Releases with its SHA-256 and signing certificate.
If `mcs` (Mono) is installed, the script also checks that the installer compiles as C# 5, the way the
compiler built into Windows (.NET Framework 4) builds it.

Translations: edit `i18n/strings.txt`. Every key has `en`, `ru`, `uk`, `pl`; the generator checks that format
specifiers match across languages.

## Tests

Tests in `test/` run on a plain JVM against fake Steam and Epic servers in `fake/` (Python, needs
`websockets`, `zstandard`, `cryptography`, `protobuf`). `PatchTest` compiles the installer with `mcs`
and runs it with `mono`. `ChunkTests`/`ManifestTests` use the test files of SteamKit2. See `test/run_all.sh`.

## License

GPL-3.0 (`LICENSE`): the app contains code ported from Legendary, which is GPL-3.0.
Third-party code and reference projects are listed in `THIRD_PARTY_NOTICES.txt`.

© 2026 H_IDE
