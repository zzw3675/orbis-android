package com.xiaojia.profilebrowser;
import android.content.Context;
import android.os.Build;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/** 本地崩溃日志：未捕获异常落盘后再交给系统默认处理（不吞崩溃）。
    每进程一个文件避免多环境进程并发写坏；内容脱敏，不含节点/订阅/token/密码。
    用户在管理台「说明」里可查看/复制/清除。 */
public class CrashLog {
    private static boolean installed;
    private static final int MAX_BYTES = 64 * 1024;

    public static synchronized void install(Context ctx) {
        if (installed) return;
        installed = true;
        final Context app = ctx.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev =
            Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, err) -> {
            try { record(app, "未捕获异常 · 线程 " + thread.getName(), err); }
            catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(thread, err);
            else { android.os.Process.killProcess(android.os.Process.myPid()); }
        });
    }

    /** 记录一次已处理但值得留痕的异常（渲染进程崩溃、进程复用冲突等）。 */
    public static void record(Context ctx, String what, Throwable err) {
        try {
            Context app = ctx.getApplicationContext();
            StringBuilder sb = new StringBuilder();
            sb.append("\n==== ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                    .format(new Date()))
              .append(" · ").append(what)
              .append("\n进程: ").append(processName())
              .append(" · Android ").append(Build.VERSION.RELEASE)
              .append(" (API ").append(Build.VERSION.SDK_INT).append(")")
              .append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
              .append('\n');
            if (err != null) {
                StringWriter sw = new StringWriter();
                err.printStackTrace(new PrintWriter(sw));
                sb.append(sw);
            }
            File f = fileFor(app);
            // 超限先截断旧内容，只保留尾部
            if (f.exists() && f.length() > MAX_BYTES) {
                byte[] all = java.nio.file.Files.readAllBytes(f.toPath());
                int from = Math.max(0, all.length - MAX_BYTES / 2);
                java.nio.file.Files.write(f.toPath(),
                    Arrays.copyOfRange(all, from, all.length));
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(redact(sb.toString()).getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Throwable ignored) { /* 日志本身绝不能再引发崩溃 */ }
    }

    /** 脱敏：节点链接、订阅地址、token、密码一律抹掉。 */
    static String redact(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?i)(vless|vmess|trojan|hysteria2|hy2|ss|ssr)://\\S+", "$1://<已隐藏>");
        s = s.replaceAll("(?i)(https?://\\S*[?&](token|password|passwd|pwd|key|secret)=)[^&\\s]+", "$1<已隐藏>");
        s = s.replaceAll("(?i)\\b(token|password|passwd|pwd|secret)\\s*[:=]\\s*\\S+", "$1=<已隐藏>");
        return s;
    }

    static String processName() {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                String n = android.app.Application.getProcessName();
                if (n != null) return n;
            }
        } catch (Throwable ignored) {}
        return "pid" + android.os.Process.myPid();
    }

    static File fileFor(Context app) {
        String p = processName().replaceAll("[^A-Za-z0-9_.-]", "_");
        return new File(app.getFilesDir(), "crash_" + p + ".log");
    }

    /** 汇总所有进程的崩溃日志（新的在后），供查看/复制。 */
    public static String readAll(Context ctx) {
        try {
            File[] fs = ctx.getApplicationContext().getFilesDir()
                .listFiles((d, n) -> n.startsWith("crash_") && n.endsWith(".log"));
            if (fs == null || fs.length == 0) return "";
            Arrays.sort(fs, Comparator.comparingLong(File::lastModified));
            StringBuilder sb = new StringBuilder();
            for (File f : fs) {
                String t = new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
                if (!t.trim().isEmpty()) sb.append(t);
            }
            String s = sb.toString().trim();
            if (s.length() > 30000) s = "…（只显示最近部分）\n" + s.substring(s.length() - 30000);
            return s;
        } catch (Throwable e) { return ""; }
    }

    public static void clear(Context ctx) {
        try {
            File[] fs = ctx.getApplicationContext().getFilesDir()
                .listFiles((d, n) -> n.startsWith("crash_") && n.endsWith(".log"));
            if (fs != null) for (File f : fs) f.delete();
        } catch (Throwable ignored) {}
    }
}
