package com.h_ide4pda.gamecourier.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Steam Workshop items through the logged-on Steam connection (PublishedFile service), and the computer's
 * appworkshop_<appid>.acf. An item's files are a manifest (hcontent_file) of the game's Workshop depot
 * (appinfo depots/workshopdepot, else the app's own id), downloaded like any depot.
 */
public final class Workshop {
    private Workshop() { }

    public static final class Item {
        public long id;
        /** The game the item is for. */
        public int appId;
        public String title = "";
        public long fileSize;
        /** Manifest of the item's files (hcontent_file); 0 for items kept as a single web file. */
        public long manifest;
        public String fileUrl = "";
        public long timeUpdated;
        public int result;
        public boolean banned;

        /** Items Steam downloads through its content system; old items stored as one web file are not handled. */
        public boolean downloadable() { return result == 1 && manifest != 0 && !banned; }
    }

    static Item parse(Proto.Msg m) {
        Item i = new Item();
        i.result = m.getInt(1, 0);
        i.id = m.getLong(2, 0);
        i.appId = m.getInt(5, 0);
        i.fileSize = m.getLong(8, 0);
        i.fileUrl = nz(m.getString(10));
        i.manifest = m.getLong(14, 0);
        i.title = nz(m.getString(16)).trim();
        i.timeUpdated = m.getLong(20, 0) & 0xFFFFFFFFL;
        i.banned = m.getBool(28);
        if (i.title.isEmpty()) i.title = String.valueOf(i.id);
        return i;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    /** Details of these items, in the order Steam gives them. */
    public static List<Item> details(CMClient cm, List<Long> ids) throws IOException {
        List<Item> out = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += 100) {
            Proto.Writer w = new Proto.Writer();
            for (long id : ids.subList(from, Math.min(ids.size(), from + 100))) w.fixed64(1, id);
            w.bool(8, true).bool(15, true);   // short descriptions without BBCode: they are not shown, so the answer stays small
            Proto.Msg r = cm.service("PublishedFile.GetDetails#1", w, true, 30000);
            for (Proto.Msg d : r.getMsgs(1)) out.add(parse(d));
        }
        return out;
    }

    /** Items of this game the logged-on account is subscribed to. */
    public static List<Item> subscriptions(CMClient cm, int appId) throws IOException {
        List<Item> out = new ArrayList<>();
        int total = -1;
        for (int page = 1; page <= 50; page++) {
            Proto.Writer w = new Proto.Writer()
                    .fixed64(1, cm.steamId()).uint32(2, appId).uint32(4, page).uint32(5, 100)
                    .string(6, "mysubscriptions").bool(24, true).bool(32, true);
            Proto.Msg r = cm.service("PublishedFile.GetUserFiles#1", w, true, 30000);
            if (total < 0) total = r.getInt(1, 0);
            List<Proto.Msg> got = r.getMsgs(3);
            for (Proto.Msg d : got) {
                Item i = parse(d);
                if (i.appId == 0 || i.appId == appId) out.add(i);
            }
            if (got.isEmpty() || out.size() >= total) break;
        }
        Log.i("Workshop subscriptions for " + appId + ": " + out.size() + " (Steam counts " + total + ")");
        return out;
    }

    private static final Pattern ID_IN_LINK = Pattern.compile("[?&]id=(\\d{3,20})");
    private static final Pattern BARE_ID = Pattern.compile("^\\s*(\\d{3,20})\\s*$");

    /** The item id in a Workshop link (…/sharedfiles/filedetails/?id=123, …/workshop/filedetails/?id=123) or a bare number; 0 if none. */
    public static long parseId(String text) {
        if (text == null) return 0;
        Matcher m = ID_IN_LINK.matcher(text);
        if (!m.find()) {
            m = BARE_ID.matcher(text);
            if (!m.find()) return 0;
        }
        try { return Long.parseLong(m.group(1)); } catch (NumberFormatException e) { return 0; }
    }

    /** Workshop items installed on the computer, from its appworkshop_<appid>.acf: id → manifest. */
    public static final class Installed {
        public int appId;
        public final Map<Long, Long> manifests = new LinkedHashMap<>();
        public final Map<Long, Long> timeUpdated = new HashMap<>();
    }

    public static Installed parseAcf(byte[] data) throws IOException {
        KV root = KV.parseText(data);
        if (!root.name.equalsIgnoreCase("AppWorkshop")) throw new IOException("Not an appworkshop file");
        Installed in = new Installed();
        in.appId = (int) root.num("appid", 0);
        for (KV c : root.get("WorkshopItemsInstalled").children) {
            long id;
            try { id = Long.parseLong(c.name); } catch (NumberFormatException e) { continue; }
            in.manifests.put(id, Library.parseU64(c.str("manifest")));
            in.timeUpdated.put(id, c.num("timeupdated", 0));
        }
        return in;
    }
}
