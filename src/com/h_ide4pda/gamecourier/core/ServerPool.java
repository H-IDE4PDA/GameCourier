package com.h_ide4pda.gamecourier.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Chooses the content server for each request. A thread stays with its server, so its next request goes over the
 * connection that is already open: opening one takes longer than fetching a small chunk, and Android keeps only a
 * few idle connections, fewer than Steam gives servers. The thread moves on to the next server when a request fails,
 * and after HOLD_MS anyway, so that no thread spends a long download on a slow server.
 */
public final class ServerPool {
    public static final long HOLD_MS = 30_000;
    private static final int MAX_FAILURES = 5;

    private static final class Held {
        final Downloader.CdnServer server;
        final long since;
        Held(Downloader.CdnServer s, long t) { server = s; since = t; }
    }

    private final List<Downloader.CdnServer> turns = new ArrayList<>();
    private int next;
    private ThreadLocal<Held> held = new ThreadLocal<>();

    /**
     * {@code servers}: best first. Every server gets a turn before any gets its second one, so that the threads start
     * on different servers; a server that Steam lists with more entries gets more turns, up to four.
     */
    public synchronized void set(List<Downloader.CdnServer> servers) {
        turns.clear();
        next = 0;
        held = new ThreadLocal<>();
        for (int i = 0; i < 4; i++) for (Downloader.CdnServer s : servers) if (s.entries > i) turns.add(s);
    }

    public synchronized boolean isEmpty() { return turns.isEmpty(); }

    public Downloader.CdnServer pick() { return pick(System.nanoTime() / 1_000_000); }

    public synchronized Downloader.CdnServer pick(long nowMs) {
        Held h = held.get();
        if (h != null && nowMs - h.since < HOLD_MS && h.server.failures < MAX_FAILURES) return h.server;
        int n = turns.size();
        Downloader.CdnServer s = null;
        for (int k = 0; k < n && s == null; k++) {
            Downloader.CdnServer c = turns.get(next);
            next = (next + 1) % n;
            if (c.failures < MAX_FAILURES) s = c;
        }
        if (s == null) {
            for (Downloader.CdnServer c : turns) c.failures = 0;
            s = turns.get(next);
            next = (next + 1) % n;
        }
        held.set(new Held(s, nowMs));
        return s;
    }

    /** A request to this server failed: this thread takes another one next time. */
    public synchronized void failed(Downloader.CdnServer s) {
        s.failures++;
        held.remove();
    }

    public synchronized void worked(Downloader.CdnServer s) {
        if (s.failures > 0) s.failures--;
    }
}
