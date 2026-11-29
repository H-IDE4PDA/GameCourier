package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.tukaani.xz.LZMAInputStream;

/** Decrypts and decompresses depot chunks and encrypted file names (same rules as SteamKit2 DepotChunk). */
public final class ChunkCodec {
    private ChunkCodec() {}

    /** AES-256: first 16 bytes are the ECB-encrypted IV, the rest is CBC with PKCS#7 padding. */
    public static byte[] decrypt(byte[] data, int off, int len, byte[] key) throws IOException {
        if (len < 32) throw new IOException("Encrypted data too short (" + len + " bytes)");
        try {
            SecretKeySpec k = new SecretKeySpec(key, "AES");
            Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.DECRYPT_MODE, k);
            byte[] iv = ecb.doFinal(data, off, 16);
            Cipher cbc = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cbc.init(Cipher.DECRYPT_MODE, k, new IvParameterSpec(iv));
            return cbc.doFinal(data, off + 16, len - 16);
        } catch (Exception e) {
            throw new IOException("Decryption failed (wrong depot key?): " + e.getMessage(), e);
        }
    }

    /** Turns a downloaded chunk into its original bytes and checks size and Adler checksum. */
    public static byte[] process(byte[] encrypted, byte[] depotKey, int expectedSize, long expectedChecksum) throws IOException {
        byte[] d = decrypt(encrypted, 0, encrypted.length, depotKey);
        byte[] out;
        if (d.length >= 4 && d[0] == 'V' && d[1] == 'S' && d[2] == 'Z' && d[3] == 'a') out = vzstd(d, expectedSize);
        else if (d.length >= 3 && d[0] == 'V' && d[1] == 'Z' && d[2] == 'a') out = vzip(d, expectedSize);
        else if (d.length >= 4 && d[0] == 'P' && d[1] == 'K' && d[2] == 3 && d[3] == 4) out = pkzip(d, expectedSize);
        else throw new IOException(String.format("Unknown chunk compression %02X%02X%02X%02X", d[0], d[1], d[2], d[3]));
        if (out.length != expectedSize) throw new IOException("Chunk size mismatch: " + out.length + " != " + expectedSize);
        long adler = adler32(out, 0, out.length);
        if (adler != (expectedChecksum & 0xFFFFFFFFL)) throw new IOException("Chunk checksum mismatch");
        return out;
    }

    static int le32(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8) | ((d[p + 2] & 0xFF) << 16) | ((d[p + 3] & 0xFF) << 24);
    }

    static byte[] vzip(byte[] d, int expected) throws IOException {
        final int header = 7, props = 5, footer = 10;
        if (d.length < header + props + footer) throw new IOException("VZip too short");
        if ((d[d.length - 2] & 0xFF) != 'z' || (d[d.length - 1] & 0xFF) != 'v') throw new IOException("VZip footer missing");
        int size = le32(d, d.length - 6);
        if (size < 0 || size != expected) throw new IOException("VZip size " + size + " != " + expected);
        byte propsByte = d[header];
        int dictSize = le32(d, header + 1);
        int start = header + props, clen = d.length - footer - start;
        byte[] out = new byte[size];
        LZMAInputStream lz = new LZMAInputStream(new ByteArrayInputStream(d, start, clen), size, propsByte, dictSize);
        // Like SteamKit2, decode exactly the expected size and tolerate an end marker after it;
        // the Adler checksum still guards the result.
        lz.enableRelaxedEndCondition();
        InputStream in = lz;
        int p = 0;
        while (p < size) {
            int n = in.read(out, p, size - p);
            if (n < 0) throw new IOException("VZip: unexpected end of LZMA data");
            p += n;
        }
        return out;
    }

    static byte[] vzstd(byte[] d, int expected) throws IOException {
        final int header = 8, footer = 15;
        if (d.length < header + footer) throw new IOException("VZstd too short");
        if (d[d.length - 3] != 'z' || d[d.length - 2] != 's' || d[d.length - 1] != 'v') throw new IOException("VZstd footer missing");
        int size = le32(d, d.length - 11);
        if (size < 0 || size != expected) throw new IOException("VZstd size " + size + " != " + expected);
        byte[] out = new byte[size];
        int n = Zstd.decompress(d, header, d.length - header - footer, out);
        if (n != size) throw new IOException("VZstd produced " + n + " bytes, expected " + size);
        return out;
    }

    static byte[] pkzip(byte[] d, int expected) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(d))) {
            ZipEntry e = z.getNextEntry();
            if (e == null) throw new IOException("Empty zip chunk");
            byte[] out = new byte[expected];
            int p = 0;
            while (p < expected) {
                int n = z.read(out, p, expected - p);
                if (n < 0) break;
                p += n;
            }
            if (p != expected) throw new IOException("Zip chunk has " + p + " bytes, expected " + expected);
            return out;
        }
    }

    /** Adler-32 with seed 0, as Steam uses for chunk checksums. */
    public static long adler32(byte[] b, int off, int len) {
        long s1 = 0, s2 = 0;
        int i = off, end = off + len;
        while (i < end) {
            int n = Math.min(3800, end - i);
            for (int k = 0; k < n; k++) {
                s1 += b[i++] & 0xFF;
                s2 += s1;
            }
            s1 %= 65521;
            s2 %= 65521;
        }
        return (s2 << 16) | s1;
    }
}
