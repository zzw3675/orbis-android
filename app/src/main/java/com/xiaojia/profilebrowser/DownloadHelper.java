package com.xiaojia.profilebrowser;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.widget.Toast;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

// 网页下载（文件 + 图片）：旧版没实现 setDownloadListener、也没长按保存，
// WebView 点下载链接/长按图片默认毫无反应，表现为「下载不了」。
// 这里自实现下载而不是用系统 DownloadManager：DownloadManager 不走本环境
// 代理、也不带本环境 Cookie，下载流量会暴露真实 IP、登录后文件还会 403。
// 自实现走 envProxy()（sing-box 本地转发/手填代理），出口与网页一致。
public class DownloadHelper {
    static final String CHANNEL = "ova_downloads";
    static final AtomicInteger SEQ = new AtomicInteger(4200);

    public interface Done { void onDone(boolean ok, String name, Uri uri, String mime, String err); }

    /** http/https 下载。toGallery=true 存相册 Pictures/Ova，否则存 Download/Ova
        （mime 是图片时自动进相册）。cookie/referer/ua 由调用方从 WebView 取。
        suppressFail=true 时失败不弹 toast/通知（调用方还要走页面内兜底，
        最终失败由调用方统一提示，避免先报失败后又成功）。 */
    public static void downloadHttp(Context ctx, String url, String ua, String disposition,
            String mime, String referer, String cookie, Proxy proxy, boolean toGallery,
            Done done) {
        downloadHttp(ctx, url, ua, disposition, mime, referer, cookie, proxy, toGallery,
            false, done);
    }
    public static void downloadHttp(Context ctx, String url, String ua, String disposition,
            String mime, String referer, String cookie, Proxy proxy, boolean toGallery,
            boolean suppressFail, Done done) {
        Context app = ctx.getApplicationContext();
        int id = SEQ.incrementAndGet();
        String guess = guessName(url, disposition, mime);
        notifyProgress(app, id, guess, -1);
        toast(app, "开始下载：" + guess);
        new Thread(() -> {
            // 带 Cookie/Referer 先试；签名 URL 有时带 Cookie 反而 403、
            // 防盗链有时认 Referer 不对，401/403 时依次降级重试：
            // 去 Cookie → 去 Cookie+Referer。仍走环境代理，不漏真实 IP。
            String[][] variants = {
                {cookie, referer}, {null, referer}, {null, null}};
            Exception last = null;
            for (int v = 0; v < variants.length; v++) {
                if (v > 0 && (variants[v][0] == null && cookie == null)
                        && (variants[v][1] == null && referer == null)) continue;
                try {
                    Saved sv = fetchHttp(app, url, ua, disposition, mime,
                        variants[v][1], variants[v][0], proxy, toGallery, id);
                    notifyDone(app, id, sv.name, sv.uri, sv.mime);
                    if (done != null) done.onDone(true, sv.name, sv.uri, sv.mime, null);
                    return;
                } catch (Exception e) {
                    last = e;
                    String m = e.getMessage() == null ? "" : e.getMessage();
                    boolean auth = m.contains("HTTP 401") || m.contains("HTTP 403")
                        || m.contains("不是图片");
                    if (!auth) break; // 网络/空文件等错误换头也没用，直接报
                }
            }
            CrashLog.record(app, "下载失败 " + guess, last);
            String err = last == null ? "未知错误"
                : (last.getMessage() == null ? last.toString() : last.getMessage());
            if (!suppressFail) {
                notifyFail(app, id, guess, err);
                toast(app, "下载失败：" + err);
            } else {
                // 兜底还要继续，先撤掉进度通知，免得一直转圈
                try { NotificationManager nm = nm(app); if (nm != null) nm.cancel(id); }
                catch (Exception ignored) {}
            }
            if (done != null) done.onDone(false, guess, null, mime, err);
        }).start();
    }
    static Saved fetchHttp(Context app, String url, String ua, String disposition,
            String mime, String referer, String cookie, Proxy proxy,
            boolean toGallery, int id) throws IOException {
        HttpURLConnection conn = null;
        try {
            String cur = url;
            for (int hop = 0; hop <= 8; hop++) {
                URL u = new URL(cur);
                conn = (HttpURLConnection) (proxy == null
                    ? u.openConnection() : u.openConnection(proxy));
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                if (ua != null && !ua.isEmpty()) conn.setRequestProperty("User-Agent", ua);
                if (referer != null && !referer.isEmpty())
                    conn.setRequestProperty("Referer", referer);
                if (cookie != null && !cookie.isEmpty())
                    conn.setRequestProperty("Cookie", cookie);
                conn.setRequestProperty("Accept",
                    toGallery ? "image/avif,image/webp,image/png,image/jpeg,*/*"
                              : "*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect(); conn = null;
                    if (loc == null || loc.isEmpty()) throw new IOException("重定向无地址");
                    cur = new URL(u, loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300)
                    throw new IOException("服务器返回 HTTP " + code
                        + (code == 401 || code == 403 ? "（可能要登录或链接已过期）" : ""));
                String realMime = cleanMime(conn.getContentType());
                if (realMime == null) realMime = cleanMime(mime);
                // 签名过期/要登录时常返回 200 的网页，存下来是假图片，判失败走兜底
                if (toGallery && realMime != null && !realMime.startsWith("image/")
                        && !"application/octet-stream".equals(realMime))
                    throw new IOException("服务器返回的是网页不是图片（链接可能已过期或要登录）");
                String name = guessName(cur, conn.getHeaderField("Content-Disposition"), realMime);
                long total = conn.getContentLengthLong();
                try (InputStream in = conn.getInputStream()) {
                    return saveStream(app, in, name, realMime,
                        toGallery || isImage(realMime, name), id, total);
                }
            }
            throw new IOException("重定向次数太多");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** data: URL（网页内嵌图片/文件）直接解码保存。 */
    public static void saveDataUrl(Context ctx, String dataUrl, String disposition,
            String mime, boolean toGallery, Done done) {
        Context app = ctx.getApplicationContext();
        int id = SEQ.incrementAndGet();
        new Thread(() -> {
            try {
                int comma = dataUrl.indexOf(',');
                if (comma < 0) throw new IOException("data 链接格式不对");
                String meta = dataUrl.substring(5, comma).toLowerCase(Locale.ROOT);
                String realMime = cleanMime(meta.split(";")[0]);
                if (realMime == null) realMime = cleanMime(mime);
                String payload = dataUrl.substring(comma + 1);
                byte[] bytes = meta.contains("base64")
                    ? Base64.decode(payload, Base64.DEFAULT)
                    : URLDecoder.decode(payload, "UTF-8").getBytes(StandardCharsets.UTF_8);
                String name = guessName(null, disposition, realMime);
                Saved s = saveStream(app, new ByteArrayInputStream(bytes), name, realMime,
                    toGallery || isImage(realMime, name), id, bytes.length);
                notifyDone(app, id, s.name, s.uri, s.mime);
                toast(app, "已保存：" + s.name);
                if (done != null) done.onDone(true, s.name, s.uri, s.mime, null);
            } catch (Exception e) {
                String err = e.getMessage() == null ? e.toString() : e.getMessage();
                notifyFail(app, id, "文件", err);
                toast(app, "保存失败：" + err);
                if (done != null) done.onDone(false, null, null, mime, err);
            }
        }).start();
    }

    /** blob: 下载的分块落盘：JS 把 blob 分块 base64 送过来，先写临时文件，
        完成后再搬进相册/下载目录。 */
    public static class BlobSaver {
        final Context app; final int id; final File tmp;
        String name, mime; OutputStream out; long written;
        public BlobSaver(Context ctx, String name, String mime) throws IOException {
            app = ctx.getApplicationContext();
            id = SEQ.incrementAndGet();
            this.mime = cleanMime(mime);
            this.name = guessName(null, null, this.mime);
            if (name != null && !name.trim().isEmpty()) this.name = sanitize(name.trim());
            // canvas 导出是 png、原名可能是 .jpg：扩展名跟真实 mime 对齐
            if (this.mime != null && this.mime.startsWith("image/")) {
                String ext = MimeTypeMap.getSingleton()
                    .getExtensionFromMimeType(this.mime);
                if ("jpeg".equals(ext)) ext = "jpg";
                int dot = this.name.lastIndexOf('.');
                if (ext != null && dot > 0
                        && !this.name.substring(dot + 1).equalsIgnoreCase(ext)
                        && !("jpg".equalsIgnoreCase(ext)
                            && "jpeg".equalsIgnoreCase(this.name.substring(dot + 1))))
                    this.name = this.name.substring(0, dot) + "." + ext;
                else if (ext != null && dot < 0) this.name = this.name + "." + ext;
            }
            tmp = File.createTempFile("ova_blob_", ".part", app.getCacheDir());
            out = new BufferedOutputStream(new FileOutputStream(tmp));
            notifyProgress(app, id, this.name, -1);
        }
        public synchronized void chunk(String b64) throws IOException {
            byte[] b = Base64.decode(b64, Base64.DEFAULT);
            out.write(b); written += b.length;
        }
        public synchronized void finish(boolean toGallery, Done done) {
            new Thread(() -> {
                try {
                    out.close(); out = null;
                    if (written <= 0) throw new IOException("页面给的是空文件");
                    try (InputStream in = new BufferedInputStream(new FileInputStream(tmp))) {
                        Saved s = saveStream(app, in, name, mime,
                            toGallery || isImage(mime, name), id, written);
                        notifyDone(app, id, s.name, s.uri, s.mime);
                        toast(app, "已保存：" + s.name);
                        if (done != null) done.onDone(true, s.name, s.uri, s.mime, null);
                    }
                } catch (Exception e) {
                    String err = e.getMessage() == null ? e.toString() : e.getMessage();
                    notifyFail(app, id, name, err);
                    toast(app, "保存失败：" + err);
                    if (done != null) done.onDone(false, name, null, mime, err);
                } finally { tmp.delete(); }
            }).start();
        }
        public synchronized void abort(String err) { abort(err, false); }
        public synchronized void abort(String err, boolean quiet) {
            try { if (out != null) out.close(); } catch (Exception ignored) {}
            tmp.delete();
            if (quiet) {
                try { NotificationManager nm = nm(app); if (nm != null) nm.cancel(id); }
                catch (Exception ignored) {}
                return;
            }
            notifyFail(app, id, name, err);
            toast(app, "保存失败：" + err);
        }
    }

    static class Saved { String name, mime; Uri uri; }

    /** 写到 MediaStore（API29+ 免存储权限）：图片进 Pictures/Ova（相册可见），
        其他进 Download/Ova。API26-28 写公共目录并通知媒体扫描（需存储权限，
        调用方已申请）。 */
    static Saved saveStream(Context app, InputStream in, String name, String mime,
            boolean gallery, int notifId, long total) throws IOException {
        name = ensureExt(sanitize(name), mime);
        if (mime == null) mime = mimeOf(name);
        Saved s = new Saved(); s.name = name; s.mime = mime;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            if (mime != null) cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                (gallery ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS) + "/Ova");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = gallery
                ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri uri = app.getContentResolver().insert(collection, cv);
            if (uri == null) throw new IOException("建不了保存位置（存储空间？）");
            try {
                try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IOException("打不开保存位置");
                    if (copyWithProgress(app, in, out, notifId, name, total) <= 0)
                        throw new IOException("下载到空文件（链接可能已过期）");
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                app.getContentResolver().update(uri, done, null, null);
                s.uri = uri;
                // MediaStore 可能因重名改名，读回真实显示名
                try (android.database.Cursor c = app.getContentResolver().query(uri,
                        new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) s.name = c.getString(0);
                } catch (Exception ignored) {}
                return s;
            } catch (IOException | RuntimeException e) {
                try { app.getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
                throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                gallery ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS), "Ova");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("建不了保存目录");
            File f = dedupe(new File(dir, name));
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f))) {
                if (copyWithProgress(app, in, out, notifId, name, total) <= 0)
                    throw new IOException("下载到空文件（链接可能已过期）");
            } catch (IOException e) { f.delete(); throw e; }
            s.name = f.getName(); s.uri = Uri.fromFile(f);
            MediaScannerConnection.scanFile(app, new String[]{f.getAbsolutePath()},
                mime == null ? null : new String[]{mime}, null);
            return s;
        }
    }

    static long copyWithProgress(Context app, InputStream in, OutputStream out,
            int notifId, String name, long total) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long doneBytes = 0; int lastPct = -1; long lastAt = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            doneBytes += n;
            if (total > 0) {
                int pct = (int) (doneBytes * 100 / total);
                long now = System.currentTimeMillis();
                if (pct != lastPct && now - lastAt > 500) {
                    lastPct = pct; lastAt = now;
                    notifyProgress(app, notifId, name, pct);
                }
            }
        }
        out.flush();
        return doneBytes;
    }

    // ---------- 文件名 / MIME ----------
    static String guessName(String url, String disposition, String mime) {
        String name = null;
        try { name = URLUtil.guessFileName(url, disposition, mime); }
        catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty() || "downloadfile.bin".equals(name))
            name = "ova_" + System.currentTimeMillis();
        return ensureExt(sanitize(name), mime);
    }
    static String sanitize(String name) {
        name = name.replaceAll("[\\\\/:*?\"<>|\\u0000-\\u001f]", "_").trim();
        while (name.startsWith(".")) name = name.substring(1);
        if (name.isEmpty()) name = "ova_" + System.currentTimeMillis();
        if (name.length() > 120) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            name = name.substring(0, Math.min(110, name.length())) + ext;
        }
        return name;
    }
    static String ensureExt(String name, String mime) {
        if (mime == null) return name;
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1) : null;
        if (ext != null && ext.length() <= 8) return name;
        String e = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
        if (e == null) {
            if ("image/jpeg".equals(mime)) e = "jpg";
            else if ("image/png".equals(mime)) e = "png";
            else if ("image/webp".equals(mime)) e = "webp";
            else if ("image/gif".equals(mime)) e = "gif";
        }
        return e == null ? name : name + "." + e;
    }
    static String cleanMime(String mime) {
        if (mime == null) return null;
        mime = mime.split(";")[0].trim().toLowerCase(Locale.ROOT);
        return mime.contains("/") ? mime : null;
    }
    static String mimeOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return null;
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(
            name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
    static boolean isImage(String mime, String name) {
        if (mime != null && mime.startsWith("image/")) return true;
        String m = name == null ? null : mimeOf(name);
        return m != null && m.startsWith("image/");
    }
    static File dedupe(File f) {
        if (!f.exists()) return f;
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File c = new File(f.getParentFile(), base + " (" + i + ")" + ext);
            if (!c.exists()) return c;
        }
        return f;
    }

    // ---------- 通知 ----------
    static NotificationManager nm(Context app) {
        NotificationManager nm = (NotificationManager)
            app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26
                && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                "Ova 下载", NotificationManager.IMPORTANCE_LOW));
        }
        return nm;
    }
    static void notifyProgress(Context app, int id, String name, int pct) {
        try {
            NotificationManager nm = nm(app); if (nm == null) return;
            Notification.Builder b = new Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("正在下载")
                .setContentText(name + (pct >= 0 ? " · " + pct + "%" : ""))
                .setOngoing(true).setOnlyAlertOnce(true);
            if (pct >= 0) b.setProgress(100, pct, false);
            else b.setProgress(0, 0, true);
            nm.notify(id, b.build());
        } catch (Exception ignored) { /* 没通知权限时静默，toast 兜底 */ }
    }
    static void notifyDone(Context app, int id, String name, Uri uri, String mime) {
        try {
            NotificationManager nm = nm(app); if (nm == null) return;
            Notification.Builder b = new Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("下载完成，点开查看")
                .setContentText(name)
                .setAutoCancel(true);
            if (uri != null) {
                Intent view = new Intent(Intent.ACTION_VIEW);
                view.setDataAndType(uri, mime == null ? "*/*" : mime);
                view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
                b.setContentIntent(PendingIntent.getActivity(app, id, view,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            }
            nm.notify(id, b.build());
        } catch (Exception ignored) {}
        toast(app, "下载完成：" + name);
    }
    static void notifyFail(Context app, int id, String name, String err) {
        try {
            NotificationManager nm = nm(app); if (nm == null) return;
            nm.notify(id, new Notification.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("下载失败")
                .setContentText(name + "：" + err)
                .setAutoCancel(true).build());
        } catch (Exception ignored) {}
    }
    static void toast(Context app, String msg) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
            Toast.makeText(app, msg, Toast.LENGTH_LONG).show());
    }
}
