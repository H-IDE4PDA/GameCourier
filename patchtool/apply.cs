// GameCourier: installs a game update downloaded on the phone into the Steam library of this computer.
// The installer .bat next to it ("Install update.bat" and its translations) compiles this file with the C# compiler that ships with Windows
// (.NET Framework 4) and runs it. Nothing is changed until every new file is built and verified.
// With --egl it instead adds an Epic game folder downloaded on the phone to Epic Games Launcher, old or new ("Add to Epic Games Launcher.bat").
// A folder with workshop.txt holds Steam Workshop items instead: they go to steamapps\workshop\content\<appid>\<item id>,
// and steamapps\workshop\appworkshop_<appid>.acf lists them as installed.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using Microsoft.Win32;

public static class GameCourierPatch
{
    sealed class PatchError : Exception { public PatchError(string m) : base(m) { } }

    sealed class Part { public long Dest; public int Len; public uint Adler; public bool FromData; public long SrcOff; public string Src; }
    sealed class FileItem { public string Path; public long Size; public string Sha, Depot; public List<Part> Parts = new List<Part>(); }
    sealed class DepotItem { public string Id, OldGid, NewGid, Size, Dlc; public bool Optional; }
    sealed class WsFile { public string Path, Sha; public long Size; }
    sealed class WsItem { public string Id, Manifest, TimeUpdated, Title, Ugc; public long Size; public List<WsFile> Files = new List<WsFile>(); public List<string> Dirs = new List<string>(); }

    sealed class Plan
    {
        public string AppId, InstallDir, Name, FromBuild, ToBuild;
        public string LangFrom, LangTo;   // LANG: the appmanifest's language that makes Steam delete the game, and the right one
        public long DataSize = -1;
        public List<DepotItem> Depots = new List<DepotItem>();
        public List<FileItem> Files = new List<FileItem>();
        public List<string> Dels = new List<string>();
        public List<string> Dirs = new List<string>();
    }

    static bool Quiet;
    static int L;

    // @@STRINGS-BEGIN (generated from i18n/strings.txt by tools/gen_strings.py)
    const int FILE_BAT = 0;
    const int UNEXPECTED = 1;
    const int PRESS_ENTER = 2;
    const int ERROR = 3;
    const int HEADER = 4;
    const int COUNTS = 5;
    const int DATA_SHORT = 6;
    const int LIBRARY = 7;
    const int NO_GAME_DIR = 8;
    const int ALREADY = 9;
    const int STATE_FLAGS = 10;
    const int RESUME = 11;
    const int DONE = 12;
    const int CAN_DELETE = 13;
    const int NO_PLAN = 14;
    const int FORMAT = 15;
    const int PLAN_BROKEN = 16;
    const int PLAN_SHORT = 17;
    const int BAD_PATH = 18;
    const int NO_ACF_IN = 19;
    const int READ_FAILED = 20;
    const int NOT_FOUND_QUIET = 21;
    const int NOT_FOUND = 22;
    const int ASK_PATH = 23;
    const int NO_PATH = 24;
    const int STEAM_RUNNING_QUIET = 25;
    const int STEAM_RUNNING = 26;
    const int OTHER_VERSION = 27;
    const int NO_SPACE = 28;
    const int LOCKED = 29;
    const int NO_WRITE_FILE = 30;
    const int NO_WRITE_DIR = 31;
    const int CANT_WRITE_DIR = 32;
    const int MISSING_SRC = 33;
    const int DATA_BROKEN = 34;
    const int LOCAL_DIFFERS = 35;
    const int BUILDING = 36;
    const int HASH_MISMATCH = 37;
    const int NO_WRITE_BUILD = 38;
    const int DISK_ERROR = 39;
    const int AND_MORE = 40;
    const int HINT_COPY = 41;
    const int HINT_LOCAL = 42;
    const int HINT_MANIFEST = 43;
    const int FAILED_FILES = 44;
    const int ALL_BUILT = 45;
    const int DELETE_FAILED = 46;
    const int REPLACED = 47;
    const int ACF_UPDATED = 48;
    const int PROGRESS = 49;
    const int GB = 50;
    const int MB = 51;
    const int KB = 52;
    const int EGL_HEADER = 53;
    const int EGL_NO_DATA = 54;
    const int EGL_EXE_MISSING = 55;
    const int EGL_NOT_INSTALLED = 56;
    const int EGL_RUNNING = 57;
    const int EGL_RUNNING_QUIET = 58;
    const int EGL_REPLACE = 59;
    const int EGL_CANCELLED = 60;
    const int EGL_ACCESS = 61;
    const int EGL_DONE = 62;
    const int LANG_FIXED = 63;
    const int EGL_NO_LIST = 64;
    const int EGL_BACKUP = 65;
    const int DLC_ENABLED = 66;
    const int WS_HEADER = 67;
    const int WS_LIST_BROKEN = 68;
    const int WS_MISSING = 69;
    const int WS_COPYING = 70;
    const int WS_BAD_FILE = 71;
    const int WS_ACF_UPDATED = 72;
    const int WS_ACF_CREATED = 73;
    const int WS_DONE = 74;
    const int WS_CAN_DELETE = 75;
    const int ONLY_MISSING = 76;
    static readonly string[] Langs = { "en", "ru", "uk", "pl" };
    static readonly string[][] Texts = {
        new string[] {
            "Install update.bat",
            "Unexpected error: {0}",
            "Press Enter to close this window.",
            "ERROR: {0}",
            "Update for “{0}”: build {1} → {2}",
            "Changed files: {0}, to delete: {1}",
            "data.bin is incomplete ({0} of {1} bytes). Copy the update folder from the phone again.",
            "Steam library: {0}",
            "Game folder not found: {0}",
            "The game is already updated to build {0}. Nothing to do.",
            "Note: Steam marked the game as incomplete or waiting for an update (StateFlags {0}). Continuing.",
            "Continuing the interrupted installation.",
            "Done! The game is updated to build {0}. Start Steam: nothing more needs downloading.",
            "You can delete the update folder now.",
            "patch.txt is missing next to the installer. Copy the whole update folder.",
            "Unknown update format version: {0}",
            "patch.txt is damaged (line {0}: {1}). Copy the update folder again.",
            "patch.txt is incomplete. Copy the update folder from the phone again.",
            "Invalid path in the update: {0}",
            "{1} is not in {0}",
            "Could not read {0}: {1}",
            "The game was not found in any Steam library.",
            "{0} was not found in the Steam libraries.",
            "Enter the path to the steamapps folder where the game is installed (for example D:\\SteamLibrary\\steamapps):",
            "No path entered.",
            "Steam is running. Close it and start the installation again.",
            "Steam is running. Close it completely (icon next to the clock → right-click → “Exit Steam”) and press Enter.",
            "This update was made for another version of the game: the computer has build {0}, but the update is for build {1}.\nCopy a fresh appmanifest_{2}.acf to the phone and download the update again. Game files were not changed.",
            "Not enough space on drive {0}: {1} needed, {2} free.",
            "The file is in use by another program: {0}\nClose the game and Steam and start the installation again. Game files were not changed.",
            "No permission to write to {0}\nRun the installation as administrator. Game files were not changed.",
            "No permission to write to the game folder {0}\nRight-click “{1}” → “Run as administrator”. Game files were not changed.",
            "Cannot write to the game folder {0}: {1}. Game files were not changed.",
            "file {0} is missing",
            "data.bin is damaged",
            "file {0} on the computer differs from build {1}",
            "Building files",
            "checksum mismatch",
            "No permission to write to the game folder. Run the installation as administrator. Game files were not changed.",
            "Disk error while building files: {0}. Game files were not changed.",
            "  … and {0} more",
            "The update folder was copied with errors. Copy it from the phone again.",
            "The game files on the computer differ from build {0}. Verify the integrity of the game files in Steam (needs internet) or download the update again.",
            "The built files do not match the manifest. Download the update again.",
            "Files that could not be built: {0}. {1} Game files were not changed.",
            "Files built and verified: {0}.",
            "Could not delete {0}: {1}",
            "Files replaced: {0}, old files deleted: {1}.",
            "appmanifest updated (copy of the old one: {0}).",
            "{0}: {1}% ({2} of {3})",
            " GB",
            " MB",
            " KB",
            "Adding “{0}” to Epic Games Launcher\nGame folder: {1}",
            "The GameCourier folder inside the game folder has no data for Epic Games Launcher. Download the game again with GameCourier 0.7.2 or newer and copy the whole folder.",
            "The game files are incomplete: {0} was not found. Copy the whole game folder from the phone.",
            "Epic Games Launcher was not found on this computer. Install it, start it once, and run this file again.",
            "Epic Games Launcher is running. Close it completely (icon next to the clock → right-click → “Exit”) and press Enter.",
            "Epic Games Launcher is running; close it and try again.",
            "The launcher already lists this game in {0}. Replace that entry with this folder? Files in the other folder are not deleted. (y/n)",
            "Cancelled. Nothing was changed.",
            "No permission to write to {0}. Run this file as administrator (right-click → “Run as administrator”).",
            "Done: the game is added to Epic Games Launcher.\nStart the launcher and sign in (needs the internet): the game should be in the installed list. If the launcher offers to verify the files, let it.",
            "Game language in the appmanifest: {0} → {1}. With {0}, Steam would delete the game's files: the game has no files for that language. The language in the game itself is chosen in its settings.",
            "Epic Games Launcher has no list of installed games yet (installations.jsonl in {0}). Start the launcher, sign in, close it and run this file again. If that does not help, use the backup way from the app's instructions.",
            "A copy of the launcher's game list: {0}\nIf something goes wrong, close the launcher and copy it back as {1}",
            "DLC switched on in Steam: {0}.",
            "Steam Workshop items for “{0}”: {1}",
            "workshop.txt is incomplete or damaged. Copy the folder from the phone again.",
            "The file {0} is missing or incomplete: the folder was not copied completely. Copy it from the phone again. Nothing has been changed.",
            "Copying and checking the items",
            "The file {0} differs from the item on Steam: it was copied with errors. Copy the folder from the phone again. Nothing has been changed.",
            "{0} updated (copy of the old one: {1}).",
            "{0} created.",
            "Done! Workshop items installed: {0}. Start Steam.",
            "This folder can be deleted now.",
            "The game on this computer already has build {0}. From this update only what it lacks is installed: depots {1} (files: {2}).",
        },
        new string[] {
            "Установить обновление.bat",
            "Непредвиденная ошибка: {0}",
            "Нажмите Enter, чтобы закрыть окно.",
            "ОШИБКА: {0}",
            "Обновление «{0}»: сборка {1} → {2}",
            "Изменённых файлов: {0}, удаляемых: {1}",
            "Файл data.bin неполный ({0} из {1} байт). Скопируйте папку обновления с телефона ещё раз.",
            "Библиотека Steam: {0}",
            "Не найдена папка игры: {0}",
            "Игра уже обновлена до сборки {0}. Ничего делать не нужно.",
            "Внимание: Steam отметил игру как незаконченную или ждущую обновления (StateFlags {0}). Продолжаю.",
            "Продолжаю прерванную установку.",
            "Готово! Игра обновлена до сборки {0}. Запускайте Steam: докачивать ничего не нужно.",
            "Папку обновления теперь можно удалить.",
            "Нет файла patch.txt рядом с установщиком. Скопируйте папку обновления целиком.",
            "Неизвестная версия формата обновления: {0}",
            "patch.txt повреждён (строка {0}: {1}). Скопируйте папку обновления ещё раз.",
            "patch.txt неполный. Скопируйте папку обновления с телефона ещё раз.",
            "Недопустимый путь в обновлении: {0}",
            "В папке {0} нет {1}",
            "Не удалось прочитать {0}: {1}",
            "Не нашёл игру ни в одной библиотеке Steam.",
            "Не нашёл {0} в библиотеках Steam.",
            "Введите путь к папке steamapps, где установлена игра (например D:\\SteamLibrary\\steamapps):",
            "Путь не введён.",
            "Steam запущен. Закройте его и запустите установку снова.",
            "Steam запущен. Закройте его полностью (значок у часов → правой кнопкой → «Выход») и нажмите Enter.",
            "Это обновление сделано для другой версии игры: на компьютере сборка {0}, а обновление рассчитано на сборку {1}.\nСкопируйте на телефон свежий appmanifest_{2}.acf и скачайте обновление заново. Файлы игры не изменены.",
            "Мало места на диске {0}: нужно {1}, свободно {2}.",
            "Файл занят другой программой: {0}\nЗакройте игру и Steam и запустите установку снова. Файлы игры не изменены.",
            "Нет прав на запись в {0}\nЗапустите установку от имени администратора. Файлы игры не изменены.",
            "Нет прав на запись в папку игры {0}\nЗапустите «{1}» правой кнопкой → «Запуск от имени администратора». Файлы игры не изменены.",
            "Не получается записать в папку игры {0}: {1}. Файлы игры не изменены.",
            "нет файла {0}",
            "data.bin повреждён",
            "файл {0} на компьютере отличается от сборки {1}",
            "Собираю файлы",
            "контрольная сумма не совпала",
            "Нет прав на запись в папку игры. Запустите установку от имени администратора. Файлы игры не изменены.",
            "Ошибка диска при сборке файлов: {0}. Файлы игры не изменены.",
            "  … и ещё {0}",
            "Папка обновления скопировалась с ошибками. Скопируйте её с телефона ещё раз.",
            "Файлы игры на компьютере отличаются от сборки {0}. Проверьте целостность файлов игры в Steam (нужен интернет) или скачайте обновление заново.",
            "Собранные файлы не совпали с манифестом. Скачайте обновление заново.",
            "Не собрались файлы: {0}. {1} Файлы игры не изменены.",
            "Файлы собраны и проверены: {0}.",
            "Не удалось удалить {0}: {1}",
            "Заменено файлов: {0}, удалено старых: {1}.",
            "appmanifest обновлён (копия старого: {0}).",
            "{0}: {1}% ({2} из {3})",
            " ГБ",
            " МБ",
            " КБ",
            "Добавление «{0}» в Epic Games Launcher\nПапка игры: {1}",
            "В папке GameCourier внутри папки игры нет данных для Epic Games Launcher. Скачайте игру заново в GameCourier 0.7.2 или новее и скопируйте папку целиком.",
            "Файлы игры неполные: не найден {0}. Скопируйте с телефона папку игры целиком.",
            "Epic Games Launcher не найден на этом компьютере. Установите его, запустите один раз и снова запустите этот файл.",
            "Epic Games Launcher запущен. Закройте его полностью (значок у часов → правой кнопкой → «Выход») и нажмите Enter.",
            "Epic Games Launcher запущен; закройте его и попробуйте снова.",
            "В лаунчере эта игра уже записана в папке {0}. Заменить запись на эту папку? Файлы в той папке не удаляются. (y/n)",
            "Отменено. Ничего не изменено.",
            "Нет прав на запись в {0}. Запустите этот файл от имени администратора (правой кнопкой → «Запуск от имени администратора»).",
            "Готово: игра добавлена в Epic Games Launcher.\nЗапустите лаунчер и войдите в аккаунт (нужен интернет): игра должна быть в списке установленных. Если лаунчер предложит проверить файлы — согласитесь.",
            "Язык игры в appmanifest: {0} → {1}. С языком {0} Steam удалил бы файлы игры: у игры нет файлов для этого языка. Язык в самой игре выбирается в её настройках.",
            "У Epic Games Launcher ещё нет списка установленных игр (installations.jsonl в {0}). Запустите лаунчер, войдите в аккаунт, закройте его и снова запустите этот файл. Если не поможет — используйте запасной способ из инструкции в приложении.",
            "Копия списка игр лаунчера: {0}\nЕсли что-то пойдёт не так, закройте лаунчер и скопируйте её обратно как {1}",
            "DLC включены в Steam: {0}.",
            "Предметы мастерской Steam для «{0}»: {1}",
            "workshop.txt неполный или повреждён. Скопируйте папку с телефона ещё раз.",
            "Файла {0} нет или он неполный: папка скопировалась не целиком. Скопируйте её с телефона ещё раз. Ничего не изменено.",
            "Копирую и проверяю предметы",
            "Файл {0} отличается от предмета в Steam: он скопировался с ошибками. Скопируйте папку с телефона ещё раз. Ничего не изменено.",
            "{0} обновлён (копия старого: {1}).",
            "{0} создан.",
            "Готово! Установлено предметов мастерской: {0}. Запускайте Steam.",
            "Эту папку теперь можно удалить.",
            "Игра на этом компьютере уже обновлена до сборки {0}. Из обновления будет установлено только то, чего здесь нет: депо {1} (файлов: {2}).",
        },
        new string[] {
            "Встановити оновлення.bat",
            "Неочікувана помилка: {0}",
            "Натисніть Enter, щоб закрити вікно.",
            "ПОМИЛКА: {0}",
            "Оновлення «{0}»: збірка {1} → {2}",
            "Змінених файлів: {0}, до видалення: {1}",
            "Файл data.bin неповний ({0} з {1} байт). Скопіюйте папку оновлення з телефона ще раз.",
            "Бібліотека Steam: {0}",
            "Не знайдено папку гри: {0}",
            "Гру вже оновлено до збірки {0}. Нічого робити не потрібно.",
            "Увага: Steam позначив гру як незавершену або таку, що чекає на оновлення (StateFlags {0}). Продовжую.",
            "Продовжую перервану установку.",
            "Готово! Гру оновлено до збірки {0}. Запускайте Steam: нічого докачувати не потрібно.",
            "Тепер папку оновлення можна видалити.",
            "Поруч з інсталятором немає файлу patch.txt. Скопіюйте папку оновлення повністю.",
            "Невідома версія формату оновлення: {0}",
            "patch.txt пошкоджено (рядок {0}: {1}). Скопіюйте папку оновлення ще раз.",
            "patch.txt неповний. Скопіюйте папку оновлення з телефона ще раз.",
            "Неприпустимий шлях в оновленні: {0}",
            "У папці {0} немає {1}",
            "Не вдалося прочитати {0}: {1}",
            "Не знайшов гру в жодній бібліотеці Steam.",
            "Не знайшов {0} у бібліотеках Steam.",
            "Введіть шлях до папки steamapps, де встановлено гру (наприклад D:\\SteamLibrary\\steamapps):",
            "Шлях не введено.",
            "Steam запущено. Закрийте його і запустіть установку знову.",
            "Steam запущено. Повністю закрийте його (значок біля годинника → правою кнопкою → вихід зі Steam) і натисніть Enter.",
            "Це оновлення зроблено для іншої версії гри: на комп’ютері збірка {0}, а оновлення розраховане на збірку {1}.\nСкопіюйте на телефон свіжий appmanifest_{2}.acf і завантажте оновлення заново. Файли гри не змінено.",
            "Замало місця на диску {0}: потрібно {1}, вільно {2}.",
            "Файл зайнятий іншою програмою: {0}\nЗакрийте гру та Steam і запустіть установку знову. Файли гри не змінено.",
            "Немає прав на запис у {0}\nЗапустіть установку від імені адміністратора. Файли гри не змінено.",
            "Немає прав на запис у папку гри {0}\nЗапустіть «{1}» правою кнопкою → «Запуск від імені адміністратора». Файли гри не змінено.",
            "Не вдається записати в папку гри {0}: {1}. Файли гри не змінено.",
            "немає файлу {0}",
            "data.bin пошкоджено",
            "файл {0} на комп’ютері відрізняється від збірки {1}",
            "Збираю файли",
            "контрольна сума не збіглася",
            "Немає прав на запис у папку гри. Запустіть установку від імені адміністратора. Файли гри не змінено.",
            "Помилка диска під час збирання файлів: {0}. Файли гри не змінено.",
            "  … і ще {0}",
            "Папка оновлення скопіювалася з помилками. Скопіюйте її з телефона ще раз.",
            "Файли гри на комп’ютері відрізняються від збірки {0}. Перевірте цілісність файлів гри в Steam (потрібен інтернет) або завантажте оновлення заново.",
            "Зібрані файли не збіглися з маніфестом. Завантажте оновлення заново.",
            "Не вдалося зібрати файлів: {0}. {1} Файли гри не змінено.",
            "Файли зібрано й перевірено: {0}.",
            "Не вдалося видалити {0}: {1}",
            "Замінено файлів: {0}, видалено старих: {1}.",
            "appmanifest оновлено (копія старого: {0}).",
            "{0}: {1}% ({2} з {3})",
            " ГБ",
            " МБ",
            " КБ",
            "Додавання «{0}» до Epic Games Launcher\nТека гри: {1}",
            "У теці GameCourier усередині теки гри немає даних для Epic Games Launcher. Завантажте гру заново в GameCourier 0.7.2 або новішому і скопіюйте теку повністю.",
            "Файли гри неповні: не знайдено {0}. Скопіюйте з телефона теку гри повністю.",
            "Epic Games Launcher не знайдено на цьому комп’ютері. Встановіть його, запустіть один раз і знову запустіть цей файл.",
            "Epic Games Launcher запущено. Повністю закрийте його (значок біля годинника → правою кнопкою → «Вихід») і натисніть Enter.",
            "Epic Games Launcher запущено; закрийте його і спробуйте знову.",
            "У лаунчері ця гра вже записана в теці {0}. Замінити запис на цю теку? Файли в тій теці не видаляються. (y/n)",
            "Скасовано. Нічого не змінено.",
            "Немає прав на запис у {0}. Запустіть цей файл від імені адміністратора (правою кнопкою → «Запуск від імені адміністратора»).",
            "Готово: гру додано до Epic Games Launcher.\nЗапустіть лаунчер і увійдіть в акаунт (потрібен інтернет): гра має бути в списку встановлених. Якщо лаунчер запропонує перевірити файли — погодьтеся.",
            "Мова гри в appmanifest: {0} → {1}. З мовою {0} Steam видалив би файли гри: гра не має файлів для цієї мови. Мову в самій грі вибирають у її налаштуваннях.",
            "У Epic Games Launcher ще немає списку встановлених ігор (installations.jsonl у {0}). Запустіть лаунчер, увійдіть в акаунт, закрийте його і знову запустіть цей файл. Якщо не допоможе — скористайтеся запасним способом з інструкції в застосунку.",
            "Копія списку ігор лаунчера: {0}\nЯкщо щось піде не так, закрийте лаунчер і скопіюйте її назад як {1}",
            "DLC увімкнено в Steam: {0}.",
            "Предмети майстерні Steam для «{0}»: {1}",
            "workshop.txt неповний або пошкоджений. Скопіюйте папку з телефона ще раз.",
            "Файлу {0} немає або він неповний: папка скопіювалася не повністю. Скопіюйте її з телефона ще раз. Нічого не змінено.",
            "Копіюю і перевіряю предмети",
            "Файл {0} відрізняється від предмета в Steam: він скопіювався з помилками. Скопіюйте папку з телефона ще раз. Нічого не змінено.",
            "{0} оновлено (копія старого: {1}).",
            "{0} створено.",
            "Готово! Встановлено предметів майстерні: {0}. Запускайте Steam.",
            "Цю папку тепер можна видалити.",
            "Гра на цьому комп’ютері вже оновлена до збірки {0}. З оновлення буде встановлено лише те, чого тут немає: депо {1} (файлів: {2}).",
        },
        new string[] {
            "Zainstaluj aktualizację.bat",
            "Nieoczekiwany błąd: {0}",
            "Naciśnij Enter, aby zamknąć okno.",
            "BŁĄD: {0}",
            "Aktualizacja „{0}”: wersja {1} → {2}",
            "Zmienione pliki: {0}, do usunięcia: {1}",
            "Plik data.bin jest niekompletny ({0} z {1} bajtów). Skopiuj folder aktualizacji z telefonu jeszcze raz.",
            "Biblioteka Steam: {0}",
            "Nie znaleziono folderu gry: {0}",
            "Gra jest już zaktualizowana do wersji {0}. Nic nie trzeba robić.",
            "Uwaga: Steam oznaczył grę jako niedokończoną lub czekającą na aktualizację (StateFlags {0}). Kontynuuję.",
            "Kontynuuję przerwaną instalację.",
            "Gotowe! Gra zaktualizowana do wersji {0}. Uruchom Steam: nic nie trzeba dopobierać.",
            "Folder aktualizacji można teraz usunąć.",
            "Obok instalatora brakuje pliku patch.txt. Skopiuj cały folder aktualizacji.",
            "Nieznana wersja formatu aktualizacji: {0}",
            "Plik patch.txt jest uszkodzony (wiersz {0}: {1}). Skopiuj folder aktualizacji jeszcze raz.",
            "Plik patch.txt jest niekompletny. Skopiuj folder aktualizacji z telefonu jeszcze raz.",
            "Niedozwolona ścieżka w aktualizacji: {0}",
            "W folderze {0} nie ma pliku {1}",
            "Nie udało się odczytać {0}: {1}",
            "Nie znaleziono gry w żadnej bibliotece Steam.",
            "Nie znaleziono {0} w bibliotekach Steam.",
            "Podaj ścieżkę do folderu steamapps, w którym zainstalowana jest gra (np. D:\\SteamLibrary\\steamapps):",
            "Nie podano ścieżki.",
            "Steam jest uruchomiony. Zamknij go i uruchom instalację ponownie.",
            "Steam jest uruchomiony. Zamknij go całkowicie (ikona obok zegara → prawy przycisk → wyjście ze Steam) i naciśnij Enter.",
            "Ta aktualizacja jest dla innej wersji gry: na komputerze jest wersja {0}, a aktualizacja jest przeznaczona dla wersji {1}.\nSkopiuj na telefon aktualny plik appmanifest_{2}.acf i pobierz aktualizację ponownie. Pliki gry nie zostały zmienione.",
            "Za mało miejsca na dysku {0}: potrzeba {1}, wolne {2}.",
            "Plik jest używany przez inny program: {0}\nZamknij grę i Steam, a potem uruchom instalację ponownie. Pliki gry nie zostały zmienione.",
            "Brak uprawnień do zapisu w {0}\nUruchom instalację jako administrator. Pliki gry nie zostały zmienione.",
            "Brak uprawnień do zapisu w folderze gry {0}\nKliknij „{1}” prawym przyciskiem → „Uruchom jako administrator”. Pliki gry nie zostały zmienione.",
            "Nie można zapisać w folderze gry {0}: {1}. Pliki gry nie zostały zmienione.",
            "brak pliku {0}",
            "plik data.bin jest uszkodzony",
            "plik {0} na komputerze różni się od wersji {1}",
            "Składam pliki",
            "suma kontrolna się nie zgadza",
            "Brak uprawnień do zapisu w folderze gry. Uruchom instalację jako administrator. Pliki gry nie zostały zmienione.",
            "Błąd dysku podczas składania plików: {0}. Pliki gry nie zostały zmienione.",
            "  … i jeszcze {0}",
            "Folder aktualizacji skopiował się z błędami. Skopiuj go z telefonu jeszcze raz.",
            "Pliki gry na komputerze różnią się od wersji {0}. Sprawdź spójność plików gry w Steam (potrzebny internet) albo pobierz aktualizację ponownie.",
            "Złożone pliki nie zgadzają się z manifestem. Pobierz aktualizację ponownie.",
            "Nie udało się złożyć plików: {0}. {1} Pliki gry nie zostały zmienione.",
            "Pliki złożone i sprawdzone: {0}.",
            "Nie udało się usunąć {0}: {1}",
            "Zastąpione pliki: {0}, usunięte stare: {1}.",
            "Zaktualizowano appmanifest (kopia starego: {0}).",
            "{0}: {1}% ({2} z {3})",
            " GB",
            " MB",
            " KB",
            "Dodawanie „{0}” do Epic Games Launcher\nFolder gry: {1}",
            "Folder GameCourier w folderze gry nie zawiera danych dla Epic Games Launcher. Pobierz grę ponownie w GameCourier 0.7.2 lub nowszym i skopiuj cały folder.",
            "Pliki gry są niekompletne: nie znaleziono {0}. Skopiuj z telefonu cały folder gry.",
            "Nie znaleziono Epic Games Launcher na tym komputerze. Zainstaluj go, uruchom raz i ponownie uruchom ten plik.",
            "Epic Games Launcher jest uruchomiony. Zamknij go całkowicie (ikona obok zegara → prawy przycisk → „Zakończ”) i naciśnij Enter.",
            "Epic Games Launcher jest uruchomiony; zamknij go i spróbuj ponownie.",
            "Launcher ma już tę grę w folderze {0}. Zastąpić wpis tym folderem? Pliki w tamtym folderze nie zostaną usunięte. (y/n)",
            "Anulowano. Nic nie zostało zmienione.",
            "Brak uprawnień do zapisu w {0}. Uruchom ten plik jako administrator (prawy przycisk → „Uruchom jako administrator”).",
            "Gotowe: gra została dodana do Epic Games Launcher.\nUruchom launcher i zaloguj się (potrzebny internet): gra powinna być na liście zainstalowanych. Jeśli launcher zaproponuje sprawdzenie plików — zgódź się.",
            "Język gry w appmanifest: {0} → {1}. Z językiem {0} Steam usunąłby pliki gry: gra nie ma plików dla tego języka. Język w samej grze wybiera się w jej ustawieniach.",
            "Epic Games Launcher nie ma jeszcze listy zainstalowanych gier (installations.jsonl w {0}). Uruchom launcher, zaloguj się, zamknij go i ponownie uruchom ten plik. Jeśli to nie pomoże, użyj sposobu zapasowego z instrukcji w aplikacji.",
            "Kopia listy gier launchera: {0}\nJeśli coś pójdzie nie tak, zamknij launcher i skopiuj ją z powrotem jako {1}",
            "DLC włączone w Steam: {0}.",
            "Przedmioty z Warsztatu Steam dla „{0}”: {1}",
            "workshop.txt jest niepełny lub uszkodzony. Skopiuj folder z telefonu jeszcze raz.",
            "Brak pliku {0} lub jest niepełny: folder nie skopiował się w całości. Skopiuj go z telefonu jeszcze raz. Nic nie zostało zmienione.",
            "Kopiuję i sprawdzam przedmioty",
            "Plik {0} różni się od przedmiotu w Steam: skopiował się z błędami. Skopiuj folder z telefonu jeszcze raz. Nic nie zostało zmienione.",
            "{0} zaktualizowany (kopia starego: {1}).",
            "{0} utworzony.",
            "Gotowe! Zainstalowano przedmiotów z Warsztatu: {0}. Uruchom Steam.",
            "Ten folder można teraz usunąć.",
            "Gra na tym komputerze ma już kompilację {0}. Z aktualizacji zostanie zainstalowane tylko to, czego tu brakuje: depoty {1} (pliki: {2}).",
        },
    };
    // @@STRINGS-END

    static string T(int k) { string s = Texts[L][k]; return s.Length == 0 ? Texts[0][k] : s; }
    static string F(int k, params object[] a) { return string.Format(T(k), a); }

    /** Language of the messages: --lang from the phone's .bat, otherwise the language of Windows; English for any other. */
    static void ChooseLanguage(string[] args)
    {
        string lang = null;
        for (int i = 0; i + 1 < args.Length; i++) if (args[i] == "--lang") lang = args[i + 1];
        if (lang == null) { try { lang = System.Globalization.CultureInfo.CurrentUICulture.TwoLetterISOLanguageName; } catch { } }
        L = 0;
        for (int i = 0; i < Langs.Length; i++) if (string.Equals(Langs[i], lang, StringComparison.OrdinalIgnoreCase)) L = i;
    }

    public static int Main(string[] args)
    {
        try { Console.OutputEncoding = new UTF8Encoding(false); } catch { }
        ChooseLanguage(args);
        int code;
        try { code = Run(args); }
        catch (PatchError e) { Fail(e.Message); code = 1; }
        catch (Exception e) { Fail(F(UNEXPECTED, e)); code = 1; }
        if (!Quiet)
        {
            Console.WriteLine();
            Console.WriteLine(T(PRESS_ENTER));
            try { Console.ReadLine(); } catch { }
        }
        return code;
    }

    static void Fail(string m)
    {
        Console.WriteLine();
        Console.WriteLine(F(ERROR, m));
    }

    static int Run(string[] args)
    {
        string dir = null, steamappsArg = null, eglDataArg = null, eglNewDataArg = null;
        bool stopAfterBuild = false, egl = false;
        for (int i = 0; i < args.Length; i++)
        {
            if (args[i] == "--yes") Quiet = true;
            else if (args[i] == "--egl") egl = true;
            else if (args[i] == "--test-stop-after-build") stopAfterBuild = true;
            else if (args[i] == "--steamapps" && i + 1 < args.Length) steamappsArg = args[++i];
            else if (args[i] == "--egl-data" && i + 1 < args.Length) eglDataArg = args[++i];
            else if (args[i] == "--egl-new-data" && i + 1 < args.Length) eglNewDataArg = args[++i];
            else if (args[i] == "--lang" && i + 1 < args.Length) i++;
            else if (dir == null) dir = args[i];
        }
        if (dir == null) dir = AppDomain.CurrentDomain.BaseDirectory;
        dir = Path.GetFullPath(dir);
        if (egl) return AddToEpicLauncher(dir, eglDataArg, eglNewDataArg);
        if (File.Exists(Path.Combine(dir, "workshop.txt"))) return InstallWorkshop(dir, steamappsArg);

        Plan plan = ReadPlan(Path.Combine(dir, "patch.txt"));
        Console.WriteLine(F(HEADER, plan.Name, plan.FromBuild, plan.ToBuild));
        Console.WriteLine(F(COUNTS, plan.Files.Count, plan.Dels.Count));
        Console.WriteLine();

        string dataPath = Path.Combine(dir, "data.bin");
        long dataLen = File.Exists(dataPath) ? new FileInfo(dataPath).Length : -1;
        if (dataLen != plan.DataSize)
            throw new PatchError(F(DATA_SHORT, dataLen, plan.DataSize));

        string steamapps = FindSteamapps(plan.AppId, steamappsArg);
        string acfPath = Path.Combine(steamapps, "appmanifest_" + plan.AppId + ".acf");
        Console.WriteLine(F(LIBRARY, steamapps));
        WaitForSteamToClose();

        Vdf acf = Vdf.Parse(File.ReadAllText(acfPath, Encoding.UTF8));
        string installDir = acf.Str("installdir");
        if (string.IsNullOrEmpty(installDir)) installDir = plan.InstallDir;
        string gameDir = Path.Combine(Path.Combine(steamapps, "common"), installDir);
        if (!Directory.Exists(gameDir)) throw new PatchError(F(NO_GAME_DIR, gameDir));

        // The game here already has the new build (another computer's appmanifest was used, or Steam updated it):
        // of this update only the depots it lacks, a DLC added on the phone, are installed.
        List<string> only = MissingDepotsOnly(plan, acf);
        if (only != null)
        {
            // said only when the update was made for an older build: a plan for this build installs just these anyway
            if (plan.FromBuild != plan.ToBuild)
            {
                Console.WriteLine(F(ONLY_MISSING, plan.ToBuild, string.Join(", ", only.ToArray()), OnlyDepots(plan, only).Files.Count));
                Console.WriteLine();
            }
            plan = OnlyDepots(plan, only);
        }

        string stateFile = Path.Combine(dir, ".sdlstate");
        bool swapping = File.Exists(stateFile) && File.ReadAllText(stateFile).Trim() == "SWAP " + plan.ToBuild;
        if (!swapping)
        {
            if (AlreadyUpdated(plan, acf))
            {
                // Files are up to date; a wrong language in the appmanifest is still fixed (games from GameCourier before 0.7.3),
                // and an optional DLC Steam would delete without its "optionaldlc" entry gets it.
                if (LanguageToFix(plan, acf) != null || OptionalDlcMissing(plan, acf)) UpdateAcf(plan, acf, acfPath, dir);
                else Console.WriteLine(F(ALREADY, plan.ToBuild));
                return 0;
            }
            if (only == null) CheckVersion(plan, acf);
            if (acf.Str("StateFlags") != "4")
                Console.WriteLine(F(STATE_FLAGS, acf.Str("StateFlags")));
            CheckFreeSpace(plan, gameDir);
            CheckWritable(gameDir);
            CheckNotLocked(plan, gameDir);
            Build(plan, dir, dataPath, gameDir);
            File.WriteAllText(stateFile, "SWAP " + plan.ToBuild);
            if (stopAfterBuild) return 3;
        }
        else
        {
            Console.WriteLine(T(RESUME));
            CheckNotLocked(plan, gameDir);
        }

        Swap(plan, gameDir);
        UpdateAcf(plan, acf, acfPath, dir);
        File.Delete(stateFile);
        Console.WriteLine();
        Console.WriteLine(F(DONE, plan.ToBuild));
        Console.WriteLine(T(CAN_DELETE));
        return 0;
    }

    // ---------------------------------------------------------------- plan

    static Plan ReadPlan(string path)
    {
        if (!File.Exists(path)) throw new PatchError(T(NO_PLAN));
        Plan p = new Plan();
        FileItem cur = null;
        bool end = false;
        int n = 0;
        foreach (string raw in File.ReadAllLines(path, Encoding.UTF8))
        {
            n++;
            if (raw.Length == 0) continue;
            string[] f = raw.Split('\t');
            try
            {
                switch (f[0])
                {
                    case "GAMECOURIER-PATCH": if (f[1] != "1") throw new PatchError(F(FORMAT, f[1])); break;
                    case "APP": p.AppId = f[1]; p.InstallDir = f[2]; p.Name = f.Length > 3 ? f[3] : f[2]; break;
                    case "BUILD": p.FromBuild = f[1]; p.ToBuild = f[2]; break;
                    case "LANG": p.LangFrom = f[1]; p.LangTo = f[2]; break;
                    case "DEPOT":
                        DepotItem d = new DepotItem();
                        d.Id = f[1]; d.OldGid = f[2]; d.NewGid = f[3]; d.Size = f[4]; d.Dlc = f[5];
                        d.Optional = f.Length > 6 && f[6] == "1";
                        p.Depots.Add(d);
                        break;
                    case "DATA": p.DataSize = long.Parse(f[1]); break;
                    case "COUNTS": break;
                    case "DIR": p.Dirs.Add(Safe(f[1])); break;
                    case "DEL": p.Dels.Add(Safe(f[1])); break;
                    case "FILE":
                        cur = new FileItem();
                        cur.Path = Safe(f[1]); cur.Size = long.Parse(f[2]); cur.Sha = f[3]; cur.Depot = f.Length > 4 ? f[4] : null;
                        p.Files.Add(cur);
                        break;
                    case "O":
                    case "D":
                        if (cur == null) throw new FormatException("part before file");
                        Part part = new Part();
                        part.Dest = long.Parse(f[1]);
                        part.Len = int.Parse(f[2]);
                        part.Adler = Convert.ToUInt32(f[3], 16);
                        part.SrcOff = long.Parse(f[4]);
                        part.FromData = f[0] == "D";
                        if (!part.FromData) part.Src = Safe(string.Join("\t", f, 5, f.Length - 5));
                        cur.Parts.Add(part);
                        break;
                    case "END": end = true; break;
                    default: throw new FormatException("unknown line");
                }
            }
            catch (PatchError) { throw; }
            catch (Exception e) { throw new PatchError(F(PLAN_BROKEN, n, e.Message)); }
        }
        if (!end || p.AppId == null || p.ToBuild == null || p.DataSize < 0)
            throw new PatchError(T(PLAN_SHORT));
        return p;
    }

    /** Relative path from the manifest, refusing anything that would leave the game folder. */
    static string Safe(string rel)
    {
        string s = rel.Replace('\\', '/');
        if (s.StartsWith("/") || s.Contains(":")) throw new PatchError(F(BAD_PATH, rel));
        foreach (string seg in s.Split('/')) if (seg == "..") throw new PatchError(F(BAD_PATH, rel));
        return s.Replace('/', Path.DirectorySeparatorChar);
    }

    // --------------------------------------------------------------- steam

    static string FindSteamapps(string appId, string given)
    {
        string acfName = "appmanifest_" + appId + ".acf";
        if (given != null)
        {
            if (File.Exists(Path.Combine(given, acfName))) return Path.GetFullPath(given);
            throw new PatchError(F(NO_ACF_IN, given, acfName));
        }
        List<string> roots = new List<string>();
        AddRoot(roots, RegistryValue(@"HKEY_CURRENT_USER\Software\Valve\Steam", "SteamPath"));
        AddRoot(roots, RegistryValue(@"HKEY_LOCAL_MACHINE\SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"));
        AddRoot(roots, RegistryValue(@"HKEY_LOCAL_MACHINE\SOFTWARE\Valve\Steam", "InstallPath"));
        AddRoot(roots, @"C:\Program Files (x86)\Steam");
        AddRoot(roots, @"C:\Program Files\Steam");
        List<string> libs = new List<string>();
        foreach (string r in roots)
        {
            AddLib(libs, Path.Combine(r, "steamapps"));
            string lf = Path.Combine(Path.Combine(r, "steamapps"), "libraryfolders.vdf");
            if (!File.Exists(lf)) continue;
            try
            {
                Vdf v = Vdf.Parse(File.ReadAllText(lf, Encoding.UTF8));
                foreach (Vdf c in v.Children)
                {
                    string p = c.Value ?? c.Str("path");
                    if (!string.IsNullOrEmpty(p) && c.Name != "TimeNextStatsReport" && c.Name != "ContentStatsID") AddLib(libs, Path.Combine(p, "steamapps"));
                }
            }
            catch (Exception e) { Console.WriteLine(F(READ_FAILED, lf, e.Message)); }
        }
        foreach (string l in libs) if (File.Exists(Path.Combine(l, acfName))) return l;
        if (Quiet) throw new PatchError(T(NOT_FOUND_QUIET));
        while (true)
        {
            Console.WriteLine(F(NOT_FOUND, acfName));
            Console.WriteLine(T(ASK_PATH));
            string s = Console.ReadLine();
            if (s == null) throw new PatchError(T(NO_PATH));
            s = s.Trim().Trim('"');
            if (s.Length > 0 && File.Exists(Path.Combine(s, acfName))) return Path.GetFullPath(s);
            if (s.Length > 0 && File.Exists(Path.Combine(Path.Combine(s, "steamapps"), acfName))) return Path.GetFullPath(Path.Combine(s, "steamapps"));
        }
    }

    static string RegistryValue(string key, string name)
    {
        try { return Microsoft.Win32.Registry.GetValue(key, name, null) as string; } catch { return null; }
    }

    static void AddRoot(List<string> list, string p)
    {
        if (string.IsNullOrEmpty(p)) return;
        try { p = Path.GetFullPath(p.Replace('/', Path.DirectorySeparatorChar)); } catch { return; }
        foreach (string x in list) if (string.Equals(x, p, StringComparison.OrdinalIgnoreCase)) return;
        list.Add(p);
    }

    static void AddLib(List<string> list, string p) { AddRoot(list, p); }

    // ---- Epic Games Launcher ----
    // The phone leaves in <game>\GameCourier the build manifest, a .mancpn and the old launcher's entry (egl.item, with
    // @@INSTALL@@ in place of the game folder). Which launcher is installed is read from the registry:
    //  - the new launcher (2026, installed per user in %LOCALAPPDATA%\Epic Games\Launcher) names its data folder in
    //    HKCU\Software\Epic Games\EpicGamesLauncher\AppDataPath and lists installed games in installations.jsonl there,
    //    one JSON object per line, appended; the build manifest goes to <game>\.egstore\<installationId>.manifest;
    //  - the old launcher keeps a {GUID}.item per game in <AppDataPath from HKLM>\Manifests (by default
    //    %PROGRAMDATA%\Epic\EpicGamesLauncher\Data\Manifests) and .manifest + .mancpn in <game>\.egstore, as Legendary's EGL sync writes them.

    const string EGL_INSTALL = "@@INSTALL@@";
    const string EGL_KEY = "Software\\Epic Games\\EpicGamesLauncher";

    static string RegValue(RegistryHive hive, RegistryView view, string key, string name)
    {
        try
        {
            using (RegistryKey root = RegistryKey.OpenBaseKey(hive, view))
            using (RegistryKey k = root.OpenSubKey(key))
                return k == null ? null : k.GetValue(name) as string;
        }
        catch { return null; }
    }

    /** Data folder of the new launcher, or null. */
    static string NewLauncherData()
    {
        string p = RegValue(RegistryHive.CurrentUser, RegistryView.Default, EGL_KEY, "AppDataPath");
        return !string.IsNullOrEmpty(p) && Directory.Exists(p) ? p : null;
    }

    /** Manifests folder of the old launcher, or null. */
    static string OldLauncherManifests()
    {
        string d = RegValue(RegistryHive.LocalMachine, RegistryView.Registry32, EGL_KEY, "AppDataPath");
        if (string.IsNullOrEmpty(d)) d = RegValue(RegistryHive.LocalMachine, RegistryView.Registry64, EGL_KEY, "AppDataPath");
        if (string.IsNullOrEmpty(d))
            d = Path.Combine(Path.Combine(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "Epic"), "EpicGamesLauncher"), "Data");
        string m = Path.Combine(d, "Manifests");
        return Directory.Exists(m) ? m : null;
    }

    static int AddToEpicLauncher(string dir, string dataArg, string newDataArg)
    {
        dir = dir.TrimEnd('\\', '/');
        string tools = Path.Combine(dir, "GameCourier");
        string template = Path.Combine(tools, "egl.item"), manifest = Path.Combine(tools, "egl.manifest"), mancpn = Path.Combine(tools, "egl.mancpn");
        if (!File.Exists(template) || !File.Exists(manifest) || !File.Exists(mancpn)) throw new PatchError(T(EGL_NO_DATA));
        string item = File.ReadAllText(template, Encoding.UTF8);
        string app = JsonStr(item, "AppName"), guid = JsonStr(item, "InstallationGuid");
        string name = JsonStr(item, "DisplayName"), exe = JsonStr(item, "LaunchExecutable");
        if (string.IsNullOrEmpty(app) || guid == null || !Regex.IsMatch(guid, "^[0-9A-F]{32}$")) throw new PatchError(T(EGL_NO_DATA));
        Console.WriteLine(F(EGL_HEADER, string.IsNullOrEmpty(name) ? app : name, dir));
        Console.WriteLine();
        if (!string.IsNullOrEmpty(exe) && !File.Exists(Path.Combine(dir, exe.Replace('/', Path.DirectorySeparatorChar).Replace('\\', Path.DirectorySeparatorChar))))
            throw new PatchError(F(EGL_EXE_MISSING, exe));

        // --egl-data / --egl-new-data (tests) name the folders instead of the registry.
        string newData = newDataArg, data = dataArg;
        if (newData == null && data == null)
        {
            newData = NewLauncherData();
            if (newData == null) data = OldLauncherManifests();
        }
        if (newData != null) return AddToNewLauncher(dir, tools, item, manifest, app, guid, newData);
        if (data == null || !Directory.Exists(data)) throw new PatchError(T(EGL_NOT_INSTALLED));
        WaitForLauncherToClose();

        // Entries of the same game: one for this folder is replaced quietly, one for another folder only if the user agrees.
        string target = Path.Combine(data, guid + ".item");
        List<string> stale = new List<string>();
        foreach (string f in Directory.GetFiles(data, "*.item"))
        {
            string other;
            try { other = File.ReadAllText(f, Encoding.UTF8); } catch { continue; }
            if (JsonStr(other, "AppName") != app || SamePath(f, target)) continue;
            string loc = JsonStr(other, "InstallLocation") ?? "";
            if (!SamePath(loc, dir))
            {
                if (!Quiet)
                {
                    Console.WriteLine(F(EGL_REPLACE, loc));
                    string answer = Console.ReadLine();
                    if (answer == null || !answer.Trim().StartsWith("y", StringComparison.OrdinalIgnoreCase))
                    {
                        Console.WriteLine(T(EGL_CANCELLED));
                        return 1;
                    }
                }
            }
            stale.Add(f);
        }

        string egstore = Path.Combine(dir, ".egstore");
        try
        {
            Directory.CreateDirectory(egstore);
            File.Copy(manifest, Path.Combine(egstore, guid + ".manifest"), true);
            File.Copy(mancpn, Path.Combine(egstore, guid + ".mancpn"), true);
        }
        catch (UnauthorizedAccessException) { throw new PatchError(F(EGL_ACCESS, egstore)); }

        string text = item.Replace(EGL_INSTALL, JsonEscape(dir));
        try
        {
            string tmp = target + ".tmp";
            File.WriteAllText(tmp, text, new UTF8Encoding(false));
            if (File.Exists(target)) File.Delete(target);
            File.Move(tmp, target);
            foreach (string f in stale) File.Delete(f);
        }
        catch (UnauthorizedAccessException) { throw new PatchError(F(EGL_ACCESS, data)); }
        Console.WriteLine(T(EGL_DONE));
        return 0;
    }

    static int AddToNewLauncher(string dir, string tools, string item, string manifest, string app, string guid, string data)
    {
        string list = Path.Combine(data, "installations.jsonl");
        if (!File.Exists(list)) throw new PatchError(F(EGL_NO_LIST, data));
        string ns = JsonStr(item, "CatalogNamespace") ?? "", itemId = JsonStr(item, "CatalogItemId") ?? "";
        string version = JsonStr(item, "AppVersionString") ?? "", exe = JsonStr(item, "LaunchExecutable") ?? "", cmd = JsonStr(item, "LaunchCommand") ?? "";
        if (ns.Length == 0 || itemId.Length == 0 || version.Length == 0) throw new PatchError(T(EGL_NO_DATA));
        WaitForLauncherToClose();

        // The last line of each installation is its state. This game in this folder keeps its installation;
        // in another folder it is removed (a "deleted" line, as the launcher writes) if the user agrees.
        List<string> order = new List<string>();
        Dictionary<string, string> last = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (string line in File.ReadAllLines(list, Encoding.UTF8))
        {
            string id = JsonStr(line, "installationId");
            if (string.IsNullOrEmpty(id)) continue;
            if (!last.ContainsKey(id)) order.Add(id);
            last[id] = line;
        }
        string useId = null;
        List<string> remove = new List<string>();
        foreach (string id in order)
        {
            string line = last[id];
            if (Regex.IsMatch(line, "\"deleted\"\\s*:\\s*true")) continue;
            if (JsonStr(line, "artifactId") != app || JsonStr(line, "namespace") != ns) continue;
            string other = (JsonStr(line, "dir") ?? "").TrimEnd('\\', '/');
            if (SamePath(other, dir)) { useId = id; continue; }
            if (!Quiet)
            {
                Console.WriteLine(F(EGL_REPLACE, other));
                string answer = Console.ReadLine();
                if (answer == null || !answer.Trim().StartsWith("y", StringComparison.OrdinalIgnoreCase))
                {
                    Console.WriteLine(T(EGL_CANCELLED));
                    return 1;
                }
            }
            remove.Add(id);
        }
        if (useId == null) useId = guid;
        remove.Remove(useId);   // a copy of this folder registered elsewhere has the same id: the new line replaces it

        string now = DateTime.UtcNow.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", System.Globalization.CultureInfo.InvariantCulture);
        StringBuilder add = new StringBuilder();
        foreach (string id in remove)
            add.Append("{\"installationId\":").Append(JsonQuote(id)).Append(",\"deleted\":true,\"writtenAt\":").Append(JsonQuote(now)).Append("}\n");
        add.Append("{\"installationId\":").Append(JsonQuote(useId)).Append(",\"complete\":true,\"dir\":").Append(JsonQuote(dir))
            .Append(",\"platform\":\"Windows\",\"namespace\":").Append(JsonQuote(ns)).Append(",\"itemId\":").Append(JsonQuote(itemId))
            .Append(",\"artifactId\":").Append(JsonQuote(app)).Append(",\"version\":").Append(JsonQuote(version))
            .Append(",\"tags\":[\"\"],\"sidecar\":{\"revision\":0},\"launchCommand\":").Append(JsonQuote(cmd))
            .Append(",\"launchExecutable\":").Append(JsonQuote(exe)).Append(",\"writtenAt\":").Append(JsonQuote(now)).Append("}\n");

        string egstore = Path.Combine(dir, ".egstore");
        try
        {
            Directory.CreateDirectory(egstore);
            File.Copy(manifest, Path.Combine(egstore, useId + ".manifest"), true);
        }
        catch (UnauthorizedAccessException) { throw new PatchError(F(EGL_ACCESS, egstore)); }

        string backup = Path.Combine(tools, "installations.jsonl.backup");
        try
        {
            File.Copy(list, backup, true);
            byte[] old = File.ReadAllBytes(list);
            string text = add.ToString();
            if (old.Length > 0 && old[old.Length - 1] != (byte)'\n') text = "\n" + text;
            byte[] bytes = new UTF8Encoding(false).GetBytes(text);
            using (FileStream fs = new FileStream(list, FileMode.Append, FileAccess.Write)) fs.Write(bytes, 0, bytes.Length);
        }
        catch (UnauthorizedAccessException) { throw new PatchError(F(EGL_ACCESS, list)); }
        Console.WriteLine(T(EGL_DONE));
        Console.WriteLine(F(EGL_BACKUP, backup, list));
        return 0;
    }

    /** A JSON string as the new launcher writes it: quotes, backslashes and control characters escaped, the rest as is. */
    static string JsonQuote(string s)
    {
        StringBuilder b = new StringBuilder("\"");
        foreach (char c in s)
        {
            if (c == '"') b.Append("\\\"");
            else if (c == '\\') b.Append("\\\\");
            else if (c < 0x20) b.Append("\\u").Append(((int)c).ToString("x4"));
            else b.Append(c);
        }
        return b.Append('"').ToString();
    }

    static void WaitForLauncherToClose()
    {
        while (true)
        {
            Process[] ps;
            try { ps = Process.GetProcessesByName("EpicGamesLauncher"); } catch { return; }
            if (ps.Length == 0) return;
            if (Quiet) throw new PatchError(T(EGL_RUNNING_QUIET));
            Console.WriteLine(T(EGL_RUNNING));
            Console.ReadLine();
        }
    }

    static bool SamePath(string a, string b)
    {
        try { a = Path.GetFullPath(a); b = Path.GetFullPath(b); } catch { }
        return string.Equals(a.TrimEnd('\\', '/'), b.TrimEnd('\\', '/'), StringComparison.OrdinalIgnoreCase);
    }

    /** A string field of a launcher entry; enough for the flat JSON the launcher and the phone write. */
    static string JsonStr(string json, string key)
    {
        Match m = Regex.Match(json, "\"" + Regex.Escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        if (!m.Success) return null;
        string s = m.Groups[1].Value;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.Length; i++)
        {
            char c = s[i];
            if (c != '\\' || i + 1 >= s.Length) { b.Append(c); continue; }
            char e = s[++i];
            if (e == 'n') b.Append('\n');
            else if (e == 'r') b.Append('\r');
            else if (e == 't') b.Append('\t');
            else if (e == 'b') b.Append('\b');
            else if (e == 'f') b.Append('\f');
            else if (e == 'u' && i + 4 < s.Length) { b.Append((char)Convert.ToInt32(s.Substring(i + 1, 4), 16)); i += 4; }
            else b.Append(e);
        }
        return b.ToString();
    }

    static string JsonEscape(string s)
    {
        StringBuilder b = new StringBuilder();
        foreach (char c in s)
        {
            if (c == '"') b.Append("\\\"");
            else if (c == '\\') b.Append("\\\\");
            else if (c < 0x20 || c > 0x7E) b.Append("\\u").Append(((int)c).ToString("x4"));
            else b.Append(c);
        }
        return b.ToString();
    }

    static void WaitForSteamToClose()
    {
        while (true)
        {
            Process[] ps;
            try { ps = Process.GetProcessesByName("steam"); } catch { return; }
            if (ps.Length == 0) return;
            if (Quiet) throw new PatchError(T(STEAM_RUNNING_QUIET));
            Console.WriteLine(T(STEAM_RUNNING));
            Console.ReadLine();
        }
    }

    static string InstalledManifest(Vdf acf, string depot)
    {
        Vdf inst = acf.Get("InstalledDepots");
        Vdf e = inst != null ? inst.Get(depot) : null;
        string cur = e != null ? e.Str("manifest") : null;
        return string.IsNullOrEmpty(cur) ? "0" : cur;
    }

    static bool AlreadyUpdated(Plan plan, Vdf acf)
    {
        if (acf.Str("buildid") != plan.ToBuild) return false;
        foreach (DepotItem d in plan.Depots) if (InstalledManifest(acf, d.Id) != d.NewGid) return false;
        return true;
    }

    /**
     * The depots of the plan this computer lacks, when it already has the new build of every other one: then only
     * they are installed. Null otherwise, or when the plan does not say which depot each file is from.
     */
    static List<string> MissingDepotsOnly(Plan plan, Vdf acf)
    {
        if (acf.Str("buildid") != plan.ToBuild) return null;
        List<string> missing = new List<string>();
        foreach (DepotItem d in plan.Depots)
        {
            string cur = InstalledManifest(acf, d.Id);
            if (cur == d.NewGid) continue;
            // only depots the phone added (a DLC): a depot the other computer had is not this one's to install
            if (cur == "0" && d.OldGid == "0") { missing.Add(d.Id); continue; }
            return null;
        }
        if (missing.Count == 0) return null;
        foreach (FileItem f in plan.Files) if (f.Depot == null) return null;
        return missing;
    }

    /** The plan cut down to these depots: their files only, nothing deleted, from the build the computer has. */
    static Plan OnlyDepots(Plan plan, List<string> ids)
    {
        Plan p = new Plan();
        p.AppId = plan.AppId; p.InstallDir = plan.InstallDir; p.Name = plan.Name;
        p.FromBuild = plan.ToBuild; p.ToBuild = plan.ToBuild;
        p.LangFrom = plan.LangFrom; p.LangTo = plan.LangTo;
        p.DataSize = plan.DataSize;
        foreach (DepotItem d in plan.Depots) if (ids.Contains(d.Id)) p.Depots.Add(d);
        foreach (FileItem f in plan.Files) if (ids.Contains(f.Depot)) p.Files.Add(f);
        p.Dirs.AddRange(plan.Dirs);   // a folder that is there already stays as it is
        return p;
    }

    static void CheckVersion(Plan plan, Vdf acf)
    {
        bool allOld = true;
        foreach (DepotItem d in plan.Depots) if (InstalledManifest(acf, d.Id) != d.OldGid) allOld = false;
        if (!allOld || acf.Str("buildid") != plan.FromBuild)
            throw new PatchError(F(OTHER_VERSION, acf.Str("buildid"), plan.FromBuild, plan.AppId));
    }

    static void CheckFreeSpace(Plan plan, string gameDir)
    {
        long need = 64L << 20;
        foreach (FileItem f in plan.Files) need += f.Size;
        try
        {
            long free = new DriveInfo(Path.GetPathRoot(gameDir)).AvailableFreeSpace;
            if (free < need)
                throw new PatchError(F(NO_SPACE, Path.GetPathRoot(gameDir), Size(need), Size(free)));
        }
        catch (PatchError) { throw; }
        catch (Exception) { }
    }

    /** Fails early, before anything changes, when a file to replace is open (the game is running). */
    static void CheckNotLocked(Plan plan, string gameDir)
    {
        List<string> paths = new List<string>();
        foreach (FileItem f in plan.Files) paths.Add(Path.Combine(gameDir, f.Path));
        foreach (string d in plan.Dels) paths.Add(Path.Combine(gameDir, d));
        foreach (string p in paths)
        {
            if (!File.Exists(p)) continue;
            ClearReadOnly(p);
            try { using (new FileStream(p, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) { } }
            catch (IOException) { throw new PatchError(F(LOCKED, p)); }
            catch (UnauthorizedAccessException) { throw new PatchError(F(NO_WRITE_FILE, p)); }
        }
    }

    static void CheckWritable(string gameDir)
    {
        string probe = Path.Combine(gameDir, "gamecourier_write_test.tmp");
        try
        {
            File.WriteAllText(probe, "test");
            File.Delete(probe);
        }
        catch (UnauthorizedAccessException)
        {
            throw new PatchError(F(NO_WRITE_DIR, gameDir, T(FILE_BAT)));
        }
        catch (IOException e)
        {
            throw new PatchError(F(CANT_WRITE_DIR, gameDir, e.Message));
        }
    }

    static void ClearReadOnly(string p)
    {
        try
        {
            FileAttributes a = File.GetAttributes(p);
            if ((a & FileAttributes.ReadOnly) != 0) File.SetAttributes(p, a & ~FileAttributes.ReadOnly);
        }
        catch { }
    }

    // --------------------------------------------------------------- build

    static void Build(Plan plan, string dir, string dataPath, string gameDir)
    {
        foreach (string d in plan.Dirs) Directory.CreateDirectory(Path.Combine(gameDir, d));
        long total = 0, done = 0;
        foreach (FileItem f in plan.Files) total += f.Size;
        List<string> problems = new List<string>();
        List<string> created = new List<string>();
        bool localDiffers = false, dataBroken = false;
        Dictionary<string, FileStream> sources = new Dictionary<string, FileStream>(StringComparer.OrdinalIgnoreCase);
        Stopwatch tick = Stopwatch.StartNew();
        byte[] buf = new byte[1 << 20];
        using (FileStream data = new FileStream(dataPath, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16))
        {
            try
            {
              try
              {
                foreach (FileItem f in plan.Files)
                {
                    string target = Path.Combine(gameDir, f.Path);
                    string tmp = target + ".sdlnew";
                    string parent = Path.GetDirectoryName(tmp);
                    if (!string.IsNullOrEmpty(parent)) Directory.CreateDirectory(parent);
                    created.Add(tmp);
                    string problem = null;
                    using (SHA1 sha = SHA1.Create())
                    using (FileStream w = new FileStream(tmp, FileMode.Create, FileAccess.ReadWrite, FileShare.None, 1 << 16))
                    {
                        w.SetLength(f.Size);
                        long pos = 0;
                        bool contiguous = true;
                        foreach (Part p in f.Parts)
                        {
                            if (p.Len > buf.Length) buf = new byte[p.Len];
                            FileStream src;
                            if (p.FromData) src = data;
                            else
                            {
                                string sp = Path.Combine(gameDir, p.Src);
                                if (!sources.TryGetValue(sp, out src))
                                {
                                    if (!File.Exists(sp)) { problem = F(MISSING_SRC, p.Src); localDiffers = true; break; }
                                    if (sources.Count >= 32) { foreach (FileStream s in sources.Values) s.Dispose(); sources.Clear(); }
                                    src = new FileStream(sp, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16);
                                    sources[sp] = src;
                                }
                            }
                            src.Position = p.SrcOff;
                            int got = ReadFully(src, buf, p.Len);
                            if (got != p.Len || Adler32(buf, p.Len) != p.Adler)
                            {
                                if (p.FromData) { problem = T(DATA_BROKEN); dataBroken = true; }
                                else { problem = F(LOCAL_DIFFERS, p.Src, plan.FromBuild); localDiffers = true; }
                                break;
                            }
                            w.Position = p.Dest;
                            w.Write(buf, 0, p.Len);
                            if (contiguous && p.Dest == pos) { sha.TransformBlock(buf, 0, p.Len, null, 0); pos += p.Len; }
                            else contiguous = false;
                            done += p.Len;
                            if (tick.ElapsedMilliseconds > 500) { Progress(T(BUILDING), done, total); tick.Restart(); }
                        }
                        if (problem == null && f.Sha != "-")
                        {
                            string gotHash;
                            if (contiguous && pos == f.Size)
                            {
                                sha.TransformFinalBlock(buf, 0, 0);
                                gotHash = Hex(sha.Hash);
                            }
                            else
                            {
                                w.Flush();
                                w.Position = 0;
                                using (SHA1 full = SHA1.Create()) gotHash = Hex(full.ComputeHash(w));
                            }
                            if (!string.Equals(gotHash, f.Sha, StringComparison.OrdinalIgnoreCase)) problem = T(HASH_MISMATCH);
                        }
                    }
                    if (problem != null) problems.Add(f.Path + ": " + problem);
                }
              }
              catch (Exception e)
              {
                  foreach (FileStream s in sources.Values) s.Dispose();
                  sources.Clear();
                  foreach (string t in created) { try { File.Delete(t); } catch { } }
                  if (e is UnauthorizedAccessException)
                      throw new PatchError(T(NO_WRITE_BUILD));
                  if (e is IOException)
                      throw new PatchError(F(DISK_ERROR, e.Message));
                  throw;
              }
            }
            finally
            {
                foreach (FileStream s in sources.Values) s.Dispose();
            }
        }
        Progress(T(BUILDING), total, total);
        Console.WriteLine();
        if (problems.Count > 0)
        {
            foreach (string t in created) { try { File.Delete(t); } catch { } }
            Console.WriteLine();
            for (int i = 0; i < Math.Min(10, problems.Count); i++) Console.WriteLine("  " + problems[i]);
            if (problems.Count > 10) Console.WriteLine(F(AND_MORE, problems.Count - 10));
            string hint = dataBroken
                ? T(HINT_COPY)
                : localDiffers
                    ? F(HINT_LOCAL, plan.FromBuild)
                    : T(HINT_MANIFEST);
            throw new PatchError(F(FAILED_FILES, problems.Count, hint));
        }
        Console.WriteLine(F(ALL_BUILT, plan.Files.Count));
    }

    static int ReadFully(Stream s, byte[] b, int len)
    {
        int p = 0;
        while (p < len)
        {
            int n = s.Read(b, p, len - p);
            if (n <= 0) break;
            p += n;
        }
        return p;
    }

    /** Adler-32 with seed 0, as Steam uses for chunk checksums. */
    static uint Adler32(byte[] b, int len)
    {
        uint a = 0, s = 0;
        int i = 0;
        while (i < len)
        {
            int n = Math.Min(3800, len - i);
            for (int k = 0; k < n; k++) { a += b[i++]; s += a; }
            a %= 65521;
            s %= 65521;
        }
        return (s << 16) | a;
    }

    // ---------------------------------------------------------------- swap

    static void Swap(Plan plan, string gameDir)
    {
        int moved = 0;
        foreach (FileItem f in plan.Files)
        {
            string target = Path.Combine(gameDir, f.Path);
            string tmp = target + ".sdlnew";
            if (!File.Exists(tmp)) continue;
            if (File.Exists(target)) { ClearReadOnly(target); File.Delete(target); }
            File.Move(tmp, target);
            moved++;
        }
        int deleted = 0;
        foreach (string d in plan.Dels)
        {
            string p = Path.Combine(gameDir, d);
            if (!File.Exists(p)) continue;
            ClearReadOnly(p);
            try { File.Delete(p); deleted++; }
            catch (Exception e) { Console.WriteLine(F(DELETE_FAILED, p, e.Message)); }
        }
        Console.WriteLine(F(REPLACED, moved, deleted));
    }

    static void UpdateAcf(Plan plan, Vdf acf, string acfPath, string dir)
    {
        string backup = Path.Combine(dir, "appmanifest_" + plan.AppId + "_" + plan.FromBuild + ".acf.backup");
        if (!File.Exists(backup)) File.Copy(acfPath, backup);
        acf.Set("StateFlags", "4");
        acf.Set("buildid", plan.ToBuild);
        acf.Set("LastUpdated", ((long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds).ToString());
        acf.Set("UpdateResult", "0");
        acf.Set("StagingSize", "0");
        acf.Set("BytesToDownload", "0");
        acf.Set("BytesDownloaded", "0");
        acf.Set("BytesToStage", "0");
        acf.Set("BytesStaged", "0");
        acf.Set("TargetBuildID", "0");
        Vdf inst = acf.Get("InstalledDepots");
        if (inst == null) { inst = new Vdf("InstalledDepots", null); acf.Children.Add(inst); }
        foreach (DepotItem d in plan.Depots)
        {
            Vdf e = inst.Get(d.Id);
            if (e == null) { e = new Vdf(d.Id, null); inst.Children.Add(e); }
            e.Set("manifest", d.NewGid);
            e.Set("size", d.Size);
            if (d.Dlc != "0" && e.Get("dlcappid") == null) e.Set("dlcappid", d.Dlc);
        }
        long sum = 0;
        foreach (Vdf e in inst.Children) { long v; if (long.TryParse(e.Str("size"), out v)) sum += v; }
        if (sum > 0) acf.Set("SizeOnDisk", sum.ToString());
        List<string> enabled = EnableDlc(plan, acf);
        string oldLang = LanguageToFix(plan, acf);
        if (oldLang != null)
        {
            foreach (string name in new string[] { "UserConfig", "MountedConfig" })
            {
                Vdf sec = acf.Get(name);
                if (sec == null) { sec = new Vdf(name, null); acf.Children.Add(sec); }
                sec.Set("language", plan.LangTo);
            }
        }
        string tmp = acfPath + ".sdlnew";
        File.WriteAllText(tmp, acf.ToText(), new UTF8Encoding(false));
        ClearReadOnly(acfPath);
        File.Replace(tmp, acfPath, null);
        Console.WriteLine(F(ACF_UPDATED, Path.GetFileName(backup)));
        if (oldLang != null) Console.WriteLine(F(LANG_FIXED, oldLang, plan.LangTo));
        if (enabled.Count > 0) Console.WriteLine(F(DLC_ENABLED, string.Join(", ", enabled.ToArray())));
    }

    /**
     * A DLC whose files the update brings must not stay switched off in Steam (DisabledDLC, the box unticked in the
     * game's properties): its appid leaves that list. An optional DLC (Counter-Strike 2 Workshop Tools), which Steam
     * does not download by itself, must also be listed in "optionaldlc", as Steam does when its box is ticked:
     * without that Steam deletes its files. Returns the DLC switched on.
     */
    static List<string> EnableDlc(Plan plan, Vdf acf)
    {
        List<string> dlc = new List<string>(), optional = new List<string>();
        foreach (DepotItem d in plan.Depots)
        {
            if (d.Dlc == "0") continue;
            if (!dlc.Contains(d.Dlc)) dlc.Add(d.Dlc);
            if (d.Optional && !optional.Contains(d.Dlc)) optional.Add(d.Dlc);
        }
        List<string> enabled = new List<string>();
        foreach (string name in new string[] { "UserConfig", "MountedConfig" })
        {
            Vdf sec = acf.Get(name);
            if (sec == null)
            {
                if (optional.Count == 0) continue;
                sec = new Vdf(name, null);
                acf.Children.Add(sec);
            }
            Vdf off = sec.Get("DisabledDLC");
            if (off != null && off.Value != null)
            {
                List<string> keep = new List<string>();
                foreach (string x in off.Value.Split(','))
                {
                    string id = x.Trim();
                    if (id.Length == 0) continue;
                    if (dlc.Contains(id)) { if (!enabled.Contains(id)) enabled.Add(id); }
                    else keep.Add(id);
                }
                if (keep.Count == 0) sec.Children.Remove(off);
                else off.Value = string.Join(",", keep.ToArray());
            }
            if (optional.Count > 0)
            {
                Vdf on = sec.Get("optionaldlc");
                List<string> list = new List<string>();
                if (on != null && on.Value != null) foreach (string x in on.Value.Split(',')) if (x.Trim().Length > 0) list.Add(x.Trim());
                foreach (string id in optional)
                {
                    if (list.Contains(id)) continue;
                    list.Add(id);
                    if (!enabled.Contains(id)) enabled.Add(id);
                }
                if (on == null) sec.Children.Add(new Vdf("optionaldlc", string.Join(",", list.ToArray())));
                else on.Value = string.Join(",", list.ToArray());
            }
        }
        return enabled;
    }

    /** An optional DLC of the plan that is installed but missing from "optionaldlc": Steam would delete its files. */
    static bool OptionalDlcMissing(Plan plan, Vdf acf)
    {
        foreach (DepotItem d in plan.Depots)
        {
            if (!d.Optional || d.Dlc == "0") continue;
            foreach (string name in new string[] { "UserConfig", "MountedConfig" })
            {
                Vdf sec = acf.Get(name);
                Vdf on = sec != null ? sec.Get("optionaldlc") : null;
                bool listed = false;
                if (on != null && on.Value != null) foreach (string x in on.Value.Split(',')) if (x.Trim() == d.Dlc) listed = true;
                if (!listed) return true;
            }
        }
        return false;
    }

    /** The appmanifest's language when the plan says Steam would delete the game with it, otherwise null. */
    static string LanguageToFix(Plan plan, Vdf acf)
    {
        if (plan.LangTo == null) return null;
        foreach (string name in new string[] { "MountedConfig", "UserConfig" })
        {
            Vdf sec = acf.Get(name);
            string l = sec != null ? sec.Str("language") : null;
            if (!string.IsNullOrEmpty(l) && !string.Equals(l, plan.LangTo, StringComparison.OrdinalIgnoreCase)) return l;
        }
        return null;
    }

    // ------------------------------------------------------------ workshop

    static int InstallWorkshop(string dir, string steamappsArg)
    {
        string appId = null, name = null, account = null;
        List<WsItem> items = new List<WsItem>();
        Dictionary<string, WsItem> byId = new Dictionary<string, WsItem>();
        bool end = false;
        foreach (string raw in File.ReadAllLines(Path.Combine(dir, "workshop.txt"), Encoding.UTF8))
        {
            if (raw.Length == 0) continue;
            string[] f = raw.Split('\t');
            switch (f[0])
            {
                case "GAMECOURIER-WORKSHOP": if (f[1] != "1") throw new PatchError(F(FORMAT, f[1])); break;
                case "APP": appId = f[1]; name = f.Length > 3 ? f[3] : f[2]; break;
                case "ACCOUNT": account = f[1]; break;
                case "ITEM":
                {
                    WsItem it = new WsItem();
                    it.Id = f[1]; it.Manifest = f[2]; it.TimeUpdated = f[3]; it.Size = long.Parse(f[4]); it.Title = f.Length > 5 ? f[5] : f[1];
                    // an old item kept as one web file: manifest -1 and the file's handle, as Steam writes them
                    it.Ugc = f.Length > 6 && f[6].Length > 0 ? f[6] : null;
                    items.Add(it); byId[it.Id] = it;
                    break;
                }
                case "F": { WsFile w = new WsFile(); w.Size = long.Parse(f[2]); w.Sha = f[3]; w.Path = Safe(f[4]); byId[f[1]].Files.Add(w); break; }
                case "D": byId[f[1]].Dirs.Add(Safe(f[2])); break;
                case "END": end = true; break;
            }
        }
        if (!end || appId == null) throw new PatchError(T(WS_LIST_BROKEN));
        Console.WriteLine(F(WS_HEADER, name, items.Count));
        foreach (WsItem it in items) Console.WriteLine("  " + it.Title + " (" + it.Id + ", " + Size(it.Size) + ")");
        Console.WriteLine();
        string steamapps = FindSteamapps(appId, steamappsArg);
        Console.WriteLine(F(LIBRARY, steamapps));
        WaitForSteamToClose();

        string wsRoot = Path.Combine(steamapps, "workshop");
        string content = Path.Combine(Path.Combine(wsRoot, "content"), appId);
        long need = 64L << 20, total = 0;
        foreach (WsItem it in items) foreach (WsFile w in it.Files)
        {
            string src = Path.Combine(Path.Combine(dir, it.Id), w.Path);
            if (!File.Exists(src) || new FileInfo(src).Length != w.Size) throw new PatchError(F(WS_MISSING, Path.Combine(it.Id, w.Path)));
            need += w.Size; total += w.Size;
        }
        try
        {
            long free = new DriveInfo(Path.GetPathRoot(Path.GetFullPath(steamapps))).AvailableFreeSpace;
            if (free < need) throw new PatchError(F(NO_SPACE, Path.GetPathRoot(Path.GetFullPath(steamapps)), Size(need), Size(free)));
        }
        catch (PatchError) { throw; }
        catch (Exception) { }
        Directory.CreateDirectory(content);

        // 1. Every item is copied next to its place and checked file by file; nothing installed changes until all are right.
        long done = 0;
        try
        {
            foreach (WsItem it in items)
            {
                string tmp = Path.Combine(content, it.Id + ".sdlnew");
                if (Directory.Exists(tmp)) DeleteTree(tmp);
                Directory.CreateDirectory(tmp);
                foreach (string d in it.Dirs) Directory.CreateDirectory(Path.Combine(tmp, d));
                foreach (WsFile w in it.Files)
                {
                    string src = Path.Combine(Path.Combine(dir, it.Id), w.Path), dst = Path.Combine(tmp, w.Path);
                    Directory.CreateDirectory(Path.GetDirectoryName(dst));
                    string got = CopyHashed(src, dst, done, total);
                    done += w.Size;
                    if (w.Sha != "-" && got != w.Sha) throw new PatchError(F(WS_BAD_FILE, Path.Combine(it.Id, w.Path)));
                }
            }
            Progress(T(WS_COPYING), total, total);
            Console.WriteLine();
        }
        catch
        {
            foreach (WsItem it in items) { string tmp = Path.Combine(content, it.Id + ".sdlnew"); try { if (Directory.Exists(tmp)) DeleteTree(tmp); } catch { } }
            throw;
        }

        // 2. The checked copies take the place of the old versions.
        foreach (WsItem it in items)
        {
            string target = Path.Combine(content, it.Id), tmp = target + ".sdlnew", old = target + ".sdlold";
            if (Directory.Exists(old)) DeleteTree(old);
            if (Directory.Exists(target)) Directory.Move(target, old);
            Directory.Move(tmp, target);
            try { if (Directory.Exists(old)) DeleteTree(old); }
            catch (Exception e) { Console.WriteLine(F(DELETE_FAILED, old, e.Message)); }
        }

        // 3. Steam's list of the game's Workshop items.
        UpdateWorkshopAcf(wsRoot, appId, account, items, dir);
        Console.WriteLine();
        Console.WriteLine(F(WS_DONE, items.Count));
        Console.WriteLine(T(WS_CAN_DELETE));
        return 0;
    }

    /** Copies a file and returns the SHA-1 of what was written, read back from the disk. */
    static string CopyHashed(string src, string dst, long doneBefore, long total)
    {
        byte[] buf = new byte[1 << 20];
        using (FileStream i = new FileStream(src, FileMode.Open, FileAccess.Read, FileShare.Read))
        using (FileStream o = new FileStream(dst, FileMode.Create, FileAccess.Write, FileShare.None))
        {
            int n;
            long copied = 0;
            while ((n = i.Read(buf, 0, buf.Length)) > 0)
            {
                o.Write(buf, 0, n);
                copied += n;
                if ((copied & ((64L << 20) - 1)) < n) Progress(T(WS_COPYING), doneBefore + copied, total);
            }
        }
        using (FileStream r = new FileStream(dst, FileMode.Open, FileAccess.Read, FileShare.Read))
        using (SHA1 sha = SHA1.Create())
            return Hex(sha.ComputeHash(r));
    }

    static void DeleteTree(string d)
    {
        foreach (string f in Directory.GetFiles(d, "*", SearchOption.AllDirectories)) ClearReadOnly(f);
        Directory.Delete(d, true);
    }

    static Vdf Section(Vdf parent, string name)
    {
        Vdf s = parent.Get(name);
        if (s == null) { s = new Vdf(name, null); parent.Children.Add(s); }
        return s;
    }

    static void UpdateWorkshopAcf(string wsRoot, string appId, string account, List<WsItem> items, string dir)
    {
        string path = Path.Combine(wsRoot, "appworkshop_" + appId + ".acf");
        string now = ((long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds).ToString();
        Vdf acf;
        string backup = null;
        if (File.Exists(path))
        {
            backup = Path.Combine(dir, "appworkshop_" + appId + ".acf.backup");
            if (!File.Exists(backup)) File.Copy(path, backup);
            acf = Vdf.Parse(File.ReadAllText(path, Encoding.UTF8));
        }
        else
        {
            acf = new Vdf("AppWorkshop", null);
            acf.Set("appid", appId);
            acf.Set("SizeOnDisk", "0");
            acf.Set("NeedsUpdate", "0");
            acf.Set("NeedsDownload", "0");
            acf.Set("TimeLastUpdated", "0");
            acf.Set("TimeLastFullCheck", "0");
            acf.Set("TimeLastAppRan", "0");
            acf.Set("LastBuildID", "0");
        }
        Vdf inst = Section(acf, "WorkshopItemsInstalled"), det = Section(acf, "WorkshopItemDetails");
        foreach (WsItem it in items)
        {
            Vdf e = Section(inst, it.Id);
            e.Set("size", it.Size.ToString());
            e.Set("timeupdated", it.TimeUpdated);
            e.Set("manifest", it.Manifest);
            if (it.Ugc != null) e.Set("ugchandle", it.Ugc);
            Vdf d = Section(det, it.Id);
            d.Set("manifest", it.Manifest);
            if (it.Ugc != null) d.Set("ugchandle", it.Ugc);
            d.Set("timeupdated", it.TimeUpdated);
            d.Set("timetouched", now);
            if (account != null) d.Set("subscribedby", account);
            d.Set("latest_timeupdated", it.TimeUpdated);
            d.Set("latest_manifest", it.Manifest);
        }
        long sum = 0;
        foreach (Vdf e in inst.Children) { long v; if (long.TryParse(e.Str("size"), out v)) sum += v; }
        acf.Set("SizeOnDisk", sum.ToString());
        acf.Set("TimeLastUpdated", now);
        Directory.CreateDirectory(wsRoot);
        string tmp = path + ".sdlnew";
        File.WriteAllText(tmp, acf.ToText(), new UTF8Encoding(false));
        if (File.Exists(path)) { ClearReadOnly(path); File.Replace(tmp, path, null); }
        else File.Move(tmp, path);
        Console.WriteLine(backup != null ? F(WS_ACF_UPDATED, Path.GetFileName(path), Path.GetFileName(backup)) : F(WS_ACF_CREATED, Path.GetFileName(path)));
    }

    // ---------------------------------------------------------------- misc

    static void Progress(string what, long done, long total)
    {
        int pct = total > 0 ? (int)(done * 100 / total) : 100;
        Console.Write("\r" + F(PROGRESS, what, pct, Size(done), Size(total)) + "    ");
    }

    static string Size(long b)
    {
        if (b >= 1L << 30) return (b / (double)(1L << 30)).ToString("0.00") + T(GB);
        if (b >= 1L << 20) return (b / (double)(1L << 20)).ToString("0.0") + T(MB);
        return (b / 1024) + T(KB);
    }

    static string Hex(byte[] b)
    {
        StringBuilder s = new StringBuilder(b.Length * 2);
        foreach (byte x in b) s.Append(x.ToString("x2"));
        return s.ToString();
    }
}

/** Minimal reader and writer for Steam's text KeyValues files (appmanifest, libraryfolders). */
sealed class Vdf
{
    public string Name, Value;
    public List<Vdf> Children = new List<Vdf>();

    public Vdf(string name, string value) { Name = name; Value = value; }

    public Vdf Get(string key)
    {
        foreach (Vdf c in Children) if (string.Equals(c.Name, key, StringComparison.OrdinalIgnoreCase)) return c;
        return null;
    }

    public string Str(string key)
    {
        Vdf c = Get(key);
        return c != null ? c.Value : null;
    }

    public void Set(string key, string value)
    {
        Vdf c = Get(key);
        if (c != null && c.Value != null) c.Value = value;
        else if (c == null) Children.Add(new Vdf(key, value));
    }

    public static Vdf Parse(string s)
    {
        int i = 0;
        if (s.Length > 0 && s[0] == '\uFEFF') i = 1;
        string name = Token(s, ref i);
        string brace = Token(s, ref i);
        if (name == null || brace != "{") throw new FormatException("not a KeyValues file");
        Vdf root = new Vdf(name, null);
        ReadChildren(s, ref i, root);
        return root;
    }

    static void ReadChildren(string s, ref int i, Vdf node)
    {
        while (true)
        {
            string key = Token(s, ref i);
            if (key == null || key == "}") return;
            string val = Token(s, ref i);
            if (val == null) return;
            if (val == "{")
            {
                Vdf c = new Vdf(key, null);
                ReadChildren(s, ref i, c);
                node.Children.Add(c);
            }
            else node.Children.Add(new Vdf(key, val));
            SkipConditional(s, ref i);
        }
    }

    static void SkipWs(string s, ref int i)
    {
        while (i < s.Length)
        {
            if (char.IsWhiteSpace(s[i])) { i++; continue; }
            if (s[i] == '/' && i + 1 < s.Length && s[i + 1] == '/') { while (i < s.Length && s[i] != '\n') i++; continue; }
            break;
        }
    }

    static void SkipConditional(string s, ref int i)
    {
        int j = i;
        while (j < s.Length && (s[j] == ' ' || s[j] == '\t')) j++;
        if (j < s.Length && s[j] == '[') { while (j < s.Length && s[j] != ']') j++; i = Math.Min(s.Length, j + 1); }
    }

    /** Returns a token; braces come back as "{" or "}" (quoted strings never collide because quotes are consumed). */
    static string Token(string s, ref int i)
    {
        SkipWs(s, ref i);
        if (i >= s.Length) return null;
        char c = s[i];
        if (c == '{' || c == '}') { i++; return c.ToString(); }
        StringBuilder b = new StringBuilder();
        if (c == '"')
        {
            i++;
            while (i < s.Length && s[i] != '"')
            {
                if (s[i] == '\\' && i + 1 < s.Length)
                {
                    char n = s[i + 1];
                    if (n == 'n') b.Append('\n');
                    else if (n == 't') b.Append('\t');
                    else b.Append(n);
                    i += 2;
                }
                else b.Append(s[i++]);
            }
            i++;
            string v = b.ToString();
            return v == "{" || v == "}" ? v + "\u0000" : v;
        }
        while (i < s.Length && !char.IsWhiteSpace(s[i]) && s[i] != '{' && s[i] != '}' && s[i] != '"') b.Append(s[i++]);
        return b.ToString();
    }

    public string ToText()
    {
        StringBuilder b = new StringBuilder();
        Write(b, 0);
        return b.ToString();
    }

    void Write(StringBuilder b, int depth)
    {
        string ind = new string('\t', depth);
        if (Value != null)
        {
            b.Append(ind).Append('"').Append(Esc(Name)).Append("\"\t\t\"").Append(Esc(Value)).Append("\"\n");
            return;
        }
        b.Append(ind).Append('"').Append(Esc(Name)).Append("\"\n").Append(ind).Append("{\n");
        foreach (Vdf c in Children) c.Write(b, depth + 1);
        b.Append(ind).Append("}\n");
    }

    static string Esc(string s)
    {
        return s.Replace("\u0000", "").Replace("\\", "\\\\").Replace("\"", "\\\"");
    }
}
