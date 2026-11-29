package com.h_ide4pda.gamecourier.core;

import java.io.IOException;

/** A Steam call that came back with a non-OK EResult (or failed in a Steam-specific way). */
public class SteamException extends IOException {
    public final int eresult;

    public SteamException(String msg, int eresult) {
        super(msg + " (" + name(eresult) + ")");
        this.eresult = eresult;
    }

    public SteamException(String msg) {
        super(msg);
        this.eresult = 2;
    }

    public static String name(int r) {
        switch (r) {
            case 1: return "OK";
            case 2: return "Fail";
            case 3: return "NoConnection";
            case 5: return "InvalidPassword";
            case 6: return "LoggedInElsewhere";
            case 8: return "InvalidParam";
            case 9: return "FileNotFound";
            case 10: return "Busy";
            case 15: return "AccessDenied";
            case 16: return "Timeout";
            case 20: return "ServiceUnavailable";
            case 21: return "NotLoggedOn";
            case 27: return "Expired";
            case 29: return "DuplicateRequest";
            case 34: return "LogonSessionReplaced";
            case 35: return "ConnectFailed";
            case 48: return "TryAnotherCM";
            case 63: return "AccountLogonDenied";
            case 65: return "InvalidLoginAuthCode";
            case 84: return "RateLimitExceeded";
            case 85: return "AccountLoginDeniedNeedTwoFactor";
            case 88: return "TwoFactorCodeMismatch";
            default: return "EResult " + r;
        }
    }
}
