package com.h_ide4pda.gamecourier.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.HashSet;
import java.util.Set;

/**
 * The "Preparing files" step of a download: makes the folders and decides which files have to exist before their
 * data comes. A game can have tens of thousands of files and every call to the phone's shared storage is slow, so
 * a folder is checked and made once, and a file is normally left to be made by its first chunk.
 */
final class FilePrep {
    private final File root;
    private final Downloader.Listener listener;
    private final int total;
    private final Set<String> folders = new HashSet<>();
    private int done;
    private long lastReport;

    FilePrep(File root, int totalFiles, Downloader.Listener listener) {
        this(root, totalFiles, 0, listener);
    }

    /** {@code doneFiles}: files of earlier parts of the same download, for the count on the screen. */
    FilePrep(File root, int totalFiles, int doneFiles, Downloader.Listener listener) {
        this.root = root;
        this.total = totalFiles;
        this.done = doneFiles;
        this.listener = listener;
        report(true);
    }

    /** The file {@code rel} inside the root, its folder made; refuses a name that leads out of the root. */
    File file(String rel) throws IOException {
        int cut = rel.lastIndexOf('/');
        String name = rel.substring(cut + 1);
        if (name.isEmpty() || name.equals(".") || name.equals("..")) throw new IOException("Unsafe path in manifest: " + rel);
        String folder = cut < 0 ? "" : rel.substring(0, cut);
        if (!folders.contains(folder)) {
            File dir = folder.isEmpty() ? root : Downloader.safeChild(root, folder);
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot create folder " + dir);
            folders.add(folder);
        }
        return new File(root, rel);
    }

    /**
     * Readies one file. Its chunks make it and give it its length as they are written, so it is touched here only
     * when they cannot: an empty file, a longer file of another version, data that does not reach the end of the
     * file, or a file without a SHA-1 (the check after the download skips those).
     */
    void ready(File out, long size, long dataEnd, boolean hasSha) throws IOException {
        long length = out.length();
        boolean leave = size > 0 && (length == size || (length < size && dataEnd == size && hasSha));
        if (!leave && !(size == 0 && length == 0 && out.exists())) {
            try (RandomAccessFile raf = new RandomAccessFile(out, "rw")) { raf.setLength(size); }
        }
        done++;
        report(done == total);
    }

    int done() { return done; }

    private void report(boolean now) {
        long t = System.currentTimeMillis();
        if (!now && t - lastReport < 300) return;
        lastReport = t;
        listener.onPrepare(done, total);
    }
}
