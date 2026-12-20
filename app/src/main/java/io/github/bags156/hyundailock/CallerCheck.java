package io.github.bags156.hyundailock;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.security.MessageDigest;

/** Answers whether a caller is your launcher, by package name and signing certificate. */
final class CallerCheck {

    static final String LAUNCHER_PACKAGE = "dev.bags156.launcher";
    /** SHA-256 of the launcher's signing certificate (its open release key). */
    static final String LAUNCHER_CERT_SHA256 = "ae894c0cd278367179951167c2ac022e83fe1be3b76427b9867e038b45199259";

    private CallerCheck() {
    }

    static boolean isLauncher(Context context, String caller) {
        if (!LAUNCHER_PACKAGE.equals(caller)) {
            return false;
        }
        try {
            PackageManager pm = context.getPackageManager();
            Signature[] signers;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo info = pm.getPackageInfo(caller, PackageManager.GET_SIGNING_CERTIFICATES);
                signers = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
            } else {
                @SuppressWarnings("deprecation")
                PackageInfo info = pm.getPackageInfo(caller, PackageManager.GET_SIGNATURES);
                signers = info.signatures;
            }
            if (signers == null) {
                return false;
            }
            for (Signature signer : signers) {
                if (LAUNCHER_CERT_SHA256.equals(sha256(signer.toByteArray()))) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            // Not installed, not visible, or no certificate: not the launcher.
        }
        return false;
    }

    static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(String.format(java.util.Locale.US, "%02x", b));
        }
        return hex.toString();
    }
}
