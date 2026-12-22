package com.xiaojia.profilebrowser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** 甲骨文同步服务客户端：只传密文 blob，token 鉴权。
 *  接口：GET /v1/meta、PUT /v1/backup、GET /v1/backup[?ts=] */
public class SyncClient {
    public static class Meta {
        public boolean exists; public long created; public long size;
        public int envCount; public String device = "";
    }
    static String base(String server) {
        String s = server == null ? "" : server.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
    static HttpURLConnection conn(String server, String path, String token, String method)
            throws Exception {
        URL u = new URL(base(server) + path);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000); c.setReadTimeout(120000);
        c.setRequestProperty("Authorization", "Bearer " + token.trim());
        c.setRequestProperty("User-Agent", "Ova-Sync/1");
        return c;
    }
    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
    static void check(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        if (code >= 200 && code < 300) return;
        String msg = "";
        try { msg = new String(readAll(c.getErrorStream()), StandardCharsets.UTF_8); }
        catch (Exception ignored) {}
        if (code == 401) throw new Exception("token 不对，服务器拒绝");
        if (code == 404) throw new Exception("服务器上还没有备份");
        throw new Exception("服务器返回 " + code + (msg.isEmpty() ? "" : "：" + msg.trim()));
    }
    public static Meta meta(String server, String token) throws Exception {
        HttpURLConnection c = conn(server, "/v1/meta", token, "GET");
        if (c.getResponseCode() == 404) { Meta m = new Meta(); m.exists = false; return m; }
        check(c);
        String json = new String(readAll(c.getInputStream()), StandardCharsets.UTF_8);
        Meta m = new Meta(); m.exists = true;
        m.created = BackupCrypto.jsonLong(json, "created");
        m.size = BackupCrypto.jsonLong(json, "size");
        m.envCount = (int) BackupCrypto.jsonLong(json, "envCount");
        m.device = BackupCrypto.jsonStr(json, "device");
        return m;
    }
    public static void upload(String server, String token, byte[] blob,
                              BackupCrypto.Header h) throws Exception {
        HttpURLConnection c = conn(server, "/v1/backup", token, "PUT");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setRequestProperty("X-Ova-Created", String.valueOf(h.created));
        c.setRequestProperty("X-Ova-Env-Count", String.valueOf(h.envCount));
        c.setRequestProperty("X-Ova-Device",
            URLEncoder.encode(h.device, "UTF-8"));
        c.setFixedLengthStreamingMode(blob.length);
        try (OutputStream os = c.getOutputStream()) { os.write(blob); }
        check(c);
        readAll(c.getInputStream());
    }
    public static byte[] download(String server, String token) throws Exception {
        HttpURLConnection c = conn(server, "/v1/backup", token, "GET");
        check(c);
        return readAll(c.getInputStream());
    }
}
