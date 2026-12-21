package com.xiaojia.profilebrowser;
import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

// IP 风险检测：记录每环境出口 IP 历史（分段），识别多环境共用同一 IP、
// 共用持续多久、IP 频繁变化。数据只存本机 files/iphistory.json。
public class IpRisk {
    public static class Seg {
        public String envId = "", ip = "", region = "";
        public long start = 0, lastSeen = 0;
        public int checks = 0;
        JSONObject toJson() {
            try { JSONObject o = new JSONObject();
                o.put("envId", envId); o.put("ip", ip); o.put("region", region);
                o.put("start", start); o.put("lastSeen", lastSeen); o.put("checks", checks);
                return o;
            } catch (Exception e) { return new JSONObject(); }
        }
        static Seg fromJson(JSONObject o) {
            Seg s = new Seg();
            s.envId = o.optString("envId"); s.ip = o.optString("ip");
            s.region = o.optString("region"); s.start = o.optLong("start");
            s.lastSeen = o.optLong("lastSeen"); s.checks = o.optInt("checks");
            return s;
        }
        public long durationMs(long now) {
            long end = Math.max(lastSeen, start);
            return Math.max(0, end - start);
        }
    }

    static File file(Context c) { return new File(c.getFilesDir(), "iphistory.json"); }

    public static synchronized List<Seg> load(Context c) {
        List<Seg> out = new ArrayList<>();
        try {
            File f = file(c); if (!f.exists()) return out;
            String t = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JSONArray a = new JSONArray(t);
            for (int i = 0; i < a.length(); i++) out.add(Seg.fromJson(a.getJSONObject(i)));
        } catch (Exception ignored) {}
        return out;
    }

    /** 记录一次检测：与上一段同 IP 则延长该段，换 IP 则新开一段。跨进程文件锁防写坏。 */
    public static synchronized Seg record(Context c, String envId, String ip, String region) {
        if (envId == null || ip == null || ip.trim().isEmpty()) return null;
        ip = ip.trim();
        long now = System.currentTimeMillis();
        try (RandomAccessFile raf = new RandomAccessFile(file(c), "rw");
             FileChannel ch = raf.getChannel();
             FileLock lock = ch.lock()) {
            List<Seg> segs = new ArrayList<>();
            if (raf.length() > 0) {
                byte[] buf = new byte[(int) raf.length()];
                raf.seek(0); raf.readFully(buf);
                JSONArray a = new JSONArray(new String(buf, StandardCharsets.UTF_8));
                for (int i = 0; i < a.length(); i++) segs.add(Seg.fromJson(a.getJSONObject(i)));
            }
            Seg cur = null;
            for (Seg s : segs) if (s.envId.equals(envId)) cur = s; // 最后一段
            Seg result;
            if (cur != null && cur.ip.equals(ip)) {
                cur.lastSeen = now; cur.checks++;
                if (region != null && !region.isEmpty()) cur.region = region;
                result = cur;
            } else {
                result = new Seg();
                result.envId = envId; result.ip = ip;
                result.region = region == null ? "" : region;
                result.start = now; result.lastSeen = now; result.checks = 1;
                segs.add(result);
            }
            // 每环境最多留最近 100 段
            Map<String, Integer> counts = new HashMap<>();
            for (Seg s : segs) counts.merge(s.envId, 1, Integer::sum);
            Iterator<Seg> it = segs.iterator();
            while (it.hasNext()) {
                Seg s = it.next();
                if (counts.getOrDefault(s.envId, 0) > 100) {
                    it.remove(); counts.merge(s.envId, -1, Integer::sum);
                }
            }
            JSONArray a = new JSONArray();
            for (Seg s : segs) a.put(s.toJson());
            byte[] bytes = a.toString().getBytes(StandardCharsets.UTF_8);
            raf.seek(0); raf.setLength(0); raf.write(bytes);
            return result;
        } catch (Exception e) { return null; }
    }

    public static Seg currentSeg(List<Seg> segs, String envId) {
        Seg cur = null;
        for (Seg s : segs) if (s.envId.equals(envId)) cur = s;
        return cur;
    }
    public static List<Seg> segsOf(List<Seg> segs, String envId) {
        List<Seg> out = new ArrayList<>();
        for (Seg s : segs) if (s.envId.equals(envId)) out.add(s);
        return out;
    }
    /** 当前出口 IP -> 环境列表（只算 lastIp 非空的）。 */
    public static Map<String, List<Store.Env>> byCurrentIp(List<Store.Env> envs) {
        Map<String, List<Store.Env>> m = new LinkedHashMap<>();
        for (Store.Env e : envs)
            if (e.lastIp != null && !e.lastIp.trim().isEmpty())
                m.computeIfAbsent(e.lastIp.trim(), k -> new ArrayList<>()).add(e);
        return m;
    }
    /** 同一账号识别：账号备注相同 + 平台（起始网址域名）相同。账号为空不算。 */
    public static String accountKey(Store.Env e) {
        if (e.account == null || e.account.trim().isEmpty()) return null;
        String host = "";
        try { host = new java.net.URI(e.url).getHost(); } catch (Exception ignored) {}
        if (host == null) host = "";
        return e.account.trim().toLowerCase(Locale.ROOT) + "@" + host.toLowerCase(Locale.ROOT);
    }
    /** 一组共用 IP 环境的共用起始时间 = 各自当前段 start 的最大值。 */
    public static long sharedSince(List<Seg> segs, List<Store.Env> group) {
        long since = 0;
        for (Store.Env e : group) {
            Seg s = currentSeg(segs, e.id);
            if (s != null) since = Math.max(since, s.start);
        }
        return since;
    }
    /** 最近 sinceMs 内该环境换了几次 IP（新段数-1 的近似：段起始落在窗口内）。 */
    public static int changesSince(List<Seg> segs, String envId, long sinceMs) {
        int n = 0;
        for (Seg s : segs) if (s.envId.equals(envId) && s.start >= sinceMs) n++;
        return Math.max(0, n - 1);
    }
    public static String fmtDuration(long ms) {
        if (ms < 60_000) return "不到 1 分钟";
        long min = ms / 60_000;
        if (min < 60) return min + " 分钟";
        long h = min / 60;
        if (h < 24) return h + " 小时" + (min % 60 > 0 ? " " + (min % 60) + " 分" : "");
        long d = h / 24;
        return d + " 天" + (h % 24 > 0 ? " " + (h % 24) + " 小时" : "");
    }
    public static String fmtTime(long ts) {
        if (ts <= 0) return "未知";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date(ts));
    }

    // ---- 出口 IP 查询：多服务轮换兜底（单个服务如 ipinfo 会 429 限流），无 API key ----
    public static class Result {
        public String ip, region, service;
        Result(String ip, String region, String service) {
            this.ip = ip; this.region = region; this.service = service;
        }
    }
    /** 经指定代理（null=直连）查出口 IP；全部失败抛异常带各服务原因。 */
    public static Result query(java.net.Proxy px) throws Exception {
        String[][] services = {
            {"ipapi.co", "https://ipapi.co/json/"},
            {"ip-api.com", "http://ip-api.com/json/?fields=status,query,country,regionName,city,isp"},
            {"ipinfo.io", "https://ipinfo.io/json"},
            {"api.ipify.org", "https://api.ipify.org?format=json"},
            {"ifconfig.me", "https://ifconfig.me/ip"},
        };
        StringBuilder errors = new StringBuilder();
        for (String[] svc : services) {
            try {
                String body = httpGet(svc[1], px);
                String[] r = parse(svc[0], body);
                if (r != null) return new Result(r[0], r[1], svc[0]);
                errors.append(svc[0]).append("：返回无 IP；");
            } catch (Exception e) {
                String m = e.getMessage();
                if (m == null) m = e.getClass().getSimpleName();
                if (m.length() > 60) m = m.substring(0, 60);
                errors.append(svc[0]).append("：").append(m).append("；");
            }
        }
        throw new Exception(errors.toString());
    }
    static String httpGet(String url, java.net.Proxy px) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
            (px == null ? new java.net.URL(url).openConnection()
                        : new java.net.URL(url).openConnection(px));
        c.setConnectTimeout(6000); c.setReadTimeout(6000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Orbis");
        c.setRequestProperty("Accept", "application/json,text/plain,*/*");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String body = "";
        if (in != null) {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder(); String line;
                while ((line = br.readLine()) != null) sb.append(line);
                body = sb.toString();
            }
        }
        if (code != 200) throw new IOException("HTTP " + code);
        return body;
    }
    static String[] parse(String svc, String body) {
        if (body == null) return null;
        body = body.trim();
        try {
            if ("ifconfig.me".equals(svc))
                return body.matches("[0-9a-fA-F:.]+") ? new String[]{body, ""} : null;
            JSONObject j = new JSONObject(body);
            String ip = j.optString("ip", j.optString("query", ""));
            if (ip.isEmpty()) return null;
            String region = "";
            if ("ipapi.co".equals(svc))
                region = join(j.optString("country_name"), j.optString("region"), j.optString("city"));
            else if ("ip-api.com".equals(svc)) {
                if (!"success".equals(j.optString("status"))) return null;
                region = join(j.optString("country"), j.optString("regionName"), j.optString("city"));
            } else if ("ipinfo.io".equals(svc))
                region = join(j.optString("country"), j.optString("region"), j.optString("city"));
            return new String[]{ip, region};
        } catch (Exception e) { return null; }
    }
    static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts)
            if (p != null && !p.trim().isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(p.trim());
            }
        return sb.toString();
    }
}
