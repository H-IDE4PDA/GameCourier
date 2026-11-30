"""Generates PatchTool.java, which carries the Windows installer files (Steam updates, Epic Games Launcher) inside the app."""
import sys, os
here = os.path.dirname(os.path.abspath(__file__))
out = sys.argv[1]

def lit(text):
    parts = []
    for line in text.splitlines(keepends=True):
        s = []
        for ch in line:
            o = ord(ch)
            if ch == '\\': s.append('\\\\')
            elif ch == '"': s.append('\\"')
            elif ch == '\n': s.append('\\n')
            elif ch == '\r': s.append('\\r')
            elif ch == '\t': s.append('\\t')
            elif o < 32: raise SystemExit("control char in source")
            elif o >= 0x10000: raise SystemExit("character outside the BMP in source")
            elif o > 126: s.append('\\u%04x' % o)
            else: s.append(ch)
        parts.append('"' + ''.join(s) + '"')
    return '\n            + '.join(parts) if parts else '""'

def lit_parts(text, limit=30000):
    """The text as several literals: a class file keeps a string constant of at most 65535 bytes."""
    chunks, cur, size = [], [], 0
    for line in text.splitlines(keepends=True):
        n = len(line.encode('utf-8')) + line.count('\0')
        if cur and size + n > limit:
            chunks.append(''.join(cur)); cur, size = [], 0
        cur.append(line); size += n
    if cur: chunks.append(''.join(cur))
    return ',\n        '.join(lit(c) for c in chunks)

cs = open(os.path.join(here, 'apply.cs'), encoding='utf-8').read()
bat = open(os.path.join(here, 'install.bat'), encoding='ascii').read()
bat_epic = open(os.path.join(here, 'install_epic.bat'), encoding='ascii').read()
java = '''package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

/** Windows installer for Steam updates built by SteamPatch and for adding Epic games to Epic Games Launcher. Generated from patchtool/ by gen_patchtool.py; do not edit. */
public final class PatchTool {
    private PatchTool() { }

    private static final String BAT = %s;

    private static final String EPIC_BAT = %s;

    /** apply.cs, joined at run time from parts (a single string constant may not exceed 64 KB). */
    public static final String SOURCE = join(new String[] {
        %s
    });

    private static String join(String[] parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) b.append(p);
        return b.toString();
    }

    /** The .bat that builds and runs the installer; its messages come out in the phone's language. */
    public static String bat() { return BAT.replace("@LANG@", I18n.lang()); }

    public static String batName() { return t(S.FILE_BAT); }

    /** The .bat in an Epic game folder that adds the game to Epic Games Launcher (apply.cs --egl). */
    public static String epicBat() { return EPIC_BAT.replace("@LANG@", I18n.lang()); }

    public static String epicBatName() { return t(S.FILE_BAT_EPIC); }

    public static String readmeName() { return t(S.FILE_README_NAME); }

    public static String folderHintName() { return t(S.FILE_HINT_NAME); }

    /** Text of the hint file in the updates folder itself. */
    public static String folderHint() { return t(S.FILE_HINT); }

    public static String readme(String game, long from, long to) { return I18n.f(S.FILE_README_HEAD, game, from, to) + t(S.FILE_README); }

    /** Names of the help files in every language, so a folder never keeps two copies after the phone's language changes. */
    public static String[] allNames(int key) {
        String[] r = new String[I18n.CODES.length];
        for (int i = 0; i < r.length; i++) r[i] = t(key, I18n.CODES[i]);
        return r;
    }
}
''' % (lit(bat), lit(bat_epic), lit_parts(cs))
open(out, 'w', encoding='ascii').write(java)
