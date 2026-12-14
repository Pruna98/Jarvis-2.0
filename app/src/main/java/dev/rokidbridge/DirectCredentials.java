package dev.rokidbridge;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

public final class DirectCredentials {
    public final String ssid;
    public final String password;

    private DirectCredentials(String ssid, String password) {
        this.ssid = ssid;
        this.password = password;
    }

    private static byte[] derive(byte[] key, String purpose) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(purpose.getBytes(StandardCharsets.US_ASCII));
    }

    public static DirectCredentials forCode(String code) {
        byte[] key = Wire.key(code);
        try {
            byte[] fingerprint = derive(key, "rokid-media-bridge/p2p/ssid/v1");
            StringBuilder name = new StringBuilder("DIRECT-RM-");
            for (int i = 0; i < 5; i++) {
                int value = fingerprint[i] & 255;
                name.append(Character.forDigit(value >>> 4, 16)).append(Character.forDigit(value & 15, 16));
            }
            byte[] secret = derive(key, "rokid-media-bridge/p2p/passphrase/v1");
            String password = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
            return new DirectCredentials(name.toString(), password);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Нет поддержки HMAC-SHA256", e);
        }
    }
}
