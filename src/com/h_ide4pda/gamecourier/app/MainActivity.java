package com.h_ide4pda.gamecourier.app;

import static com.h_ide4pda.gamecourier.core.I18n.t;
import com.h_ide4pda.gamecourier.core.S;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.h_ide4pda.gamecourier.core.DownloadQueue;
import com.h_ide4pda.gamecourier.core.DownloadQueue.Job;
import com.h_ide4pda.gamecourier.core.EpicApi;
import com.h_ide4pda.gamecourier.core.EpicDownloader;
import com.h_ide4pda.gamecourier.core.EpicManifest;
import com.h_ide4pda.gamecourier.core.Json;
import com.h_ide4pda.gamecourier.core.Library;
import com.h_ide4pda.gamecourier.core.Log;
import com.h_ide4pda.gamecourier.core.SteamAuth;
import com.h_ide4pda.gamecourier.core.SteamException;
import com.h_ide4pda.gamecourier.core.SteamPatch;

public final class MainActivity extends Activity {
    private static final String VERSION = "0.7.5";
    // Idle connections Android keeps. It reads this once, at the app's first web request, so it is set before any.
    static { System.setProperty("http.maxConnections", "16"); }
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    /**
     * Checks of the computer's games for updates run on their own thread and their results are kept while the app runs,
     * so opening a game does not wait behind the whole list and coming back does not start the list over.
     */
    private final ExecutorService updatesBg = Executors.newSingleThreadExecutor();
    /** Reading the appmanifest files: local and quick, never behind a network request. */
    private final ExecutorService filesBg = Executors.newSingleThreadExecutor();
    private static final long UPDATE_CHECK_TTL = 10 * 60 * 1000L;
    /** UI thread only: key of an appmanifest -> {note, "1" if it needs an update or a fix}, when it was checked, queued checks. */
    private final Map<String, String[]> updateNotes = new HashMap<>();
    private final Map<String, Long> updateNoteTime = new HashMap<>();
    private final Set<String> updateQueued = new HashSet<>();
    /** Checks that failed (no network, Steam busy): shown, and tried again on the next visit to the list. */
    private final Set<String> updateFailed = new HashSet<>();
    /** Game details fetched by the list check, reused by a game's screen: appId -> {AppDetails, Long time}. */
    private final Map<Integer, Object[]> detailsCache = new java.util.concurrent.ConcurrentHashMap<>();
    /** The update list on screen: key -> button and the line under the explanation. */
    private Map<String, Button> updateButtons = new HashMap<>();
    private Runnable updatesStatus;
    /** Where the update list was scrolled when a game was opened, so "back" returns to the same place. */
    private int updatesScrollY;
    /** Grows with every screen change, so a result that arrives late never lands on another screen. */
    private int screenSeq;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private SteamSession session;
    private EpicSession epic;
    private String screen = "";
    /** Search text and list position of each library, kept while the app runs (back from a game returns to them). */
    private final String[] query = {"", ""};
    private final int[] listPos = {0, 0}, listTop = {0, 0};
    private Library.AppDetails currentApp;
    private Runnable gameBack;
    private Runnable workshopBack;
    private Runnable guideBack;
    private AlertDialog guardDialog;
    private Runnable poller;

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        setTheme(android.R.style.Theme_DeviceDefault_DayNight);
        super.onCreate(b);
        com.h_ide4pda.gamecourier.core.I18n.setLanguage(Locale.getDefault().getLanguage());
        initLog(this);
        Log.i("GameCourier " + VERSION + " on Android " + Build.VERSION.RELEASE + " (" + Build.MANUFACTURER + " " + Build.MODEL + ")");
        TrafficMeter.tick(this, TrafficMeter.typeOf(this, null), null);
        session = SteamSession.get(this);
        epic = EpicSession.get(this);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        setContentView(root);
        if (DownloadService.queue(this).active() != null) showDownload();
        else showLibrary(false);
    }

    /** Counts the app's traffic while the screen is open and keeps the screen on when the user asked for it. */
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!TrafficMeter.workerTicking) TrafficMeter.tick(MainActivity.this, TrafficMeter.typeOf(MainActivity.this, null), null);
            updateKeepScreen();
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        // back from the "all files access" switch: show the appmanifest files right away
        if (screen.equals("updates") && Environment.isExternalStorageManager() && !updatesListed) showLaptopUpdates();
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(ticker);
        TrafficMeter.flush(this);
        super.onPause();
    }

    private void updateKeepScreen() {
        Job a = DownloadService.queue(this).active();
        boolean on = screen.equals("dark") || (AppSettings.keepScreenOn(this) && a != null && a.running());
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    protected void onDestroy() {
        stopPolling();
        bg.shutdownNow();
        updatesBg.shutdownNow();
        filesBg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (screen.equals("game") && gameBack != null) gameBack.run();
        else if (screen.equals("workshop") && workshopBack != null) workshopBack.run();
        else if (screen.equals("guide") && guideBack != null) guideBack.run();
        else if (screen.equals("game") || screen.equals("download") || screen.equals("epicgame") || screen.equals("updates") || screen.equals("settings")) showLibrary(false);
        else if (screen.equals("update")) showLaptopUpdates();
        else if (screen.equals("dark")) showDownload();
        else super.onBackPressed();
    }

    static void initLog(Context c) {
        final File f = new File(c.getFilesDir(), "gamecourier.log");
        Log.setSink(line -> {
            synchronized (MainActivity.class) {
                if (f.length() > 3_000_000) {
                    File old = new File(f.getPath() + ".1");
                    old.delete();
                    f.renameTo(old);
                }
                try (FileOutputStream o = new FileOutputStream(f, true)) {
                    o.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (IOException ignored) { }
            }
        });
    }

    // ---------------------------------------------------------- ui helpers

    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    /** A status line that takes no room while it is empty. */
    private TextView status(float sp) {
        final TextView t = text("", sp, false);
        t.setVisibility(View.GONE);
        t.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { t.setVisibility(e.length() == 0 ? View.GONE : View.VISIBLE); }
        });
        return t;
    }

    private TextView text(String s, float sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(12), dp(16), dp(16));
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private void setScreen(String name, View v) {
        stopPolling();
        if (screen.equals("dark") && !name.equals("dark")) leaveDark();
        screen = name;
        screenSeq++;
        updateButtons = new HashMap<>();
        updatesStatus = null;
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.addView(content);
        return s;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    static String size(long b) {
        if (b >= 1L << 30) return String.format(Locale.US, t(S.UI_001), b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, t(S.UI_002), b / (double) (1L << 20));
        if (b >= 1L << 10) return String.format(Locale.US, t(S.UI_003), b / 1024.0);
        return b + t(S.UI_004);
    }

    static String friendlyError(Throwable t) {
        if (t instanceof SteamException) {
            int r = ((SteamException) t).eresult;
            if (r == 5) return t(S.UI_005);
            if (r == 84) return t(S.UI_006);
            if (r == 65 || r == 88) return t(S.UI_007);
            if (r == 15) return t(S.UI_008);
        }
        String m = t.getMessage();
        if (t instanceof java.net.UnknownHostException) return t(S.UI_009);
        if (t instanceof OutOfMemoryError) return t(S.SVC_OUT_OF_MEMORY);
        return m == null ? t.toString() : m;
    }

    // --------------------------------------------------------------- stores

    private String store() { return getPreferences(MODE_PRIVATE).getString("store", "steam"); }

    private void setStore(String s) { getPreferences(MODE_PRIVATE).edit().putString("store", s).apply(); showLibrary(false); }

    /** Steam / Epic Games switch shown at the top of the library and login screens. */
    private LinearLayout storeSwitch() {
        LinearLayout r = row();
        boolean epicNow = store().equals("epic");
        Button steam = button(epicNow ? "Steam" : "● Steam", v -> setStore("steam"));
        Button eg = button(epicNow ? "● Epic Games" : "Epic Games", v -> setStore("epic"));
        steam.setEnabled(epicNow);
        eg.setEnabled(!epicNow);
        r.addView(steam, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(eg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    /** Opens the library (or the login) of the selected store. */
    private void showLibrary(boolean forceRefresh) {
        if (store().equals("epic")) {
            if (epic.hasLogin()) showEpicLibrary(forceRefresh); else showEpicLogin();
        } else {
            if (session.hasSavedLogin()) showSteamLibrary(forceRefresh); else showLogin();
        }
    }

    private View downloadBanner() {
        DownloadQueue q = DownloadService.queue(this);
        Job a = q.active();
        int w = q.waitingCount();
        int h = q.history().size();
        if (a == null && w == 0 && h == 0) return null;
        String label = a == null ? t(S.UI_010) + h + ")"
                : (a.running() ? t(S.UI_011) : t(S.UI_012)) + a.name + (w > 0 ? t(S.UI_013) + w : "");
        return button(label + " →", v -> showDownload());
    }

    // --------------------------------------------------------------- login

    private void showLogin() {
        LinearLayout c = column();
        c.addView(storeSwitch());
        c.addView(text("GameCourier", 28, true));
        c.addView(text(t(S.UI_014), 15, false));
        final EditText user = new EditText(this);
        user.setHint(t(S.UI_015));
        user.setSingleLine(true);
        user.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        user.setText(session.accountName());
        final EditText pass = new EditText(this);
        pass.setHint(t(S.UI_016));
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final TextView status = status(14);
        final Button go = button(t(S.UI_017), null);
        go.setOnClickListener(v -> {
            final String u = user.getText().toString().trim(), p = pass.getText().toString();
            if (u.isEmpty() || p.isEmpty()) { status.setText(t(S.UI_018)); return; }
            go.setEnabled(false);
            status.setText(t(S.UI_019));
            bg.execute(() -> {
                try {
                    session.login(u, p, new SteamAuth.Listener() {
                        @Override public void onGuardRequired(SteamAuth.GuardPrompt prompt) { ui.post(() -> showGuard(prompt)); }
                        @Override public void onCodeRejected() { ui.post(() -> toast(t(S.UI_020))); }
                    });
                    ui.post(() -> {
                        dismissGuard();
                        showLibrary(true);
                    });
                } catch (Throwable t) {
                    Log.e("Login failed", t);
                    ui.post(() -> {
                        dismissGuard();
                        go.setEnabled(true);
                        status.setText(friendlyError(t));
                    });
                }
            });
        });
        c.addView(user);
        c.addView(pass);
        c.addView(go);
        c.addView(status);
        TextView note = text(t(S.UI_021)
                + t(S.UI_022), 12, false);
        note.setAlpha(0.7f);
        c.addView(note);
        c.addView(footer());
        setScreen("login", scroll(c));
    }

    private void showGuard(SteamAuth.GuardPrompt p) {
        dismissGuard();
        LinearLayout c = column();
        StringBuilder msg = new StringBuilder();
        if (p.appConfirmation) msg.append(t(S.UI_023));
        if (p.appCode) msg.append(msg.length() > 0 ? t(S.UI_024) : t(S.UI_025));
        else if (p.emailCode) msg.append(msg.length() > 0 ? t(S.UI_026) : t(S.UI_027)).append(p.emailHint != null ? " (" + p.emailHint + ")" : "").append(":");
        if (p.emailConfirmation && !p.emailCode) msg.append(msg.length() > 0 ? "\n\n" : "").append(t(S.UI_028));
        c.addView(text(msg.toString(), 15, false));
        final EditText code = new EditText(this);
        boolean needsCode = p.appCode || p.emailCode;
        if (needsCode) {
            code.setHint(t(S.UI_029));
            code.setSingleLine(true);
            code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            c.addView(code);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Steam Guard").setView(c).setCancelable(false)
                .setNegativeButton(t(S.UI_030), (d, w) -> session.cancelLogin());
        if (needsCode) b.setPositiveButton(t(S.UI_031), null);
        guardDialog = b.create();
        guardDialog.show();
        if (needsCode) {
            guardDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String s = code.getText().toString().trim();
                if (!s.isEmpty()) {
                    session.submitGuardCode(s);
                    code.setText("");
                    toast(t(S.UI_032));
                }
            });
        }
    }

    private void dismissGuard() {
        if (guardDialog != null) {
            try { guardDialog.dismiss(); } catch (Exception ignored) { }
            guardDialog = null;
        }
    }

    // ------------------------------------------------------------- library

    private void showSteamLibrary(boolean forceRefresh) {
        LinearLayout c = column();
        c.addView(storeSwitch());
        LinearLayout top = row();
        final TextView title = text(t(S.UI_033), 22, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button refresh = button(t(S.UI_034), null);
        top.addView(refresh);
        top.addView(small("⚙", v -> showSettings()));
        top.addView(button(t(S.UI_035), v -> new AlertDialog.Builder(this).setMessage(t(S.UI_036))
                .setPositiveButton(t(S.UI_035), (d, w) -> { session.logout(); showLogin(); })
                .setNegativeButton(t(S.UI_030), null).show()));
        c.addView(top);
        View banner = downloadBanner();
        if (banner != null) c.addView(banner);
        c.addView(button(t(S.UI_037), v -> { updatesScrollY = 0; showLaptopUpdates(); }));
        final EditText search = searchBox(c, 0);
        final TextView status = status(14);
        c.addView(status);
        final ListView list = new ListView(this);
        c.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        c.addView(footer());
        final List<Library.Game> shown = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);

        final Runnable apply = () -> {
            List<Library.Game> all = session.cachedGames();
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            adapter.clear();
            if (all != null) {
                for (Library.Game g : all) {
                    if (q.isEmpty() || g.name.toLowerCase(Locale.ROOT).contains(q) || String.valueOf(g.appId).equals(q)) {
                        shown.add(g);
                        adapter.add(g.name);
                    }
                }
                title.setText(t(S.UI_039) + all.size() + ")");
            }
            adapter.notifyDataSetChanged();
        };
        watchSearch(search, 0, list, apply);
        list.setOnItemClickListener((AdapterView<?> parent, View view, int pos, long id) -> {
            rememberPosition(0, list);
            if (pos < shown.size()) openGame(shown.get(pos), status);
        });

        final Runnable doRefresh = () -> {
            refresh.setEnabled(false);
            status.setText(t(S.UI_019));
            bg.execute(() -> {
                try {
                    session.refreshGames((what, done, total) -> ui.post(() -> status.setText(
                            (what.equals("packages") ? t(S.UI_040) : t(S.UI_041)) + done + " / " + total)));
                    ui.post(() -> { status.setText(""); refresh.setEnabled(true); apply.run(); });
                } catch (Throwable t) {
                    Log.e("Library refresh failed", t);
                    ui.post(() -> {
                        refresh.setEnabled(true);
                        status.setText(t(S.UI_042) + friendlyError(t));
                        if (!session.hasSavedLogin()) showLibrary(false);
                    });
                }
            });
        };
        refresh.setOnClickListener(v -> doRefresh.run());
        setScreen("library", c);
        apply.run();
        list.setSelectionFromTop(listPos[0], listTop[0]);
        if (forceRefresh || session.cachedGames() == null) doRefresh.run();
    }

    private void openGame(final Library.Game g, final TextView status) {
        status.setText(t(S.UI_043) + g.name + t(S.UI_RQ) + "…");
        bg.execute(() -> {
            try {
                final Library.AppDetails d = session.details(g.appId);
                ui.post(() -> { status.setText(""); showGame(d); });
            } catch (Throwable t) {
                Log.e("Details failed", t);
                ui.post(() -> status.setText(t(S.UI_042) + friendlyError(t)));
            }
        });
    }

    // ---------------------------------------------------------------- epic

    private void showEpicLogin() {
        LinearLayout c = column();
        c.addView(storeSwitch());
        c.addView(text(t(S.UI_044), 22, true));
        final TextView status = text(t(S.UI_045), 13, false);
        c.addView(status);
        c.addView(button(t(S.UI_046), v -> manualEpicCode(status)));
        final WebView web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUserAgentString(ws.getUserAgentString().replace("; wv", ""));
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        final boolean[] handled = {false};
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                if (handled[0] || url == null || !url.contains("/id/api/redirect")) return;
                view.evaluateJavascript("document.body ? document.body.innerText : ''", value -> {
                    String code = EpicApi.extractCode(value);
                    if (code != null && !handled[0]) {
                        handled[0] = true;
                        finishEpicLogin(code, status);
                    } else if (code == null) {
                        Log.w("Epic redirect page without a code");
                        status.setText(t(S.UI_047));
                    }
                });
            }
        });
        c.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setScreen("epiclogin", c);
        web.loadUrl(EpicApi.loginUrl());
    }

    private void manualEpicCode(final TextView status) {
        LinearLayout c = column();
        c.addView(text(t(S.UI_048), 14, false));
        final EditText code = new EditText(this);
        code.setHint("authorizationCode");
        code.setSingleLine(false);
        c.addView(code);
        AlertDialog d = new AlertDialog.Builder(this).setTitle(t(S.UI_049)).setView(c)
                .setNeutralButton(t(S.UI_050), null)
                .setPositiveButton(t(S.UI_017), null)
                .setNegativeButton(t(S.UI_030), null).create();
        d.show();
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(EpicApi.loginUrl()))); }
            catch (Exception e) { toast(t(S.UI_051)); }
        });
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String c2 = EpicApi.extractCode(code.getText().toString());
            if (c2 == null) { toast(t(S.UI_052)); return; }
            d.dismiss();
            finishEpicLogin(c2, status);
        });
    }

    private void finishEpicLogin(final String code, final TextView status) {
        status.setText(t(S.UI_053));
        bg.execute(() -> {
            try {
                epic.loginWithCode(code);
                ui.post(() -> showEpicLibrary(true));
            } catch (Throwable t) {
                Log.e("Epic login failed", t);
                ui.post(() -> status.setText(t(S.UI_054) + friendlyError(t) + t(S.UI_055)));
            }
        });
    }

    private void showEpicLibrary(boolean forceRefresh) {
        LinearLayout c = column();
        c.addView(storeSwitch());
        LinearLayout top = row();
        final TextView title = text(t(S.UI_056), 22, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button refresh = button(t(S.UI_034), null);
        top.addView(refresh);
        top.addView(small("⚙", v -> showSettings()));
        top.addView(button(t(S.UI_035), v -> new AlertDialog.Builder(this).setMessage(t(S.UI_057))
                .setPositiveButton(t(S.UI_035), (d, w) -> {
                    epic.logout();
                    try { CookieManager.getInstance().removeAllCookies(null); } catch (Exception ignored) { }
                    showLibrary(false);
                })
                .setNegativeButton(t(S.UI_030), null).show()));
        c.addView(top);
        View banner = downloadBanner();
        if (banner != null) c.addView(banner);
        c.addView(button(t(S.UI_037), v -> { updatesScrollY = 0; showLaptopUpdates(); }));
        final EditText search = searchBox(c, 1);
        final TextView status = status(14);
        c.addView(status);
        final ListView list = new ListView(this);
        c.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        c.addView(footer());
        final List<EpicApi.Game> shown = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        final Runnable apply = () -> {
            List<EpicApi.Game> all = epic.cachedGames();
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            adapter.clear();
            if (all != null) {
                for (EpicApi.Game g : all) {
                    if (q.isEmpty() || g.title.toLowerCase(Locale.ROOT).contains(q)) { shown.add(g); adapter.add(g.title); }
                }
                title.setText(t(S.UI_058) + all.size() + ")");
            }
            adapter.notifyDataSetChanged();
        };
        watchSearch(search, 1, list, apply);
        list.setOnItemClickListener((AdapterView<?> parent, View view, int pos, long id) -> {
            rememberPosition(1, list);
            if (pos < shown.size()) showEpicGame(shown.get(pos));
        });
        final Runnable doRefresh = () -> {
            refresh.setEnabled(false);
            status.setText(t(S.UI_059));
            bg.execute(() -> {
                try {
                    epic.refreshGames((what, done, total) -> ui.post(() -> status.setText(t(S.UI_060) + done + " / " + total)));
                    ui.post(() -> { status.setText(""); refresh.setEnabled(true); apply.run(); });
                } catch (Throwable t) {
                    Log.e("Epic library refresh failed", t);
                    ui.post(() -> {
                        refresh.setEnabled(true);
                        status.setText(t(S.UI_042) + friendlyError(t));
                        if (!epic.hasLogin()) showLibrary(false);
                    });
                }
            });
        };
        refresh.setOnClickListener(v -> doRefresh.run());
        setScreen("epiclibrary", c);
        apply.run();
        list.setSelectionFromTop(listPos[1], listTop[1]);
        if (forceRefresh || epic.cachedGames() == null) doRefresh.run();
    }

    private void showEpicGame(final EpicApi.Game g) {
        LinearLayout c = column();
        c.addView(button(t(S.UI_061), v -> showLibrary(false)));
        c.addView(text(g.title, 22, true));
        c.addView(text(t(S.UI_062) + g.folder + t(S.UI_RQ) + " · " + g.appName, 13, false));
        final TextView summary = text(t(S.UI_063), 14, false);
        c.addView(summary);
        final long[] installSize = {0};
        final Button go = button(downloadLabel(), v -> {
            Job j = new Job();
            j.kind = "epic";
            j.name = g.title;
            j.epicAppName = g.appName;
            j.epicNamespace = g.namespace;
            j.epicCatalogItemId = g.catalogItemId;
            j.epicFolder = g.folder;
            j.epicBuildVersion = g.buildVersion;
            j.estimate = installSize[0];
            enqueue(j, () -> showLibrary(false));
        });
        go.setEnabled(false);
        c.addView(go);
        TextView note = text(t(S.UI_064), 12, false);
        note.setAlpha(0.7f);
        c.addView(note);
        c.addView(text(t(S.UI_EPIC_PC), 14, false));
        setScreen("epicgame", scroll(c));
        bg.execute(() -> {
            try {
                EpicManifest m = EpicDownloader.fetchManifest(epic.api(), g, null);
                final long install = m.installSize(), dl = m.downloadSize();
                installSize[0] = install;
                ui.post(() -> {
                    File root = DownloadService.epicRoot();
                    File probe = root.exists() ? root : Environment.getExternalStorageDirectory();
                    summary.setText(t(S.UI_065) + m.buildVersion + t(S.UI_066) + size(install) + t(S.UI_067) + size(dl)
                            + t(S.UI_068) + size(probe.getUsableSpace()) + queueSpaceNote(install, probe.getUsableSpace())
                            + t(S.UI_069) + g.folder);
                    go.setEnabled(true);
                });
            } catch (Throwable t) {
                Log.e("Epic manifest failed", t);
                ui.post(() -> { summary.setText(t(S.UI_070) + friendlyError(t)); go.setEnabled(true); });
            }
        });
    }

    // ---------------------------------------------------------------- game

    /** Steam language codes and the matching locale, so the names come out in the phone's language. */
    private static final Map<String, String> LANG = new HashMap<>();
    private static final String[] LANG_PAIRS;
    static {
        String[] l = {"english", "en", "russian", "ru", "ukrainian", "uk", "german", "de", "french", "fr", "italian", "it",
                "spanish", "es-ES", "latam", "es-419", "polish", "pl", "brazilian", "pt-BR", "portuguese", "pt-PT", "japanese", "ja",
                "koreana", "ko", "schinese", "zh-Hans", "tchinese", "zh-Hant", "czech", "cs", "dutch", "nl", "turkish", "tr",
                "arabic", "ar", "hungarian", "hu", "swedish", "sv", "danish", "da", "finnish", "fi", "norwegian", "nb", "thai", "th",
                "greek", "el", "romanian", "ro", "bulgarian", "bg", "vietnamese", "vi", "indonesian", "id"};
        for (int i = 0; i < l.length; i += 2) LANG.put(l[i], l[i + 1]);
        LANG_PAIRS = l;
    }

    /** The Steam language of the phone's language: exact region first (pt-BR, zh-TW), then the language alone. */
    private static String phoneSteamLanguage() {
        Locale p = Locale.getDefault();
        String any = null;
        for (int i = 0; i < LANG_PAIRS.length; i += 2) {
            Locale g = Locale.forLanguageTag(LANG_PAIRS[i + 1]);
            if (!g.getLanguage().equals(p.getLanguage())) continue;
            if (!g.getCountry().isEmpty() && g.getCountry().equals(p.getCountry())) return LANG_PAIRS[i];
            if (!g.getScript().isEmpty() && g.getScript().equals(p.getScript())) return LANG_PAIRS[i];
            if (any == null) any = LANG_PAIRS[i];
        }
        return any != null ? any : "english";
    }

    private static final String[] LANG_ORDER = {"english", "russian", "ukrainian", "german", "french", "italian", "spanish", "latam",
            "polish", "brazilian", "portuguese", "japanese", "koreana", "schinese", "tchinese", "czech", "turkish"};

    private static String langName(String code) {
        String tag = LANG.get(code);
        if (tag == null) return code;
        String n = Locale.forLanguageTag(tag).getDisplayName(Locale.forLanguageTag(com.h_ide4pda.gamecourier.core.I18n.lang()));
        return n.isEmpty() ? code : n.substring(0, 1).toUpperCase(Locale.forLanguageTag(tag)) + n.substring(1);
    }

    private void showGame(final Library.AppDetails app) { showGame(app, null); }

    /** {@code back}: where Back goes (the game on the computer it was opened from); null: the game list. */
    private void showGame(final Library.AppDetails app, final Runnable back) {
        currentApp = app;
        gameBack = back;
        LinearLayout c = column();
        c.addView(back != null ? button(t(S.UI_143), v -> back.run()) : button(t(S.UI_061), v -> showLibrary(false)));
        c.addView(text(app.name, 22, true));
        c.addView(text("AppID " + app.appId + t(S.UI_101) + app.installDir + t(S.UI_102) + app.buildId, 13, false));

        final List<String> langs = new ArrayList<>(app.languages);
        for (String l : app.supportedLanguages) if (!langs.contains(l)) langs.add(l);
        if (langs.isEmpty()) for (String l : LANG_ORDER) langs.add(l);
        int def = langs.indexOf(phoneSteamLanguage());
        if (def < 0) def = Math.max(0, langs.indexOf("english"));
        List<String> names = new ArrayList<>();
        for (String l : langs) names.add(langName(l));
        c.addView(text(t(S.UI_103), 14, true));
        final Spinner lang = new Spinner(this);
        lang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        lang.setSelection(def);
        c.addView(lang);
        final TextView langNote = text("", 12, false);
        langNote.setAlpha(0.7f);
        c.addView(langNote);

        // DLC: one box per DLC with files of its own; DLC not on the account are shown but cannot be picked.
        final Map<Library.Dlc, CheckBox> dlcBoxes = new LinkedHashMap<>();
        final boolean[] syncing = {false};
        CheckBox allDlc = null;
        if (!app.dlcs.isEmpty() || app.dlcWithoutFiles > 0) {
            c.addView(text(t(S.UI_DLC_TITLE), 14, true));
            int owned = 0, notOwned = 0;
            for (Library.Dlc x : app.dlcs) { if (x.owned) owned++; else notOwned++; }
            if (owned > 0) {
                TextView hint = text(t(S.UI_DLC_HINT), 12, false);
                hint.setAlpha(0.7f);
                c.addView(hint);
            }
            if (owned > 1) {
                allDlc = new CheckBox(this);
                allDlc.setText(t(S.UI_DLC_ALL));
                allDlc.setChecked(true);
                c.addView(allDlc);
            }
            for (Library.Dlc x : app.dlcs) {
                CheckBox b = new CheckBox(this);
                if (x.owned) {
                    b.setChecked(true);
                    dlcBoxes.put(x, b);
                } else {
                    b.setText(x.name + t(S.UI_DLC_NOT_OWNED));
                    b.setChecked(false);
                    b.setEnabled(false);
                }
                c.addView(b);
            }
            StringBuilder note = new StringBuilder();
            if (notOwned > 0) note.append(t(S.UI_DLC_FREE));
            if (app.dlcWithoutFiles > 0) {
                if (note.length() > 0) note.append('\n');
                note.append(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_DLC_NO_FILES, app.dlcWithoutFiles));
            }
            if (note.length() > 0) {
                TextView n = text(note.toString(), 12, false);
                n.setAlpha(0.7f);
                c.addView(n);
            }
        }
        final CheckBox allBox = allDlc;

        final TextView summary = text("", 14, false);
        c.addView(summary);
        final Button go = button(downloadLabel(), null);
        c.addView(go);
        final TextView depotsText = text("", 12, false);
        depotsText.setAlpha(0.7f);
        c.addView(depotsText);

        final Runnable recalc = () -> {
            String l = langs.get(Math.max(0, lang.getSelectedItemPosition()));
            List<Library.Depot> sel = Library.select(app, l, chosenDlc(dlcBoxes));
            for (Map.Entry<Library.Dlc, CheckBox> e : dlcBoxes.entrySet()) {
                long sz = 0;
                for (Library.Depot d : Library.select(app, l, java.util.Collections.singleton(e.getKey().appId)))
                    if (d.dlcAppId == e.getKey().appId) sz += d.size;
                e.getValue().setText(e.getKey().name + (sz > 0 ? " — " + size(sz) : ""));
            }
            langNote.setText(app.languages.contains(l) ? t(S.UI_105)
                    : !Library.installLanguage(app, l).equalsIgnoreCase(l) ? t(S.UI_LANG_FALLBACK)
                    : t(S.UI_106));
            long size = 0, dl = 0;
            StringBuilder sb = new StringBuilder(t(S.UI_107));
            for (Library.Depot d : sel) {
                size += d.size;
                dl += d.downloadSize > 0 ? d.downloadSize : d.size;
                sb.append("• ").append(d.depotId).append(d.name != null ? " " + d.name : "")
                        .append(d.size > 0 ? " — " + size(d.size) : "").append('\n');
            }
            File rootDir = DownloadService.libraryRoot();
            File probe = rootDir.exists() ? rootDir : Environment.getExternalStorageDirectory();
            summary.setText(sel.isEmpty() ? t(S.UI_108) :
                    t(S.UI_109) + size(size) + t(S.UI_067) + size(dl) + t(S.UI_068) + size(probe.getUsableSpace())
                            + queueSpaceNote(size, probe.getUsableSpace())
                            + t(S.UI_110) + app.installDir);
            depotsText.setText(sb.toString());
            go.setEnabled(!sel.isEmpty());
        };
        lang.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { recalc.run(); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        for (CheckBox b : dlcBoxes.values()) {
            b.setOnCheckedChangeListener((v, x) -> {
                if (syncing[0]) return;
                if (allBox != null) {
                    boolean every = true;
                    for (CheckBox o : dlcBoxes.values()) if (!o.isChecked()) every = false;
                    syncing[0] = true;
                    allBox.setChecked(every);
                    syncing[0] = false;
                }
                recalc.run();
            });
        }
        if (allBox != null) {
            allBox.setOnCheckedChangeListener((v, x) -> {
                if (syncing[0]) return;
                syncing[0] = true;
                for (CheckBox o : dlcBoxes.values()) o.setChecked(x);
                syncing[0] = false;
                recalc.run();
            });
        }
        go.setOnClickListener(v -> {
            String l = langs.get(Math.max(0, lang.getSelectedItemPosition()));
            List<Library.Depot> sel = Library.select(app, l, chosenDlc(dlcBoxes));
            Job j = new Job();
            j.kind = "steam";
            j.appId = app.appId;
            j.name = app.name;
            j.language = l;
            j.installDir = app.installDir;
            for (Library.Depot d : sel) { j.depotIds.add(d.depotId); j.estimate += d.size; }
            enqueue(j, () -> showLibrary(false));
        });
        recalc.run();
        setScreen("game", scroll(c));
    }

    private static Set<Integer> chosenDlc(Map<Library.Dlc, CheckBox> boxes) {
        Set<Integer> out = new HashSet<>();
        for (Map.Entry<Library.Dlc, CheckBox> e : boxes.entrySet()) if (e.getValue().isChecked()) out.add(e.getKey().appId);
        return out;
    }

    /** The download button either starts at once or joins the queue. */
    private String downloadLabel() {
        DownloadQueue q = DownloadService.queue(this);
        return q.busy() ? t(S.UI_111) + q.waitingCount() + t(S.UI_112) + DownloadQueue.MAX_WAITING + ")" : t(S.UI_113);
    }

    /** Line about the queue ahead and whether the phone has room for all of it. */
    private String queueSpaceNote(long thisSize, long free) {
        DownloadQueue q = DownloadService.queue(this);
        String net = t(S.UI_114) + NetworkGate.label(NetworkGate.mode(this)) + t(S.UI_115);
        if (!q.busy()) return (thisSize > free ? t(S.UI_116) : "") + net;
        long ahead = q.queuedEstimate();
        return t(S.UI_117) + size(ahead) + (ahead + thisSize > free ? t(S.UI_118) : "") + net;
    }

    private void enqueue(Job j, Runnable afterQueued) {
        if (!ensureDownloadPermissions()) return;
        DownloadQueue.Result r = DownloadService.enqueue(this, j);
        toast(r.message);
        if (!r.ok) return;
        if (r.startNow) showDownload();
        else afterQueued.run();
    }

    /** Storage access is required; notifications and battery exemption are requested once. */
    /** The system page with the "all files access" switch of this app. */
    private void openFilesAccess() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    private boolean ensureDownloadPermissions() {
        if (!Environment.isExternalStorageManager()) {
            new AlertDialog.Builder(this).setTitle(t(S.UI_119))
                    .setMessage(t(S.UI_120))
                    .setPositiveButton(t(S.UI_121), (d, w) -> openFilesAccess())
                    .setNegativeButton(t(S.UI_030), null).show();
            return false;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName()) && !getPreferences(MODE_PRIVATE).getBoolean("askedBattery", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedBattery", true).apply();
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                Log.w("Battery optimization prompt unavailable: " + e);
            }
        }
        return true;
    }

    // ------------------------------------------------------ laptop updates

    private static final int PICK_ACF = 7;

    /** appmanifest_*.acf copied from the computer into Download/SteamUpdates. */
    private static List<File> findAcfFiles() {
        List<File> out = new ArrayList<>();
        File[] k = DownloadService.ensureUpdatesFolder().listFiles();
        if (k == null) return out;
        java.util.Arrays.sort(k);
        for (File f : k) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (f.isFile() && n.startsWith("appmanifest") && n.endsWith(".acf") && f.length() < 2_000_000) out.add(f);
        }
        return out;
    }

    private boolean updatesListed;

    /** The whole way in plain words: which file goes from where to where, for updates, DLC, the Workshop and new games. */
    private void showGuide(final Runnable back) {
        guideBack = back;
        LinearLayout c = column();
        c.addView(button(t(S.UI_061), v -> back.run()));
        c.addView(text(t(S.UI_GUIDE_TITLE), 22, true));
        c.addView(text(t(S.UI_GUIDE_INTRO), 14, false));
        String[][] parts = {
                {t(S.UI_GUIDE_FOLDERS_H), t(S.UI_GUIDE_FOLDERS)},
                {t(S.UI_GUIDE_UPDATE_H), t(S.UI_GUIDE_UPDATE)},
                {t(S.UI_GUIDE_WS_H), t(S.UI_GUIDE_WS)},
                {t(S.UI_GUIDE_GAME_H), t(S.UI_GUIDE_GAME)},
                {t(S.UI_GUIDE_NUMBER_H), t(S.UI_GUIDE_NUMBER)},
        };
        for (String[] p : parts) {
            TextView h = text(p[0], 17, true);
            h.setPadding(0, dp(16), 0, dp(4));
            c.addView(h);
            TextView body = text(p[1], 14, false);
            body.setTextIsSelectable(true);
            c.addView(body);
        }
        setScreen("guide", scroll(c));
    }

    private void showLaptopUpdates() {
        updatesListed = Environment.isExternalStorageManager();
        LinearLayout c = column();
        c.addView(button(t(S.UI_061), v -> showLibrary(false)));
        c.addView(text(t(S.UI_122), 22, true));
        c.addView(button(t(S.UI_GUIDE_OPEN), v -> showGuide(this::showLaptopUpdates)));
        c.addView(text(t(S.UI_123)
                + t(S.UI_124)
                + t(S.UI_125)
                + t(S.UI_126), 14, false));
        final TextView status = status(14);
        c.addView(status);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        c.addView(list);
        c.addView(button(t(S.UI_127), v -> pickAcf()));
        final ScrollView updatesScroll = scroll(c);
        setScreen("updates", updatesScroll);
        if (!Environment.isExternalStorageManager()) {
            status.setText(t(S.UI_128));
            // right under the explanation, so the way to the switch is one tap; onResume reloads the list
            c.addView(button(t(S.UI_ALLOW_FILES), v -> openFilesAccess()), c.indexOfChild(status) + 1);
            return;
        }
        status.setText(t(S.UI_129));
        final int seq = screenSeq;
        filesBg.execute(() -> {
            final List<Object[]> rows = new ArrayList<>();
            for (File f : findAcfFiles()) {
                try {
                    byte[] b = java.nio.file.Files.readAllBytes(f.toPath());
                    rows.add(new Object[]{f.getName(), SteamPatch.parseAcf(b), b, f});
                } catch (Exception e) {
                    Log.w("Not an appmanifest: " + f + ": " + e.getMessage());
                }
            }
            ui.post(() -> {
                if (seq != screenSeq) return;
                final List<String> keys = new ArrayList<>();
                for (Object[] r : rows) {
                    final SteamPatch.Installed in = (SteamPatch.Installed) r[1];
                    final String fileName = (String) r[0];
                    final byte[] bytes = (byte[]) r[2];
                    final File f = (File) r[3];
                    final String key = fileName + ":" + bytes.length + ":" + java.util.Arrays.hashCode(bytes);
                    Button b = button(updateLine(in, key), v -> { updatesScrollY = updatesScroll.getScrollY(); showLaptopUpdate(bytes, fileName, f); });
                    b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    list.addView(b);
                    updateButtons.put(key, b);
                    keys.add(key);
                    if (freshNote(key) == null || updateFailed.contains(key)) queueUpdateCheck(key, in);
                }
                updatesStatus = () -> {
                    if (rows.isEmpty()) { status.setText(t(S.UI_130)); return; }
                    int checked = 0, updates = 0;
                    for (String k : keys) {
                        String[] n = freshNote(k);
                        if (n == null) continue;
                        checked++;
                        if (n[1].equals("1")) updates++;
                    }
                    status.setText(t(S.UI_131) + rows.size() + (checked < keys.size() ? t(S.UI_132) : t(S.UI_137) + updates));
                };
                updatesStatus.run();
                final int y = updatesScrollY;
                if (y > 0) updatesScroll.post(() -> updatesScroll.scrollTo(0, y));
            });
        });
    }

    /** A game's line in the update list, with the result of its check when there is one. */
    private String updateLine(SteamPatch.Installed in, String key) {
        String[] n = freshNote(key);
        return title(in) + t(S.UI_133) + in.buildId + (n != null ? " · " + n[0] : "");
    }

    private String[] freshNote(String key) {
        Long at = updateNoteTime.get(key);
        return at != null && System.currentTimeMillis() - at < UPDATE_CHECK_TTL ? updateNotes.get(key) : null;
    }

    /** Checks one game on the update thread; the result goes to the cache and to its button if the list is on screen. */
    private void queueUpdateCheck(final String key, final SteamPatch.Installed in) {
        if (!updateQueued.add(key)) return;
        updatesBg.execute(() -> {
            String note;
            boolean update = false;
            try {
                Library.AppDetails app = session.details(in.appId);
                detailsCache.put(in.appId, new Object[]{app, System.currentTimeMillis()});
                List<Library.Depot> t = SteamPatch.targets(app, in);
                if (SteamPatch.upToDate(app, in, t) && SteamPatch.languageFix(app, in) != null) {
                    note = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_LANG_FIX_NOTE, in.language);
                    update = true;
                }
                else if (SteamPatch.upToDate(app, in, t)) note = t(S.UI_134);
                else if (app.buildId == in.buildId) {
                    // the same build: Steam lists depots the computer does not have, which is no game update
                    note = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_SAME_BUILD, SteamPatch.changedDepots(in, t));
                    for (Library.Depot d : t) if (!in.depots.containsKey(d.depotId)) Log.i("App " + in.appId + ": depot " + d.depotId
                            + " (" + d.name + ", lang '" + d.language + "', dlc " + d.dlcAppId + ", " + d.size + " bytes) is not installed on the computer");
                }
                else { note = t(S.UI_135) + app.buildId; update = true; }
            } catch (Throwable e) {
                note = t(S.UI_136) + friendlyError(e);
            }
            final String n = note;
            final boolean u = update;
            final boolean failed = note.startsWith(t(S.UI_136));
            ui.post(() -> {
                updateQueued.remove(key);
                updateNotes.put(key, new String[]{n, u ? "1" : "0"});
                updateNoteTime.put(key, System.currentTimeMillis());
                if (failed) updateFailed.add(key); else updateFailed.remove(key);
                Button b = updateButtons.get(key);
                if (b != null) b.setText(title(in) + t(S.UI_133) + in.buildId + " · " + n);
                if (updatesStatus != null) updatesStatus.run();
            });
        });
    }

    private static String title(SteamPatch.Installed in) {
        return in.name != null && !in.name.isEmpty() ? in.name : in.installDir;
    }

    private void pickAcf() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(i, PICK_ACF);
        } catch (Exception e) {
            toast(t(S.UI_138) + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_ACF || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        bg.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException(t(S.UI_139));
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    if (o.size() > 2_000_000) throw new IOException(t(S.UI_140));
                }
                final byte[] b = o.toByteArray();
                SteamPatch.parseAcf(b);
                String name = uri.getLastPathSegment();
                final String shown = name == null ? t(S.UI_141) : name.substring(name.lastIndexOf('/') + 1);
                ui.post(() -> showLaptopUpdate(b, shown, null));
            } catch (Exception e) {
                Log.w("Picked file rejected: " + e);
                ui.post(() -> toast(t(S.UI_142) + friendlyError(e)));
            }
        });
    }

    /**
     * A game on the computer, from its appmanifest: the update, DLC owned but not on the computer, the whole game
     * again. {@code file}: the appmanifest in Download/SteamUpdates (null when picked by hand), which can be removed.
     */
    private void showLaptopUpdate(final byte[] acfBytes, final String fileName, final File file) {
        final SteamPatch.Installed in;
        try {
            in = SteamPatch.parseAcf(acfBytes);
        } catch (IOException e) {
            toast(friendlyError(e));
            return;
        }
        final Runnable again = () -> showLaptopUpdate(acfBytes, fileName, file);
        LinearLayout c = column();
        c.addView(button(t(S.UI_143), v -> showLaptopUpdates()));
        c.addView(text(title(in), 22, true));
        String updated = "";
        if (in.lastUpdated > 0) {
            java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM,
                    Locale.forLanguageTag(com.h_ide4pda.gamecourier.core.I18n.lang()));
            updated = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_PC_UPDATED, df.format(new java.util.Date(in.lastUpdated * 1000)));
        }
        c.addView(text(t(S.UI_144) + fileName + " · AppID " + in.appId + t(S.UI_145) + in.buildId + t(S.UI_146) + langName(in.language)
                + t(S.UI_147) + in.installDir + t(S.UI_RQ) + updated, 13, false));
        final TextView info = text(t(S.UI_148), 14, false);
        c.addView(info);
        final LinearLayout dlcBox = new LinearLayout(this);
        dlcBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(dlcBox);
        final Button go = button(DownloadService.queue(this).busy() ? downloadLabel() : t(S.UI_149), null);
        go.setEnabled(false);
        c.addView(go);
        final TextView newsTitle = text("", 16, true);
        newsTitle.setVisibility(View.GONE);
        c.addView(newsTitle);
        final TextView news = text("", 13, false);
        news.setVisibility(View.GONE);
        news.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);
        news.setTextIsSelectable(true);
        c.addView(news);
        final TextView depotsText = text("", 12, false);
        depotsText.setAlpha(0.7f);
        c.addView(depotsText);
        final LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        c.addView(more);
        if (file != null) {
            more.addView(button(t(S.UI_PC_REMOVE), v -> new AlertDialog.Builder(this)
                    .setMessage(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_PC_REMOVE_ASK, file.getName()))
                    .setPositiveButton(t(S.UI_PC_REMOVE), (d, w) -> {
                        if (file.delete() || !file.exists()) { Log.i("Removed " + file); updatesScrollY = 0; showLaptopUpdates(); }
                        else toast(t(S.UI_PC_REMOVE_FAILED));
                    })
                    .setNegativeButton(t(S.UI_030), null).show()));
        }
        setScreen("update", scroll(c));
        final int seq = screenSeq;
        Object[] cached = detailsCache.get(in.appId);
        final Library.AppDetails known = cached != null && System.currentTimeMillis() - (Long) cached[1] < UPDATE_CHECK_TTL
                ? (Library.AppDetails) cached[0] : null;
        // details the list has just fetched are used at once; otherwise this request goes first, not behind the list
        (known != null ? filesBg : bg).execute(() -> {
            try {
                final Library.AppDetails app = known != null ? known : session.details(in.appId);
                if (known == null) detailsCache.put(in.appId, new Object[]{app, System.currentTimeMillis()});
                final List<Library.Depot> updateTargets = SteamPatch.targets(app, in);
                final List<Library.Dlc> missing = SteamPatch.missingDlc(app, in);
                ui.post(() -> {
                    if (seq != screenSeq) return;
                    int at = 0;
                    if (app.hasWorkshop) more.addView(button(t(S.UI_WS_OPEN), v -> showWorkshop(in, app, again)), at++);
                    // the whole game, as from the game list: when it is gone from the computer or should be downloaded anew
                    more.addView(button(t(S.UI_PC_WHOLE), v -> showGame(app, again)), at++);
                    TextView wholeNote = text(t(S.UI_PC_WHOLE_NOTE), 12, false);
                    wholeNote.setAlpha(0.7f);
                    more.addView(wholeNote, at);
                    if (!in.betaKey.isEmpty() && !in.betaKey.equalsIgnoreCase("public")) {
                        info.setText(t(S.UI_154) + in.betaKey + t(S.UI_155));
                        return;
                    }
                    if (updateTargets.isEmpty()) {
                        info.setText(t(S.UI_156));
                        return;
                    }
                    final Map<Library.Dlc, CheckBox> boxes = dlcList(dlcBox, app, in, missing);
                    final String langFix = SteamPatch.languageFix(app, in);
                    final String langText = langFix == null ? "" : com.h_ide4pda.gamecourier.core.I18n.f(S.UI_LANG_FIX, in.language, langFix, in.appId);
                    final boolean upToDate = SteamPatch.upToDate(app, in, updateTargets);
                    final Runnable recalc = () -> {
                        Set<Integer> add = chosenDlc(boxes);
                        List<Library.Depot> targets = SteamPatch.targets(app, in, add);
                        long dlcSize = 0;
                        for (Library.Depot d : targets) if (d.dlcAppId != 0 && add.contains(d.dlcAppId)) dlcSize += d.size;
                        String dlcLine = add.isEmpty() ? "" : com.h_ide4pda.gamecourier.core.I18n.f(S.UI_PC_DLC_SIZE, size(dlcSize));
                        StringBuilder sb = new StringBuilder(t(S.UI_150));
                        for (Library.Depot d : targets) {
                            Long old = in.depots.get(d.depotId);
                            sb.append("• ").append(d.depotId).append(d.name != null ? " " + d.name : "")
                                    .append(old == null ? t(S.UI_151) + (d.size > 0 ? ", " + size(d.size) : "") : old == d.manifestGid ? t(S.UI_152) : t(S.UI_153)).append('\n');
                        }
                        depotsText.setText(sb.toString());
                        String where = t(S.UI_163) + SteamPatch.folderName(app, in);
                        boolean busy = DownloadService.queue(this).busy();
                        if (upToDate && add.isEmpty() && langFix == null) {
                            info.setText(t(S.UI_157) + app.buildId + t(S.UI_158));
                            go.setText(busy ? downloadLabel() : t(S.UI_149));
                            go.setEnabled(false);
                            return;
                        }
                        if (upToDate) {
                            // Nothing new in the game: only the ticked DLC, or an update with no files that fixes the language.
                            info.setText(t(S.UI_157) + app.buildId + (add.isEmpty() ? "" : t(S.UI_PC_ONLY_DLC)) + dlcLine
                                    + (langText.isEmpty() ? "" : "\n\n" + langText) + "\n\n" + where);
                            go.setText(busy ? downloadLabel() : add.isEmpty() ? t(S.UI_LANG_FIX_GO) : t(S.UI_PC_GO_DLC));
                        } else {
                            info.setText(t(S.UI_159) + app.buildId + t(S.UI_160) + SteamPatch.changedDepots(in, updateTargets)
                                    + t(S.UI_112) + updateTargets.size() + t(S.UI_161)
                                    + t(S.UI_162) + NetworkGate.label(NetworkGate.mode(this)) + "\n"
                                    + where + dlcLine
                                    + (SteamPatch.alreadyDownloaded(new File(DownloadService.updatesRoot(), SteamPatch.folderName(app, in)),
                                            in.appId, in.buildId, app.buildId, targets) ? t(S.UI_164) : "")
                                    + (langText.isEmpty() ? "" : "\n\n" + langText));
                            go.setText(busy ? downloadLabel() : add.isEmpty() ? t(S.UI_149) : t(S.UI_PC_GO_BOTH));
                        }
                        go.setEnabled(true);
                    };
                    for (CheckBox b : boxes.values()) b.setOnCheckedChangeListener((v, x) -> recalc.run());
                    recalc.run();
                    loadNews(newsTitle, news, in, upToDate);
                    go.setOnClickListener(v -> {
                        Set<Integer> add = chosenDlc(boxes);
                        Job j = new Job();
                        j.kind = "steam-patch";
                        j.appId = in.appId;
                        j.name = app.name + (upToDate && !add.isEmpty() ? t(S.UI_PC_JOB_DLC) : t(S.UI_165));
                        j.language = in.language;
                        j.installDir = in.installDir;
                        j.acf = acfBytes;
                        j.addDlc.addAll(add);
                        enqueue(j, this::showLaptopUpdates);
                    });
                });
            } catch (Throwable t) {
                Log.e("Update check failed", t);
                ui.post(() -> { if (seq == screenSeq) info.setText(t(S.UI_042) + friendlyError(t)); });
            }
        });
    }

    /**
     * The game's Steam Workshop: items of this game the account is subscribed to, marked with what the computer has
     * (from its appworkshop_<appid>.acf copied into Download/SteamUpdates), and items added by link. Ticked items are
     * downloaded into their own folder in SteamUpdates with an installer for the computer.
     */
    private void showWorkshop(final SteamPatch.Installed in, final Library.AppDetails app, final Runnable back) {
        workshopBack = back;
        LinearLayout c = column();
        c.addView(button(t(S.UI_143), v -> back.run()));
        c.addView(text(t(S.UI_WS_TITLE) + " · " + app.name, 22, true));
        TextView how = text(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_HOW, app.appId) + "\n" + t(S.UI_WS_LINK_NOTE), 13, false);
        how.setAlpha(0.8f);
        c.addView(how);
        c.addView(button(t(S.UI_GUIDE_OPEN), v -> showGuide(() -> showWorkshop(in, app, back))));
        // the game's Workshop in the Steam app (or the browser): to find and subscribe to items
        LinearLayout links = row();
        links.addView(button(t(S.UI_WS_BROWSE), v -> openUrl("https://steamcommunity.com/app/" + app.appId + "/workshop/")),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // back from the Steam app after subscribing: the list again, with the new subscriptions
        links.addView(small("⟳", v -> showWorkshop(in, app, back)));
        c.addView(links);
        final TextView pcNote = text("", 13, false);
        c.addView(pcNote);
        final TextView status = status(14);
        status.setText(t(S.UI_WS_LOADING));
        c.addView(status);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        c.addView(list);
        c.addView(text(t(S.UI_WS_ADD_TITLE), 14, true));
        final EditText link = new EditText(this);
        link.setSingleLine(true);
        link.setHint(t(S.UI_WS_ADD_HINT));
        c.addView(link);
        final Button add = button(t(S.UI_WS_ADD), null);
        c.addView(add);
        final TextView summary = text("", 14, false);
        c.addView(summary);
        final Button go = button(t(S.UI_WS_GO), null);
        go.setEnabled(false);
        c.addView(go);
        setScreen("workshop", scroll(c));
        final int seq = screenSeq;

        final Map<Long, com.h_ide4pda.gamecourier.core.Workshop.Item> items = new LinkedHashMap<>();
        final Map<Long, CheckBox> boxes = new LinkedHashMap<>();
        final com.h_ide4pda.gamecourier.core.Workshop.Installed[] pc = {null};
        final boolean[] subsKnown = {false};   // the account's subscriptions came: an item not among them is marked so
        final Set<Long> notSubscribed = new HashSet<>();   // Steam removes these from the computer when it syncs
        final Runnable recalc = () -> {
            long bytes = 0;
            int n = 0;
            for (Map.Entry<Long, CheckBox> e : boxes.entrySet()) {
                if (!e.getValue().isChecked()) continue;
                n++;
                bytes += items.get(e.getKey()).fileSize;
            }
            summary.setText(n == 0 ? "" : com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_CHOSEN, n, size(bytes))
                    + t(S.UI_114) + NetworkGate.label(NetworkGate.mode(this)) + t(S.UI_115));
            go.setText(DownloadService.queue(this).busy() ? downloadLabel() : t(S.UI_WS_GO));
            go.setEnabled(n > 0);
        };
        // one line per item; returns its box, or null when the item cannot be downloaded
        final java.util.function.BiFunction<com.h_ide4pda.gamecourier.core.Workshop.Item, Boolean, CheckBox> addRow = (it, subscribed) -> {
            CheckBox b = new CheckBox(this);
            String state = "";
            boolean tick = false;
            if (!it.downloadable()) state = t(S.UI_WS_UNSUPPORTED);
            else if (pc[0] != null) {
                Boolean current = pc[0].upToDate(it);
                if (current == null) { state = t(S.UI_WS_MISSING); tick = true; }
                else if (!current) { state = t(S.UI_WS_OUTDATED); tick = true; }
                else state = t(S.UI_WS_ON_PC);
            }
            if (!subscribed) { state += t(S.UI_WS_NOT_SUBSCRIBED); notSubscribed.add(it.id); }
            b.setText(it.title + (it.fileSize > 0 ? " — " + size(it.fileSize) : "") + state);
            b.setChecked(tick);
            items.put(it.id, it);
            // ↗ the item's page in the Steam app (or the browser): subscribe, unsubscribe, read about it
            LinearLayout line = row();
            line.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            line.addView(small("↗", v -> openUrl("https://steamcommunity.com/sharedfiles/filedetails/?id=" + it.id)));
            list.addView(line);
            if (!it.downloadable()) { b.setEnabled(false); return null; }
            boxes.put(it.id, b);
            b.setOnCheckedChangeListener((v, x) -> recalc.run());
            return b;
        };

        bg.execute(() -> {
            com.h_ide4pda.gamecourier.core.Workshop.Installed found = null;
            String pcText;
            File acf = new File(DownloadService.updatesRoot(), "appworkshop_" + app.appId + ".acf");
            try {
                if (acf.isFile()) {
                    found = com.h_ide4pda.gamecourier.core.Workshop.parseAcf(java.nio.file.Files.readAllBytes(acf.toPath()));
                    pcText = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_PC_FOUND, acf.getName(), found.manifests.size());
                } else pcText = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_PC_NONE, acf.getName());
            } catch (Exception e) {
                Log.w("appworkshop file rejected: " + e);
                pcText = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_PC_BAD, acf.getName());
            }
            String err = null;
            List<com.h_ide4pda.gamecourier.core.Workshop.Item> subs = new ArrayList<>();
            try {
                subs = session.workshopSubscriptions(app.appId);
            } catch (Throwable e) {
                Log.e("Workshop subscriptions failed", e);
                err = friendlyError(e);
            }
            // items the computer has, or GameCourier downloaded for this game, without a subscription: shown too,
            // so their page is one tap away
            List<com.h_ide4pda.gamecourier.core.Workshop.Item> onPc = new ArrayList<>();
            Set<Long> mine = new java.util.LinkedHashSet<>();
            if (found != null) mine.addAll(found.manifests.keySet());
            File downloaded = new File(new File(DownloadService.updatesRoot(), DownloadService.workshopFolderName(app)), "workshop.txt");
            try {
                if (downloaded.isFile()) mine.addAll(com.h_ide4pda.gamecourier.core.Workshop.downloadedIds(java.nio.file.Files.readAllBytes(downloaded.toPath()), app.appId));
            } catch (Exception e) {
                Log.w("workshop.txt unreadable: " + e);
            }
            {
                Set<Long> known = new HashSet<>();
                for (com.h_ide4pda.gamecourier.core.Workshop.Item it : subs) known.add(it.id);
                List<Long> rest = new ArrayList<>();
                for (Long id : mine) if (!known.contains(id)) rest.add(id);
                if (!rest.isEmpty()) {
                    try {
                        for (com.h_ide4pda.gamecourier.core.Workshop.Item it : session.workshopDetails(rest))
                            if (it.result == 1 && it.appId == app.appId) onPc.add(it);
                    } catch (Throwable e) {
                        Log.w("Details of the computer's Workshop items failed: " + e);
                    }
                }
            }
            final com.h_ide4pda.gamecourier.core.Workshop.Installed f = found;
            final String pt = pcText, er = err;
            final List<com.h_ide4pda.gamecourier.core.Workshop.Item> got = subs, extra = onPc;
            ui.post(() -> {
                if (seq != screenSeq) return;
                pc[0] = f;
                subsKnown[0] = er == null;
                pcNote.setText(pt);
                if (er != null) status.setText(t(S.UI_WS_SUBS_FAILED) + er);
                else if (got.isEmpty()) status.setText(t(S.UI_WS_NO_SUBS));
                else status.setText(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_SUBS, got.size()));
                for (com.h_ide4pda.gamecourier.core.Workshop.Item it : got) if (!items.containsKey(it.id)) addRow.apply(it, true);
                for (com.h_ide4pda.gamecourier.core.Workshop.Item it : extra) if (!items.containsKey(it.id)) addRow.apply(it, !subsKnown[0]);
                recalc.run();
            });
        });

        add.setOnClickListener(v -> {
            final long id = com.h_ide4pda.gamecourier.core.Workshop.parseId(link.getText().toString());
            if (id == 0) { toast(t(S.UI_WS_BAD_LINK)); return; }
            if (boxes.containsKey(id)) { boxes.get(id).setChecked(true); link.setText(""); return; }
            add.setEnabled(false);
            bg.execute(() -> {
                String problem = null;
                com.h_ide4pda.gamecourier.core.Workshop.Item it = null;
                try {
                    List<com.h_ide4pda.gamecourier.core.Workshop.Item> r = session.workshopDetails(java.util.Collections.singletonList(id));
                    it = r.isEmpty() ? null : r.get(0);
                    if (it == null || it.result != 1) problem = t(S.UI_WS_NOT_FOUND);
                    else if (it.appId != app.appId) problem = t(S.UI_WS_OTHER_GAME);
                } catch (Throwable e) {
                    problem = t(S.UI_042) + friendlyError(e);
                }
                final String pr = problem;
                final com.h_ide4pda.gamecourier.core.Workshop.Item item = it;
                ui.post(() -> {
                    if (seq != screenSeq) return;
                    add.setEnabled(true);
                    if (pr != null) { toast(pr); return; }
                    CheckBox b = items.containsKey(item.id) ? boxes.get(item.id) : addRow.apply(item, !subsKnown[0]);
                    if (b != null) b.setChecked(true);
                    else toast(t(S.UI_WS_UNSUPPORTED).replace(" · ", ""));
                    link.setText("");
                    recalc.run();
                });
            });
        });

        go.setOnClickListener(v -> {
            int unsubscribed = 0;
            for (Map.Entry<Long, CheckBox> e : boxes.entrySet())
                if (e.getValue().isChecked() && notSubscribed.contains(e.getKey())) unsubscribed++;
            final Runnable start = () -> {
            Job j = new Job();
            j.kind = "steam-workshop";
            j.appId = app.appId;
            j.name = app.name + t(S.UI_WS_JOB);
            j.language = in.language;
            j.installDir = app.installDir;
            for (Map.Entry<Long, CheckBox> e : boxes.entrySet()) {
                if (!e.getValue().isChecked()) continue;
                j.workshopIds.add(e.getKey());
                j.estimate += items.get(e.getKey()).fileSize;
            }
            if (j.workshopIds.isEmpty()) return;
            enqueue(j, back);
            };
            if (unsubscribed == 0) { start.run(); return; }
            // Steam deletes installed items the account is not subscribed to the next time its subscriptions change
            new AlertDialog.Builder(this)
                    .setMessage(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_UNSUB_WARN, unsubscribed))
                    .setPositiveButton(t(S.UI_WS_UNSUB_GO), (d, w) -> start.run())
                    .setNegativeButton(t(S.UI_030), null)
                    .show();
        });
    }

    /**
     * The game's DLC with files, as on the computer: installed ones marked, owned missing ones with a box to add them
     * (unticked), DLC not on the account shown but not to be picked. Returns the boxes of the missing owned DLC.
     */
    private Map<Library.Dlc, CheckBox> dlcList(LinearLayout box, Library.AppDetails app, SteamPatch.Installed in, List<Library.Dlc> missing) {
        Map<Library.Dlc, CheckBox> boxes = new LinkedHashMap<>();
        if (app.dlcs.isEmpty()) return boxes;
        box.addView(text(t(S.UI_DLC_TITLE), 14, true));
        Set<Integer> installed = in.installedDlc();
        boolean notOwned = false;
        for (Library.Dlc x : app.dlcs) {
            CheckBox b = new CheckBox(this);
            if (installed.contains(x.appId)) {
                b.setText(x.name + t(S.UI_PC_DLC_INSTALLED));
                b.setChecked(true);
                b.setEnabled(false);
            } else if (missing.contains(x)) {
                long sz = 0;
                for (Library.Depot d : Library.select(app, in.language, java.util.Collections.singleton(x.appId)))
                    if (d.dlcAppId == x.appId) sz += d.size;
                b.setText(x.name + (sz > 0 ? " — " + size(sz) : "") + (in.disabledDlc.contains(x.appId) ? t(S.UI_PC_DLC_OFF) : ""));
                b.setChecked(false);
                boxes.put(x, b);
            } else if (!x.owned) {
                b.setText(x.name + t(S.UI_DLC_NOT_OWNED));
                b.setEnabled(false);
                notOwned = true;
            } else {
                continue;   // owned, but no files for the computer's language
            }
            box.addView(b);
        }
        StringBuilder note = new StringBuilder();
        if (!boxes.isEmpty()) note.append(t(S.UI_PC_DLC_NOTE));
        if (notOwned) { if (note.length() > 0) note.append('\n'); note.append(t(S.UI_DLC_FREE)); }
        if (note.length() > 0) {
            TextView n = text(note.toString(), 12, false);
            n.setAlpha(0.7f);
            box.addView(n);
        }
        return boxes;
    }

    /**
     * "What's new": the game's Steam announcements posted after the computer last updated it;
     * {@code latest}: the game is up to date, so only the newest patch notes.
     */
    private void loadNews(final TextView title, final TextView body, final SteamPatch.Installed in, final boolean latest) {
        title.setText(t(latest ? S.UI_NEWS_LATEST_TITLE : S.UI_NEWS_TITLE));
        title.setVisibility(View.VISIBLE);
        body.setText(t(S.UI_NEWS_LOADING));
        body.setVisibility(View.VISIBLE);
        final int seq = screenSeq;
        bg.execute(() -> {
            String out;
            try {
                List<com.h_ide4pda.gamecourier.core.SteamNews.Item> items =
                        com.h_ide4pda.gamecourier.core.SteamNews.since(in.appId, latest ? 0 : in.lastUpdated);
                if (latest && items.size() > 1) items = items.subList(0, 1);
                java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM,
                        Locale.forLanguageTag(com.h_ide4pda.gamecourier.core.I18n.lang()));
                StringBuilder sb = new StringBuilder();
                if (!latest && in.lastUpdated <= 0) sb.append(t(S.UI_NEWS_LATEST)).append("\n\n");
                if (items.isEmpty()) {
                    sb.append(latest || in.lastUpdated <= 0 ? t(S.UI_NEWS_EMPTY)
                            : com.h_ide4pda.gamecourier.core.I18n.f(S.UI_NEWS_NONE, df.format(new java.util.Date(in.lastUpdated * 1000))));
                    sb.append("\n\n");
                }
                for (com.h_ide4pda.gamecourier.core.SteamNews.Item i : items) {
                    sb.append(df.format(new java.util.Date(i.date * 1000))).append(" · ").append(i.title).append('\n');
                    String txt = i.text;
                    if (txt.length() > 900) txt = txt.substring(0, 900).trim() + "…";
                    if (!txt.isEmpty()) sb.append(txt).append('\n');
                    if (!i.url.isEmpty()) sb.append(com.h_ide4pda.gamecourier.core.I18n.f(S.UI_NEWS_MORE, i.url)).append('\n');
                    sb.append('\n');
                }
                sb.append(t(S.UI_NEWS_NOTE));
                out = sb.toString();
            } catch (Throwable e) {
                Log.w("Steam news failed: " + e);
                out = com.h_ide4pda.gamecourier.core.I18n.f(S.UI_NEWS_ERROR, friendlyError(e));
            }
            final String text = out;
            ui.post(() -> { if (seq == screenSeq) body.setText(text); });
        });
    }

    // ------------------------------------------------------------ download

    private void showDownload() {
        final DownloadQueue q = DownloadService.queue(this);
        LinearLayout c = column();
        c.addView(button(t(S.UI_166), v -> showLibrary(false)));
        c.addView(text(t(S.UI_167), 22, true));
        c.addView(text(t(S.UI_168), 14, true));
        c.addView(networkSwitch());
        final TextView condLine = text(conditionsSummary(), 12, false);
        condLine.setAlpha(0.7f);
        c.addView(condLine);
        LinearLayout tools = row();
        tools.addView(button(t(S.UI_169), v -> showDarkScreen()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tools.addView(button(t(S.UI_170), v -> showSettings()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(tools);

        final LinearLayout activeBox = new LinearLayout(this);
        activeBox.setOrientation(LinearLayout.VERTICAL);
        final TextView name = text("", 18, true);
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        final TextView line1 = text("", 16, true);
        final TextView line2 = text("", 14, false);
        final TextView line3 = text("", 14, false);
        final LinearLayout actions = row();
        final Button action = button(t(S.UI_171), null);
        final Button cancel = button(t(S.UI_172), null);
        actions.addView(action, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final TextView help = text("", 14, false);
        activeBox.addView(name);
        activeBox.addView(bar);
        activeBox.addView(line1);
        activeBox.addView(line2);
        activeBox.addView(line3);
        activeBox.addView(actions);
        activeBox.addView(help);
        c.addView(activeBox);
        final TextView idle = text(t(S.UI_173), 14, false);
        c.addView(idle);

        final TextView queueTitle = text("", 16, true);
        queueTitle.setPadding(0, dp(16), 0, dp(4));
        c.addView(queueTitle);
        final LinearLayout queueBox = new LinearLayout(this);
        queueBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(queueBox);
        final LinearLayout historyHead = row();
        historyHead.setPadding(0, dp(16), 0, 0);
        historyHead.addView(text(t(S.UI_174), 16, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final LinearLayout historyBox = new LinearLayout(this);
        historyBox.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] rebuild = new Runnable[1];
        historyHead.addView(button(t(S.UI_175), v -> { q.clearHistory(); rebuild[0].run(); }));
        c.addView(historyHead);
        c.addView(historyBox);
        final TextView trafficLine = text("", 12, false);
        trafficLine.setAlpha(0.7f);
        c.addView(trafficLine);
        c.addView(button(t(S.UI_176), v -> shareLog()));
        c.addView(footer());

        rebuild[0] = () -> {
            List<Job> w = q.waiting();
            queueTitle.setText(t(S.UI_177) + w.size() + t(S.UI_112) + DownloadQueue.MAX_WAITING);
            queueBox.removeAllViews();
            if (w.isEmpty()) {
                TextView t = text(t(S.UI_178), 13, false);
                t.setAlpha(0.7f);
                queueBox.addView(t);
            }
            for (int i = 0; i < w.size(); i++) {
                final Job j = w.get(i);
                LinearLayout r = row();
                r.addView(text((i + 1) + ". " + j.name + "\n" + kindLabel(j) + (j.estimate > 0 ? " · ≈ " + size(j.estimate) : ""), 14, false),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                // the first in line goes up into the download itself: the running one gives way and waits first in line
                final boolean first = i == 0;
                r.addView(small("▲", v -> { if (first) DownloadService.promote(this, j); else q.move(j, -1); rebuild[0].run(); }));
                r.addView(small("▼", v -> { q.move(j, 1); rebuild[0].run(); }));
                r.addView(small("✕", v -> { DownloadService.cancel(this, j); rebuild[0].run(); }));
                queueBox.addView(r);
            }
            List<Job> h = q.history();
            historyHead.setVisibility(h.isEmpty() ? View.GONE : View.VISIBLE);
            historyBox.removeAllViews();
            for (final Job j : h) {
                String head = DownloadQueue.DONE.equals(j.phase) ? "✓ " : DownloadQueue.CANCELLED.equals(j.phase) ? "— " : "✗ ";
                String sub = DownloadQueue.DONE.equals(j.phase) ? t(S.UI_179) + kindLabel(j)
                        : DownloadQueue.CANCELLED.equals(j.phase) ? t(S.UI_180) : t(S.UI_181) + j.error;
                Button b = button(head + j.name + "\n" + sub, v -> showFinished(j, rebuild[0]));
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                historyBox.addView(b);
            }
        };

        action.setOnClickListener(v -> {
            Job a = q.active();
            if (a == null) return;
            if (a.running() && !q.paused()) DownloadService.pause(this);
            else DownloadService.resume(this);
        });
        cancel.setOnClickListener(v -> {
            final Job a = q.active();
            if (a == null) return;
            new AlertDialog.Builder(this)
                    .setMessage(t(S.UI_182) + a.name + t(S.UI_183))
                    .setPositiveButton(t(S.UI_184), (d, x) -> { DownloadService.cancel(this, a); rebuild[0].run(); })
                    .setNegativeButton(t(S.UI_185), null).show();
        });

        // setScreen() cancels any previous poller, so it must run before the new one is created
        setScreen("download", scroll(c));
        final int[] seen = {-1};
        poller = new Runnable() {
            @Override public void run() {
                int ver = q.version();
                if (ver != seen[0]) { seen[0] = ver; rebuild[0].run(); }
                trafficLine.setText(trafficText());
                condLine.setText(conditionsSummary());
                Job a = q.active();
                activeBox.setVisibility(a != null ? View.VISIBLE : View.GONE);
                idle.setVisibility(a == null ? View.VISIBLE : View.GONE);
                if (a != null) {
                    name.setText(a.name);
                    long done = a.done, total = a.total;
                    int permille = total > 0 ? (int) Math.min(1000, done * 1000 / total) : 0;
                    bar.setProgress(permille);
                    bar.setIndeterminate(a.running() && total == 0);
                    line1.setText(String.format(Locale.US, "%.1f%%", permille / 10.0) + (total > 0 ? " · " + size(done) + t(S.UI_112) + size(total) : ""));
                    String eta = "";
                    if (a.running() && a.speed > 0 && total > done) {
                        long sec = (total - done) / a.speed;
                        eta = sec >= 3600 ? String.format(Locale.US, t(S.UI_186), sec / 3600, (sec % 3600) / 60)
                                : String.format(Locale.US, t(S.UI_187), Math.max(1, sec / 60));
                    }
                    line2.setText(a.running() && a.speed > 0 ? t(S.UI_188) + size(a.speed) + t(S.UI_189) + eta : "");
                    line3.setText(a.status + (a.running() && a.totalChunks > 0 ? t(S.UI_190) + a.doneChunks + " / " + a.totalChunks : ""));
                    boolean pausing = a.running() && q.paused();
                    if (a.preparing() && !pausing) {
                        bar.setIndeterminate(false);
                        bar.setProgress((int) (a.prepDone * 1000L / Math.max(1, a.prepTotal)));
                        line1.setText(prepareText(a));
                        line2.setText("");
                        line3.setText(t(S.UI_PREPARE_NOTE));
                    }
                    if (a.running() && !pausing) {
                        action.setText(t(S.UI_171));
                        help.setText(t(S.UI_191)
                                + (q.waitingCount() > 0 ? t(S.UI_192) : ""));
                    } else {
                        action.setText(t(S.UI_193));
                        help.setText(pausing ? t(S.UI_194) : t(S.UI_195)
                                + (q.waitingCount() > 0 ? t(S.UI_196) : ""));
                    }
                }
                ui.postDelayed(this, 500);
            }
        };
        ui.post(poller);
    }

    // ------------------------------------------------------------- settings

    private static final String PROFILE_URL = "https://4pda.to/forum/index.php?showuser=4077878";
    private static final String TOPIC_URL = "https://4pda.to/forum/index.php?showtopic=1130672";

    private String conditionsSummary() {
        List<String> l = new ArrayList<>();
        if (AppSettings.onlyCharging(this)) l.add(t(S.UI_197));
        if (AppSettings.lowBattery(this)) l.add(t(S.UI_198) + AppSettings.lowBatteryLevel(this) + "%");
        if (AppSettings.overheat(this)) l.add(t(S.UI_199));
        if (!AppSettings.keepCpuAwake(this)) l.add(t(S.UI_200));
        if (AppSettings.keepScreenOn(this)) l.add(t(S.UI_201));
        return l.isEmpty() ? t(S.UI_202) : t(S.UI_203) + android.text.TextUtils.join(", ", l);
    }

    /** "Preparing files: 12,340 of 36,000", for the screen and the notification. */
    static String prepareText(Job a) {
        java.text.NumberFormat n = java.text.NumberFormat.getIntegerInstance();
        return com.h_ide4pda.gamecourier.core.I18n.f(S.UI_PREPARE_COUNT, n.format(a.prepDone), n.format(a.prepTotal));
    }

    private String trafficText() {
        if (!TrafficMeter.supported()) return t(S.UI_204);
        long[] t = TrafficMeter.totals(this);
        String since = new java.text.SimpleDateFormat("dd.MM.yyyy", Locale.ROOT).format(new java.util.Date(t[3]));
        return t(S.UI_205) + since + ": Wi-Fi " + size(t[0]) + t(S.UI_206) + size(t[1]) + (t[2] > 0 ? t(S.UI_207) + size(t[2]) : "");
    }

    private CheckBox check(String label, final String key, boolean value, final Runnable after) {
        CheckBox b = new CheckBox(this);
        b.setText(label);
        b.setChecked(value);
        b.setOnCheckedChangeListener((v, on) -> {
            AppSettings.set(this, key, on);
            Log.i("Setting " + key + " = " + on);
            if (after != null) after.run();
        });
        return b;
    }

    private TextView note(String s) {
        TextView t = text(s, 12, false);
        t.setAlpha(0.7f);
        return t;
    }

    private TextView section(String s) {
        TextView t = text(s, 17, true);
        t.setPadding(0, dp(18), 0, dp(2));
        return t;
    }

    private void showSettings() {
        LinearLayout c = column();
        c.addView(button(t(S.UI_143), v -> showLibrary(false)));
        c.addView(text(t(S.UI_208), 22, true));

        c.addView(section(t(S.UI_209)));
        c.addView(networkSwitch());

        c.addView(section(t(S.UI_210)));
        c.addView(check(t(S.UI_211), AppSettings.ONLY_CHARGING, AppSettings.onlyCharging(this), null));
        c.addView(check(t(S.UI_212), AppSettings.LOW_BATTERY, AppSettings.lowBattery(this), null));
        LinearLayout lr = row();
        lr.addView(text(t(S.UI_213), 14, false));
        final Spinner level = new Spinner(this);
        final int[] levels = {10, 15, 20, 25, 30, 40, 50};
        List<String> names = new ArrayList<>();
        int sel = 2;
        for (int i = 0; i < levels.length; i++) { names.add(levels[i] + "%"); if (levels[i] == AppSettings.lowBatteryLevel(this)) sel = i; }
        level.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        level.setSelection(sel);
        level.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { AppSettings.setInt(MainActivity.this, AppSettings.LOW_BATTERY_LEVEL, levels[pos]); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        lr.addView(level);
        c.addView(lr);
        c.addView(note(t(S.UI_214)));
        c.addView(check(t(S.UI_215), AppSettings.OVERHEAT, AppSettings.overheat(this), null));
        c.addView(note(t(S.UI_216) + (int) AppSettings.HOT_C + t(S.UI_217) + (int) AppSettings.COOL_C + " °C."));
        final TextView battery = note("");
        c.addView(battery);

        c.addView(section(t(S.UI_218)));
        c.addView(check(t(S.UI_219), AppSettings.KEEP_CPU, AppSettings.keepCpuAwake(this), null));
        c.addView(note(t(S.UI_220)));
        c.addView(check(t(S.UI_221), AppSettings.KEEP_SCREEN, AppSettings.keepScreenOn(this), this::updateKeepScreen));
        c.addView(note(t(S.UI_222)
                + t(S.UI_223)));

        c.addView(section(t(S.UI_224)));
        final TextView traffic = text(trafficText(), 14, false);
        c.addView(traffic);
        c.addView(note(t(S.UI_225)));
        c.addView(button(t(S.UI_226), v -> new AlertDialog.Builder(this).setMessage(t(S.UI_227))
                .setPositiveButton(t(S.UI_228), (d, x) -> { TrafficMeter.reset(this); traffic.setText(trafficText()); })
                .setNegativeButton(t(S.UI_030), null).show()));

        c.addView(footer());
        setScreen("settings", scroll(c));
        poller = new Runnable() {
            @Override public void run() {
                int[] b = NetworkGate.battery(MainActivity.this);
                battery.setText(t(S.UI_229) + (b[0] >= 0 ? t(S.UI_230) + b[0] + "%" : t(S.UI_231)) + (b[1] == 1 ? t(S.UI_232) : "")
                        + (b[2] != Integer.MIN_VALUE ? String.format(Locale.US, t(S.UI_233), b[2] / 10f) : ""));
                traffic.setText(trafficText());
                ui.postDelayed(this, 2000);
            }
        };
        ui.post(poller);
    }

    // ---------------------------------------------------------- dark screen

    /** Black screen with dim text: the screen stays on (so Wi-Fi keeps full speed) at minimum brightness. */
    private void showDarkScreen() {
        final DownloadQueue q = DownloadService.queue(this);
        final FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(Color.BLACK);
        final TextView t = new TextView(this);
        t.setTextColor(0xFF5A5A5A);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        f.setOnClickListener(v -> showDownload());
        setScreen("dark", f);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = 0.01f;
        getWindow().setAttributes(lp);
        WindowInsetsController ic = getWindow().getInsetsController();
        if (ic != null) {
            ic.hide(WindowInsets.Type.systemBars());
            ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        updateKeepScreen();
        final java.util.Random rnd = new java.util.Random();
        final long[] moved = {0};
        poller = new Runnable() {
            @Override public void run() {
                Job a = q.active();
                String s;
                if (a == null) s = t(S.UI_234);
                else if (a.preparing() && !q.paused()) s = a.name + "\n" + prepareText(a);
                else {
                    int pct = a.total > 0 ? (int) (a.done * 100 / a.total) : 0;
                    s = a.name + "\n" + pct + "%" + (a.running() && a.speed > 0 ? " · " + size(a.speed) + t(S.UI_189) : "")
                            + (a.running() && a.speed > 0 ? "" : "\n" + a.status);
                }
                int w = q.waitingCount();
                t.setText(s + (w > 0 ? t(S.UI_235) + w : "") + t(S.UI_236));
                long now = System.currentTimeMillis();
                if (now - moved[0] > 60_000) {
                    // Moves the text a little every minute so the same pixels do not stay lit for hours.
                    moved[0] = now;
                    t.setTranslationX((rnd.nextFloat() - 0.5f) * dp(120));
                    t.setTranslationY((rnd.nextFloat() - 0.5f) * dp(260));
                }
                ui.postDelayed(this, 1000);
            }
        };
        ui.post(poller);
    }

    private void leaveDark() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(lp);
        WindowInsetsController ic = getWindow().getInsetsController();
        if (ic != null) ic.show(WindowInsets.Type.systemBars());
        ui.post(this::updateKeepScreen);
    }

    // ---------------------------------------------------------------- about

    /** "Made for 4PDA by H_IDE ↗" (opens the author's profile) and "About" with the About text. */
    private LinearLayout footer() {
        LinearLayout r = row();
        r.setGravity(Gravity.CENTER);
        r.setPadding(0, dp(10), 0, 0);
        TextView made = text("Made for 4PDA by H_IDE ↗", 13, false);
        made.setAlpha(0.75f);
        made.setPadding(dp(8), dp(8), dp(8), dp(8));
        made.setOnClickListener(v -> openProfile());
        r.addView(made);
        TextView info = text(t(S.UI_237), 13, true);
        info.setAlpha(0.85f);
        info.setPadding(dp(4), dp(8), dp(8), dp(8));
        info.setContentDescription(t(S.UI_238));
        info.setOnClickListener(v -> showAbout());
        r.addView(info);
        return r;
    }

    private void openProfile() { openUrl(PROFILE_URL); }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast(t(S.UI_239) + url);
        }
    }

    static String aboutText(String version) {
        return "GameCourier " + version + "\n"
                + t(S.UI_240)
                + t(S.UI_241)
                + t(S.UI_242)
                + t(S.UI_243)
                + t(S.UI_244)
                + t(S.UI_245)
                + t(S.UI_246)
                + t(S.UI_247)
                + t(S.UI_248)
                + t(S.UI_249)
                + t(S.UI_250)
                + t(S.UI_251)
                + t(S.UI_252)
                + t(S.UI_253)
                + t(S.UI_254)
                + t(S.UI_255)
                + t(S.UI_256)
                + t(S.UI_257)
                + t(S.UI_258)
                + t(S.UI_259);
    }

    private void showAbout() {
        TextView t = text(aboutText(VERSION), 14, false);
        t.setPadding(dp(20), dp(12), dp(20), dp(4));
        t.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this).setTitle(t(S.UI_238)).setView(sv)
                .setNeutralButton(t(S.UI_260), (d, w) -> openProfile())
                .setNegativeButton(t(S.UI_261), (d, w) -> openUrl(TOPIC_URL))
                .setPositiveButton(t(S.UI_262), null).show();
    }

    /** Only Wi-Fi / any network / only mobile data. Applies at once, also to the running download. */
    private LinearLayout networkSwitch() {
        final LinearLayout r = row();
        final String[] modes = {NetworkGate.WIFI, NetworkGate.ANY, NetworkGate.MOBILE};
        final String[] labels = {t(S.UI_263), t(S.UI_264), t(S.UI_265)};
        final Button[] bs = new Button[3];
        final Runnable mark = () -> {
            String cur = NetworkGate.mode(this);
            for (int i = 0; i < 3; i++) {
                bs[i].setText((modes[i].equals(cur) ? "● " : "") + labels[i]);
                bs[i].setEnabled(!modes[i].equals(cur));
            }
        };
        for (int i = 0; i < 3; i++) {
            final String m = modes[i];
            bs[i] = button(labels[i], v -> {
                NetworkGate.setMode(this, m);
                Log.i("Network mode: " + m);
                mark.run();
                toast(NetworkGate.MOBILE.equals(m) || NetworkGate.ANY.equals(m)
                        ? t(S.UI_266) : t(S.UI_267));
            });
            bs[i].setPadding(dp(4), bs[i].getPaddingTop(), dp(4), bs[i].getPaddingBottom());
            r.addView(bs[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        mark.run();
        return r;
    }

    /** Search field with a clear button; starts with the text the user left in this library (0 Steam, 1 Epic). */
    private EditText searchBox(LinearLayout parent, int which) {
        LinearLayout r = row();
        final EditText search = new EditText(this);
        search.setHint(t(S.UI_038));
        search.setSingleLine(true);
        search.setText(query[which]);
        search.setSelection(search.getText().length());
        r.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final Button clear = small("✕", v -> search.setText(""));
        clear.setContentDescription(t(S.UI_SEARCH_CLEAR));
        clear.setVisibility(query[which].isEmpty() ? View.GONE : View.VISIBLE);
        r.addView(clear);
        search.setTag(clear);
        parent.addView(r);
        return search;
    }

    private void watchSearch(final EditText search, final int which, final ListView list, final Runnable apply) {
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b2, int c2) { }
            @Override public void onTextChanged(CharSequence s, int a, int b2, int c2) { }
            @Override public void afterTextChanged(Editable e) {
                query[which] = e.toString();
                listPos[which] = 0;
                listTop[which] = 0;
                ((View) search.getTag()).setVisibility(e.length() == 0 ? View.GONE : View.VISIBLE);
                apply.run();
                list.setSelection(0);
            }
        });
    }

    private void rememberPosition(int which, ListView list) {
        listPos[which] = list.getFirstVisiblePosition();
        View first = list.getChildAt(0);
        listTop[which] = first == null ? 0 : first.getTop() - list.getPaddingTop();
    }

    private Button small(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setMinWidth(0);
        b.setMinimumWidth(dp(48));
        b.setPadding(dp(6), 0, dp(6), 0);
        return b;
    }

    private static String kindLabel(Job j) {
        if ("epic".equals(j.kind)) return "Epic Games";
        if ("steam-patch".equals(j.kind)) return t(S.UI_268);
        if ("steam-workshop".equals(j.kind)) return t(S.UI_WS_KIND);
        return "Steam";
    }

    private void showFinished(final Job j, final Runnable rebuild) {
        String msg;
        if (DownloadQueue.DONE.equals(j.phase)) {
            msg = "epic".equals(j.kind) ? epicDoneHelp(j) : "steam-patch".equals(j.kind) ? patchDoneHelp(j)
                    : "steam-workshop".equals(j.kind) ? workshopDoneHelp(j) : steamDoneHelp(j);
        } else if (DownloadQueue.CANCELLED.equals(j.phase)) {
            msg = t(S.UI_269);
        } else {
            msg = t(S.UI_042) + j.error + t(S.UI_270);
        }
        if (j.wifiBytes + j.mobileBytes > 0) msg += t(S.UI_271) + size(j.wifiBytes) + t(S.UI_272) + size(j.mobileBytes);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(j.name).setMessage(msg)
                .setNeutralButton(t(S.UI_273), (d, x) -> { DownloadService.queue(this).removeFromHistory(j); rebuild.run(); });
        if (DownloadQueue.DONE.equals(j.phase)) b.setPositiveButton(t(S.UI_262), null);
        else b.setPositiveButton(t(S.UI_274), (d, x) -> { toast(DownloadService.retry(this, j).message); rebuild.run(); })
                .setNegativeButton(t(S.UI_262), null);
        b.show();
    }

    private static String steamDoneHelp(Job st) {
        return t(S.UI_275)
                + t(S.UI_276)
                + t(S.UI_277)
                + t(S.UI_278)
                + t(S.UI_279)
                + t(S.UI_280) + (st.installDir != null ? st.installDir : "") + "\n"
                + t(S.UI_281) + st.appId + ".acf";
    }

    private static String patchDoneHelp(Job st) {
        if (st.gameDir == null) return st.patchSummary != null ? st.patchSummary : t(S.UI_282);
        String dir = new File(st.gameDir).getName();
        return t(S.UI_283) + dir + ".\n"
                + (st.patchSummary != null ? st.patchSummary + "\n" : "") + "\n"
                + t(S.UI_276)
                + t(S.UI_284)
                + t(S.UI_285)
                + t(S.UI_286)
                + t(S.UI_287)
                + t(S.UI_288);
    }

    private static String workshopDoneHelp(Job st) {
        String dir = st.gameDir != null ? new File(st.gameDir).getName() : "";
        return com.h_ide4pda.gamecourier.core.I18n.f(S.UI_WS_DONE, dir, st.patchSummary != null ? st.patchSummary : "");
    }

    private static String epicDoneHelp(Job st) {
        return com.h_ide4pda.gamecourier.core.I18n.f(S.UI_EPIC_DONE, st.epicFolder != null ? st.epicFolder : "");
    }

    private void stopPolling() {
        if (poller != null) ui.removeCallbacks(poller);
        poller = null;
    }

    private void shareLog() {
        String text;
        File f = new File(getFilesDir(), "gamecourier.log");
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length(), start = Math.max(0, len - 80_000);
            byte[] b = new byte[(int) (len - start)];
            raf.seek(start);
            raf.readFully(b);
            text = new String(b, StandardCharsets.UTF_8);
        } catch (IOException e) {
            text = Log.dump();
        }
        ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        try { cb.setPrimaryClip(ClipData.newPlainText("GameCourier log", text.length() > 50_000 ? text.substring(text.length() - 50_000) : text)); } catch (Exception ignored) { }
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, "GameCourier log");
        startActivity(Intent.createChooser(i, t(S.UI_176)));
    }
}
