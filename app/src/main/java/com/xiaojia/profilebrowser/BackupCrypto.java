package com.xiaojia.profilebrowser;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** 登录态备份端到端加密：口令 PBKDF2-HMAC-SHA256 派生密钥 + AES-256-GCM。
 *  文件格式：魔数 "OVA1" + 4 字节大端头长 + JSON 头（盐/IV/迭代/时间）+ 密文。
 *  头部作为 GCM AAD，篡改头部也会解密失败。服务器/备份文件里只有密文。 */
public class BackupCrypto {
    static final byte[] MAGIC = {'O','V','A','1'};
    static final int ITERATIONS = 310000;

    public static class Header {
        public long created; public int envCount; public String device = "";
    }
    public static class Decrypted {
        public byte[] plain; public Header header;
    }

    static byte[] deriveKey(char[] pass, byte[] salt, int iter) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pass, salt, iter, 256);
        byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).getEncoded();
        spec.clearPassword();
        return key;
    }

    public static byte[] encrypt(byte[] plain, char[] pass, Header h) throws Exception {
        SecureRandom rnd = new SecureRandom();
        byte[] salt = new byte[16]; rnd.nextBytes(salt);
        byte[] iv = new byte[12]; rnd.nextBytes(iv);
        String head = "{\"v\":1,\"kdf\":\"PBKDF2WithHmacSHA256\",\"iter\":" + ITERATIONS
            + ",\"salt\":\"" + Base64.getEncoder().encodeToString(salt)
            + "\",\"iv\":\"" + Base64.getEncoder().encodeToString(iv)
            + "\",\"created\":" + h.created
            + ",\"envCount\":" + h.envCount
            + ",\"device\":\"" + jsonEsc(h.device) + "\"}";
        byte[] headBytes = head.getBytes(StandardCharsets.UTF_8);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,
            new SecretKeySpec(deriveKey(pass, salt, ITERATIONS), "AES"),
            new GCMParameterSpec(128, iv));
        c.updateAAD(headBytes);
        byte[] cipher = c.doFinal(plain);
        byte[] out = new byte[4 + 4 + headBytes.length + cipher.length];
        System.arraycopy(MAGIC, 0, out, 0, 4);
        out[4] = (byte) (headBytes.length >>> 24);
        out[5] = (byte) (headBytes.length >>> 16);
        out[6] = (byte) (headBytes.length >>> 8);
        out[7] = (byte) headBytes.length;
        System.arraycopy(headBytes, 0, out, 8, headBytes.length);
        System.arraycopy(cipher, 0, out, 8 + headBytes.length, cipher.length);
        return out;
    }

    /** 只读头部元数据（不解密），用于冲突提示。格式不对抛异常。 */
    public static Header readHeader(byte[] data) throws Exception {
        String head = headJson(data);
        Header h = new Header();
        h.created = jsonLong(head, "created");
        h.envCount = (int) jsonLong(head, "envCount");
        h.device = jsonStr(head, "device");
        return h;
    }

    public static Decrypted decrypt(byte[] data, char[] pass) throws Exception {
        String head = headJson(data);
        int headLen = headLen(data);
        byte[] salt = Base64.getDecoder().decode(jsonStr(head, "salt"));
        byte[] iv = Base64.getDecoder().decode(jsonStr(head, "iv"));
        int iter = (int) jsonLong(head, "iter");
        if (iter < 10000 || iter > 5000000) throw new Exception("备份头迭代次数异常");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,
            new SecretKeySpec(deriveKey(pass, salt, iter), "AES"),
            new GCMParameterSpec(128, iv));
        c.updateAAD(head.getBytes(StandardCharsets.UTF_8));
        Decrypted d = new Decrypted();
        try {
            d.plain = c.doFinal(data, 8 + headLen, data.length - 8 - headLen);
        } catch (Exception e) {
            throw new Exception("口令不对或备份已损坏");
        }
        d.header = readHeader(data);
        return d;
    }

    static int headLen(byte[] data) throws Exception {
        if (data == null || data.length < 9) throw new Exception("不是 Ova 备份文件");
        for (int i = 0; i < 4; i++)
            if (data[i] != MAGIC[i]) throw new Exception("不是 Ova 备份文件");
        int n = ((data[4] & 0xff) << 24) | ((data[5] & 0xff) << 16)
              | ((data[6] & 0xff) << 8) | (data[7] & 0xff);
        if (n <= 0 || n > 65536 || 8 + n >= data.length) throw new Exception("备份头损坏");
        return n;
    }
    static String headJson(byte[] data) throws Exception {
        return new String(data, 8, headLen(data), StandardCharsets.UTF_8);
    }
    static long jsonLong(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(json);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }
    static String jsonStr(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) return "";
        return m.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
    }
    static String jsonEsc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", " ").replace("\r", " ");
    }
}
