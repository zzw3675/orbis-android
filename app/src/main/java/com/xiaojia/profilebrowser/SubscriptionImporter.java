package com.xiaojia.profilebrowser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 订阅导入：拉取一次、解析节点链接、导入节点库。
// 订阅地址只在本次拉取时使用，不保存、不写日志（地址可能带 token）。
public class SubscriptionImporter {
    private static final Pattern LINK = Pattern.compile(
        "(vless|vmess|trojan|hysteria2|hy2|ss)://[^\\s\"'<>]+",
        Pattern.CASE_INSENSITIVE);
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /** 从订阅内容里抽节点链接：明文逐行，或整段 base64（标准/URL-safe、有无换行和填充都行）。 */
    public static List<String> extractLinks(String content) {
        List<String> out = new ArrayList<>();
        if (content == null) return out;
        Matcher m = LINK.matcher(content);
        while (m.find()) out.add(m.group().trim());
        if (!out.isEmpty()) return out;
        String decoded = tryBase64Decode(content);
        if (decoded != null && !decoded.equals(content)) {
            Matcher m2 = LINK.matcher(decoded);
            while (m2.find()) out.add(m2.group().trim());
        }
        return out;
    }

    static String tryBase64Decode(String content) {
        String s = content.replaceAll("\\s+", "");
        if (s.length() < 16) return null;
        // 只接受 base64 字符集，避免把普通文本误解码
        if (!s.matches("[A-Za-z0-9+/=_-]+")) return null;
        s = s.replace('-', '+').replace('_', '/');
        int rem = s.length() % 4;
        if (rem == 1) return null;
        if (rem > 0) s += "====".substring(rem);
        try {
            byte[] bytes = Base64.getDecoder().decode(s);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** 拉取订阅内容。失败抛带中文说明的异常；异常信息不包含订阅地址。 */
    public static String fetch(String urlText) throws Exception {
        String trimmed = urlText == null ? "" : urlText.trim();
        URL url;
        try {
            url = new URL(trimmed);
        } catch (Exception e) {
            throw new Exception("订阅地址格式不对，请检查后重试");
        }
        String proto = url.getProtocol();
        if (!proto.equals("https") && !proto.equals("http")) {
            throw new Exception("订阅地址只支持 http/https 开头");
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(true);
            // 常见订阅服务端按 UA 返回 base64 节点列表
            conn.setRequestProperty("User-Agent", "v2rayNG/1.8.5");
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new Exception("订阅拉取失败：服务器返回 HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                    if (buf.size() > MAX_BYTES) {
                        throw new Exception("订阅内容太大（超过 2MB），已停止导入");
                    }
                }
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (java.net.SocketTimeoutException e) {
            throw new Exception("订阅拉取超时：网络不通或服务器没响应，换个网络再试");
        } catch (java.net.UnknownHostException e) {
            throw new Exception("订阅拉取失败：域名解析不了，检查地址或网络");
        } catch (javax.net.ssl.SSLException e) {
            throw new Exception("订阅拉取失败：HTTPS 证书/连接异常");
        } catch (Exception e) {
            if (e.getMessage() != null && e.getMessage().startsWith("订阅")) throw e;
            throw new Exception("订阅拉取失败：" + e.getClass().getSimpleName());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
