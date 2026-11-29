package com.h_ide4pda.gamecourier.core;

import java.util.Locale;

/**
 * Interface texts in four languages. The app follows the phone's language; any language other than
 * Russian, Ukrainian or Polish gets English. Texts live in i18n/strings.txt and are compiled into S.java.
 */
public final class I18n {
    private I18n() { }

    public static final String[] CODES = {"en", "ru", "uk", "pl"};
    private static final String[][] TABLES = new String[CODES.length][];
    private static volatile int lang;

    public static void setLanguage(String iso) {
        int l = 0;
        for (int i = 0; i < CODES.length; i++) if (CODES[i].equalsIgnoreCase(iso)) l = i;
        lang = l;
    }

    public static String lang() { return CODES[lang]; }

    private static synchronized String[] table(int l) {
        if (TABLES[l] == null) {
            switch (l) {
                case 1: TABLES[l] = S.ru(); break;
                case 2: TABLES[l] = S.uk(); break;
                case 3: TABLES[l] = S.pl(); break;
                default: TABLES[l] = S.en();
            }
        }
        return TABLES[l];
    }

    /** Text in the current language (English when a translation is missing). */
    public static String t(int key) {
        String s = table(lang)[key];
        return s == null || s.isEmpty() ? table(0)[key] : s;
    }

    /** Text in a given language, for files that must not change with the phone (none yet). */
    public static String t(int key, String language) {
        int l = 0;
        for (int i = 0; i < CODES.length; i++) if (CODES[i].equalsIgnoreCase(language)) l = i;
        String s = table(l)[key];
        return s == null || s.isEmpty() ? table(0)[key] : s;
    }

    /** Formatted text, with numbers in the plain western style. */
    public static String f(int key, Object... args) {
        return String.format(Locale.US, t(key), args);
    }
}
