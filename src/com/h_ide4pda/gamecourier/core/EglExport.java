package com.h_ide4pda.gamecourier.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Lets Epic Games Launcher take a folder downloaded by GameCourier as an installed game, the way Legendary's
 * "egl-sync" export does. The launcher needs <game>/.egstore/{GUID}.manifest and .mancpn plus its entry {GUID}.item
 * in ProgramData. The phone keeps all three in the visible GameCourier folder (a hidden .egstore might not be copied
 * from the phone), and the Windows installer (patchtool/apply.cs --egl) puts them in place with the folder where the
 * game ends up.
 */
public final class EglExport {
    private EglExport() { }

    /** Folder inside the game folder with the installer and the launcher data. */
    public static final String TOOL_DIR = "GameCourier";
    public static final String ITEM = "egl.item", MANIFEST = "egl.manifest", MANCPN = "egl.mancpn";
    /** Replaced by the installer with the game folder on the computer. */
    public static final String INSTALL = "@@INSTALL@@";

    /** Writes everything the computer needs; returns the installation GUID. */
    public static String write(File gameDir, EpicApi.Game g, EpicManifest m, byte[] rawManifest, List<String> baseUrls,
                               EpicApi.LauncherInfo info) throws IOException {
        File tools = new File(gameDir, TOOL_DIR);
        if (!tools.isDirectory() && !tools.mkdirs()) throw new IOException("Cannot create " + tools);
        String guid = previousGuid(new File(tools, ITEM), g.appName);
        if (guid == null) guid = UUID.randomUUID().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT);
        Downloader.writeFile(new File(tools, MANIFEST), rawManifest);
        Downloader.writeFile(new File(tools, MANCPN), utf8(mancpn(g)));
        Downloader.writeFile(new File(tools, ITEM), utf8(item(g, m, baseUrls, info, guid)));
        Downloader.writeFile(new File(tools, "apply.cs"), SteamPatch.utf8(PatchTool.SOURCE));
        for (String n : PatchTool.allNames(S.FILE_BAT_EPIC)) if (!n.equals(PatchTool.epicBatName())) new File(gameDir, n).delete();
        Downloader.writeFile(new File(gameDir, PatchTool.epicBatName()), PatchTool.epicBat().replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII));
        Log.i("Epic Games Launcher data written for " + g.appName + ", installation " + guid);
        return guid;
    }

    static String mancpn(EpicApi.Game g) {
        Map<String, Object> o = new TreeMap<>();
        o.put("AppName", g.appName);
        o.put("CatalogItemId", g.catalogItemId);
        o.put("CatalogNamespace", g.namespace);
        o.put("FormatVersion", 0);
        return json(o);
    }

    /** The launcher's entry with the fields Legendary fills (models/egl.py); the three locations wait for the installer. */
    static String item(EpicApi.Game g, EpicManifest m, List<String> baseUrls, EpicApi.LauncherInfo info, String guid) {
        Map<String, Object> o = new TreeMap<>();
        o.put("AppCategories", Arrays.asList("public", "games", "applications"));
        o.put("AppName", g.appName);
        o.put("AppVersionString", m.buildVersion);
        o.put("BaseURLs", baseUrls != null ? new ArrayList<>(baseUrls) : Collections.emptyList());
        o.put("BuildLabel", "Live");
        o.put("CatalogItemId", g.catalogItemId);
        o.put("CatalogNamespace", g.namespace);
        o.put("ChunkDbs", Collections.emptyList());
        o.put("CompatibleApps", Collections.emptyList());
        o.put("DisplayName", g.title != null ? g.title : g.appName);
        o.put("FormatVersion", 0);
        o.put("FullAppName", "");
        o.put("HostInstallationGuid", "");
        o.put("InstallComponents", Collections.emptyList());
        o.put("InstallLocation", INSTALL);
        o.put("InstallSessionId", "");
        o.put("InstallSize", m.installSize());
        o.put("InstallTags", Collections.emptyList());
        o.put("InstallationGuid", guid);
        o.put("LaunchCommand", m.launchCommand);
        o.put("LaunchExecutable", m.launchExe);
        o.put("MainGameAppName", g.appName);
        o.put("MainWindowProcessName", "");
        o.put("MandatoryAppFolderName", info.folderName);
        o.put("ManifestLocation", INSTALL + "/.egstore");
        o.put("OwnershipToken", info.ownershipToken ? "true" : "false");
        o.put("PrereqIds", Collections.emptyList());
        o.put("ProcessNames", Collections.emptyList());
        o.put("StagingLocation", INSTALL + "/.egstore/bps");
        o.put("TechnicalType", "");
        o.put("VaultThumbnailUrl", "");
        o.put("VaultTitleText", "");
        o.put("bCanRunOffline", info.canRunOffline);
        o.put("bIsApplication", true);
        o.put("bIsExecutable", true);
        o.put("bIsIncompleteInstall", false);
        o.put("bIsManaged", false);
        o.put("bNeedsValidation", false);
        o.put("bRequiresAuth", true);
        return json(o);
    }

    /** GUID of an earlier download of the same game into this folder, so the launcher keeps one entry for it. */
    private static String previousGuid(File item, String appName) {
        if (!item.isFile()) return null;
        try {
            Object j = Json.parse(new String(java.nio.file.Files.readAllBytes(item.toPath()), StandardCharsets.UTF_8));
            String guid = Json.str(j, "InstallationGuid");
            return appName.equals(Json.str(j, "AppName")) && guid != null && guid.matches("[0-9A-F]{32}") ? guid : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** JSON as Python's json.dump(indent=4, sort_keys=True) writes it, which is how Legendary writes these files. */
    static String json(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 0);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v, int depth) {
        if (v == null) b.append("null");
        else if (v instanceof String) quote(b, (String) v);
        else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) b.append(v);
        else if (v instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) v;
            if (m.isEmpty()) { b.append("{}"); return; }
            b.append("{");
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                b.append(first ? "\n" : ",\n");
                first = false;
                indent(b, depth + 1);
                quote(b, String.valueOf(e.getKey()));
                b.append(": ");
                write(b, e.getValue(), depth + 1);
            }
            b.append("\n");
            indent(b, depth);
            b.append("}");
        } else if (v instanceof List) {
            List<?> l = (List<?>) v;
            if (l.isEmpty()) { b.append("[]"); return; }
            b.append("[");
            for (int i = 0; i < l.size(); i++) {
                b.append(i == 0 ? "\n" : ",\n");
                indent(b, depth + 1);
                write(b, l.get(i), depth + 1);
            }
            b.append("\n");
            indent(b, depth);
            b.append("]");
        } else throw new IllegalArgumentException("JSON: " + v.getClass());
    }

    private static void indent(StringBuilder b, int depth) {
        for (int i = 0; i < depth * 4; i++) b.append(' ');
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20 || c > 0x7E) b.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }
}
