import com.h_ide4pda.gamecourier.core.*;

import java.util.*;

/** Which content server each download thread uses. */
public class ServerPoolTest {
    static int fails = 0;
    static void check(String w, boolean ok) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + w); }

    static List<Downloader.CdnServer> servers(int n, int entries) {
        List<Downloader.CdnServer> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(new Downloader.CdnServer("s" + i, entries));
        return l;
    }

    public static void main(String[] a) throws Exception {
        // 27 servers and 8 threads, as in Lithuania: a thread keeps its server, and the threads use different ones
        final ServerPool pool = new ServerPool();
        pool.set(servers(27, 4));
        final Set<Object> all = Collections.synchronizedSet(new HashSet<>());
        final int[] changes = new int[8];
        final java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(8);
        Thread[] t = new Thread[8];
        for (int i = 0; i < 8; i++) {
            final int id = i;
            t[i] = new Thread(() -> {
                try { start.await(); } catch (Exception e) { throw new RuntimeException(e); }
                Object last = null;
                for (int k = 0; k < 1000; k++) {
                    Downloader.CdnServer s = pool.pick(1000);
                    if (s != last) changes[id]++;
                    last = s;
                    all.add(s);
                    pool.worked(s);
                }
            });
            t[i].start();
        }
        for (Thread x : t) x.join();
        check("each thread keeps one server " + Arrays.toString(changes), Arrays.stream(changes).allMatch(c -> c == 1));
        check("8 threads start on 8 servers: " + all.size(), all.size() == 8);

        ServerPool one = new ServerPool();
        one.set(servers(3, 1));
        Downloader.CdnServer s0 = one.pick(0);
        check("kept until the time is up", one.pick(ServerPool.HOLD_MS - 1) == s0);
        Downloader.CdnServer s1 = one.pick(ServerPool.HOLD_MS);
        check("then the next one", s1 != s0);
        one.failed(s1);
        Downloader.CdnServer s2 = one.pick(ServerPool.HOLD_MS + 1);
        check("another one after a failure", s2 != s1 && s2 != s0);

        // a server that fails for the other threads is left too, and a dead one is not chosen again
        for (int i = 0; i < 5; i++) failElsewhere(one, s2);
        check("left after five failures elsewhere", one.pick(ServerPool.HOLD_MS + 2) != s2);
        boolean dead = false;
        for (int i = 0; i < 20; i++) if (one.pick(ServerPool.HOLD_MS * (3 + i)) == s2) dead = true;
        check("a dead server is skipped", !dead);
        for (int i = 0; i < 5; i++) { failElsewhere(one, s0); failElsewhere(one, s1); }
        check("all dead: starts over", one.pick(ServerPool.HOLD_MS * 100) != null);
        System.out.println(fails == 0 ? "SERVERS PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    /** A failure seen by another thread. */
    static void failElsewhere(ServerPool p, Downloader.CdnServer s) throws Exception {
        Thread t = new Thread(() -> p.failed(s));
        t.start();
        t.join();
    }
}
