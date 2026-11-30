package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/** Epic Games Store web API (endpoints and client id as used by Legendary). */
public final class EpicApi {
    public static final String CLIENT_ID = "34a02cf8f4414e29b15921876da36f9a";
    private static final String CLIENT_SECRET = "daafbccc737745039dffe53d94fc76cf";
    private static final String USER_AGENT = "UELauncher/11.0.1-14907503+++Portal+Release-Live Windows/10.0.19041.1.256.64bit";

    /** Base URLs, overridable for tests. */
    public static String OAUTH = "https://account-public-service-prod03.ol.epicgames.com";
    public static String LAUNCHER = "https://launcher-public-service-prod06.ol.epicgames.com";
    public static String CATALOG = "https://catalog-public-service-prod06.ol.epicgames.com";

    public static String loginUrl() {
        try {
            String redirect = "https://www.epicgames.com/id/api/redirect?clientId=" + CLIENT_ID + "&responseType=code";
            return "https://www.epicgames.com/id/login?redirectUrl=" + URLEncoder.encode(redirect, "UTF-8");
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Pulls the authorization code out of the redirect page text, a pasted JSON or a bare code. */
    public static String extractCode(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("authorizationCode\\W+([0-9a-fA-F]{16,})").matcher(raw);
        if (m.find()) return m.group(1);
        String t = raw.trim().replace("\"", "");
        if (t.matches("[0-9a-fA-F]{16,}")) return t;
        return null;
    }

    public static final class Token {
        public String accessToken, refreshToken, accountId, displayName;
        public long expiresAtMs, refreshExpiresAtMs;
    }

    public static final class Game {
        public String appName, namespace, catalogItemId, title, folder, buildVersion;
        public boolean dlc;
        public String mainGameId;
    }

    public static final class ManifestInfo {
        public final List<String> manifestUrls = new ArrayList<>();
        public final List<String> baseUrls = new ArrayList<>();
        public String hash;
        public final Map<String, String> secrets = new LinkedHashMap<>();
    }

    public static class EpicException extends IOException {
        public final String code;
        EpicException(String code, String msg) { super(msg); this.code = code; }
    }

    private volatile Token token;

    public EpicApi(Token t) { token = t; }
    public Token token() { return token; }

    // ------------------------------------------------------------------ auth

    public static Token loginWithCode(String code) throws IOException {
        return tokenRequest("grant_type=authorization_code&code=" + enc(code) + "&token_type=eg1");
    }

    public static Token refresh(String refreshToken) throws IOException {
        return tokenRequest("grant_type=refresh_token&refresh_token=" + enc(refreshToken) + "&token_type=eg1");
    }

    private static Token tokenRequest(String form) throws IOException {
        HttpURLConnection c = open(OAUTH + "/account/api/oauth/token", null);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString((CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8)));
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = c.getOutputStream()) { o.write(form.getBytes(StandardCharsets.UTF_8)); }
        Object j = readJson(c);
        Token t = new Token();
        t.accessToken = Json.str(j, "access_token");
        t.refreshToken = Json.str(j, "refresh_token");
        t.accountId = Json.str(j, "account_id");
        t.displayName = Json.str(j, "displayName");
        t.expiresAtMs = System.currentTimeMillis() + seconds(Json.str(j, "expires_in"), 3600) * 1000;
        t.refreshExpiresAtMs = System.currentTimeMillis() + seconds(Json.str(j, "refresh_expires"), 86400) * 1000;
        if (t.accessToken == null || t.refreshToken == null) throw new EpicException("no_token", "Epic did not return a token");
        Log.i("Epic login OK");
        return t;
    }

    private static long seconds(String s, long def) {
        if (s == null) return def;
        try { return (long) Double.parseDouble(s); } catch (NumberFormatException e) { return def; }
    }

    /** Refreshes the access token when it is about to expire. Returns the token to save. */
    public synchronized Token ensureFresh() throws IOException {
        Token t = token;
        if (t == null) throw new EpicException("no_login", t(S.EPICS_001));
        if (System.currentTimeMillis() < t.expiresAtMs - 5 * 60 * 1000) return t;
        Log.i("Refreshing Epic token");
        token = refresh(t.refreshToken);
        return token;
    }

    // --------------------------------------------------------------- library

    /** Owned games for Windows (DLC and Unreal Engine content filtered out). */
    public List<Game> games(final Library.Progress progress) throws IOException {
        ensureFresh();
        Object assets = getJson(LAUNCHER + "/launcher/api/public/assets/Windows?label=Live");
        if (!(assets instanceof List)) throw new IOException("Epic: unexpected asset list");
        final List<Game> all = new ArrayList<>();
        for (Object a : (List<?>) assets) {
            String ns = Json.str(a, "namespace");
            if ("ue".equals(ns)) continue;
            Game g = new Game();
            g.appName = Json.str(a, "appName");
            g.namespace = ns;
            g.catalogItemId = Json.str(a, "catalogItemId");
            g.buildVersion = Json.str(a, "buildVersion");
            if (g.appName == null || g.namespace == null || g.catalogItemId == null) continue;
            all.add(g);
        }
        Log.i("Epic assets: " + all.size());
        ExecutorService pool = Executors.newFixedThreadPool(6);
        final AtomicInteger done = new AtomicInteger();
        List<Future<?>> fs = new ArrayList<>();
        for (final Game g : all) {
            fs.add(pool.submit(() -> {
                try { fillCatalog(g); } catch (IOException e) { Log.w("Epic catalog for " + g.appName + ": " + e.getMessage()); }
                int d = done.incrementAndGet();
                if (progress != null) progress.onProgress("apps", d, all.size());
                return null;
            }));
        }
        try { for (Future<?> f : fs) f.get(); } catch (Exception e) { throw new IOException(e); } finally { pool.shutdown(); }
        List<Game> games = new ArrayList<>();
        for (Game g : all) if (!g.dlc && g.title != null) games.add(g);
        Collections.sort(games, (a, b) -> a.title.compareToIgnoreCase(b.title));
        Log.i("Epic games: " + games.size());
        return games;
    }

    private Map<String, Object> catalogItem(Game g) throws IOException {
        Object j = getJson(CATALOG + "/catalog/api/shared/namespace/" + enc(g.namespace) + "/bulk/items?id=" + enc(g.catalogItemId)
                + "&includeDLCDetails=true&includeMainGameDetails=true&country=US&locale=en");
        return Json.obj(j, g.catalogItemId);
    }

    /** Catalog attributes that Epic Games Launcher keeps for an installed game (read the way Legendary reads them). */
    public static final class LauncherInfo {
        public String folderName = "";
        public boolean canRunOffline = true, ownershipToken;
    }

    public LauncherInfo launcherInfo(Game g) throws IOException {
        ensureFresh();
        Map<String, Object> item = catalogItem(g);
        if (item == null) throw new IOException("Epic catalog has no item " + g.catalogItemId);
        return launcherInfo(Json.obj(item, "customAttributes"));
    }

    static LauncherInfo launcherInfo(Map<String, Object> ca) {
        LauncherInfo i = new LauncherInfo();
        i.folderName = attr(ca, "FolderName", "");
        i.canRunOffline = "true".equals(attr(ca, "CanRunOffline", "true"));
        i.ownershipToken = "true".equals(attr(ca, "OwnershipToken", "false").toLowerCase(java.util.Locale.ROOT));
        return i;
    }

    private static String attr(Map<String, Object> ca, String name, String def) {
        String v = ca != null ? Json.str(Json.obj(ca, name), "value") : null;
        return v != null ? v : def;
    }

    private void fillCatalog(Game g) throws IOException {
        Map<String, Object> item = catalogItem(g);
        if (item == null) { g.title = g.appName; g.folder = g.appName; return; }
        g.title = Json.str(item, "title");
        Map<String, Object> main = Json.obj(item, "mainGameItem");
        g.dlc = main != null;
        if (main != null) g.mainGameId = Json.str(main, "id");
        List<Object> cats = Json.arr(item, "categories");
        if (cats != null) for (Object c : cats) if ("mods".equals(Json.str(c, "path"))) g.dlc = true;
        Map<String, Object> ca = Json.obj(item, "customAttributes");
        String folder = ca != null ? Json.str(Json.obj(ca, "FolderName"), "value") : null;
        g.folder = folder != null && !folder.trim().isEmpty() ? folder.trim() : g.appName;
    }

    public ManifestInfo manifestInfo(Game g) throws IOException {
        ensureFresh();
        Object j = getJson(LAUNCHER + "/launcher/api/public/assets/v2/platform/Windows/namespace/" + enc(g.namespace)
                + "/catalogItem/" + enc(g.catalogItemId) + "/app/" + enc(g.appName) + "/label/Live");
        List<Object> el = Json.arr(j, "elements");
        if (el == null || el.isEmpty()) throw new IOException("Epic returned no build for " + g.appName);
        Object e = el.get(0);
        ManifestInfo mi = new ManifestInfo();
        mi.hash = Json.str(e, "hash");
        List<Object> ms = Json.arr(e, "manifests");
        if (ms != null) {
            for (Object m : ms) {
                String uri = Json.str(m, "uri");
                if (uri == null) continue;
                String base = uri.substring(0, uri.lastIndexOf('/'));
                if (!mi.baseUrls.contains(base)) mi.baseUrls.add(base);
                List<Object> qp = Json.arr(m, "queryParams");
                if (qp != null && !qp.isEmpty()) {
                    StringBuilder q = new StringBuilder();
                    for (Object p : qp) {
                        if (q.length() > 0) q.append('&');
                        q.append(Json.str(p, "name")).append('=').append(Json.str(p, "value"));
                    }
                    mi.manifestUrls.add(uri + "?" + q);
                } else mi.manifestUrls.add(uri);
            }
        }
        Map<String, Object> sec = Json.obj(e, "secrets");
        if (sec != null) for (Map.Entry<String, Object> s : sec.entrySet()) mi.secrets.put(s.getKey().toUpperCase(java.util.Locale.US), String.valueOf(s.getValue()));
        if (mi.manifestUrls.isEmpty()) throw new IOException("Epic returned no manifest URLs");
        return mi;
    }

    // ------------------------------------------------------------------- http

    private Object getJson(String url) throws IOException {
        HttpURLConnection c = open(url, token);
        return readJson(c);
    }

    private static HttpURLConnection open(String url, Token t) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", USER_AGENT);
        if (t != null) c.setRequestProperty("Authorization", "bearer " + t.accessToken);
        return c;
    }

    private static Object readJson(HttpURLConnection c) throws IOException {
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
            Object j = null;
            try { if (!body.isEmpty()) j = Json.parse(body); } catch (RuntimeException ignored) { }
            String err = j != null ? Json.str(j, "errorCode") : null;
            if (err != null) {
                String msg = Json.str(j, "errorMessage");
                throw new EpicException(err, "Epic: " + (msg != null ? msg : err));
            }
            if (code >= 400) throw new EpicException("http_" + code, "Epic: HTTP " + code);
            if (j == null) throw new IOException("Epic: unreadable answer");
            return j;
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** Downloads one of the manifest URLs and checks it against the API hash. */
    public static byte[] downloadManifest(ManifestInfo mi) throws IOException {
        IOException last = null;
        for (String url : mi.manifestUrls) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(60000);
                c.setRequestProperty("User-Agent", USER_AGENT);
                try {
                    int code = c.getResponseCode();
                    if (code != 200) throw new IOException("HTTP " + code);
                    byte[] data = readAll(c.getInputStream());
                    if (mi.hash != null && !mi.hash.equalsIgnoreCase(Downloader.hex(EpicManifest.sha1(data)))) throw new IOException("manifest hash mismatch");
                    return data;
                } finally {
                    c.disconnect();
                }
            } catch (IOException e) {
                Log.w("Epic manifest from " + new URL(url).getHost() + ": " + e.getMessage());
                last = e;
            }
        }
        throw last != null ? last : new IOException("No manifest URL worked");
    }
}
