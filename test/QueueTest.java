import com.h_ide4pda.gamecourier.core.DownloadQueue;
import com.h_ide4pda.gamecourier.core.DownloadQueue.Job;

import java.io.File;
import java.util.*;

/** Queue rules: one active, ten waiting, duplicates, order, pause/cancel, history, and surviving a restart. */
public class QueueTest {
    static int fails = 0;
    static void check(String what, boolean ok) {
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }

    static Job steam(int appId) {
        Job j = new Job();
        j.kind = "steam"; j.appId = appId; j.name = "Игра " + appId; j.language = "russian"; j.depotIds = Arrays.asList(appId + 1, appId + 2);
        j.estimate = 1000L * appId;
        return j;
    }

    public static void main(String[] a) throws Exception {
        File f = File.createTempFile("queue", ".json");
        f.delete();
        DownloadQueue q = new DownloadQueue(f);

        DownloadQueue.Result r = q.add(steam(10));
        check("first job starts at once", r.ok && r.startNow && q.active().appId == 10);
        check("same game twice refused", !q.add(steam(10)).ok);
        for (int i = 1; i <= 10; i++) check("queued " + i, q.add(steam(100 + i)).ok);
        check("11th waiting refused", !q.add(steam(999)).ok && q.waitingCount() == 10);
        Job patch = steam(10); patch.kind = "steam-patch"; patch.acf = "\"AppState\"{}".getBytes("UTF-8");
        check("update of the same app is a different job but the queue is full", !q.add(patch).ok);

        Job running = q.begin();
        check("worker gets the active job", running != null && running.appId == 10 && running.running());
        check("begin again while running returns the same job", q.begin() == running);
        running.done = 500; running.total = 1000;
        q.finish(running, DownloadQueue.DONE);
        check("finished goes to history, next becomes active", q.history().get(0).appId == 10 && q.active().appId == 101 && q.waitingCount() == 9);
        check("free slot accepts the update now", q.add(patch).ok && q.waitingCount() == 10);

        List<Job> w = q.waiting();
        q.move(w.get(2), -1);
        check("moved up", q.waiting().get(1).appId == 104);
        q.move(q.waiting().get(0), -5);
        check("top stays top", q.waiting().get(0).appId == 102);
        q.move(q.waiting().get(0), 100);
        check("moved to the bottom", q.waiting().get(9).appId == 102);

        Job b = q.begin();
        q.pause();
        check("pause flag", q.paused());
        q.finish(b, DownloadQueue.PAUSED);
        check("paused job stays active", q.active() == b && DownloadQueue.PAUSED.equals(b.phase));
        check("paused queue gives the worker nothing", q.begin() == null);
        check("resume", q.resume() && !q.paused() && q.begin() == b);

        check("cancel of a running job asks to stop the worker", q.cancel(b) == DownloadQueue.After.STOP_WORKER && b.cancel);
        q.finish(b, DownloadQueue.CANCELLED);
        check("cancelled job in history", q.history().get(0) == b && DownloadQueue.CANCELLED.equals(b.phase));
        Job c = q.active();
        q.pause();
        check("cancel of a paused active job promotes the next without starting", q.cancel(c) == DownloadQueue.After.NOTHING && q.active() != c);
        check("remove waiting job", q.cancel(q.waiting().get(0)) == DownloadQueue.After.NOTHING && q.waitingCount() == 7);

        DownloadQueue.Result rr = q.retry(b);
        check("retry puts it back in the queue " + rr.message, rr.ok && !q.history().contains(b) && q.waiting().get(q.waitingCount() - 1).appId == b.appId);

        // restart: everything comes back, a running job waits for the user
        Job now = q.active();
        q.resume();
        q.begin();
        now.done = 4242; now.total = 9999; now.gameDir = "/x/Игра"; now.wifiBytes = 123456789L; now.mobileBytes = 42;
        q.saveProgress();
        int waitingBefore = q.waitingCount(), historyBefore = q.history().size();
        DownloadQueue q2 = new DownloadQueue(f);
        check("restored active", q2.active() != null && q2.active().appId == now.appId && q2.active().done == 4242 && "/x/Игра".equals(q2.active().gameDir));
        check("restored traffic of the job", q2.active().wifiBytes == 123456789L && q2.active().mobileBytes == 42);
        check("restored running job is paused", DownloadQueue.PAUSED.equals(q2.active().phase) && q2.paused());
        check("restored waiting order", q2.waitingCount() == waitingBefore && q2.waiting().get(0).appId == q.waiting().get(0).appId);
        check("restored history", q2.history().size() == historyBefore);
        Job restoredPatch = null;
        for (Job j : q2.waiting()) if ("steam-patch".equals(j.kind)) restoredPatch = j;
        check("restored update keeps its appmanifest", restoredPatch != null && new String(restoredPatch.acf, "UTF-8").equals("\"AppState\"{}"));
        check("restored depots", q2.active().depotIds.size() == 2);
        Job fresh = steam(5000);
        q2.add(fresh);
        Set<Integer> ids = new HashSet<>();
        List<Job> every = new ArrayList<>(q2.waiting()); every.addAll(q2.history()); every.add(q2.active());
        for (Job j : every) ids.add(j.id);
        check("ids stay unique after restart", ids.size() == every.size());
        q2.clearHistory();
        check("history cleared", q2.history().isEmpty());

        // cancel of the last active job with nothing waiting, then adding starts at once even if the queue was paused
        DownloadQueue q3 = new DownloadQueue(null);
        Job only = steam(1);
        q3.add(only);
        q3.pause();
        q3.cancel(only);
        check("empty after cancel", q3.active() == null);
        check("adding to an empty paused queue starts", q3.add(steam(2)).startNow && !q3.paused() && q3.begin() != null);

        // ▲ on the first in line: it takes over the download, the running job gives way and waits first in line
        DownloadQueue q4 = new DownloadQueue(null);
        Job x = steam(20), y = steam(21), z = steam(22);
        q4.add(x); q4.add(y); q4.add(z);
        check("x runs", q4.begin() == x && x.running());
        check("promote y while x runs: x must stop", q4.promote(y) == DownloadQueue.After.STOP_WORKER && q4.givingWay(x) && !q4.givingWay(y));
        q4.finish(x, DownloadQueue.PAUSED);
        check("y active, x first in line, then z", q4.active() == y && q4.waiting().equals(Arrays.asList(x, z))
                && DownloadQueue.QUEUED.equals(x.phase) && !q4.givingWay(y));
        check("worker takes y", q4.begin() == y && y.running());
        // the running job finishes before it is stopped: the chosen one still comes next
        q4.promote(z);
        q4.finish(y, DownloadQueue.DONE);
        check("finished first: z next, then x", q4.active() == z && q4.waiting().equals(Arrays.asList(x)));
        // the chosen job is cancelled before the swap: the stopped job simply continues
        q4.begin();
        q4.promote(x);
        q4.cancel(x);
        q4.finish(z, DownloadQueue.PAUSED);
        check("cancelled meanwhile: z stays and runs again", q4.active() == z && q4.waiting().isEmpty() && q4.begin() == z);
        // a paused queue swaps at once and stays paused
        Job v = steam(23);
        q4.add(v);
        q4.pause();
        q4.finish(z, DownloadQueue.PAUSED);
        check("paused queue: swapped at once, nothing starts", q4.promote(v) == DownloadQueue.After.NOTHING && q4.active() == v
                && q4.waiting().equals(Arrays.asList(z)) && q4.begin() == null);
        check("resume starts the promoted job", q4.resume() && q4.begin() == v);

        f.delete();
        System.out.println(fails == 0 ? "QUEUE TEST PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
