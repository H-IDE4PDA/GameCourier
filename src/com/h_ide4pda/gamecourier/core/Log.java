package com.h_ide4pda.gamecourier.core;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Process-wide log: kept in memory for the UI and forwarded to an optional sink (a file on Android). */
public final class Log {
    public interface Sink { void write(String line); }

    private static final ArrayDeque<String> recent = new ArrayDeque<>();
    private static volatile Sink sink;
    private static final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private Log() {}

    public static void setSink(Sink s) { sink = s; }

    public static void i(String msg) { add("I", msg); }
    public static void w(String msg) { add("W", msg); }

    public static void e(String msg, Throwable t) {
        StringWriter sw = new StringWriter();
        if (t != null) t.printStackTrace(new PrintWriter(sw));
        add("E", msg + (t == null ? "" : "\n" + sw));
    }

    private static void add(String level, String msg) {
        String line;
        synchronized (fmt) { line = fmt.format(new Date()) + " " + level + " " + msg; }
        synchronized (recent) {
            recent.addLast(line);
            while (recent.size() > 400) recent.removeFirst();
        }
        Sink s = sink;
        if (s != null) {
            try { s.write(line); } catch (Throwable ignored) { }
        } else {
            System.out.println(line);
        }
    }

    public static String dump() {
        StringBuilder b = new StringBuilder();
        synchronized (recent) { for (String l : recent) b.append(l).append('\n'); }
        return b.toString();
    }
}
