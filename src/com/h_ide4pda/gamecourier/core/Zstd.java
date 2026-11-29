package com.h_ide4pda.gamecourier.core;

import java.io.IOException;

/**
 * Zstandard decoder for single frames whose decompressed size is known.
 * Port of fzstd by Arjun Barrett (MIT License, https://github.com/101arrowz/fzstd).
 */
public final class Zstd {
    private Zstd() {}

    private static final class Huf { int b; int[] s; int[] n; }
    private static final class Fse { int b; int[] s; int[] n; int[] t; }

    private static final class State {
        int b, y, l, m;
        int e;
        final int[] o = {1, 4, 8};
        Huf h;
        Fse[] t;
    }

    private static IOException bad(String m) { return new IOException("zstd: " + m); }

    /** Byte at absolute index, 0 outside the array (mirrors JS typed-array reads). */
    private static int g(byte[] d, int i) { return (i >= 0 && i < d.length) ? d[i] & 0xFF : 0; }

    /** Byte inside a window [base, base+len), 0 outside it (mirrors JS subarray reads). */
    private static int gw(byte[] d, int base, int len, int i) { return (i >= 0 && i < len) ? d[base + i] & 0xFF : 0; }

    private static int msb(int val) {
        int bits = 0;
        while ((1L << bits) <= val) ++bits;
        return bits - 1;
    }

    private static final int[] LLB = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    private static final int[] MLB = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    private static final int[] LLBL = baseline(LLB, 0);
    private static final int[] MLBL = baseline(MLB, 3);

    private static int[] baseline(int[] b, int s) {
        int[] bl = new int[b.length];
        for (int i = 0; i < b.length; i++) { bl[i] = s; s += 1 << b[i]; }
        return bl;
    }

    private static final Fse DLLT, DMLT, DOCT;
    static {
        try {
            DLLT = rfse(bytes(81, 16, 99, 140, 49, 198, 24, 99, 12, 33, 196, 24, 99, 102, 102, 134, 70, 146, 4), 0, 6).t;
            DMLT = rfse(bytes(33, 20, 196, 24, 99, 140, 33, 132, 16, 66, 8, 33, 132, 16, 66, 8, 33, 68, 68, 68, 68, 68, 68, 68, 68, 36, 9), 0, 6).t;
            DOCT = rfse(bytes(32, 132, 16, 66, 102, 70, 68, 68, 68, 68, 36, 73, 2), 0, 5).t;
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    private static final class FseResult { int pos; Fse t; }

    private static FseResult rfse(byte[] dat, int bt, int mal) throws IOException {
        int tpos = (bt << 3) + 4;
        int al = (g(dat, bt) & 15) + 5;
        if (al > mal) throw bad("FSE accuracy too high");
        int sz = 1 << al;
        int probs = sz, sym = -1, re, ht = sz;
        int[] freq = new int[256]; // also used as the decoding-state counters, as in fzstd
        int[] nstate = new int[sz];
        int[] syms = new int[sz];
        int[] nbits = new int[sz];
        while (sym < 255 && probs > 0) {
            int bits = msb(probs + 1);
            int cbt = tpos >> 3;
            int msk = (1 << (bits + 1)) - 1;
            int val = ((g(dat, cbt) | (g(dat, cbt + 1) << 8) | (g(dat, cbt + 2) << 16)) >> (tpos & 7)) & msk;
            int msk1fb = (1 << bits) - 1;
            int msv = msk - probs - 1;
            int sval = val & msk1fb;
            if (sval < msv) { tpos += bits; val = sval; }
            else {
                tpos += bits + 1;
                if (val > msk1fb) val -= msv;
            }
            if (sym + 1 > 255) throw bad("invalid data");
            freq[++sym] = --val;
            if (val == -1) {
                probs += val;
                if (ht - 1 < 0) throw bad("invalid data");
                syms[--ht] = sym;
            } else probs -= val;
            if (val == 0) {
                do {
                    int rbt = tpos >> 3;
                    re = ((g(dat, rbt) | (g(dat, rbt + 1) << 8)) >> (tpos & 7)) & 3;
                    tpos += 2;
                    sym += re;
                } while (re == 3);
            }
        }
        if (sym > 255 || probs != 0) throw bad("invalid data");
        int sympos = 0;
        int sstep = (sz >> 1) + (sz >> 3) + 3;
        int smask = sz - 1;
        for (int s = 0; s <= sym; ++s) {
            int sf = freq[s];
            if (sf < 1) { freq[s] = -sf; continue; }
            for (int i = 0; i < sf; ++i) {
                syms[sympos] = s;
                do { sympos = (sympos + sstep) & smask; } while (sympos >= ht);
            }
        }
        if (sympos != 0) throw bad("invalid data");
        for (int i = 0; i < sz; ++i) {
            int ns = freq[syms[i]]++;
            int nb = nbits[i] = al - msb(ns);
            nstate[i] = (ns << nb) - sz;
        }
        FseResult r = new FseResult();
        r.pos = (tpos + 7) >> 3;
        Fse t = new Fse();
        t.b = al; t.s = syms; t.n = nbits; t.t = nstate;
        r.t = t;
        return r;
    }

    private static final class HufResult { int pos; Huf h; }

    private static HufResult rhu(byte[] dat, int bt) throws IOException {
        int i = 0, wc = -1;
        int[] hw = new int[257];
        int[] rc = new int[13];
        int[] ri = new int[13];
        int hb = g(dat, bt);
        if (hb < 128) {
            FseResult fr = rfse(dat, bt + 1, 6);
            Fse fdt = fr.t;
            bt += hb;
            int epos = fr.pos << 3;
            int lb = g(dat, bt);
            if (lb == 0) throw bad("invalid data");
            int st1 = 0, st2 = 0, btr1 = fdt.b, btr2 = btr1;
            int fpos = (++bt << 3) - 8 + msb(lb);
            for (;;) {
                fpos -= btr1;
                if (fpos < epos) break;
                int cbt = fpos >> 3;
                st1 += ((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (fpos & 7)) & ((1 << btr1) - 1);
                if (wc + 1 > 255) throw bad("invalid data");
                hw[++wc] = fdt.s[st1];
                fpos -= btr2;
                if (fpos < epos) break;
                cbt = fpos >> 3;
                st2 += ((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (fpos & 7)) & ((1 << btr2) - 1);
                if (wc + 1 > 255) throw bad("invalid data");
                hw[++wc] = fdt.s[st2];
                btr1 = fdt.n[st1];
                st1 = fdt.t[st1];
                btr2 = fdt.n[st2];
                st2 = fdt.t[st2];
            }
            if (++wc > 255) throw bad("invalid data");
        } else {
            wc = hb - 127;
            for (; i < wc; i += 2) {
                int b = g(dat, ++bt);
                hw[i] = b >> 4;
                hw[i + 1] = b & 15;
            }
            ++bt;
        }
        int wes = 0;
        for (i = 0; i < wc; ++i) {
            int wt = hw[i];
            if (wt > 11) throw bad("invalid data");
            wes += wt != 0 ? (1 << (wt - 1)) : 0;
        }
        int mb = msb(wes) + 1;
        int ts = 1 << mb;
        int rem = ts - wes;
        if ((rem & (rem - 1)) != 0) throw bad("invalid data");
        hw[wc++] = msb(rem) + 1;
        if (mb > 12) throw bad("invalid data");
        for (i = 0; i < wc; ++i) {
            int wt = hw[i];
            hw[i] = wt != 0 ? (mb + 1 - wt) : 0;
            if (hw[i] < 0 || hw[i] > 12) throw bad("invalid data");
            ++rc[hw[i]];
        }
        int[] syms = new int[ts];
        int[] nb = new int[ts];
        ri[mb] = 0;
        for (i = mb; i > 0; --i) {
            int pv = ri[i];
            ri[i - 1] = pv + rc[i] * (1 << (mb - i));
            if (ri[i - 1] > ts) throw bad("invalid data");
            for (int k = pv; k < ri[i - 1]; k++) nb[k] = i;
        }
        if (ri[0] != ts) throw bad("invalid data");
        for (i = 0; i < wc; ++i) {
            int bits = hw[i];
            if (bits != 0) {
                int code = ri[bits];
                ri[bits] = code + (1 << (mb - bits));
                if (ri[bits] > ts) throw bad("invalid data");
                for (int k = code; k < ri[bits]; k++) syms[k] = i;
            }
        }
        HufResult r = new HufResult();
        r.pos = bt;
        Huf h = new Huf();
        h.n = nb; h.b = mb; h.s = syms;
        r.h = h;
        return r;
    }

    /** Decodes one Huffman stream dat[base, base+len) into out[ob, ob+ss). */
    private static void dhu(byte[] dat, int base, int len, byte[] out, int ob, int ss, Huf hu) throws IOException {
        int lb = gw(dat, base, len, len - 1);
        int msk = (1 << hu.b) - 1, eb = -hu.b;
        if (lb == 0) throw bad("invalid data");
        int st = 0, btr = hu.b, pos = (len << 3) - 8 + msb(lb) - btr, i = -1;
        while (pos > eb && i < ss) {
            int cbt = pos >> 3;
            int val = (gw(dat, base, len, cbt) | (gw(dat, base, len, cbt + 1) << 8) | (gw(dat, base, len, cbt + 2) << 16)) >> (pos & 7);
            st = ((st << btr) | val) & msk;
            if (i + 1 >= ss) throw bad("invalid data");
            out[ob + ++i] = (byte) hu.s[st];
            pos -= (btr = hu.n[st]);
        }
        if (pos != eb || i + 1 != ss) throw bad("invalid data");
    }

    private static void dhu4(byte[] dat, int base, int len, byte[] out, int ob, int ss, Huf hu) throws IOException {
        int bt = 6;
        int sz1 = (ss + 3) >> 2, sz2 = sz1 << 1, sz3 = sz1 + sz2;
        int[][] parts = new int[4][];
        int l0 = gw(dat, base, len, 0) | (gw(dat, base, len, 1) << 8);
        int l1 = gw(dat, base, len, 2) | (gw(dat, base, len, 3) << 8);
        int l2 = gw(dat, base, len, 4) | (gw(dat, base, len, 5) << 8);
        int[] starts = {bt, bt + l0, bt + l0 + l1, bt + l0 + l1 + l2};
        int[] ends = {bt + l0, bt + l0 + l1, bt + l0 + l1 + l2, len};
        int[] os = {0, sz1, sz2, sz3};
        int[] oe = {sz1, sz2, sz3, ss};
        for (int k = 0; k < 4; k++) {
            int s = Math.min(starts[k], len), e = Math.min(Math.max(ends[k], s), len);
            int o1 = Math.min(os[k], ss), o2 = Math.min(Math.max(oe[k], o1), ss);
            dhu(dat, base + s, e - s, out, ob + o1, o2 - o1, hu);
        }
    }

    /** Reads the frame header and decodes all blocks into out (whose length must be the decompressed size). */
    public static int decompress(byte[] dat, int off, int len, byte[] out) throws IOException {
        byte[] d = dat;
        if (off != 0 || len != dat.length) {
            d = new byte[len];
            System.arraycopy(dat, off, d, 0, len);
        }
        if (d.length < 6 || g(d, 0) != 0x28 || g(d, 1) != 0xB5 || g(d, 2) != 0x2F || g(d, 3) != 0xFD) throw bad("bad magic");
        int flg = g(d, 4);
        int ss = (flg >> 5) & 1, df = flg & 3, fcf = flg >> 6;
        if ((flg & 8) != 0) throw bad("invalid data");
        int bt = 6 - ss;
        int db = df == 3 ? 4 : df;
        bt += db;
        int fsb = fcf != 0 ? (1 << fcf) : ss;
        long fss = 0;
        for (int i = 0; i < fsb; i++) fss |= (long) g(d, bt + i) << (8 * i);
        if (fcf == 1) fss += 256;
        long ws = fss;
        if (ss == 0) {
            long wb = 1L << (10 + (g(d, 5) >> 3));
            ws = wb + (wb >> 3) * (g(d, 5) & 7);
        }
        if (ws > 2145386496L) throw bad("window size too large");
        State st = new State();
        st.b = bt + fsb;
        st.y = 0;
        st.e = 0;
        st.m = (int) Math.min(131072, Math.max(ws, 1));
        while (st.l == 0) {
            rzb(d, st, out);
            st.e = st.y;
        }
        return st.y;
    }

    private static void rzb(byte[] dat, State st, byte[] out) throws IOException {
        int bt = st.b;
        if (bt + 3 > dat.length) throw bad("unexpected EOF");
        int b0 = g(dat, bt), btype = (b0 >> 1) & 3;
        st.l = b0 & 1;
        int sz = (b0 >> 3) | (g(dat, bt + 1) << 5) | (g(dat, bt + 2) << 13);
        int ebt = (bt += 3) + sz;
        if (btype == 1) {
            if (bt >= dat.length) throw bad("unexpected EOF");
            st.b = bt + 1;
            if (st.y + sz > out.length) throw bad("output too small");
            java.util.Arrays.fill(out, st.y, st.y + sz, dat[bt]);
            st.y += sz;
            return;
        }
        if (ebt > dat.length) throw bad("unexpected EOF");
        if (btype == 0) {
            st.b = ebt;
            if (st.y + sz > out.length) throw bad("output too small");
            System.arraycopy(dat, bt, out, st.y, sz);
            st.y += sz;
            return;
        }
        if (btype != 2) throw bad("invalid block type");

        int b3 = g(dat, bt), lbt = b3 & 3, sf = (b3 >> 2) & 3;
        int lss = b3 >> 4, lcs = 0, s4 = 0;
        if (lbt < 2) {
            if ((sf & 1) != 0) {
                int a = g(dat, ++bt) << 4;
                int c = (sf & 2) != 0 ? (g(dat, ++bt) << 12) : 0;
                lss |= a | c;
            } else lss = b3 >> 3;
        } else {
            s4 = sf;
            if (sf < 2) {
                lss |= ((g(dat, ++bt) & 63) << 4);
                lcs = (g(dat, bt) >> 6) | (g(dat, ++bt) << 2);
            } else if (sf == 2) {
                int a = g(dat, ++bt) << 4;
                int c = (g(dat, ++bt) & 3) << 12;
                lss |= a | c;
                lcs = (g(dat, bt) >> 2) | (g(dat, ++bt) << 6);
            } else {
                int a = g(dat, ++bt) << 4;
                int c = (g(dat, ++bt) & 63) << 12;
                lss |= a | c;
                int x = g(dat, bt) >> 6;
                int y = g(dat, ++bt) << 2;
                int z = g(dat, ++bt) << 10;
                lcs = x | y | z;
            }
        }
        ++bt;
        // the block's working area inside out: [base, base+blen); literals go to its end
        int base = st.y;
        int blen = Math.min(st.m, out.length - st.y);
        int spl = blen - lss;
        if (spl < 0) throw bad("output too small");
        if (lbt == 0) {
            if (bt + lss > dat.length) throw bad("unexpected EOF");
            System.arraycopy(dat, bt, out, base + spl, lss);
            bt += lss;
        } else if (lbt == 1) {
            java.util.Arrays.fill(out, base + spl, base + blen, dat[bt++]);
        } else {
            Huf hu = st.h;
            if (lbt == 2) {
                HufResult hud = rhu(dat, bt);
                lcs += bt - hud.pos;
                bt = hud.pos;
                st.h = hu = hud.h;
            } else if (hu == null) throw bad("invalid data");
            int sStart = Math.min(bt, dat.length), sEnd = Math.min(Math.max(bt + lcs, sStart), dat.length);
            if (s4 != 0) dhu4(dat, sStart, sEnd - sStart, out, base + spl, blen - spl, hu);
            else dhu(dat, sStart, sEnd - sStart, out, base + spl, blen - spl, hu);
            bt += lcs;
        }
        int ns = g(dat, bt++);
        if (ns != 0) {
            if (ns == 255) { int a = g(dat, bt++); int c = g(dat, bt++) << 8; ns = (a | c) + 0x7F00; }
            else if (ns > 127) ns = ((ns - 128) << 8) | g(dat, bt++);
            int scm = g(dat, bt++);
            if ((scm & 3) != 0) throw bad("invalid data");
            Fse[] dts = {DMLT, DOCT, DLLT};
            for (int i = 2; i > -1; --i) {
                int md = (scm >> ((i << 1) + 2)) & 3;
                if (md == 1) {
                    Fse r = new Fse();
                    r.s = new int[]{g(dat, bt++)};
                    r.n = new int[]{0};
                    r.t = new int[]{0};
                    r.b = 0;
                    dts[i] = r;
                } else if (md == 2) {
                    FseResult fr = rfse(dat, bt, 9 - (i & 1));
                    bt = fr.pos;
                    dts[i] = fr.t;
                } else if (md == 3) {
                    if (st.t == null) throw bad("invalid data");
                    dts[i] = st.t[i];
                }
            }
            st.t = dts;
            Fse mlt = dts[0], oct = dts[1], llt = dts[2];
            int lb = g(dat, ebt - 1);
            if (lb == 0) throw bad("invalid data");
            int spos = (ebt << 3) - 8 + msb(lb) - llt.b, cbt = spos >> 3, oubt = 0;
            int lst = ((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << llt.b) - 1);
            cbt = (spos -= oct.b) >> 3;
            int ost = ((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << oct.b) - 1);
            cbt = (spos -= mlt.b) >> 3;
            int mst = ((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << mlt.b) - 1);
            for (++ns; --ns != 0; ) {
                int llc = llt.s[lst];
                int lbtr = llt.n[lst];
                int mlc = mlt.s[mst];
                int mbtr = mlt.n[mst];
                int ofc = oct.s[ost];
                int obtr = oct.n[ost];
                if (llc >= LLB.length || mlc >= MLB.length || ofc > 30) throw bad("invalid data");

                cbt = (spos -= ofc) >> 3;
                int ofp = 1 << ofc;
                int off = ofp + (((g(dat, cbt) | (g(dat, cbt + 1) << 8) | (g(dat, cbt + 2) << 16) | (g(dat, cbt + 3) << 24)) >>> (spos & 7)) & (ofp - 1));
                cbt = (spos -= MLB[mlc]) >> 3;
                int ml = MLBL[mlc] + (((g(dat, cbt) | (g(dat, cbt + 1) << 8) | (g(dat, cbt + 2) << 16)) >> (spos & 7)) & ((1 << MLB[mlc]) - 1));
                cbt = (spos -= LLB[llc]) >> 3;
                int ll = LLBL[llc] + (((g(dat, cbt) | (g(dat, cbt + 1) << 8) | (g(dat, cbt + 2) << 16)) >> (spos & 7)) & ((1 << LLB[llc]) - 1));

                cbt = (spos -= lbtr) >> 3;
                lst = llt.t[lst] + (((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << lbtr) - 1));
                cbt = (spos -= mbtr) >> 3;
                mst = mlt.t[mst] + (((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << mbtr) - 1));
                cbt = (spos -= obtr) >> 3;
                ost = oct.t[ost] + (((g(dat, cbt) | (g(dat, cbt + 1) << 8)) >> (spos & 7)) & ((1 << obtr) - 1));

                if (off > 3) {
                    st.o[2] = st.o[1];
                    st.o[1] = st.o[0];
                    st.o[0] = off -= 3;
                } else {
                    int idx = off - (ll != 0 ? 1 : 0);
                    if (idx != 0) {
                        off = idx == 3 ? st.o[0] - 1 : st.o[idx];
                        if (idx > 1) st.o[2] = st.o[1];
                        st.o[1] = st.o[0];
                        st.o[0] = off;
                    } else off = st.o[0];
                }
                if (spl + ll > blen) throw bad("invalid data");
                for (int i = 0; i < ll; ++i) out[base + oubt + i] = out[base + spl + i];
                oubt += ll;
                spl += ll;
                int stin = oubt - off;
                if (stin < 0) {
                    int n = -stin;
                    int bs = st.e + stin;
                    if (bs < 0) throw bad("match distance too far back");
                    if (n > ml) n = ml;
                    if (oubt + n > spl) throw bad("invalid data");
                    for (int i = 0; i < n; ++i) out[base + oubt + i] = out[bs + i];
                    oubt += n;
                    ml -= n;
                    stin = 0;
                }
                if (oubt + ml > spl) throw bad("invalid data");
                for (int i = 0; i < ml; ++i) out[base + oubt + i] = out[base + stin + i];
                oubt += ml;
            }
            if (oubt != spl) {
                while (spl < blen) out[base + oubt++] = out[base + spl++];
            } else oubt = blen;
            st.y += oubt;
        } else {
            st.y += lss;
            if (spl != 0) System.arraycopy(out, base + spl, out, base, lss);
        }
        st.b = ebt;
    }
}
