package com.h_ide4pda.gamecourier.app;

import static com.h_ide4pda.gamecourier.core.I18n.t;
import com.h_ide4pda.gamecourier.core.S;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.h_ide4pda.gamecourier.core.EpicApi;
import com.h_ide4pda.gamecourier.core.Library;
import com.h_ide4pda.gamecourier.core.Log;

/** Saved Epic Games login (refresh token) and cached game list. */
public final class EpicSession {
    private static EpicSession instance;

    public static synchronized EpicSession get(Context ctx) {
        if (instance == null) instance = new EpicSession(ctx.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private EpicApi api;
    private List<EpicApi.Game> games;

    private EpicSession(Context ctx) {
        this.ctx = ctx;
        prefs = ctx.getSharedPreferences("epic", Context.MODE_PRIVATE);
    }

    public boolean hasLogin() { return prefs.getString("refresh", null) != null; }
    public String displayName() { return prefs.getString("name", ""); }

    public void loginWithCode(String code) throws IOException {
        EpicApi.Token t = EpicApi.loginWithCode(code);
        synchronized (this) {
            api = new EpicApi(t);
            save(t);
        }
    }

    /** API with a fresh access token; refreshes and saves the token when needed. */
    public synchronized EpicApi api() throws IOException {
        if (api == null) {
            String refresh = prefs.getString("refresh", null);
            if (refresh == null) throw new IOException(t(S.EPICS_001));
            EpicApi.Token t = new EpicApi.Token();
            t.refreshToken = refresh;
            t.accessToken = prefs.getString("access", "");
            t.expiresAtMs = prefs.getLong("expires", 0);
            t.displayName = prefs.getString("name", "");
            api = new EpicApi(t);
        }
        try {
            EpicApi.Token t = api.ensureFresh();
            save(t);
        } catch (EpicApi.EpicException e) {
            if (e.code != null && (e.code.contains("invalid_grant") || e.code.contains("token") || e.code.contains("not_found"))) {
                Log.w("Epic login expired: " + e.code);
                prefs.edit().remove("refresh").apply();
                api = null;
            }
            throw e;
        }
        return api;
    }

    private void save(EpicApi.Token t) {
        prefs.edit().putString("refresh", t.refreshToken).putString("access", t.accessToken)
                .putLong("expires", t.expiresAtMs).putString("name", t.displayName == null ? "" : t.displayName).apply();
    }

    public synchronized void logout() {
        prefs.edit().clear().apply();
        api = null;
        games = null;
        new File(ctx.getFilesDir(), "epic_games.tsv").delete();
    }

    public synchronized List<EpicApi.Game> cachedGames() {
        if (games == null) games = readCache();
        return games;
    }

    public List<EpicApi.Game> refreshGames(Library.Progress p) throws IOException {
        List<EpicApi.Game> g = api().games(p);
        synchronized (this) { games = g; }
        writeCache(g);
        return g;
    }

    private List<EpicApi.Game> readCache() {
        File f = new File(ctx.getFilesDir(), "epic_games.tsv");
        if (!f.isFile()) return null;
        List<EpicApi.Game> out = new ArrayList<>();
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int p = 0, n;
            while (p < b.length && (n = in.read(b, p, b.length - p)) > 0) p += n;
            for (String line : new String(b, 0, p, StandardCharsets.UTF_8).split("\n")) {
                String[] c = line.split("\t", -1);
                if (c.length < 5) continue;
                EpicApi.Game g = new EpicApi.Game();
                g.appName = c[0]; g.namespace = c[1]; g.catalogItemId = c[2]; g.folder = c[3]; g.title = c[4];
                out.add(g);
            }
        } catch (Exception e) {
            return null;
        }
        return out;
    }

    private void writeCache(List<EpicApi.Game> list) {
        StringBuilder b = new StringBuilder();
        for (EpicApi.Game g : list) {
            b.append(clean(g.appName)).append('\t').append(clean(g.namespace)).append('\t').append(clean(g.catalogItemId))
                    .append('\t').append(clean(g.folder)).append('\t').append(clean(g.title)).append('\n');
        }
        try (OutputStream o = new FileOutputStream(new File(ctx.getFilesDir(), "epic_games.tsv"))) {
            o.write(b.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("Could not save the Epic game list: " + e);
        }
    }

    private static String clean(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' '); }
}
