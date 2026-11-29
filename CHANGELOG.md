# GameCourier changelog

## 0.7.1 — 2026-11-29
- Depots meant only for Steam Deck are no longer downloaded. Steam on Windows doesn't install them, but
  GameCourier downloaded them along with the regular game files: for EVERSPACE 2 that was about 30 GB extra
  when downloading the game, and in "Update a game on the computer" such a depot showed up as an update.

## 0.7.0 — 2026-11-29
- New name: GameCourier (formerly SteamDL) and a new package, `com.h_ide4pda.gamecourier`. It is a separate
  app: uninstall the old SteamDL and sign in to your accounts again.
- Four languages, picked from the phone's language: Russian, Ukrainian, Polish, and English for everything
  else. Game language names are shown in the phone's language too. The update installer on the PC speaks the
  language of the phone the update was downloaded on, and its help files are named in that language.
- "Update a game on the computer" has an "Allow file access" button: it opens the right switch, and the
  appmanifest list appears by itself when you come back.
- "Update a game on the computer" list: if the computer has the same build but Steam lists depots the computer
  doesn't have, it says "same build, but depots not on the computer: N" instead of "update available".
- Empty status lines no longer leave a blank gap above the game list.
- The default game language is the phone's language (if the game has it), otherwise English.
- New icon: a phone with a game → a laptop.
- Real screenshots from a vivo X300 in the README (docs/screenshots/real), mockups in other languages
  (docs/screenshots).
- Source code on GitHub: https://github.com/H-IDE4PDA/GameCourier

## 0.6.1 — 2026-11-29
- Link to the 4PDA topic and the package name in "About"; version number without the beta suffix.

## 0.6.0 beta — 2026-11-29 (first public release)
- Download conditions: only while charging, pause on low battery (threshold is adjustable), pause on
  overheating.
- The app's traffic counter for Wi-Fi and mobile data, plus the traffic of each download.
- "Keep the CPU awake during downloads" and "Keep the screen on during downloads" settings, "Dark screen" mode.
- Settings screen and an "About" section (author, license, data safety, disclaimer).
- "Sign out" of Steam deletes both the sign-in token and the remembered-device token; the Epic account name is
  no longer written to the log.
- Release signing of the APK.

## 0.5.0
- Network choice: Wi-Fi only / any / mobile only; when the network changes, the download pauses and resumes by
  itself.

## 0.4.0
- Download queue: one active download and up to 10 waiting, kept between launches.

## 0.3.x
- Updates for Steam games on the computer: only the changed parts, plus an installer for Windows.
- Download/SteamUpdates folder for appmanifest files and updates.
- Final SHA-1 check of Steam files, with corrupted ones downloaded again.

## 0.2.0
- Epic Games Store.

## 0.1.x
- Downloading Steam games, choosing the language, download status on the screen.
