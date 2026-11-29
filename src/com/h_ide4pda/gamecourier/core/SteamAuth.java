package com.h_ide4pda.gamecourier.core;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;

/** Password login through the Authentication service: returns a refresh token used for CM logon. */
public final class SteamAuth {
    public static final int GUARD_NONE = 1, GUARD_EMAIL_CODE = 2, GUARD_DEVICE_CODE = 3,
            GUARD_DEVICE_CONFIRMATION = 4, GUARD_EMAIL_CONFIRMATION = 5;

    /** What the account asks for after the password was accepted. */
    public static final class GuardPrompt {
        public final boolean appConfirmation;   // approve in the Steam mobile app
        public final boolean appCode;           // code from the Steam Guard authenticator
        public final boolean emailCode;         // code sent by email
        public final boolean emailConfirmation; // link sent by email
        public final String emailHint;
        GuardPrompt(boolean a, boolean b, boolean c, boolean d, String hint) {
            appConfirmation = a; appCode = b; emailCode = c; emailConfirmation = d; emailHint = hint;
        }
    }

    public interface Listener {
        /** Called once if Steam Guard is required; the UI then calls submitCode() or just waits. */
        void onGuardRequired(GuardPrompt prompt);
        void onCodeRejected();
    }

    public static final class Result {
        public final String accountName, refreshToken, guardData;
        public final long steamId;
        Result(String a, String r, String g, long s) { accountName = a; refreshToken = r; guardData = g; steamId = s; }
    }

    private final CMClient cm;
    private final LinkedBlockingQueue<String> codes = new LinkedBlockingQueue<>();
    private volatile boolean cancelled;

    public SteamAuth(CMClient cm) { this.cm = cm; }

    public void submitCode(String code) { if (code != null && !code.trim().isEmpty()) codes.add(code.trim()); }
    public void cancel() { cancelled = true; codes.add(""); }

    public Result login(String account, String password, String guardData, Listener listener) throws IOException {
        Proto.Msg key = cm.service("Authentication.GetPasswordRSAPublicKey#1",
                new Proto.Writer().string(1, account), false, 20000);
        String enc = encryptPassword(password, key.getString(1), key.getString(2));
        long ts = key.getLong(3, 0);

        Proto.Writer device = new Proto.Writer()
                .string(1, "GameCourier (Android)")
                .varint(2, 1) // k_EAuthTokenPlatformType_SteamClient
                .int32(3, CMClient.OS_TYPE);
        Proto.Writer req = new Proto.Writer()
                .string(2, account)
                .string(3, enc)
                .varint(4, ts)
                .varint(7, 1) // persistent session
                .string(8, "Client")
                .message(9, device);
        if (guardData != null && !guardData.isEmpty()) req.string(10, guardData);

        Proto.Msg begin = cm.service("Authentication.BeginAuthSessionViaCredentials#1", req, false, 20000);
        long clientId = begin.getLong(1, 0);
        byte[] requestId = begin.getBytes(2);
        long steamId = begin.getLong(5, 0);
        float interval = begin.getFloat(3, 5f);
        if (interval <= 0 || interval > 30) interval = 5f;
        long intervalMs = (long) (interval * 1000);

        List<Integer> types = new ArrayList<>();
        String emailHint = null;
        for (Proto.Msg c : begin.getMsgs(4)) {
            int t = c.getInt(1, 0);
            types.add(t);
            if (t == GUARD_EMAIL_CODE) emailHint = c.getString(2);
        }
        Log.i("Auth session started, confirmations " + types);

        boolean none = types.contains(GUARD_NONE) || types.isEmpty();
        boolean app = types.contains(GUARD_DEVICE_CONFIRMATION);
        boolean appCode = types.contains(GUARD_DEVICE_CODE);
        boolean email = types.contains(GUARD_EMAIL_CODE);
        boolean emailConf = types.contains(GUARD_EMAIL_CONFIRMATION);

        if (!none) listener.onGuardRequired(new GuardPrompt(app, appCode, email, emailConf, emailHint));

        long deadline = System.currentTimeMillis() + 5 * 60 * 1000;
        long[] client = {clientId};
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) throw new IOException("Login cancelled");
            String code = null;
            if (!none) {
                try {
                    code = codes.poll(intervalMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted");
                }
                if (cancelled) throw new IOException("Login cancelled");
            }
            if (code != null && !code.isEmpty()) {
                int type = appCode ? GUARD_DEVICE_CODE : GUARD_EMAIL_CODE;
                try {
                    cm.service("Authentication.UpdateAuthSessionWithSteamGuardCode#1", new Proto.Writer()
                            .varint(1, client[0])
                            .fixed64(2, steamId)
                            .string(3, code)
                            .varint(4, type), false, 20000);
                } catch (SteamException e) {
                    if (e.eresult == 88 || e.eresult == 65) {
                        Log.w("Steam Guard code rejected");
                        listener.onCodeRejected();
                        continue;
                    }
                    throw e;
                }
            } else if (!none && !app && !emailConf) {
                continue; // only a code can complete this login, keep waiting for it
            }
            Result r = poll(client, requestId, steamId);
            if (r != null) return r;
            if (none) {
                try { Thread.sleep(intervalMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
            }
        }
        throw new IOException("Login timed out");
    }

    private Result poll(long[] client, byte[] requestId, long steamId) throws IOException {
        Proto.Writer w = new Proto.Writer().varint(1, client[0]);
        if (requestId != null) w.bytes(2, requestId);
        Proto.Msg m = cm.service("Authentication.PollAuthSessionStatus#1", w, false, 20000);
        long newClient = m.getLong(1, 0);
        if (newClient != 0) client[0] = newClient;
        String refresh = m.getString(3);
        if (refresh == null || refresh.isEmpty()) return null;
        Log.i("Login approved");
        return new Result(m.getString(6), refresh, m.getString(7), steamId);
    }

    static String encryptPassword(String password, String modHex, String expHex) throws IOException {
        try {
            RSAPublicKeySpec spec = new RSAPublicKeySpec(new BigInteger(modHex, 16), new BigInteger(expHex, 16));
            PublicKey pk = KeyFactory.getInstance("RSA").generatePublic(spec);
            Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(Cipher.ENCRYPT_MODE, pk);
            return Base64.getEncoder().encodeToString(c.doFinal(password.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IOException("Could not encrypt the password: " + e, e);
        }
    }
}
