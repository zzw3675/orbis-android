package com.xiaojia.profilebrowser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** 登录态打包/恢复（纯 Java，可桌面实测）。
 *  包内：meta.json + files/envs.json + files/nodes.json
 *        + webview/<envId>/...（该环境 app_webview_env_<id> 的关键文件）
 *  跳过缓存类目录（体积大、与登录无关）；保留 Cookies / Local Storage /
 *  IndexedDB / Session Storage 等登录态载体，含 -wal/-journal。 */
public class BackupPack {
    static final Set<String> SKIP_DIRS = new HashSet<>(Arrays.asList(
        "Cache", "Code Cache", "GPUCache", "ShaderCache", "GrShaderCache",
        "DawnCache", "DawnGraphiteCache", "DawnWebGPUCache", "blob_storage",
        "CacheStorage", "ScriptCache", "Crashpad", "BrowserMetrics",
        "Safe Browsing", "CertificateRevocation", "OriginTrials",
        "ZxcvbnData", "hyphen-data", "MEIPreload", "Crowd Deny",
        "Subresource Filter", "FileTypePolicies", "PKIMetadata",
        "OptimizationHints", "TrustTokenKeyCommitments",
        "segmentation_platform", "component_crx_cache", "extensions_crx_cache",
        "shared_proto_db", "GraphiteDawnCache", "VideoDecodeStats"));
    static final long MAX_FILE = 64L * 1024 * 1024;
    static final long MAX_TOTAL = 220L * 1024 * 1024;

    public static class PackResult {
        public byte[] zip; public int envCount; public int fileCount; public long rawBytes;
    }

    /** dataDir = 应用数据目录（getDataDir），filesDir = getFilesDir。 */
    public static PackResult pack(File dataDir, File filesDir, List<String> envIds,
                                  String metaJson) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PackResult r = new PackResult();
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            z.setLevel(6);
            addBytes(z, "meta.json", metaJson.getBytes(StandardCharsets.UTF_8));
            addFileIf(z, new File(filesDir, "envs.json"), "files/envs.json", r);
            addFileIf(z, new File(filesDir, "nodes.json"), "files/nodes.json", r);
            for (String id : envIds) {
                if (id == null || id.isEmpty() || id.contains("/") || id.contains("..")) continue;
                File dir = new File(dataDir, "app_webview_env_" + id);
                if (!dir.isDirectory()) continue;
                r.envCount++;
                walk(z, dir, dir, "webview/" + id, r);
            }
        }
        if (r.rawBytes > MAX_TOTAL)
            throw new Exception("登录数据太大（" + (r.rawBytes / 1048576) + "MB），先清各环境缓存再备份");
        r.zip = bos.toByteArray();
        return r;
    }

    static void walk(ZipOutputStream z, File root, File cur, String prefix,
                     PackResult r) throws Exception {
        File[] kids = cur.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) {
                if (SKIP_DIRS.contains(f.getName())) continue;
                walk(z, root, f, prefix, r);
            } else if (f.isFile() && f.length() <= MAX_FILE) {
                String rel = root.toPath().relativize(f.toPath()).toString()
                    .replace(File.separatorChar, '/');
                addFileIf(z, f, prefix + "/" + rel, r);
            }
        }
    }
    static void addFileIf(ZipOutputStream z, File f, String name, PackResult r) throws Exception {
        if (!f.isFile()) return;
        z.putNextEntry(new ZipEntry(name));
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) { z.write(buf, 0, n); r.rawBytes += n; }
        } catch (IOException e) {
            // 个别文件被环境进程占用读不了：跳过不中断整包
        }
        z.closeEntry();
        r.fileCount++;
    }
    static void addBytes(ZipOutputStream z, String name, byte[] b) throws Exception {
        z.putNextEntry(new ZipEntry(name)); z.write(b); z.closeEntry();
    }

    public static class RestoreResult {
        public int envCount; public int fileCount; public String metaJson = "";
    }

    /** 恢复：先解到临时目录校验，再替换。旧数据目录改名保留，成功后删除，
     *  失败尽量回滚。调用前须确保环境进程已关（否则文件被占/写回覆盖）。 */
    public static RestoreResult restore(byte[] zipBytes, File dataDir, File filesDir)
            throws Exception {
        File tmp = new File(dataDir, "ova-restore-tmp");
        deleteTree(tmp); tmp.mkdirs();
        RestoreResult r = new RestoreResult();
        List<String> envIds = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e; byte[] buf = new byte[65536];
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.contains("..") || name.startsWith("/"))
                    throw new Exception("备份包路径异常");
                if (e.isDirectory()) continue;
                File out = new File(tmp, name);
                if (!out.getCanonicalPath().startsWith(tmp.getCanonicalPath() + File.separator))
                    throw new Exception("备份包路径异常");
                out.getParentFile().mkdirs();
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
                    int n; long total = 0;
                    while ((n = z.read(buf)) > 0) {
                        os.write(buf, 0, n); total += n;
                        if (total > MAX_TOTAL) throw new Exception("备份包太大");
                    }
                }
                r.fileCount++;
                if (name.equals("meta.json"))
                    r.metaJson = new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8);
                if (name.startsWith("webview/")) {
                    String id = name.split("/")[1];
                    if (!envIds.contains(id)) envIds.add(id);
                }
            }
        }
        if (r.metaJson.isEmpty()) { deleteTree(tmp); throw new Exception("备份包缺 meta，不是 Ova 备份"); }

        // 替换 envs/nodes
        copyIf(new File(tmp, "files/envs.json"), new File(filesDir, "envs.json"));
        copyIf(new File(tmp, "files/nodes.json"), new File(filesDir, "nodes.json"));
        // 替换每环境 WebView 数据目录（旧的先改名，全部成功再删）
        List<File[]> swaps = new ArrayList<>(); // [旧目录改名处, 目标目录]
        try {
            for (String id : envIds) {
                File src = new File(tmp, "webview/" + id);
                File dst = new File(dataDir, "app_webview_env_" + id);
                File bak = new File(dataDir, "app_webview_env_" + id + ".pre-restore");
                deleteTree(bak);
                if (dst.exists() && !dst.renameTo(bak))
                    throw new Exception("旧登录数据移不开（环境还开着？先关掉所有环境）");
                if (!src.renameTo(dst)) { // 跨文件系统兜底
                    copyTree(src, dst); deleteTree(src);
                }
                swaps.add(new File[]{bak, dst});
                r.envCount++;
            }
        } catch (Exception ex) {
            for (File[] s : swaps) { deleteTree(s[1]); if (s[0].exists()) s[0].renameTo(s[1]); }
            deleteTree(tmp);
            throw ex;
        }
        for (File[] s : swaps) deleteTree(s[0]);
        deleteTree(tmp);
        return r;
    }

    static void copyIf(File src, File dst) throws Exception {
        if (!src.isFile()) return;
        File tmp = new File(dst.getParentFile(), dst.getName() + ".restore-tmp");
        Files.copy(src.toPath(), tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
        if (!tmp.renameTo(dst))
            Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
    static void copyTree(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] k = src.listFiles();
            if (k != null) for (File f : k) copyTree(f, new File(dst, f.getName()));
        } else {
            dst.getParentFile().mkdirs();
            Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
    public static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] k = f.listFiles();
            if (k != null) for (File c : k) deleteTree(c);
        }
        f.delete();
    }
}
