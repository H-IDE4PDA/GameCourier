package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

/** Connection to a Steam CM server over WebSocket: framing, jobs, service methods, logon and heartbeat. */
public final class CMClient implements WebSocketClient.Listener {
    // EMsg values (SteamKit2 SteamLanguage.cs)
    public static final int MULTI = 1;
    public static final int SERVICE_METHOD_RESPONSE = 147;
    public static final int SERVICE_METHOD_CALL = 151;
    public static final int CLIENT_HEARTBEAT = 703;
    public static final int CLIENT_LOGOFF = 706;
    public static final int CLIENT_LOGON_RESPONSE = 751;
    public static final int CLIENT_LOGGED_OFF = 757;
    public static final int CLIENT_LICENSE_LIST = 780;
    public static final int CLIENT_GET_DEPOT_KEY = 5438;
    public static final int CLIENT_GET_DEPOT_KEY_RESPONSE = 5439;
    public static final int CLIENT_LOGON = 5514;
    public static final int PICS_PRODUCT_INFO_REQUEST = 8903;
    public static final int PICS_PRODUCT_INFO_RESPONSE = 8904;
    public static final int PICS_ACCESS_TOKEN_REQUEST = 8905;
    public static final int PICS_ACCESS_TOKEN_RESPONSE = 8906;
    public static final int SERVICE_METHOD_CALL_NONAUTHED = 9804;
    public static final int CLIENT_HELLO = 9805;

    public static final int PROTOCOL_VERSION = 65581;
    public static final int OS_TYPE = -203; // EOSType.LinuxUnknown
    private static final long JOB_NONE = -1L;

    /** One received message. */
    public static final class Packet {
        public final int emsg;
        public final Proto.Msg header;
        public final byte[] body;
        Packet(int emsg, Proto.Msg header, byte[] body) { this.emsg = emsg; this.header = header; this.body = body; }
        public Proto.Msg msg() { return Proto.Msg.parse(body); }
        public int eresult() { return header.getInt(13, 2); }
    }

    /** Decides when a multi-part job reply is complete. */
    public interface Completion { boolean isLast(Packet p); }

    private static final class Job {
        final Completion completion;
        final List<Packet> packets = Collections.synchronizedList(new ArrayList<Packet>());
        final CountDownLatch done = new CountDownLatch(1);
        volatile Throwable error;
        Job(Completion c) { completion = c; }
    }

    public interface Events {
        void onDisconnected(Throwable reason);
        void onLoggedOff(int eresult);
    }

    private volatile WebSocketClient ws;
    private final Map<Long, Job> jobs = new ConcurrentHashMap<>();
    private final AtomicLong nextJob = new AtomicLong((System.currentTimeMillis() & 0xFFFFFFL) << 20);
    private volatile long steamId;
    private volatile int sessionId;
    private volatile int cellId;
    private volatile Events events;
    private volatile Thread heartbeat;
    private volatile boolean loggedOn;

    private final Object logonLock = new Object();
    private Packet logonResponse;
    private final Object licenseLock = new Object();
    private List<Proto.Msg> licenses;

    public void setEvents(Events e) { events = e; }
    public long steamId() { return steamId; }
    public int cellId() { return cellId; }
    public boolean isConnected() { WebSocketClient w = ws; return w != null && !w.isClosed(); }
    public boolean isLoggedOn() { return loggedOn && isConnected(); }

    // ---------------------------------------------------------------- connection

    /** Fetches the CM list from the Steam Web API and connects to the first WebSocket server that answers. */
    public void connect() throws IOException {
        List<String> endpoints = fetchServerList();
        IOException last = null;
        int tries = 0;
        for (String ep : endpoints) {
            if (tries++ >= 6) break;
            int c = ep.lastIndexOf(':');
            String host = c > 0 ? ep.substring(0, c) : ep;
            int port = c > 0 ? Integer.parseInt(ep.substring(c + 1)) : 443;
            try {
                connectTo(host, port, true);
                return;
            } catch (IOException e) {
                Log.w("CM " + ep + " failed: " + e);
                last = e;
            }
        }
        throw last != null ? last : new IOException("No Steam servers available");
    }

    /** Direct connection (also used by tests with tls=false). */
    public void connectTo(String host, int port, boolean tls) throws IOException {
        Log.i("Connecting to CM " + host + ":" + port);
        ws = WebSocketClient.connect(host, port, "/cmsocket/", tls, this, 15000);
        steamId = 0;
        sessionId = 0;
        loggedOn = false;
        send(CLIENT_HELLO, new Proto.Writer().uint32(1, PROTOCOL_VERSION), 0, JOB_NONE, null, JOB_NONE);
        Log.i("Connected to CM " + host);
    }

    static List<String> fetchServerList() throws IOException {
        String body = httpGet("https://api.steampowered.com/ISteamDirectory/GetCMListForConnect/v1/?cellid=0&format=json");
        Object root = Json.parse(body);
        List<Object> list = Json.arr(Json.obj(root, "response"), "serverlist");
        List<String> out = new ArrayList<>();
        if (list != null) {
            for (Object o : list) {
                if ("websockets".equals(Json.str(o, "type"))) out.add(Json.str(o, "endpoint"));
            }
        }
        if (out.isEmpty()) throw new IOException("Steam returned no WebSocket servers");
        Log.i("CM list: " + out.size() + " websocket servers");
        return out;
    }

    static String httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " for " + url);
            return new String(readAll(c.getInputStream()), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        in.close();
        return o.toByteArray();
    }

    public void disconnect() {
        loggedOn = false;
        Thread hb = heartbeat;
        if (hb != null) hb.interrupt();
        WebSocketClient w = ws;
        if (w != null) {
            try {
                if (steamId != 0) send(CLIENT_LOGOFF, new Proto.Writer(), 0, JOB_NONE, null, JOB_NONE);
            } catch (IOException ignored) { }
            w.close();
        }
        failAllJobs(new IOException("Disconnected"));
    }

    // ---------------------------------------------------------------- sending

    private void send(int emsg, Proto.Writer body, long overrideSteamId, long jobSource, String targetJobName, long jobTarget) throws IOException {
        WebSocketClient w = ws;
        if (w == null || w.isClosed()) throw new IOException("Not connected to Steam");
        Proto.Writer h = new Proto.Writer();
        long sid = overrideSteamId != 0 ? overrideSteamId : steamId;
        h.fixed64(1, sid);
        h.int32(2, overrideSteamId != 0 ? 0 : sessionId);
        if (jobSource != JOB_NONE) h.fixed64(10, jobSource);
        if (jobTarget != JOB_NONE) h.fixed64(11, jobTarget);
        if (targetJobName != null) h.string(12, targetJobName);
        byte[] hb = h.toByteArray();
        byte[] bb = body.toByteArray();
        byte[] msg = new byte[8 + hb.length + bb.length];
        int e = emsg | 0x80000000;
        for (int i = 0; i < 4; i++) msg[i] = (byte) (e >>> (8 * i));
        for (int i = 0; i < 4; i++) msg[4 + i] = (byte) (hb.length >>> (8 * i));
        System.arraycopy(hb, 0, msg, 8, hb.length);
        System.arraycopy(bb, 0, msg, 8 + hb.length, bb.length);
        w.send(msg);
    }

    /** Sends a request and waits for every reply part until completion says it is the last one. */
    public List<Packet> callMulti(int emsg, Proto.Writer body, String targetJobName, long timeoutMs, Completion completion) throws IOException {
        long id = nextJob.incrementAndGet();
        Job job = new Job(completion);
        jobs.put(id, job);
        try {
            send(emsg, body, 0, id, targetJobName, JOB_NONE);
            if (!job.done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new IOException("Steam did not answer in time (EMsg " + emsg + ")");
            if (job.error != null) {
                if (job.error instanceof IOException) throw (IOException) job.error;
                throw new IOException(job.error);
            }
            synchronized (job.packets) { return new ArrayList<>(job.packets); }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            jobs.remove(id);
        }
    }

    public Packet call(int emsg, Proto.Writer body, long timeoutMs) throws IOException {
        return callMulti(emsg, body, null, timeoutMs, p -> true).get(0);
    }

    /** Calls a unified service method, e.g. "ContentServerDirectory.GetManifestRequestCode#1". */
    public Proto.Msg service(String method, Proto.Writer body, boolean authed, long timeoutMs) throws IOException {
        Packet p = callMulti(authed ? SERVICE_METHOD_CALL : SERVICE_METHOD_CALL_NONAUTHED, body, method, timeoutMs, x -> true).get(0);
        int r = p.eresult();
        if (r != 1) {
            String em = p.header.getString(14);
            throw new SteamException(method + " failed" + (em != null && !em.isEmpty() ? ": " + em : ""), r);
        }
        return p.msg();
    }

    // ---------------------------------------------------------------- receiving

    @Override
    public void onMessage(byte[] data) {
        try {
            dispatch(data);
        } catch (Throwable t) {
            Log.e("CM dispatch error", t);
        }
    }

    private void dispatch(byte[] data) throws IOException {
        if (data.length < 4) return;
        int raw = (data[0] & 0xFF) | ((data[1] & 0xFF) << 8) | ((data[2] & 0xFF) << 16) | ((data[3] & 0xFF) << 24);
        int emsg = raw & 0x7FFFFFFF;
        if ((raw & 0x80000000) == 0) {
            Log.i("CM: ignoring non-protobuf message " + emsg);
            return;
        }
        int hlen = (data[4] & 0xFF) | ((data[5] & 0xFF) << 8) | ((data[6] & 0xFF) << 16) | ((data[7] & 0xFF) << 24);
        Proto.Msg header = Proto.Msg.parse(data, 8, hlen);
        byte[] body = new byte[data.length - 8 - hlen];
        System.arraycopy(data, 8 + hlen, body, 0, body.length);
        Packet p = new Packet(emsg, header, body);

        if (emsg == MULTI) { handleMulti(p); return; }

        long target = header.getLong(11, JOB_NONE);
        if (target != JOB_NONE && target != 0) {
            Job job = jobs.get(target);
            if (job != null) {
                job.packets.add(p);
                boolean last;
                try { last = job.completion.isLast(p); } catch (Throwable t) { job.error = t; last = true; }
                if (last) job.done.countDown();
                return;
            }
        }

        switch (emsg) {
            case CLIENT_LOGON_RESPONSE:
                synchronized (logonLock) { logonResponse = p; logonLock.notifyAll(); }
                break;
            case CLIENT_LICENSE_LIST: {
                Proto.Msg m = p.msg();
                synchronized (licenseLock) { licenses = m.getMsgs(2); licenseLock.notifyAll(); }
                Log.i("License list: " + m.getMsgs(2).size() + " licenses");
                break;
            }
            case CLIENT_LOGGED_OFF: {
                int r = p.msg().getInt(1, 2);
                Log.w("Logged off by Steam: " + SteamException.name(r));
                loggedOn = false;
                Events ev = events;
                if (ev != null) ev.onLoggedOff(r);
                break;
            }
            default:
                break;
        }
    }

    private void handleMulti(Packet p) throws IOException {
        Proto.Msg m = p.msg();
        byte[] payload = m.getBytes(2);
        if (payload == null) return;
        if (m.getLong(1, 0) > 0) payload = readAll(new GZIPInputStream(new ByteArrayInputStream(payload)));
        int pos = 0;
        while (pos + 4 <= payload.length) {
            int len = (payload[pos] & 0xFF) | ((payload[pos + 1] & 0xFF) << 8) | ((payload[pos + 2] & 0xFF) << 16) | ((payload[pos + 3] & 0xFF) << 24);
            pos += 4;
            if (len < 0 || pos + len > payload.length) throw new IOException("Bad Multi message");
            byte[] sub = new byte[len];
            System.arraycopy(payload, pos, sub, 0, len);
            pos += len;
            dispatch(sub);
        }
    }

    @Override
    public void onClosed(Throwable reason) {
        boolean was = loggedOn;
        loggedOn = false;
        Thread hb = heartbeat;
        if (hb != null) hb.interrupt();
        failAllJobs(new IOException("Connection to Steam lost" + (reason != null ? ": " + reason.getMessage() : "")));
        synchronized (logonLock) { logonLock.notifyAll(); }
        synchronized (licenseLock) { licenseLock.notifyAll(); }
        if (reason != null) Log.w("CM connection closed: " + reason);
        Events ev = events;
        if (ev != null && (was || reason != null)) ev.onDisconnected(reason);
    }

    private void failAllJobs(Throwable t) {
        for (Job j : jobs.values()) { j.error = t; j.done.countDown(); }
    }

    // ---------------------------------------------------------------- logon

    /** Logs on with an account name and a refresh token from SteamAuth. Returns after the license list arrives. */
    public void logOn(String accountName, String refreshToken) throws IOException {
        synchronized (logonLock) { logonResponse = null; }
        synchronized (licenseLock) { licenses = null; }
        Proto.Writer b = new Proto.Writer()
                .uint32(1, PROTOCOL_VERSION)
                .uint32(2, (0x534B32 ^ 0xBAADF00D) & 0xFFFFFFFFL)
                .uint32(3, 0)
                .uint32(5, 1771)
                .string(6, "english")
                .uint32(7, OS_TYPE & 0xFFFFFFFFL)
                .bool(8, true)
                .message(11, new Proto.Writer().fixed32(1, 0x534B32 ^ 0xBAADF00D))
                .bytes(30, machineId(accountName))
                .string(50, accountName)
                .string(96, "GameCourier")
                .bool(102, true)
                .string(108, refreshToken);
        long logonSid = 0x0110000100000000L; // individual account, public universe, desktop instance
        send(CLIENT_LOGON, b, logonSid, JOB_NONE, null, JOB_NONE);

        Packet resp;
        synchronized (logonLock) {
            long deadline = System.currentTimeMillis() + 30000;
            while (logonResponse == null && isConnected()) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { logonLock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
            }
            resp = logonResponse;
        }
        if (resp == null) throw new IOException("Steam did not answer the logon");
        Proto.Msg m = resp.msg();
        int r = m.getInt(1, 2);
        if (r != 1) throw new SteamException("Steam rejected the logon", r);
        steamId = resp.header.getLong(1, 0);
        sessionId = resp.header.getInt(2, 0);
        cellId = (int) m.getLong(7, 0);
        int hbSec = m.getInt(3, 9);
        loggedOn = true;
        Log.i("Logged on, cell " + cellId + ", heartbeat " + hbSec + "s");
        startHeartbeat(Math.max(5, hbSec));

        synchronized (licenseLock) {
            long deadline = System.currentTimeMillis() + 30000;
            while (licenses == null && isConnected()) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) break;
                try { licenseLock.wait(left); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
            }
            if (licenses == null) throw new IOException("Steam did not send the license list");
        }
    }

    public List<Proto.Msg> licenses() {
        synchronized (licenseLock) { return licenses == null ? Collections.<Proto.Msg>emptyList() : new ArrayList<>(licenses); }
    }

    private void startHeartbeat(final int seconds) {
        Thread old = heartbeat;
        if (old != null) old.interrupt();
        Thread t = new Thread(() -> {
            try {
                while (loggedOn && isConnected()) {
                    Thread.sleep(seconds * 1000L);
                    send(CLIENT_HEARTBEAT, new Proto.Writer(), 0, JOB_NONE, null, JOB_NONE);
                }
            } catch (InterruptedException ignored) {
            } catch (IOException e) {
                Log.w("Heartbeat failed: " + e);
            }
        }, "cm-heartbeat");
        t.setDaemon(true);
        heartbeat = t;
        t.start();
    }

    /** Binary KeyValues "MessageObject" with hashed machine identifiers, as the Steam client sends. */
    static byte[] machineId(String seed) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0);
        writeZ(o, "MessageObject");
        String[] keys = {"BB3", "FF2", "3B3"};
        for (String k : keys) {
            o.write(1);
            writeZ(o, k);
            writeZ(o, sha1Hex("GameCourier-" + k + "-" + seed));
        }
        o.write(8);
        o.write(8);
        return o.toByteArray();
    }

    private static void writeZ(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        o.write(b, 0, b.length);
        o.write(0);
    }

    static String sha1Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x & 0xFF));
            return b.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
