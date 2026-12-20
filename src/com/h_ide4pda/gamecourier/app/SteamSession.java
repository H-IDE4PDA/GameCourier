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

import com.h_ide4pda.gamecourier.core.CMClient;
import com.h_ide4pda.gamecourier.core.Library;
import com.h_ide4pda.gamecourier.core.Log;
import com.h_ide4pda.gamecourier.core.SteamAuth;
import com.h_ide4pda.gamecourier.core.SteamException;

/** Process-wide Steam connection, saved login and cached game list. */
public final class SteamSession {
    private static SteamSession instance;

    public static synchronized SteamSession get(Context ctx) {
        if (instance == null) instance = new SteamSession(ctx.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private CMClient cm;
    private Library library;
    private volatile SteamAuth pendingAuth;
    private List<Library.Game> games;

    private SteamSession(Context ctx) {
        this.ctx = ctx;
        this.prefs = ctx.getSharedPreferences("steam", Context.MODE_PRIVATE);
    }

    public boolean hasSavedLogin() { return prefs.getString("refresh", null) != null; }
    public String accountName() { return prefs.getString("account", ""); }

    public synchronized CMClient cm() { return cm; }

    /** Drops the Steam connection; the next ensureLoggedOn() opens a new one on the current network. */
    public synchronized void dropConnection() {
        if (cm != null) cm.disconnect();
    }

    /** Connects and logs on with the saved refresh token if needed. */
    public synchronized void ensureLoggedOn() throws IOException {
        if (cm != null && cm.isLoggedOn()) return;
        String account = prefs.getString("account", null), refresh = prefs.getString("refresh", null);
        if (account == null || refresh == null) throw new IOException(t(S.STEAM_001));
        if (cm != null) cm.disconnect();
        cm = new CMClient();
        cm.connect();
        try {
            cm.logOn(account, refresh);
        } catch (SteamException e) {
            if (e.eresult == 5 || e.eresult == 15 || e.eresult == 27 || e.eresult == 84) {
                Log.w("Saved login no longer valid: " + e.getMessage());
                if (e.eresult != 84) clearLogin();
            }
            throw e;
        }
        library = new Library(cm);
    }

    /** Password login; Steam Guard prompts go to the listener, codes come back through submitGuardCode(). */
    public void login(String account, String password, SteamAuth.Listener listener) throws IOException {
        CMClient c;
        synchronized (this) {
            if (cm != null) cm.disconnect();
            cm = new CMClient();
            c = cm;
        }
        c.connect();
        SteamAuth auth = new SteamAuth(c);
        pendingAuth = auth;
        SteamAuth.Result r;
        try {
            r = auth.login(account, password, prefs.getString("guard", null), listener);
        } finally {
            pendingAuth = null;
        }
        String name = r.accountName != null && !r.accountName.isEmpty() ? r.accountName : account;
        SharedPreferences.Editor ed = prefs.edit().putString("account", name).putString("refresh", r.refreshToken);
        if (r.guardData != null && !r.guardData.isEmpty()) ed.putString("guard", r.guardData);
        ed.apply();
        synchronized (this) {
            c.logOn(name, r.refreshToken);
            library = new Library(c);
        }
    }

    public void submitGuardCode(String code) { SteamAuth a = pendingAuth; if (a != null) a.submitCode(code); }
    public void cancelLogin() { SteamAuth a = pendingAuth; if (a != null) a.cancel(); }

    public synchronized void logout() {
        if (cm != null) cm.disconnect();
        cm = null;
        library = null;
        games = null;
        // An explicit logout removes the login key and the remembered-device key; only the account name stays for the form.
        prefs.edit().remove("refresh").remove("guard").apply();
        new File(ctx.getFilesDir(), "games.tsv").delete();
    }

    private void clearLogin() { prefs.edit().remove("refresh").apply(); }

    // ---------------------------------------------------------------- games

    public synchronized List<Library.Game> cachedGames() {
        if (games == null) games = readCache();
        return games;
    }

    public List<Library.Game> refreshGames(Library.Progress p) throws IOException {
        ensureLoggedOn();
        Library lib;
        synchronized (this) { lib = library; }
        List<Library.Game> g = lib.games(p);
        synchronized (this) { games = g; }
        writeCache(g);
        return g;
    }

    public Library.AppDetails details(int appId) throws IOException {
        ensureLoggedOn();
        Library lib;
        synchronized (this) { lib = library; }
        return lib.details(appId);
    }

    /** Workshop items of the game the account is subscribed to. */
    public List<com.h_ide4pda.gamecourier.core.Workshop.Item> workshopSubscriptions(int appId) throws IOException {
        ensureLoggedOn();
        return com.h_ide4pda.gamecourier.core.Workshop.subscriptions(cm(), appId);
    }

    public List<com.h_ide4pda.gamecourier.core.Workshop.Item> workshopDetails(List<Long> ids) throws IOException {
        ensureLoggedOn();
        return com.h_ide4pda.gamecourier.core.Workshop.details(cm(), ids);
    }

    private List<Library.Game> readCache() {
        File f = new File(ctx.getFilesDir(), "games.tsv");
        List<Library.Game> out = new ArrayList<>();
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int p = 0, n;
            while (p < b.length && (n = in.read(b, p, b.length - p)) > 0) p += n;
            for (String line : new String(b, 0, p, StandardCharsets.UTF_8).split("\n")) {
                int t = line.indexOf('\t');
                if (t <= 0) continue;
                out.add(new Library.Game(Integer.parseInt(line.substring(0, t)), line.substring(t + 1)));
            }
        } catch (Exception e) {
            return null;
        }
        return out;
    }

    private void writeCache(List<Library.Game> g) {
        StringBuilder b = new StringBuilder();
        for (Library.Game x : g) b.append(x.appId).append('\t').append(x.name.replace('\n', ' ')).append('\n');
        try (OutputStream o = new FileOutputStream(new File(ctx.getFilesDir(), "games.tsv"))) {
            o.write(b.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("Could not save the game list: " + e);
        }
    }
}
