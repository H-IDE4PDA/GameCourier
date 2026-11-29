"""Generates PatchTool.java, which carries the Windows installer files inside the app."""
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

cs = open(os.path.join(here, 'apply.cs'), encoding='utf-8').read()
bat = open(os.path.join(here, 'install.bat'), encoding='ascii').read()
java = '''package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

/** Windows installer for updates built by SteamPatch. Generated from patchtool/ by gen_patchtool.py; do not edit. */
public final class PatchTool {
    private PatchTool() { }

    private static final String BAT = %s;

    public static final String SOURCE = %s;

    /** The .bat that builds and runs the installer; its messages come out in the phone's language. */
    public static String bat() { return BAT.replace("@LANG@", I18n.lang()); }

    public static String batName() { return t(S.FILE_BAT); }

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
''' % (lit(bat), lit(cs))
open(out, 'w', encoding='ascii').write(java)
