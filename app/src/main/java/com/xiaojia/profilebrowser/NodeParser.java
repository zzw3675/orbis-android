package com.xiaojia.profilebrowser;
import android.net.Uri;
import android.util.Base64;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

// 把节点链接解析成 sing-box outbound JSON。支持 vless/trojan/hysteria2/ss。
public class NodeParser {
    public static JSONObject parse(String link) throws Exception {
        link = link.trim();
        Uri u = Uri.parse(link);
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        JSONObject o = new JSONObject();
        o.put("tag", "out");
        if (scheme.equals("ss")) return parseSs(link, o);
        String host = u.getHost(); int port = u.getPort();
        if (host == null || port < 0) throw new Exception("节点链接缺少服务器或端口");
        o.put("server", host); o.put("server_port", port);
        String user = u.getUserInfo() == null ? "" : Uri.decode(u.getUserInfo());
        Map<String,String> q = new HashMap<>();
        for (String k : u.getQueryParameterNames()) q.put(k, u.getQueryParameter(k));
        if (scheme.equals("vless")) {
            o.put("type","vless"); o.put("uuid", user);
            if (q.containsKey("flow")) o.put("flow", q.get("flow"));
            o.put("tls", tls(q, host));
            JSONObject tr = transport(q); if (tr != null) o.put("transport", tr);
        } else if (scheme.equals("trojan")) {
            o.put("type","trojan"); o.put("password", user);
            o.put("tls", tls(q, host));
            JSONObject tr = transport(q); if (tr != null) o.put("transport", tr);
        } else if (scheme.equals("hysteria2") || scheme.equals("hy2")) {
            o.put("type","hysteria2"); o.put("password", user);
            JSONObject t = new JSONObject(); t.put("enabled", true);
            t.put("server_name", q.getOrDefault("sni", host));
            if ("1".equals(q.get("insecure"))) t.put("insecure", true);
            o.put("tls", t);
            if (q.containsKey("obfs")) {
                JSONObject ob = new JSONObject(); ob.put("type", q.get("obfs"));
                ob.put("password", q.getOrDefault("obfs-password","")); o.put("obfs", ob);
            }
        } else throw new Exception("暂不支持的节点类型: " + scheme);
        return o;
    }
    static JSONObject tls(Map<String,String> q, String host) throws Exception {
        JSONObject t = new JSONObject();
        String sec = q.getOrDefault("security","");
        boolean on = sec.equals("tls") || sec.equals("reality");
        t.put("enabled", on);
        if (!on) return t;
        t.put("server_name", q.getOrDefault("sni", host));
        if ("1".equals(q.get("allowInsecure")) || "1".equals(q.get("insecure"))) t.put("insecure", true);
        if (q.containsKey("alpn")) {
            JSONArray a = new JSONArray();
            for (String s : q.get("alpn").split(",")) a.put(s);
            t.put("alpn", a);
        }
        if (q.containsKey("fp")) {
            JSONObject ut = new JSONObject(); ut.put("enabled", true); ut.put("fingerprint", q.get("fp"));
            t.put("utls", ut);
        }
        if (sec.equals("reality")) {
            JSONObject r = new JSONObject(); r.put("enabled", true);
            r.put("public_key", q.getOrDefault("pbk","")); r.put("short_id", q.getOrDefault("sid",""));
            t.put("reality", r);
        }
        return t;
    }
    static JSONObject transport(Map<String,String> q) throws Exception {
        String type = q.getOrDefault("type","tcp");
        if (type.equals("tcp") || type.isEmpty()) return null;
        JSONObject tr = new JSONObject(); tr.put("type", type);
        if (type.equals("ws")) {
            tr.put("path", q.getOrDefault("path","/"));
            if (q.containsKey("host")) {
                JSONObject h = new JSONObject(); h.put("Host", q.get("host")); tr.put("headers", h);
            }
        } else if (type.equals("grpc")) {
            tr.put("service_name", q.getOrDefault("serviceName",""));
        } else if (type.equals("http")) {
            tr.put("path", q.getOrDefault("path","/"));
            if (q.containsKey("host")) {
                JSONArray a = new JSONArray(); a.put(q.get("host")); tr.put("host", a);
            }
        }
        return tr;
    }
    static JSONObject parseSs(String link, JSONObject o) throws Exception {
        String body = link.substring(5);
        int hash = body.indexOf('#'); if (hash >= 0) body = body.substring(0, hash);
        String method, password, host; int port;
        int at = body.lastIndexOf('@');
        if (at >= 0) {
            String userinfo = body.substring(0, at);
            String hp = body.substring(at + 1);
            int qm = hp.indexOf('?'); if (qm >= 0) hp = hp.substring(0, qm);
            String dec;
            try { dec = new String(Base64.decode(userinfo, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8); }
            catch (Exception e) { dec = Uri.decode(userinfo); }
            int c = dec.indexOf(':'); method = dec.substring(0, c); password = dec.substring(c + 1);
            int pc = hp.lastIndexOf(':'); host = hp.substring(0, pc); port = Integer.parseInt(hp.substring(pc + 1));
        } else {
            String dec = new String(Base64.decode(body, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8);
            int at2 = dec.lastIndexOf('@');
            String mp = dec.substring(0, at2), hp = dec.substring(at2 + 1);
            int c = mp.indexOf(':'); method = mp.substring(0, c); password = mp.substring(c + 1);
            int pc = hp.lastIndexOf(':'); host = hp.substring(0, pc); port = Integer.parseInt(hp.substring(pc + 1));
        }
        o.put("type","shadowsocks"); o.put("server",host); o.put("server_port",port);
        o.put("method",method); o.put("password",password);
        return o;
    }
    public static String config(String nodeLink, int localPort) throws Exception {
        JSONObject root = new JSONObject();
        JSONObject log = new JSONObject(); log.put("level","warn"); root.put("log", log);
        JSONArray ins = new JSONArray();
        JSONObject in = new JSONObject(); in.put("type","mixed"); in.put("tag","in");
        in.put("listen","127.0.0.1"); in.put("listen_port", localPort); ins.put(in);
        root.put("inbounds", ins);
        JSONArray outs = new JSONArray(); outs.put(parse(nodeLink));
        JSONObject direct = new JSONObject(); direct.put("type","direct"); direct.put("tag","direct"); outs.put(direct);
        root.put("outbounds", outs);
        JSONObject route = new JSONObject(); route.put("final","out"); root.put("route", route);
        return root.toString();
    }
}
