package com.xiaojia.profilebrowser;
import android.content.Context;
import android.content.Intent;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 环境保活缓存：切到别的账号/回管理台时，老环境进程与 WebView
    不销毁、页面状态原样留着，切回来不重新刷新（旧版切走即 finish
    + 杀进程，切回必重载，啪啪啪刷）。
    保活时长与个数可调（管理台「说明 → 保活设置」）；到期、超出个数、
    系统内存紧张时回收最旧的。登录态落盘逻辑不受影响（切走前照常
    flush，保活只是不销毁页面）。
    设置与登记表存 filesDir 的 JSON 文件（多进程共用，SharedPreferences
    多进程不可靠）；读写加文件锁防并发写坏。 */
public class KeepAlive {
    public static final String ACTION_EVICT = "com.xiaojia.profilebrowser.EVICT_ENV";
    // minutes: 0=不保活（旧行为），>0=保活分钟数，-1=一直保活
    public static class Settings {
        public int minutes = 30; // 远儿定的推荐值
        public int count = 3; // 远儿定的推荐值 // 最多同时保活的环境总数（含当前前台）
    }
    public static class Entry {
        public String id = ""; public int slot; public int pid;
        public long lastActive; public boolean foreground;
    }
    private static final Object LOCK = new Object();

    static File settingsFile(Context c) { return new File(c.getFilesDir(), "keepalive.json"); }
    static File lastSurfaceFile(Context c) { return new File(c.getFilesDir(), "last_surface.json"); }
    static File stateFile(Context c) { return new File(c.getFilesDir(), "keepalive_state.json"); }

    /** 跨进程文件锁：同进程先 synchronized，再拿文件锁串行化各环境进程。 */
    private interface Locked<T> { T run() throws Exception; }
    private static <T> T locked(Context c, Locked<T> body) {
        synchronized (LOCK) {
            java.io.RandomAccessFile raf = null;
            java.nio.channels.FileLock fl = null;
            try {
                raf = new java.io.RandomAccessFile(
                    new File(c.getFilesDir(), "keepalive.lock"), "rw");
                for (int i = 0; i < 50 && fl == null; i++) {
                    try { fl = raf.getChannel().tryLock(); }
                    catch (java.nio.channels.OverlappingFileLockException e) { fl = null; }
                    if (fl == null) Thread.sleep(20);
                }
                return body.run();
            } catch (Exception e) {
                return null;
            } finally {
                try { if (fl != null) fl.release(); } catch (Exception ignored) {}
                try { if (raf != null) raf.close(); } catch (Exception ignored) {}
            }
        }
    }
    private static String read(File f) {
        try {
            if (!f.exists()) return "";
            return new String(java.nio.file.Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    public static Settings loadSettings(Context c) {
        Settings s = new Settings();
        try {
            String t = read(settingsFile(c));
            if (!t.isEmpty()) {
                JSONObject o = new JSONObject(t);
                s.minutes = o.optInt("minutes", s.minutes);
                s.count = Math.max(1, Math.min(Store.SLOT_COUNT, o.optInt("count", s.count)));
            }
        } catch (Exception ignored) {}
        return s;
    }
    public static void saveSettings(Context c, Settings s) {
        locked(c, () -> {
            JSONObject o = new JSONObject();
            o.put("minutes", s.minutes);
            o.put("count", Math.max(1, Math.min(Store.SLOT_COUNT, s.count)));
            Store.writeAtomic(settingsFile(c), o.toString());
            return null;
        });
    }
    public static boolean enabled(Context c) { return loadSettings(c).minutes != 0; }

    private static List<Entry> readEntries(Context c) {
        List<Entry> out = new ArrayList<>();
        try {
            String t = read(stateFile(c));
            if (t.isEmpty()) return out;
            JSONArray a = new JSONArray(t);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Entry e = new Entry();
                e.id = o.optString("id"); e.slot = o.optInt("slot");
                e.pid = o.optInt("pid"); e.lastActive = o.optLong("lastActive");
                e.foreground = o.optBoolean("foreground");
                if (!e.id.isEmpty()) out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }
    private static void writeEntries(Context c, List<Entry> list) throws Exception {
        JSONArray a = new JSONArray();
        for (Entry e : list) {
            JSONObject o = new JSONObject();
            o.put("id", e.id); o.put("slot", e.slot); o.put("pid", e.pid);
            o.put("lastActive", e.lastActive); o.put("foreground", e.foreground);
            a.put(o);
        }
        Store.writeAtomic(stateFile(c), a.toString());
    }
    /** 进程还活着吗（同 uid，kill(pid,0) 探活）。 */
    static boolean pidAlive(int pid) {
        if (pid <= 0) return false;
        if (pid == android.os.Process.myPid()) return true;
        try { android.system.Os.kill(pid, 0); return true; }
        catch (android.system.ErrnoException e) {
            return e.errno != android.system.OsConstants.ESRCH;
        } catch (Exception e) { return false; }
    }
    /** 当前登记的保活环境（已剔除进程已死的陈旧登记）。 */
    public static List<Entry> entries(Context c) {
        List<Entry> r = locked(c, () -> {
            List<Entry> list = readEntries(c);
            boolean changed = list.removeIf(e -> !pidAlive(e.pid));
            if (changed) writeEntries(c, list);
            return list;
        });
        return r == null ? new ArrayList<>() : r;
    }
    public static boolean isKept(Context c, String envId) {
        for (Entry e : entries(c)) if (e.id.equals(envId)) return true;
        return false;
    }
    public static Entry entry(Context c, String envId) {
        for (Entry e : entries(c)) if (e.id.equals(envId)) return e;
        return null;
    }
    /** 后台保活里的新旧名次（0=最近用过）；不在后台登记里返回 -1。 */
    public static int backgroundRank(Context c, String envId) {
        List<Entry> bg = new ArrayList<>();
        for (Entry e : entries(c)) if (!e.foreground) bg.add(e);
        bg.sort((a, b) -> Long.compare(b.lastActive, a.lastActive));
        for (int i = 0; i < bg.size(); i++) if (bg.get(i).id.equals(envId)) return i;
        return -1;
    }
    private static void upsert(Context c, String id, int slot, boolean fg) {
        locked(c, () -> {
            List<Entry> list = readEntries(c);
            list.removeIf(e -> e.id.equals(id) || !pidAlive(e.pid));
            Entry e = new Entry();
            e.id = id; e.slot = slot; e.pid = android.os.Process.myPid();
            e.lastActive = System.currentTimeMillis(); e.foreground = fg;
            list.add(e);
            writeEntries(c, list);
            return null;
        });
    }
    public static void registerForeground(Context c, String id, int slot) {
        upsert(c, id, slot, true);
    }
    public static void registerBackground(Context c, String id, int slot) {
        upsert(c, id, slot, false);
    }
    /** 环境真正关闭时注销；只删自己 pid 的登记，防误删快速重进的新会话。 */
    public static void unregister(Context c, String id) {
        final int pid = android.os.Process.myPid();
        locked(c, () -> {
            List<Entry> list = readEntries(c);
            if (list.removeIf(e -> e.id.equals(id) && e.pid == pid))
                writeEntries(c, list);
            return null;
        });
    }
    static void sendEvict(Context c, String envId) {
        Intent it = new Intent(ACTION_EVICT);
        it.setPackage(c.getPackageName());
        it.putExtra("id", envId);
        c.sendBroadcast(it);
    }
    /** 主动关闭某个保活环境（管理台菜单/删环境/清全部保活）。 */
    public static void evict(Context c, String envId) {
        locked(c, () -> {
            List<Entry> list = readEntries(c);
            if (list.removeIf(e -> e.id.equals(envId))) writeEntries(c, list);
            return null;
        });
        sendEvict(c, envId);
    }
    public static void evictAll(Context c) {
        List<Entry> list = entries(c);
        locked(c, () -> { writeEntries(c, new ArrayList<>()); return null; });
        for (Entry e : list) sendEvict(c, e.id);
    }
    /** 执行保活上限：到期/超量的后台环境广播回收。
        foregroundId 非空时它占一个名额；管理台前台时传 null，名额全给后台。 */
    public static void enforce(Context c, String foregroundId) {
        Settings s = loadSettings(c);
        long now = System.currentTimeMillis();
        List<String> evictIds = new ArrayList<>();
        locked(c, () -> {
            List<Entry> list = readEntries(c);
            list.removeIf(e -> !pidAlive(e.pid));
            // 切换瞬间旧环境可能还没来得及登记后台（foreground 标记陈旧），
            // 除当前前台外都算候选，按最近使用排序回收，接收端有前台守卫防误关
            List<Entry> bg = new ArrayList<>();
            for (Entry e : list)
                if (!e.id.equals(foregroundId)) bg.add(e);
            bg.sort((a, b) -> Long.compare(b.lastActive, a.lastActive));
            int keepBg = s.minutes == 0 ? 0
                : Math.max(0, s.count - (foregroundId != null ? 1 : 0));
            for (int i = 0; i < bg.size(); i++) {
                Entry e = bg.get(i);
                boolean expired = s.minutes > 0
                    && now - e.lastActive > s.minutes * 60000L;
                if (expired || i >= keepBg) evictIds.add(e.id);
            }
            if (!evictIds.isEmpty()) {
                list.removeIf(e -> evictIds.contains(e.id));
                writeEntries(c, list);
            }
            return null;
        });
        for (String id : evictIds) sendEvict(c, id);
    }

    /** 打开环境的统一 Intent：每槽位独立任务（Manifest taskAffinity），
        已保活的实例用 REORDER_TO_FRONT 拉回前台走 onNewIntent，
        页面不重载；没保活的冷启动新建。 */
    public static Intent envIntent(Context c, Store.Env e) {
        int slot = Math.abs(e.slot) % Store.SLOT_COUNT;
        Class<?> cls;
        try { cls = Class.forName("com.xiaojia.profilebrowser.Env" + slot + "Activity"); }
        catch (Exception ex) { cls = BrowserActivity.class; }
        Intent it = new Intent(c, cls);
        it.putExtra("id", e.id); it.putExtra("name", e.name);
        it.putExtra("account", e.account); it.putExtra("node", e.node);
        it.putExtra("proxy", e.proxy); it.putExtra("url", e.url);
        it.putExtra("fingerprint", e.fingerprint); it.putExtra("seed", e.seed);
        it.putExtra("slot", slot);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return it;
    }
    /** 最后活跃界面：切出软件（Home/切应用）后点图标回来，应恢复最后
        所在的环境，而不是落到管理台主菜单。环境任务与管理台是两个任务，
        图标只直达管理台，所以靠这个记录在管理台启动时转发回去。
        用户明确回管理台（返回键/菜单）时记 main，图标回来就停管理台，
        不会被硬拉回环境。 */
    public static class LastSurface {
        public String surface = "main"; public String envId = ""; public long ts;
    }
    private static void markSurface(Context c, String surface, String envId) {
        locked(c, () -> {
            JSONObject o = new JSONObject();
            o.put("surface", surface); o.put("envId", envId == null ? "" : envId);
            o.put("ts", System.currentTimeMillis());
            Store.writeAtomic(lastSurfaceFile(c), o.toString());
            return null;
        });
    }
    public static void markEnv(Context c, String envId) { markSurface(c, "env", envId); }
    public static void markMain(Context c) { markSurface(c, "main", ""); }
    public static LastSurface lastSurface(Context c) {
        LastSurface r = new LastSurface();
        try {
            String t = read(lastSurfaceFile(c));
            if (!t.isEmpty()) {
                JSONObject o = new JSONObject(t);
                r.surface = o.optString("surface", "main");
                r.envId = o.optString("envId", "");
                r.ts = o.optLong("ts", 0);
            }
        } catch (Exception ignored) {}
        return r;
    }
    public static Intent mainIntent(Context c) {
        Intent it = new Intent(c, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return it;
    }
}
