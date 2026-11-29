package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Small RFC 6455 client: binary messages only, which is all Steam CM servers use. */
public final class WebSocketClient {
    public interface Listener {
        void onMessage(byte[] data);
        void onClosed(Throwable reason);
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final Listener listener;
    private final SecureRandom rnd = new SecureRandom();
    private volatile boolean closed;

    private WebSocketClient(Socket socket, Listener listener) throws IOException {
        this.socket = socket;
        this.in = new java.io.BufferedInputStream(socket.getInputStream(), 65536);
        this.out = socket.getOutputStream();
        this.listener = listener;
    }

    /** Connects to host:port and performs the opening handshake. tls=false is only used by local tests. */
    public static WebSocketClient connect(String host, int port, String path, boolean tls, Listener listener, int timeoutMs) throws IOException {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), timeoutMs);
        Socket s = raw;
        if (tls) {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
            ssl.setUseClientMode(true);
            ssl.startHandshake();
            if (!javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                ssl.close();
                throw new IOException("websocket: certificate does not match " + host);
            }
            s = ssl;
        }
        s.setSoTimeout(timeoutMs);
        s.setTcpNoDelay(true);
        WebSocketClient ws = new WebSocketClient(s, listener);
        ws.handshake(host, port, path, tls);
        s.setSoTimeout(0);
        Thread t = new Thread(ws::readLoop, "ws-reader");
        t.setDaemon(true);
        t.start();
        return ws;
    }

    private void handshake(String host, int port, String path, boolean tls) throws IOException {
        byte[] keyBytes = new byte[16];
        rnd.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        boolean defPort = (tls && port == 443) || (!tls && port == 80);
        String req = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + (defPort ? "" : ":" + port) + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "User-Agent: Valve/Steam HTTP Client 1.0\r\n"
                + "\r\n";
        out.write(req.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) throw new EOFException("websocket: connection closed during handshake");
            hdr.write(b);
            if (hdr.size() > 16384) throw new IOException("websocket: handshake response too long");
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = (b == '\r') ? 1 : 0;
        }
        String resp = new String(hdr.toByteArray(), StandardCharsets.ISO_8859_1);
        String first = resp.substring(0, Math.max(0, resp.indexOf('\r')));
        if (!first.contains(" 101")) throw new IOException("websocket: handshake failed: " + first);
        String expect;
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            expect = Base64.getEncoder().encodeToString(sha1.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) { throw new IOException(e); }
        boolean ok = false;
        for (String line : resp.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().toLowerCase(Locale.US).equals("sec-websocket-accept")) {
                ok = line.substring(c + 1).trim().equals(expect);
            }
        }
        if (!ok) throw new IOException("websocket: bad Sec-WebSocket-Accept");
    }

    public synchronized void send(byte[] data) throws IOException { sendFrame(0x2, data); }

    private synchronized void sendFrame(int opcode, byte[] data) throws IOException {
        if (closed) throw new IOException("websocket: closed");
        int len = data.length;
        byte[] head;
        if (len < 126) head = new byte[]{(byte) (0x80 | opcode), (byte) (0x80 | len)};
        else if (len < 65536) head = new byte[]{(byte) (0x80 | opcode), (byte) (0x80 | 126), (byte) (len >>> 8), (byte) len};
        else {
            head = new byte[10];
            head[0] = (byte) (0x80 | opcode);
            head[1] = (byte) (0x80 | 127);
            long l = len;
            for (int i = 0; i < 8; i++) head[2 + i] = (byte) (l >>> (8 * (7 - i)));
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        byte[] masked = new byte[len];
        for (int i = 0; i < len; i++) masked[i] = (byte) (data[i] ^ mask[i & 3]);
        out.write(head);
        out.write(mask);
        out.write(masked);
        out.flush();
    }

    private void readFully(byte[] b) throws IOException {
        int p = 0;
        while (p < b.length) {
            int n = in.read(b, p, b.length - p);
            if (n < 0) throw new EOFException("websocket: connection closed");
            p += n;
        }
    }

    private void readLoop() {
        Throwable reason = null;
        ByteArrayOutputStream fragments = null;
        try {
            byte[] h2 = new byte[2];
            while (!closed) {
                readFully(h2);
                boolean fin = (h2[0] & 0x80) != 0;
                int opcode = h2[0] & 0x0F;
                boolean masked = (h2[1] & 0x80) != 0;
                long len = h2[1] & 0x7F;
                if (len == 126) {
                    byte[] b = new byte[2]; readFully(b);
                    len = ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
                } else if (len == 127) {
                    byte[] b = new byte[8]; readFully(b);
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | (b[i] & 0xFF);
                }
                if (len > 256L * 1024 * 1024) throw new IOException("websocket: frame too large");
                byte[] mask = null;
                if (masked) { mask = new byte[4]; readFully(mask); }
                byte[] payload = new byte[(int) len];
                readFully(payload);
                if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];

                if (opcode == 0x8) { // close
                    reason = new IOException("websocket: closed by server");
                    try { sendFrame(0x8, new byte[0]); } catch (IOException ignored) { }
                    break;
                } else if (opcode == 0x9) { // ping
                    sendFrame(0xA, payload);
                } else if (opcode == 0xA) { // pong
                    // ignore
                } else if (opcode == 0x1 || opcode == 0x2) {
                    if (fin) listener.onMessage(payload);
                    else { fragments = new ByteArrayOutputStream(); fragments.write(payload); }
                } else if (opcode == 0x0) {
                    if (fragments == null) throw new IOException("websocket: unexpected continuation");
                    fragments.write(payload);
                    if (fin) { listener.onMessage(fragments.toByteArray()); fragments = null; }
                }
            }
        } catch (Throwable t) {
            reason = t;
        }
        boolean wasClosed = closed;
        closeQuietly();
        listener.onClosed(wasClosed ? null : reason);
    }

    public void close() {
        if (closed) return;
        try { sendFrame(0x8, new byte[0]); } catch (IOException ignored) { }
        closeQuietly();
    }

    private void closeQuietly() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
    }

    public boolean isClosed() { return closed; }
}
