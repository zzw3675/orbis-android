package com.xiaojia.profilebrowser;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** 登录态云同步（甲骨文）+ 本地加密备份。端到端加密：口令只在本机用，
 *  不保存、不上传；服务器只存密文。token 只做上传/下载鉴权。 */
public class SyncDialog {
    static final int REQ_EXPORT = 7101, REQ_IMPORT = 7102;
    static byte[] pendingExport;
    static String pendingImportPass;
    static Runnable pendingReload;

    final Activity act; final Ui ui; final Runnable reload;
    EditText serverEt, tokenEt, passEt, pass2Et;
    TextView status;
    AlertDialog dlg;

    SyncDialog(Activity act, Ui ui, Runnable reload) {
        this.act = act; this.ui = ui; this.reload = reload;
    }
    SharedPreferences prefs() { return act.getSharedPreferences("sync", Context.MODE_PRIVATE); }
    String server() { return serverEt.getText().toString().trim(); }
    String token() { return tokenEt.getText().toString().trim(); }
    String device() { return Build.MODEL == null ? "Android" : Build.MODEL; }
    static String fmtTime(long ms) {
        if (ms <= 0) return "无";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(ms));
    }
    void toast(String m) { Toast.makeText(act, m, Toast.LENGTH_LONG).show(); }
    void setStatus(String s) { act.runOnUiThread(() -> status.setText(s)); }

    public static void show(Activity act, Ui ui, Runnable reload) {
        new SyncDialog(act, ui, reload).open();
    }

    EditText field(LinearLayout box, String label, String value, String hint, boolean password) {
        TextView lb = ui.bold(act, label, 13, ui.text);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = ui.dp(act, 14); lb.setLayoutParams(llp);
        box.addView(lb);
        EditText et = new EditText(act);
        et.setText(value); et.setHint(hint); et.setSingleLine(true);
        et.setTextSize(14); et.setTextColor(ui.text); et.setHintTextColor(ui.faint);
        et.setBackground(ui.roundStroke(ui.card, ui.line, 12, act));
        ui.pad(et, act, 14, 11, 14, 11);
        if (password) et.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = ui.dp(act, 6); et.setLayoutParams(elp);
        box.addView(et);
        return et;
    }
    TextView actionBtn(LinearLayout box, String text, boolean primary, View.OnClickListener l) {
        TextView b = ui.bold(act, text, 14.5f, primary ? Color.WHITE : ui.accent);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.ripple(primary ? ui.accent : ui.accentSoft, 14, act));
        ui.pad(b, act, 16, 13, 16, 13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(act, 12); b.setLayoutParams(lp);
        b.setOnClickListener(l);
        box.addView(b);
        return b;
    }

    void open() {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        ui.pad(box, act, 20, 6, 20, 22);
        TextView intro = ui.tv(act,
            "全部环境的登录态 + 环境/节点配置，口令加密后同步到甲骨文。"
            + "服务器只存密文，看不到账号；口令不保存、不上传，忘了无法恢复。"
            + "操作前会关闭后台环境进程，保证数据一致。", 13, ui.sub);
        intro.setLineSpacing(0, 1.4f);
        box.addView(intro);
        status = ui.tv(act, "", 12.5f, ui.sub);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = ui.dp(act, 10); status.setLayoutParams(slp);
        box.addView(status);
        serverEt = field(box, "服务器地址",
            prefs().getString("server", "https://sync.5cd.cc.cd"), "https://…", false);
        tokenEt = field(box, "同步 token（鉴权用）",
            prefs().getString("token", ""), "粘贴 token", true);
        passEt = field(box, "加密口令（至少 8 位，自己记牢）", "", "口令", true);
        pass2Et = field(box, "再输一次口令（上传/导出时确认）", "", "口令", true);
        actionBtn(box, "⬆ 上传到甲骨文", true, v -> upload(false));
        actionBtn(box, "⬇ 从甲骨文恢复（覆盖本机）", false, v -> download());
        actionBtn(box, "导出本地加密备份文件", false, v -> exportLocal());
        actionBtn(box, "导入本地备份文件（覆盖本机）", false, v -> importLocal());
        ScrollView sv = new ScrollView(act); sv.addView(box);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (int) (act.getResources().getDisplayMetrics().heightPixels * 0.78f)));
        AlertDialog[] holder = new AlertDialog[1];
        dlg = new AlertDialog.Builder(act)
            .setView(ui.dialogShell(act, "登录态同步 · 备份", sv,
                ui.headerBtn(act, "关", 0, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(act, dlg);
        refreshStatus();
    }

    void saveSettings() {
        prefs().edit().putString("server", server()).putString("token", token()).apply();
    }
    void refreshStatus() {
        long up = prefs().getLong("lastUpload", 0);
        long down = prefs().getLong("lastDownload", 0);
        setStatus("本机上次上传：" + fmtTime(up) + " · 上次恢复：" + fmtTime(down)
            + "\n正在查服务器…");
        if (server().isEmpty() || token().isEmpty()) {
            setStatus("本机上次上传：" + fmtTime(up) + " · 上次恢复：" + fmtTime(down)
                + "\n填好服务器地址和 token 后可查服务器备份。");
            return;
        }
        new Thread(() -> {
            try {
                SyncClient.Meta m = SyncClient.meta(server(), token());
                setStatus("本机上次上传：" + fmtTime(up) + " · 上次恢复：" + fmtTime(down)
                    + (m.exists
                        ? "\n服务器备份：" + fmtTime(m.created) + " · " + m.envCount
                          + " 个环境 · " + (m.size / 1024) + "KB · 来自 " + m.device
                        : "\n服务器上还没有备份。"));
            } catch (Exception e) {
                setStatus("本机上次上传：" + fmtTime(up) + " · 上次恢复：" + fmtTime(down)
                    + "\n服务器查询失败：" + e.getMessage());
            }
        }).start();
    }

    char[] checkedPass(boolean confirm) {
        String p = passEt.getText().toString();
        if (p.length() < 8) { toast("口令至少 8 位"); return null; }
        if (confirm && !p.equals(pass2Et.getText().toString())) {
            toast("两次口令不一致"); return null;
        }
        return p.toCharArray();
    }
    void killEnvProcesses() {
        // 保活环境先正常关闭（落盘+注销登记），再杀后台进程保证数据一致
        try { KeepAlive.evictAll(act); } catch (Exception ignored) {}
        try {
            ActivityManager am = (ActivityManager) act.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.killBackgroundProcesses(act.getPackageName());
        } catch (Exception ignored) {}
    }
    /** 打包+加密（后台线程调用）。 */
    byte[] makeBlob(char[] pass) throws Exception {
        killEnvProcesses();
        Thread.sleep(400);
        List<Store.Env> envs = Store.load(act);
        List<String> ids = new ArrayList<>();
        for (Store.Env e : envs) ids.add(e.id);
        long now = System.currentTimeMillis();
        String meta = "{\"created\":" + now + ",\"device\":\""
            + BackupCrypto.jsonEsc(device()) + "\",\"envCount\":" + envs.size() + "}";
        BackupPack.PackResult p = BackupPack.pack(
            act.getDataDir(), act.getFilesDir(), ids, meta);
        BackupCrypto.Header h = new BackupCrypto.Header();
        h.created = now; h.envCount = p.envCount; h.device = device();
        return BackupCrypto.encrypt(p.zip, pass, h);
    }
    void restoreBlob(byte[] blob, char[] pass) throws Exception {
        BackupCrypto.Decrypted d = BackupCrypto.decrypt(blob, pass);
        killEnvProcesses();
        Thread.sleep(400);
        BackupPack.RestoreResult r = BackupPack.restore(
            d.plain, act.getDataDir(), act.getFilesDir());
        act.runOnUiThread(() -> {
            toast("已恢复 " + r.envCount + " 个环境的登录态");
            if (reload != null) reload.run();
        });
    }
    interface BgTask { void run() throws Exception; }
    void bg(String doing, BgTask t) {
        setStatus(doing);
        new Thread(() -> {
            try { t.run(); }
            catch (Exception e) {
                setStatus("失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                act.runOnUiThread(() -> toast("失败：" + e.getMessage()));
            }
        }).start();
    }

    void upload(boolean force) {
        if (server().isEmpty() || token().isEmpty()) { toast("先填服务器地址和 token"); return; }
        char[] pass = checkedPass(true); if (pass == null) return;
        saveSettings();
        bg("正在检查服务器备份…", () -> {
            SyncClient.Meta m = SyncClient.meta(server(), token());
            long lastUp = prefs().getLong("lastUpload", 0);
            if (!force && m.exists && m.created > lastUp
                    && !device().equals(m.device)) {
                act.runOnUiThread(() -> new AlertDialog.Builder(act)
                    .setTitle("服务器上有更新的备份")
                    .setMessage("服务器备份是 " + fmtTime(m.created) + " 来自 " + m.device
                        + "（" + m.envCount + " 个环境），比本机上次上传新。"
                        + "\n继续上传会覆盖它（服务器保留最近 10 个版本）。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("覆盖上传", (d, w) -> upload(true))
                    .show());
                setStatus("已暂停：服务器备份更新，等你确认。");
                return;
            }
            setStatus("正在打包加密并上传…");
            byte[] blob = makeBlob(pass);
            BackupCrypto.Header h = BackupCrypto.readHeader(blob);
            SyncClient.upload(server(), token(), blob, h);
            prefs().edit().putLong("lastUpload", h.created).apply();
            setStatus("上传完成：" + fmtTime(h.created) + " · " + h.envCount
                + " 个环境 · " + (blob.length / 1024) + "KB（密文）");
            act.runOnUiThread(() -> toast("已上传到甲骨文"));
        });
    }
    void download() {
        if (server().isEmpty() || token().isEmpty()) { toast("先填服务器地址和 token"); return; }
        char[] pass = checkedPass(false); if (pass == null) return;
        saveSettings();
        bg("正在查服务器备份…", () -> {
            SyncClient.Meta m = SyncClient.meta(server(), token());
            if (!m.exists) throw new Exception("服务器上还没有备份");
            act.runOnUiThread(() -> new AlertDialog.Builder(act)
                .setTitle("从甲骨文恢复？")
                .setMessage("服务器备份：" + fmtTime(m.created) + " · " + m.envCount
                    + " 个环境 · 来自 " + m.device
                    + "\n恢复会覆盖本机全部环境登录态和配置。")
                .setNegativeButton("取消", null)
                .setPositiveButton("覆盖恢复", (d, w) -> bg("正在下载解密恢复…", () -> {
                    byte[] blob = SyncClient.download(server(), token());
                    restoreBlob(blob, pass);
                    prefs().edit().putLong("lastDownload", System.currentTimeMillis()).apply();
                    refreshStatus();
                }))
                .show());
            setStatus("等你确认恢复。");
        });
    }
    void exportLocal() {
        char[] pass = checkedPass(true); if (pass == null) return;
        bg("正在打包加密…", () -> {
            pendingExport = makeBlob(pass);
            String name = "ova-backup-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA)
                .format(new Date()) + ".ovabak";
            act.runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/octet-stream");
                i.putExtra(Intent.EXTRA_TITLE, name);
                act.startActivityForResult(i, REQ_EXPORT);
            });
            setStatus("选保存位置…");
        });
    }
    void importLocal() {
        char[] pass = checkedPass(false); if (pass == null) return;
        pendingImportPass = new String(pass);
        pendingReload = reload;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        act.startActivityForResult(i, REQ_IMPORT);
    }
    /** MainActivity.onActivityResult 转发。 */
    public static boolean onResult(Activity act, int req, int result, Intent data) {
        if (req != REQ_EXPORT && req != REQ_IMPORT) return false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            pendingExport = null; pendingImportPass = null;
            return true;
        }
        Uri uri = data.getData();
        if (req == REQ_EXPORT && pendingExport != null) {
            byte[] blob = pendingExport; pendingExport = null;
            new Thread(() -> {
                try (OutputStream os = act.getContentResolver().openOutputStream(uri)) {
                    os.write(blob);
                    act.runOnUiThread(() -> Toast.makeText(act,
                        "加密备份已导出（" + (blob.length / 1024) + "KB）",
                        Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    act.runOnUiThread(() -> Toast.makeText(act,
                        "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        }
        if (req == REQ_IMPORT && pendingImportPass != null) {
            String pass = pendingImportPass; pendingImportPass = null;
            Runnable reload = pendingReload; pendingReload = null;
            new Thread(() -> {
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (InputStream in = act.getContentResolver().openInputStream(uri)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                    }
                    BackupCrypto.Decrypted d = BackupCrypto.decrypt(
                        bos.toByteArray(), pass.toCharArray());
                    try { KeepAlive.evictAll(act); } catch (Exception ignored) {}
                    try {
                        ActivityManager am = (ActivityManager)
                            act.getSystemService(Context.ACTIVITY_SERVICE);
                        if (am != null) am.killBackgroundProcesses(act.getPackageName());
                    } catch (Exception ignored) {}
                    Thread.sleep(400);
                    BackupPack.RestoreResult r = BackupPack.restore(
                        d.plain, act.getDataDir(), act.getFilesDir());
                    act.runOnUiThread(() -> {
                        Toast.makeText(act, "已恢复 " + r.envCount + " 个环境的登录态",
                            Toast.LENGTH_LONG).show();
                        if (reload != null) reload.run();
                    });
                } catch (Exception e) {
                    act.runOnUiThread(() -> Toast.makeText(act,
                        "导入失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        }
        return true;
    }
}
