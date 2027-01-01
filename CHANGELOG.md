# GameCourier changelog

## 0.7.5 — unreleased
- "Preparing files" now shows how many files are ready of how many, with a moving bar, on the download screen, the dark
  screen and in the notification, and says that the download starts after it. Before, a game with tens of thousands
  of files stayed at 0.0% on this step for minutes and looked stuck (issue #1).
- Preparing files does much less: files are no longer created empty at their full size in advance, each one appears
  when its data comes. The game's folder no longer shows gigabytes that have not been downloaded yet.
- Steam: games with many small files should download faster. Each download thread now stays with one content server and
  uses its open connection again, instead of going to another server (and usually a new connection) for every chunk.

## 0.7.4 — 2026-12-20
- "Update a game on the computer" is now "Games on the computer". A game's screen lists its DLC as they are on the
  computer. DLC on your account that are not on the computer can be ticked and downloaded on their own, without the
  whole game, or together with an update. The installer adds them to the appmanifest and switches them on in Steam.
- Steam Workshop: "Workshop…" on a game's screen lists the game's items you are subscribed to, marked with what the
  computer has (copy `steamapps\workshop\appworkshop_<appid>.acf` from it to Download/SteamUpdates), and takes items
  by link. Ticked items are downloaded into their own folder in SteamUpdates; "Install Workshop items.bat" in it
  copies them into the game's Workshop folder, checks every file and adds them to Steam's Workshop list, the way
  Steam records them (old items kept as one web file too). Subscribe to the items in the Steam app or on the
  Workshop page: ↗ next to an item opens its page, "Open the game's Workshop" the game's Workshop, ⟳ reloads the list. Items the computer has
  and items downloaded earlier are listed too, even without a subscription; GameCourier warns before downloading items the account is not
  subscribed to, because Steam deletes those from the computer the next time the account's subscriptions change.
- "Guide: what to copy where" on the "Games on the computer" and "Workshop…" screens explains in plain words which
  file goes from the computer to the phone and back, for updates, DLC, Workshop items and whole games.
- Optional DLC (Counter-Strike 2 Workshop Tools), which Steam does not download by itself, are now recorded the way
  Steam records them when their box is ticked (`optionaldlc` in the appmanifest), both for a whole game and for a
  DLC added to a game on the computer. Before, Steam deleted their files at its next start.
- An update with a DLC added can be installed on a computer where the game already has the new build (updated
  elsewhere or by Steam): the installer then installs only the DLC from it. Before, it refused the whole update.
  An update downloaded by an earlier build is not downloaded again for this: starting it again on the phone only
  rewrites its plan and installer.
- "Download the whole game" on that screen opens the game's full download, as from the game list: for a game that is
  no longer on the computer.
- "Remove from the list" deletes the game's appmanifest from Download/SteamUpdates on the phone (it stays there after
  the game is deleted from the computer). The screen also shows when the game was last updated.
- Steam: a DLC on your account left unticked when downloading a game is now switched off in its appmanifest
  (DisabledDLC), as Steam does for a DLC unticked in the game's properties. Before, Steam downloaded such a DLC by
  itself once the computer was online.
- Downloads: ▲ on the first job in the queue now starts it at once. The running download pauses, keeps what it
  has downloaded and becomes first in line. Before, ▲ could not move a job above the running one.
- "What's new": patch notes written the newer way (Counter-Strike 2) no longer show `[/*]` and `\[`; their list
  items are bullets again.
- Checking whether an update is already downloaded reads only the beginning of its plan, not the whole file (tens
  of megabytes for Battlefield 6).
- The list of games on the computer: opening a game while the list was still being checked no longer leaves the
  list empty after "back" (it took a restart), and the game's own check no longer waits behind the whole list. The
  results are kept for 10 minutes, so going back does not check every game again, and the list comes back scrolled
  to the same place.
- Updates for very large games (Battlefield 6) no longer run out of memory ("Failed to allocate…"). The update's
  plan, which lists every chunk of every changed file (tens of megabytes for Battlefield 6), is written straight to
  its file instead of being built in memory. Manifests are read in place from their cached copies, and an update
  keeps only the parts of the file lists it needs.
- If the memory runs out anyway, the error says in plain words that it is working memory (RAM), not storage.

## 0.7.3 — 2026-11-30
- Steam: a game that has files only for some languages, none for the one chosen (METAL GEAR SOLID V: English and
  Japanese), got the English files but the chosen language in its appmanifest. Once online, Steam then installed no
  files for that language and deleted the game's files. Now the appmanifest gets the language of the files
  downloaded (English), and the game screen says so; the language in the game itself is chosen in its settings.
- Games already copied to a computer with such a language: "Update a game on the computer" warns about it and makes
  an update with no files whose installer fixes the language. Or by hand: close Steam and in
  `steamapps\appmanifest_<appid>.acf` replace the language with `english` in `UserConfig` and `MountedConfig`.
- Epic Games (experimental): "Add to Epic Games Launcher.bat" works with the new Epic Games Launcher (installed per
  user in AppData\Local since autumn 2026): it adds the game to the launcher's list of installed games. The old
  launcher still gets its entry as before. The launcher is found through the registry, not by one fixed path, and a
  copy of its game list is kept in the game's GameCourier folder.

## 0.7.2 — 2026-11-30
- DLC choice: the game screen lists every DLC that has files of its own, with its size, and you pick which to
  download. DLC on your account (bought separately, part of the game's edition, or free DLC added to the library)
  are checked; DLC that are not on the account are shown but cannot be downloaded. The screen also says how many
  DLC have no files of their own: there is nothing to download for them.
- "Update a game on the computer" shows what's new: the game's Steam announcements posted after the computer last
  updated the game, patch notes first, with a link to the full text. When the game on the computer is already up
  to date, it shows the latest patch notes.
- Back from a game returns to the library with the same search text and list position.
- The search field has a ✕ button that clears it.
- Epic Games (experimental): a downloaded game folder now has "Add to Epic Games Launcher.bat". Run on the
  computer, it adds the copied game to Epic Games Launcher as installed, the way Legendary's EGL sync does, so the
  launcher no longer needs the "start the installation, cancel at 2–3%" trick. Not yet checked on a real computer;
  the old way stays in the instructions as a backup.
- The Epic game screen says how to move the game to the computer before you download it.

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
