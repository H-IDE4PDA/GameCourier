package com.h_ide4pda.gamecourier.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The game's announcements from the Steam news feed (Steam Web API ISteamNews/GetNewsForApp, no key needed).
 * Used as the "what's new" list when a game on the computer is updated.
 */
public final class SteamNews {
    public static final class Item {
        public String title, url, text;
        /** Unix seconds. */
        public long date;
        /** The developer tagged the post as patch notes. */
        public boolean patchNotes;
    }

    private static final String URL =
            "https://api.steampowered.com/ISteamNews/GetNewsForApp/v2/?appid=%d&count=%d&maxlength=0&feeds=steam_community_announcements";
    static final int FETCH = 15, SHOW = 5;

    private SteamNews() { }

    /** Announcements posted after {@code since} (unix seconds; 0 = the latest few). */
    public static List<Item> since(int appId, long since) throws IOException {
        return pick(parse(CMClient.httpGet(String.format(Locale.US, URL, appId, FETCH))), since);
    }

    /** Newest first. When some of the posts are tagged as patch notes, only those are kept. */
    public static List<Item> pick(List<Item> all, long since) {
        List<Item> fresh = new ArrayList<>();
        for (Item i : all) if (since <= 0 || i.date > since) fresh.add(i);
        boolean anyPatch = false;
        for (Item i : fresh) if (i.patchNotes) anyPatch = true;
        List<Item> out = new ArrayList<>();
        for (Item i : fresh) {
            if (anyPatch && !i.patchNotes) continue;
            out.add(i);
            if (out.size() == (since <= 0 ? 3 : SHOW)) break;
        }
        return out;
    }

    public static List<Item> parse(String json) throws IOException {
        Object root;
        try {
            root = Json.parse(json);
        } catch (IllegalArgumentException e) {
            throw new IOException("Steam news: " + e.getMessage());
        }
        List<Object> items = Json.arr(Json.obj(root, "appnews"), "newsitems");
        List<Item> out = new ArrayList<>();
        if (items == null) return out;
        for (Object o : items) {
            if (!(o instanceof Map)) continue;
            Item i = new Item();
            i.title = nz(Json.str(o, "title")).trim();
            i.url = nz(Json.str(o, "url")).trim();
            i.text = clean(nz(Json.str(o, "contents")));
            try {
                i.date = (long) Double.parseDouble(nz(Json.str(o, "date")));
            } catch (NumberFormatException e) {
                i.date = 0;
            }
            List<Object> tags = Json.arr(o, "tags");
            if (tags != null) for (Object t : tags) if ("patchnotes".equalsIgnoreCase(String.valueOf(t))) i.patchNotes = true;
            if (!i.title.isEmpty() || !i.text.isEmpty()) out.add(i);
        }
        out.sort((a, b) -> Long.compare(b.date, a.date));
        return out;
    }

    private static final Pattern DROP = Pattern.compile(
            "(?is)\\[img[^\\]]*\\].*?\\[/img\\]|\\[previewyoutube[^\\]]*\\].*?\\[/previewyoutube\\]|\\[video[^\\]]*\\].*?\\[/video\\]|\\{STEAM_CLAN_IMAGE\\}\\S*");
    private static final Pattern BULLET = Pattern.compile("(?i)\\[\\*\\]|<li[^>]*>");
    private static final Pattern BREAK = Pattern.compile(
            "(?i)\\[/\\*\\]|\\[/?(p|br|hr|h[1-6]|list|olist|table|tr|quote|code)\\b[^\\]]*\\]|<br\\s*/?>|</?(p|h[1-6]|ul|ol|div|tr)\\b[^>]*>");
    private static final Pattern TAG = Pattern.compile(
            "(?i)\\[/?(b|i|u|s|strike|spoiler|noparse|url|td|th|tbody|thead|center|expand|dynamiclink|carousel|li|ul|ol)\\b[^\\]]*\\]|<[^>]+>");

    /** Steam's BBCode (and stray HTML) to plain text with "• " bullets. */
    public static String clean(String s) {
        s = DROP.matcher(s).replaceAll("");
        s = BULLET.matcher(s).replaceAll("\n• ");
        s = BREAK.matcher(s).replaceAll("\n");
        s = TAG.matcher(s).replaceAll("");
        // brackets written as text are escaped in Steam's markup: \[ MAPS \]
        s = s.replace("\\[", "[").replace("\\]", "]");
        s = s.replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&amp;", "&").replace("\r", "");
        StringBuilder out = new StringBuilder();
        boolean blank = false;    // an empty line is due before the next text
        boolean bullet = false;   // a "• " whose text came on the next line ([*][p]text[/p])
        for (String line : s.split("\n")) {
            String l = line.trim();
            if (l.equals("•")) { bullet = true; continue; }
            if (l.isEmpty()) { blank = out.length() > 0; continue; }
            if (bullet && !l.startsWith("•")) l = "• " + l;
            // one empty line between paragraphs, none before a list item: a list stays together under its heading
            if (blank && !l.startsWith("•")) out.append('\n');
            blank = false;
            bullet = false;
            out.append(l).append('\n');
        }
        return out.toString().trim();
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
