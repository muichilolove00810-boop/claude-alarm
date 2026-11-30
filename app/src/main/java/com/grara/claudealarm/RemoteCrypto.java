package com.grara.claudealarm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * PC 화면 복호화 - claude_screen.py 의 encrypt 와 같은 계산.
 * blob = nonce(16) + 암호문 + mac(32), 키스트림 = HMAC(enc키, nonce + 블록번호4바이트)
 */
final class RemoteCrypto {
    private RemoteCrypto() {}

    private static byte[] hmac(byte[] key, byte[]... parts) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    static byte[] decrypt(String secret, byte[] blob) throws Exception {
        if (blob == null || blob.length < 48) throw new Exception("화면 데이터가 너무 짧아요");
        byte[] s = secret.getBytes(StandardCharsets.UTF_8);
        byte[] ke = hmac(s, "claude-alarm-enc".getBytes(StandardCharsets.US_ASCII));
        byte[] km = hmac(s, "claude-alarm-mac".getBytes(StandardCharsets.US_ASCII));
        byte[] nonce = Arrays.copyOfRange(blob, 0, 16);
        byte[] ct = Arrays.copyOfRange(blob, 16, blob.length - 32);
        byte[] mac = Arrays.copyOfRange(blob, blob.length - 32, blob.length);
        if (!MessageDigest.isEqual(hmac(km, nonce, ct), mac)) throw new Exception("화면 위조 확인 실패");
        Mac k = Mac.getInstance("HmacSHA256");
        k.init(new SecretKeySpec(ke, "HmacSHA256"));
        byte[] out = new byte[ct.length];
        byte[] ctr = new byte[4];
        for (int i = 0, block = 0; i < ct.length; i += 32, block++) {
            ctr[0] = (byte) (block >>> 24); ctr[1] = (byte) (block >>> 16);
            ctr[2] = (byte) (block >>> 8); ctr[3] = (byte) block;
            k.update(nonce);
            k.update(ctr);
            byte[] ks = k.doFinal();
            for (int j = 0; j < 32 && i + j < ct.length; j++) out[i + j] = (byte) (ct[i + j] ^ ks[j]);
        }
        return out;
    }
}
