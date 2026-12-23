package com.xiaojia.profilebrowser;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.util.regex.*;

public class MainActivity extends Activity {
    List<Store.Env> envs; LinearLayout list, platChips; Ui ui;
    String query = "", platformFilter = "全部";
    List<IpRisk.Seg> ipSegs = new ArrayList<>();
    EditText search; TextView clearSearch, countPill;
    View topBar, searchBar, platChipsBar, navBar, navDivider; boolean immersive;
    String pendingResumeEnvId; // 图标启动时待恢复的最后环境（onResume 里转发）

    // 平台预设（参照电脑版）：名称 -> 起始网址；自定义手动填
    static final String[][] PLATFORMS = {
        {"Hark", "https://hark.com"},
        {"Muse", "https://muse.ai"},
        {"ChatGPT", "https://chatgpt.com"},
        {"Claude", "https://claude.ai"},
        {"Gemini", "https://gemini.google.com"},
        {"Grok", "https://grok.com"},
        {"豆包", "https://www.doubao.com"},
        {"Cue", "https://cue.im"},
        {"自定义", ""},
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        CrashLog.install(this);
        ui = new Ui(this);
        ui.statusBar(this);
        envs = Store.load(this);
        java.util.Set<String> keptIds = new java.util.HashSet<>();
        for (KeepAlive.Entry ke : KeepAlive.entries(this)) keptIds.add(ke.id);
        if (Store.normalizeSlots(envs, keptIds)) Store.save(this, envs);
        pendingResumeEnvId = resumeEnvForLauncher(getIntent());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);

        // 顶栏：标题 + 数量 + 新建
        LinearLayout top = new LinearLayout(this); topBar = top;
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ui.pad(top, this, 20, 18, 16, 4);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView title = ui.bold(this, "Ova", 23, ui.text);
        titles.addView(title);
        TextView sub = ui.tv(this, "多账号隔离浏览器 · 每环境独立登录态与节点 IP", 12, ui.sub);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = ui.dp(this, 3); sub.setLayoutParams(subLp);
        titles.addView(sub);
        top.addView(titles);
        countPill = ui.bold(this, "", 12, ui.accent);
        countPill.setBackground(ui.round(ui.accentSoft, 12, this));
        ui.pad(countPill, this, 10, 4, 10, 4);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cpLp.rightMargin = ui.dp(this, 12); countPill.setLayoutParams(cpLp);
        top.addView(countPill);
        TextView fullTop = ui.tv(this, "⛶", 19, ui.accent);
        fullTop.setGravity(Gravity.CENTER);
        fullTop.setBackground(ui.ripple(ui.accentSoft, 22, this));
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(ui.dp(this,44), ui.dp(this,44));
        ftLp.rightMargin = ui.dp(this, 10); fullTop.setLayoutParams(ftLp);
        fullTop.setContentDescription("全屏显示（藏上下栏）");
        fullTop.setOnClickListener(v -> toggleFullscreen(!immersive));
        top.addView(fullTop);
        TextView add = ui.tv(this, "＋", 24, ui.accentText);
        add.setGravity(Gravity.CENTER);
        add.setBackground(ui.ripple(ui.accent, 22, this));
        add.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,44), ui.dp(this,44)));
        ui.elevate(add, this, 3);
        add.setContentDescription("新建环境");
        add.setOnClickListener(v -> edit(null));
        top.addView(add);
        root.addView(top);

        // 搜索：胶囊 + 放大镜 + 清除
        LinearLayout searchBox = new LinearLayout(this); searchBar = searchBox;
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(ui.roundStroke(ui.card, ui.line, 24, this));
        ui.pad(searchBox, this, 16, 0, 8, 0);
        TextView mag = ui.tv(this, "⌕", 19, ui.faint);
        mag.setGravity(Gravity.CENTER);
        searchBox.addView(mag);
        search = new EditText(this);
        search.setHint("搜索环境、账号或节点");
        search.setSingleLine(true); search.setTextSize(14.5f);
        search.setTextColor(ui.text); search.setHintTextColor(ui.faint);
        search.setBackgroundColor(Color.TRANSPARENT);
        ui.pad(search, this, 8, 12, 4, 12);
        search.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBox.addView(search);
        clearSearch = ui.tv(this, "✕", 14, ui.sub);
        clearSearch.setGravity(Gravity.CENTER);
        clearSearch.setBackground(ui.ripple(ui.chip, 15, this));
        clearSearch.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,30), ui.dp(this,30)));
        clearSearch.setVisibility(View.GONE);
        clearSearch.setContentDescription("清除搜索");
        clearSearch.setOnClickListener(v -> search.setText(""));
        searchBox.addView(clearSearch);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(ui.dp(this,16), ui.dp(this,12), ui.dp(this,16), ui.dp(this,4));
        searchBox.setLayoutParams(slp);
        search.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                clearSearch.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                render();
            }
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void onTextChanged(CharSequence s,int a,int b,int c) {}
        });
        root.addView(searchBox);

        // 平台筛选：点 Muse 只出 Muse，点 Hark 只出 Hark（按已有环境动态生成，带数量）
        HorizontalScrollView phsv = new HorizontalScrollView(this); platChipsBar = phsv;
        phsv.setHorizontalScrollBarEnabled(false);
        platChips = new LinearLayout(this);
        platChips.setOrientation(LinearLayout.HORIZONTAL);
        ui.pad(platChips, this, 16, 8, 16, 10);
        phsv.addView(platChips);
        root.addView(phsv);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        ui.pad(list, this, 16, 2, 16, 20);
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // 底部导航：图标 + 文字，选中胶囊
        LinearLayout nav = new LinearLayout(this); navBar = nav;
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(ui.navBg);
        ui.pad(nav, this, 12, 6, 12, 10);
        nav.addView(navItem("▦", "环境", true, v -> {}));
        nav.addView(navItem("＋", "新建", false, v -> edit(null)));
        nav.addView(navItem("⬡", "节点库", false, v -> nodeLibraryDialog()));
        nav.addView(navItem("◎", "IP风险", false, v -> ipRiskDialog()));
        nav.addView(navItem("☁", "同步", false, v -> SyncDialog.show(this, ui, () -> { envs = Store.load(this); render(); })));
        nav.addView(navItem("ⓘ", "说明", false, v -> about()));
        // 顶部分割线
        View divider = new View(this); navDivider = divider;
        divider.setBackgroundColor(ui.line);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(this, 0.7f))));
        root.addView(divider);
        root.addView(nav);
        FrameLayout frame = new FrameLayout(this);
        frame.addView(root, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
        render();
    }
    @Override protected void onActivityResult(int req, int result, android.content.Intent data) {
        super.onActivityResult(req, result, data);
        SyncDialog.onResult(this, req, result, data);
    }
    View navItem(String icon, String label, boolean on, View.OnClickListener l) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        ui.pad(item, this, 0, 5, 0, 5);
        item.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER);
        ui.pad(pill, this, 22, 3, 22, 3);
        if (on) pill.setBackground(ui.round(ui.accentSoft, 16, this));
        TextView ic = ui.tv(this, icon, 17, on ? ui.accent : ui.sub);
        ic.setGravity(Gravity.CENTER);
        pill.addView(ic);
        item.addView(pill);
        TextView lb = ui.tv(this, label, 11, on ? ui.accent : ui.sub);
        if (on) lb.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        lb.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lbLp.topMargin = ui.dp(this, 2); lb.setLayoutParams(lbLp);
        item.addView(lb);
        ui.pressable(item, 16, this);
        item.setOnClickListener(l);
        return item;
    }
    /** 全屏切换：藏标题/搜索/平台筛选/底栏+系统栏，列表占满；边缘划屏退出。 */
    void toggleFullscreen(boolean on) {
        immersive = on;
        int vis = on ? View.GONE : View.VISIBLE;
        if (topBar != null) topBar.setVisibility(vis);
        if (searchBar != null) searchBar.setVisibility(vis);
        if (platChipsBar != null) platChipsBar.setVisibility(vis);
        if (navBar != null) navBar.setVisibility(vis);
        if (navDivider != null) navDivider.setVisibility(vis);
        ui.setImmersive(this, on);
        if (on) toast("已全屏，从屏幕上/下边缘划一下退出");
    }
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        ui.handleSwipeExitTouch(this, ev, immersive,
            () -> { if (immersive) toggleFullscreen(false); });
        return super.dispatchTouchEvent(ev);
    }
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has && immersive) ui.setImmersive(this, true);
    }
    /** 崩溃日志查看/复制/清除（脱敏，不含节点订阅密码）。 */
    void crashLogDialog() {
        String log = CrashLog.readAll(this);
        TextView tv = ui.tv(this, log.isEmpty()
            ? "暂无崩溃日志。下次闪退后回来这里看，会记录时间、进程和堆栈。"
            : log, 11.5f, ui.text);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(0, 1.35f);
        ui.pad(tv, this, 18, 12, 18, 16);
        ScrollView sv = new ScrollView(this); sv.addView(tv);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (int) (getResources().getDisplayMetrics().heightPixels * 0.62f)));
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "崩溃日志（已脱敏）", sv,
                ui.headerBtn(this, "清除", 0, v -> {
                    CrashLog.clear(this); holder[0].dismiss(); toast("崩溃日志已清除");
                }),
                ui.headerBtn(this, "复制", 0, v -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", log));
                    toast(log.isEmpty() ? "没有日志可复制" : "崩溃日志已复制");
                }),
                ui.headerBtn(this, "好", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void about() {
        TextView msg = ui.tv(this, "每环境独立进程隔离登录态，内置 sing-box 内核绑节点换 IP，"
                + "不用开系统代理。\n\n点环境行进入；左滑编辑、右滑打开；长按或点 ⋯ "
                + "编辑/复制账号/复制节点/删除。新建时选平台自动填网址，节点链接粘贴自动识别。\n\n"
                + "网页里点下载链接、长按图片保存到相册、长按链接下载文件，"
                + "下载走本环境节点并带登录态。\n\n"
                + "切到别的账号或回管理台，老环境默认保活 3 个、30 分钟，"
                + "切回来页面原样恢复不刷新；时长和个数在「保活设置」里调，"
                + "内存紧张时自动回收最旧的。\n\n"
                + "同时最多开 32 个环境。指纹微扰默认关。常规 WebView 隔离，不碰底层。\n\n"
                + "闪退过的话，点下面「崩溃日志」能看最近崩溃原因（已脱敏，不含节点/订阅/密码），"
                + "复制发给小葭就能定位。", 14, ui.text);
        msg.setLineSpacing(0, 1.45f);
        ui.pad(msg, this, 20, 14, 20, 18);
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "Ova · 多账号隔离浏览器 v0.4.12", msg,
                ui.headerBtn(this, "崩溃日志", 0, v -> { holder[0].dismiss(); crashLogDialog(); }),
                ui.headerBtn(this, "保活设置", 0, v -> { holder[0].dismiss(); keepAliveDialog(); }),
                ui.headerBtn(this, "好", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    /** 保活设置：切账号后老环境留多久、留几个。点选项即保存生效，
        超出新上限的后台保活立刻回收。默认 3 个、30 分钟。 */
    void keepAliveDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(ui.bg);
        ui.pad(form, this, 20, 6, 20, 16);
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            form.removeAllViews();
            KeepAlive.Settings st = KeepAlive.loadSettings(this);
            TextView intro = ui.tv(this,
                "切到别的账号或回管理台后，老环境页面留着，切回来不重新刷新。"
                + "留得越久、越多，越占内存；系统内存紧张时会自动回收最旧的，"
                + "登录态不受影响。", 13.5f, ui.sub);
            intro.setLineSpacing(0, 1.45f);
            form.addView(intro);
            form.addView(keepAliveLabel("保活时长（切走后多久回收）"));
            int[] mins = {0, 5, 15, 30, 60, -1};
            String[] minNames = {"不保活", "5 分钟", "15 分钟", "30 分钟", "1 小时", "一直"};
            LinearLayout minRow = chipRow();
            for (int i = 0; i < mins.length; i++) {
                final int m = mins[i];
                minRow.addView(settingChip(minNames[i], st.minutes == m, v -> {
                    KeepAlive.Settings ns = KeepAlive.loadSettings(this);
                    ns.minutes = m; KeepAlive.saveSettings(this, ns);
                    KeepAlive.enforce(this, null); render(); rebuild[0].run();
                    toast(m == 0 ? "已关保活，切走即关（旧行为）"
                        : "保活时长已设为" + (m < 0 ? "一直" : m + " 分钟"));
                }));
            }
            form.addView(minRow);
            form.addView(keepAliveLabel("最多保活环境数（含当前打开的）"));
            int[] counts = {1, 2, 3, 4, 6, 8, 12, 16, 32};
            LinearLayout cntRow = chipRow();
            for (int n : counts) {
                cntRow.addView(settingChip(n + " 个", st.count == n, v -> {
                    KeepAlive.Settings ns = KeepAlive.loadSettings(this);
                    ns.count = n; KeepAlive.saveSettings(this, ns);
                    KeepAlive.enforce(this, null); render(); rebuild[0].run();
                    toast("最多保活 " + n + " 个环境");
                }));
            }
            form.addView(cntRow);
            int kept = KeepAlive.entries(this).size();
            TextView cur = ui.tv(this, kept == 0
                ? "当前没有保活中的环境。"
                : "当前保活中 " + kept + " 个环境（列表里标「保活中」）。",
                13, ui.sub);
            LinearLayout.LayoutParams curLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            curLp.topMargin = ui.dp(this, 16); cur.setLayoutParams(curLp);
            form.addView(cur);
            if (kept > 0) {
                TextView clear = ui.bold(this, "关闭全部保活环境（释放内存）", 13.5f, ui.danger);
                clear.setGravity(Gravity.CENTER);
                clear.setBackground(ui.ripple(ui.chip, 12, this));
                ui.pad(clear, this, 12, 11, 12, 11);
                LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clLp.topMargin = ui.dp(this, 12); clear.setLayoutParams(clLp);
                clear.setOnClickListener(v -> {
                    KeepAlive.evictAll(this); render(); rebuild[0].run();
                    toast("保活环境已全部关闭");
                });
                form.addView(clear);
            }
        };
        rebuild[0].run();
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "保活设置", form,
                ui.headerBtn(this, "好", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    TextView keepAliveLabel(String t) {
        TextView lb = ui.bold(this, t, 12.5f, ui.sub);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = ui.dp(this, 16); lp.bottomMargin = ui.dp(this, 8);
        lb.setLayoutParams(lp);
        return lb;
    }
    LinearLayout chipRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    TextView settingChip(String t, boolean on, View.OnClickListener l) {
        TextView c = ui.tv(this, t, 13, on ? Color.WHITE : ui.sub);
        if (on) c.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        c.setGravity(Gravity.CENTER);
        c.setBackground(on ? ui.ripple(ui.chipOn, 15, this)
                           : ui.roundStroke(ui.card, ui.line, 15, this));
        if (!on) ui.pressable(c, 15, this);
        ui.pad(c, this, 4, 8, 4, 8);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.rightMargin = ui.dp(this, 6); c.setLayoutParams(lp);
        c.setOnClickListener(l);
        return c;
    }
    boolean match(Store.Env e) {
        if (!"全部".equals(platformFilter) && !platformFilter.equals(BrowserActivity.platformOf(e))) return false;
        if (query.isEmpty()) return true;
        String hay = (e.name + " " + e.account + " " + e.group + " " + nodeLabel(e)).toLowerCase(Locale.ROOT);
        return hay.contains(query);
    }
    void renderPlatChips() {
        platChips.removeAllViews();
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String[] plat : PLATFORMS) counts.put(plat[0], 0);
        for (Store.Env e : envs) counts.merge(BrowserActivity.platformOf(e), 1, Integer::sum);
        List<String> names = new ArrayList<>();
        names.add("全部");
        for (Map.Entry<String, Integer> en : counts.entrySet())
            if (en.getValue() > 0) names.add(en.getKey());
        if (!names.contains(platformFilter)) platformFilter = "全部";
        for (String name : names) {
            boolean on = name.equals(platformFilter);
            int n = "全部".equals(name) ? envs.size() : counts.getOrDefault(name, 0);
            TextView c = ui.tv(this, name + " " + n, 13, on ? Color.WHITE : ui.sub);
            if (on) c.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            c.setGravity(Gravity.CENTER);
            c.setBackground(on ? ui.ripple(ui.chipOn, 17, this)
                               : ui.roundStroke(ui.card, ui.line, 17, this));
            if (!on) ui.pressable(c, 17, this);
            ui.pad(c, this, 16, 8, 16, 8);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = ui.dp(this, 8); c.setLayoutParams(lp);
            c.setOnClickListener(v -> { platformFilter = name; render(); });
            platChips.addView(c);
        }
    }
    /** 同类账号（同平台/同类别）共用同一出口 IP 的其他环境；跨类别共用不提醒、不标红。 */
    List<Store.Env> sharedSamePlatform(Store.Env e) {
        List<Store.Env> out = new ArrayList<>();
        if (e.lastIp == null || e.lastIp.trim().isEmpty()) return out;
        String cat = BrowserActivity.categoryOf(e);
        for (Store.Env x : envs)
            if (!x.id.equals(e.id) && e.lastIp.trim().equals(x.lastIp == null ? "" : x.lastIp.trim())
                    && cat.equals(BrowserActivity.categoryOf(x))) out.add(x);
        return out;
    }
    void render() {
        ipSegs = IpRisk.load(this);
        renderPlatChips();
        countPill.setText(envs.size() + " 个环境");
        list.removeAllViews();
        int shown = 0;
        for (Store.Env e : envs) {
            if (!match(e)) continue;
            shown++;
            list.addView(row(e));
        }
        if (shown == 0) list.addView(emptyState());
    }
    View emptyState() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        ui.pad(box, this, 24, 64, 24, 24);
        TextView ic = ui.tv(this, "◎", 40, ui.faint);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(ui.oval(ui.chip));
        ic.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,76), ui.dp(this,76)));
        box.addView(ic);
        boolean none = envs.isEmpty();
        TextView t = ui.bold(this, none ? "还没有环境" : "没找到符合的环境", 16, ui.text);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = ui.dp(this, 18); t.setLayoutParams(tLp);
        box.addView(t);
        TextView s = ui.tv(this, none
            ? "新建一个环境，选平台、粘节点链接，\n就能独立登录、独立 IP 打开。"
            : "换个关键词，或切回「全部」平台看看。", 13, ui.sub);
        s.setGravity(Gravity.CENTER);
        s.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = ui.dp(this, 8); s.setLayoutParams(sLp);
        box.addView(s);
        TextView cta = ui.bold(this, none ? "＋  新建环境" : "清除筛选", 14, ui.accentText);
        cta.setGravity(Gravity.CENTER);
        cta.setBackground(ui.ripple(ui.accent, 22, this));
        ui.pad(cta, this, 26, 12, 26, 12);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = ui.dp(this, 22); cta.setLayoutParams(cLp);
        ui.elevate(cta, this, 2);
        cta.setOnClickListener(v -> {
            if (none) edit(null);
            else { search.setText(""); platformFilter = "全部"; render(); }
        });
        box.addView(cta);
        return box;
    }
    View row(Store.Env e) {
        // 外层：滑动时露出左右动作底色
        FrameLayout wrap = new FrameLayout(this);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = ui.dp(this, 10); wrap.setLayoutParams(wlp);
        LinearLayout behind = new LinearLayout(this);
        behind.setOrientation(LinearLayout.HORIZONTAL);
        behind.setBackground(ui.round(ui.accent, 18, this));
        TextView openHint = ui.bold(this, "打开 ›", 13, Color.WHITE);
        openHint.setGravity(Gravity.CENTER_VERTICAL);
        ui.pad(openHint, this, 20, 0, 0, 0);
        openHint.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 1));
        behind.addView(openHint);
        TextView editHint = ui.bold(this, "‹ 编辑", 13, Color.WHITE);
        editHint.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
        ui.pad(editHint, this, 0, 0, 20, 0);
        editHint.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 1));
        behind.addView(editHint);
        wrap.addView(behind, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(ui.round(ui.card, 18, this));
        ui.pad(card, this, 14, 13, 6, 13);
        ui.elevate(card, this, 1.2f);
        ui.pressable(card, 18, this);

        String nm = (e.name == null || e.name.trim().isEmpty()) ? "未命名" : e.name;
        // 头像（圆角方）；在线状态不重要，不占视觉
        FrameLayout avBox = new FrameLayout(this);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(ui.dp(this,50), ui.dp(this,50));
        abLp.rightMargin = ui.dp(this, 13); avBox.setLayoutParams(abLp);
        TextView av = ui.bold(this, nm.substring(0, 1).toUpperCase(Locale.ROOT), 19, Color.WHITE);
        av.setGravity(Gravity.CENTER);
        av.setBackground(ui.round(Ui.avatarColor(nm), 15, this));
        avBox.addView(av, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        card.addView(avBox);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout line1 = new LinearLayout(this);
        line1.setOrientation(LinearLayout.HORIZONTAL);
        line1.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = ui.bold(this, nm, 16, ui.text);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        line1.addView(name);
        if (e.group != null && !e.group.trim().isEmpty()) {
            TextView tag = ui.bold(this, e.group.trim(), 10.5f, ui.accent);
            tag.setBackground(ui.round(ui.accentSoft, 8, this));
            ui.pad(tag, this, 7, 2, 7, 2);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.leftMargin = ui.dp(this, 8); tag.setLayoutParams(tlp);
            line1.addView(tag);
        }
        if (KeepAlive.isKept(this, e.id)) {
            TextView kept = ui.bold(this, "保活中", 10.5f, ui.accent);
            kept.setBackground(ui.round(ui.accentSoft, 8, this));
            ui.pad(kept, this, 7, 2, 7, 2);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            klp.leftMargin = ui.dp(this, 8); kept.setLayoutParams(klp);
            line1.addView(kept);
        }
        List<Store.Env> shared = sharedSamePlatform(e);
        if (!shared.isEmpty()) {
            TextView warn = ui.bold(this, "⚠ 共用IP ×" + (shared.size() + 1), 10.5f, Color.WHITE);
            warn.setBackground(ui.round(ui.danger, 8, this));
            ui.pad(warn, this, 7, 2, 7, 2);
            LinearLayout.LayoutParams wlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp2.leftMargin = ui.dp(this, 8); warn.setLayoutParams(wlp2);
            line1.addView(warn);
        }
        mid.addView(line1);
        if (!e.account.isEmpty()) {
            TextView acc = ui.tv(this, e.account, 13, ui.sub);
            acc.setSingleLine(true); acc.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = ui.dp(this, 3); acc.setLayoutParams(aLp);
            mid.addView(acc);
        }
        IpRisk.Seg curSeg = IpRisk.currentSeg(ipSegs, e.id);
        String metaText = nodeLabel(e)
            + (e.lastIp != null && !e.lastIp.isEmpty() ? "  ·  出口 " + e.lastIp : "")
            + (curSeg != null && e.lastIp != null && curSeg.ip.equals(e.lastIp.trim())
                ? "  ·  已持续 " + IpRisk.fmtDuration(System.currentTimeMillis() - curSeg.start) : "");
        TextView meta = ui.tv(this, (hasNode(e) ? "● " : "○ ") + metaText, 11.5f,
                !shared.isEmpty() ? ui.danger : hasNode(e) ? ui.accent : ui.faint);
        meta.setSingleLine(true); meta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = ui.dp(this, 4); meta.setLayoutParams(mLp);
        mid.addView(meta);
        card.addView(mid);

        TextView more = ui.tv(this, "⋯", 21, ui.faint);
        more.setGravity(Gravity.CENTER);
        more.setBackground(ui.ripple(Color.TRANSPARENT, 20, this));
        more.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,42), ui.dp(this,50)));
        more.setContentDescription("更多操作");
        more.setOnClickListener(v -> menu(e));
        card.addView(more);

        card.setOnClickListener(v -> openEnv(e));
        card.setOnLongClickListener(v -> { menu(e); return true; });
        attachSwipe(wrap, card, e);
        wrap.addView(card, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }
    /** 左滑编辑、右滑打开；横向位移足够才拦截，不影响纵向滚动和点按。 */
    void attachSwipe(View wrap, View card, Store.Env e) {
        final float[] start = new float[2];
        final boolean[] swiping = {false};
        card.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = ev.getRawX(); start[1] = ev.getRawY();
                    swiping[0] = false;
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - start[0];
                    float dy = ev.getRawY() - start[1];
                    if (!swiping[0] && Math.abs(dx) > ui.dp(this, 14)
                            && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                        swiping[0] = true;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (swiping[0]) {
                        float max = ui.dp(this, 96);
                        card.setTranslationX(Math.max(-max, Math.min(max, dx)));
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!swiping[0]) return false;
                    float dx = card.getTranslationX();
                    float threshold = ui.dp(this, 64);
                    card.animate().translationX(0).setDuration(160).start();
                    swiping[0] = false;
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (dx <= -threshold) edit(e);
                        else if (dx >= threshold) openEnv(e);
                    }
                    return true;
                }
            }
            return false;
        });
    }
    void copyAccount(Store.Env e) {
        if (e.account == null || e.account.trim().isEmpty()) { toast("这个环境没填账号备注"); return; }
        android.content.ClipboardManager cm =
            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(
            android.content.ClipData.newPlainText("account", e.account.trim()));
        toast("账号已复制");
    }
    void menu(Store.Env e) {
        boolean hasAccount = e.account != null && !e.account.trim().isEmpty();
        boolean kept = KeepAlive.isKept(this, e.id);
        List<String> itemList = new ArrayList<>();
        itemList.add("打开"); itemList.add("编辑");
        if (hasAccount) itemList.add("复制账号");
        itemList.add("复制其他环境的节点到这里");
        if (kept) itemList.add("关闭保活环境");
        itemList.add("删除");
        String[] items = itemList.toArray(new String[0]);
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, e.name.isEmpty() ? "环境" : e.name,
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(items, (d, w) -> {
                String item = items[w];
                if ("打开".equals(item)) openEnv(e);
                else if ("编辑".equals(item)) edit(e);
                else if ("复制账号".equals(item)) copyAccount(e);
                else if ("复制其他环境的节点到这里".equals(item)) copyNodeFrom(e);
                else if ("关闭保活环境".equals(item)) {
                    KeepAlive.evict(this, e.id); render();
                    toast("已关闭「" + e.name + "」的保活");
                }
                else confirmDelete(e);
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void copyNodeFrom(Store.Env target) {
        List<Store.Env> src = new ArrayList<>();
        for (Store.Env e : envs) if (e != target && hasNode(e)) src.add(e);
        if (src.isEmpty()) { toast("没有其他带节点的环境可复制"); return; }
        String[] names = new String[src.size()];
        for (int i = 0; i < src.size(); i++)
            names[i] = src.get(i).name + "（" + nodeLabel(src.get(i)) + "）";
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, "复制哪个环境的节点？",
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(names, (d, w) -> {
                target.node = src.get(w).node; target.proxy = src.get(w).proxy;
                target.lastIp = "";
                Store.save(this, envs); render();
                toast("已复制「" + src.get(w).name + "」的节点");
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    boolean hasNode(Store.Env e) {
        return (e.node != null && !e.node.trim().isEmpty())
            || (e.proxy != null && !e.proxy.trim().isEmpty());
    }
    void confirmDelete(Store.Env e) {
        TextView msg = ui.tv(this, "只删列表记录，该环境登录数据保留在应用数据里。", 14, ui.text);
        msg.setLineSpacing(0, 1.45f);
        ui.pad(msg, this, 20, 14, 20, 18);
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "删除环境「" + e.name + "」?", msg,
                ui.headerBtn(this, "取消", 0, v -> holder[0].dismiss()),
                ui.headerBtn(this, "删除", 2, v -> {
                    KeepAlive.evict(this, e.id);
                    envs.remove(e); Store.save(this, envs); render(); holder[0].dismiss();
                })))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    String nodeLabel(Store.Env e) {
        if (e.node != null && !e.node.trim().isEmpty()) {
            try {
                android.net.Uri u = android.net.Uri.parse(e.node.trim());
                String frag = u.getFragment();
                if (frag != null && !frag.isEmpty()) return android.net.Uri.decode(frag);
                return u.getScheme() + " 节点";
            } catch (Exception ex) { return "节点已设置"; }
        }
        if (e.proxy != null && !e.proxy.trim().isEmpty()) return "代理 " + e.proxy.trim();
        return "直连（未绑节点）";
    }
    void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }
    void openEnv(Store.Env e) {
        // 保活中的环境拉回前台不重载；没保活的冷启动
        startActivity(KeepAlive.envIntent(this, e));
    }
    EditText field(LinearLayout p, String label, String val, String hint) {
        TextView t = ui.bold(this, label, 12.5f, ui.sub);
        ui.pad(t, this, 2, 14, 0, 5);
        p.addView(t);
        EditText et = new EditText(this); et.setText(val == null ? "" : val);
        et.setHint(hint); et.setTextSize(14.5f); et.setTextColor(ui.text);
        et.setHintTextColor(ui.faint);
        et.setBackground(ui.roundStroke(ui.card, ui.line, 12, this));
        ui.pad(et, this, 13, 11, 13, 11);
        p.addView(et); return et;
    }
    /** 从一段文本里抽第一条节点链接（整段粘贴订阅/多行也能识别）。 */
    static String extractNode(String s) {
        if (s == null) return "";
        Matcher m = Pattern.compile(
            "(vless|vmess|trojan|hysteria2|hy2|ss)://[^\\s\"'<>]+",
            Pattern.CASE_INSENSITIVE).matcher(s);
        return m.find() ? m.group() : "";
    }
    String clipboardNode() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                return extractNode(t == null ? "" : t.toString());
            }
        } catch (Exception ignored) {}
        return "";
    }
    int platformIndexFor(String url) {
        if (url != null) for (int i = 0; i < PLATFORMS.length; i++)
            if (PLATFORMS[i][1].equals(url.trim())) return i;
        return PLATFORMS.length - 1; // 自定义
    }
    void edit(Store.Env existing) {
        boolean isNew = existing == null;
        Store.Env e = isNew ? new Store.Env() : existing;
        if (isNew) {
            // 默认值：名字自动编号、起始页 Hark（分组选平台时自动带出）
            e.name = "环境 " + (envs.size() + 1);
            e.url = PLATFORMS[0][1];
        }
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(ui.bg);
        ui.pad(form, this, 20, 2, 20, 10);

        // 平台下拉：选中自动填网址 + 环境名建议（名字没手改过才带）
        TextView platLabel = ui.bold(this, "平台", 12.5f, ui.sub);
        ui.pad(platLabel, this, 2, 12, 0, 5);
        form.addView(platLabel);
        Spinner platform = new Spinner(this);
        String[] platNames = new String[PLATFORMS.length];
        for (int i = 0; i < PLATFORMS.length; i++) platNames[i] = PLATFORMS[i][0];
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, platNames) {
            @Override public View getView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, cv, parent);
                t.setTextColor(ui.text); t.setTextSize(14.5f);
                ui.pad(t, MainActivity.this, 13, 11, 13, 11);
                return t;
            }
            @Override public View getDropDownView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getDropDownView(pos, cv, parent);
                t.setTextColor(ui.text); t.setTextSize(15);
                t.setBackgroundColor(ui.card);
                ui.pad(t, MainActivity.this, 16, 13, 16, 13);
                return t;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        platform.setAdapter(adapter);
        platform.setBackground(ui.roundStroke(ui.card, ui.line, 12, this));
        platform.setSelection(platformIndexFor(e.url));
        form.addView(platform);

        EditText name = field(form, "环境名", e.name, "如 wz01");
        EditText account = field(form, "账号（备注，可选）", e.account, "如 wz01@xxx");
        EditText group = field(form, "分组（可选）", e.group, "如 Hark / Muse");
        EditText url = field(form, "起始网址", e.url, "https://hark.com");
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final boolean[] nameTouched = {false};
        name.setOnFocusChangeListener((v, has) -> { if (has) nameTouched[0] = true; });
        platform.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            boolean first = true;
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (first) { first = false; return; } // 初始选中不覆盖已有值
                String[] plat = PLATFORMS[pos];
                if (!plat[1].isEmpty()) {
                    url.setText(plat[1]);
                    if (!nameTouched[0]) {
                        // 环境名建议：平台名 + 序号，如 Hark 2
                        int n = 1;
                        for (Store.Env x : envs)
                            if (x.name != null && x.name.startsWith(plat[0])) n++;
                        name.setText(plat[0] + " " + n);
                    }
                    if (group.getText().toString().trim().isEmpty())
                        group.setText(plat[0]);
                } else {
                    url.requestFocus();
                    toast("自定义平台，手动填起始网址");
                }
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });


        // 从节点库选当前节点（所有环境共用库；手填保留为例外）
        List<Store.LibNode> lib = Store.loadLib(this);
        TextView libLabel = ui.bold(this, "当前节点（从节点库选）", 12.5f, ui.sub);
        ui.pad(libLabel, this, 2, 14, 0, 5);
        form.addView(libLabel);
        Spinner libSpinner = new Spinner(this);
        List<String> libNames = new ArrayList<>();
        libNames.add("直连（不绑节点）");
        for (Store.LibNode n : lib) libNames.add(n.name);
        libNames.add("手填链接（例外）");
        ArrayAdapter<String> libAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, libNames) {
            @Override public View getView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, cv, parent);
                t.setTextColor(ui.text); t.setTextSize(14.5f);
                ui.pad(t, MainActivity.this, 13, 11, 13, 11);
                return t;
            }
            @Override public View getDropDownView(int pos, View cv, ViewGroup parent) {
                TextView t = (TextView) super.getDropDownView(pos, cv, parent);
                t.setTextColor(ui.text); t.setTextSize(15);
                t.setBackgroundColor(ui.card);
                ui.pad(t, MainActivity.this, 16, 13, 16, 13);
                return t;
            }
        };
        libAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        libSpinner.setAdapter(libAdapter);
        libSpinner.setBackground(ui.roundStroke(ui.card, ui.line, 12, this));
        int libSel = libNames.size() - 1;
        if (e.node == null || e.node.trim().isEmpty()) libSel = 0;
        else for (int i = 0; i < lib.size(); i++)
            if (lib.get(i).link.equals(e.node.trim())) libSel = i + 1;
        libSpinner.setSelection(libSel);
        form.addView(libSpinner);
        if (lib.isEmpty()) {
            TextView libHint = ui.tv(this, "节点库还是空的：回管理台底部「节点库」批量导入，之后每个环境都能下拉选。", 11.5f, ui.faint);
            ui.pad(libHint, this, 2, 5, 0, 0);
            form.addView(libHint);
        }
        EditText node = field(form, "节点链接（留空直连）", e.node, "粘贴 vless/hy2/ss/trojan 链接");
        node.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextView parseInfo = ui.tv(this, "", 12, ui.accent);
        ui.pad(parseInfo, this, 2, 5, 0, 0);
        form.addView(parseInfo);
        Runnable check = () -> {
            String s = node.getText().toString().trim();
            if (s.isEmpty()) { parseInfo.setText(""); return; }
            try {
                org.json.JSONObject o = NodeParser.parse(s);
                parseInfo.setTextColor(ui.accent);
                parseInfo.setText("✓ 已识别 " + o.optString("type") + " 节点 "
                    + o.optString("server") + ":" + o.optInt("server_port"));
            } catch (Exception ex) {
                parseInfo.setTextColor(ui.danger);
                parseInfo.setText("✗ 节点链接解析失败：" + ex.getMessage());
            }
        };
        node.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) {
                // 整段粘贴自动抽链接
                String raw = s.toString();
                String found = extractNode(raw);
                if (!found.isEmpty() && !found.equals(raw.trim())) {
                    node.setText(found);
                    node.setSelection(found.length());
                    return;
                }
                check.run();
            }
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void onTextChanged(CharSequence s,int a,int b,int c) {}
        });
        check.run();
        libSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            boolean first = true;
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (first) { first = false; return; }
                if (pos == 0) node.setText("");
                else if (pos <= lib.size()) node.setText(lib.get(pos - 1).link);
                else node.requestFocus(); // 手填
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        // 剪贴板里有节点链接：一键填入
        String clip = clipboardNode();
        if (!clip.isEmpty() && !clip.equals(e.node == null ? "" : e.node.trim())) {
            TextView paste = ui.bold(this, "⧉  填入剪贴板里的节点链接", 13, ui.accent);
            paste.setGravity(Gravity.CENTER);
            paste.setBackground(ui.ripple(ui.accentSoft, 12, this));
            ui.pad(paste, this, 12, 10, 12, 10);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.topMargin = ui.dp(this, 8); paste.setLayoutParams(pLp);
            paste.setOnClickListener(v -> { node.setText(clip); toast("已填入剪贴板节点"); });
            form.addView(paste);
        }
        // 从其他环境复制节点
        List<Store.Env> src = new ArrayList<>();
        for (Store.Env x : envs) if (x != e && hasNode(x)) src.add(x);
        if (!src.isEmpty()) {
            TextView cp = ui.bold(this, "从其他环境复制节点", 13, ui.accent);
            cp.setGravity(Gravity.CENTER);
            cp.setBackground(ui.ripple(ui.accentSoft, 12, this));
            ui.pad(cp, this, 12, 10, 12, 10);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = ui.dp(this, 8); cp.setLayoutParams(cLp);
            cp.setOnClickListener(v -> {
                String[] names = new String[src.size()];
                for (int i = 0; i < src.size(); i++)
                    names[i] = src.get(i).name + "（" + nodeLabel(src.get(i)) + "）";
                AlertDialog[] holder = new AlertDialog[1];
                AlertDialog dlg = new AlertDialog.Builder(this)
                    .setCustomTitle(ui.dialogHeader(this, "复制哪个环境的节点？",
                        ui.headerBtn(this, "关闭", 0, btn -> holder[0].dismiss())))
                    .setItems(names, (d, w) -> {
                        node.setText(src.get(w).node == null ? "" : src.get(w).node);
                        toast("已填入「" + src.get(w).name + "」的节点，保存生效");
                    }).create();
                holder[0] = dlg;
                ui.showTop(this, dlg);
            });
            form.addView(cp);
        }
        EditText proxy = field(form, "或 http/socks5 代理（节点留空时生效）", e.proxy, "http://127.0.0.1:7890");
        CheckBox fp = new CheckBox(this);
        fp.setText("指纹微扰（默认关，JS 层伪装）"); fp.setChecked(e.fingerprint);
        fp.setTextColor(ui.text); fp.setTextSize(13.5f);
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpLp.topMargin = ui.dp(this, 10); fp.setLayoutParams(fpLp);
        form.addView(fp);
        ScrollView sv = new ScrollView(this); sv.addView(form);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (int) (getResources().getDisplayMetrics().heightPixels * 0.72f)));
        AlertDialog[] holder = new AlertDialog[1];
        java.util.function.Consumer<Boolean> doSave = openAfter -> {
            String nodeText = node.getText().toString().trim();
            if (!nodeText.isEmpty()) {
                try { NodeParser.parse(nodeText); }
                catch (Exception ex) {
                    toast("节点链接不对：" + ex.getMessage());
                    return; // 不关弹窗，改好再存
                }
            }
            e.name = name.getText().toString().trim();
            if (e.name.isEmpty()) e.name = "未命名环境";
            e.account = account.getText().toString().trim();
            e.group = group.getText().toString().trim();
            e.url = url.getText().toString().trim();
            if (e.url.isEmpty()) e.url = PLATFORMS[0][1];
            if (!e.url.startsWith("http")) e.url = "https://" + e.url;
            if (!nodeText.equals(e.node == null ? "" : e.node)) e.lastIp = "";
            e.node = nodeText;
            e.proxy = proxy.getText().toString().trim();
            e.fingerprint = fp.isChecked();
            if (isNew) {
                e.id = UUID.randomUUID().toString().substring(0, 8);
                e.seed = (long) (Math.random() * 100000) + 1;
                // 槽位取占用最少的：删过环境后 size%8 会和现存环境撞槽，
                // 空槽却闲着；撞槽的两个环境不能同时开、切换要杀进程冷启。
                int[] slotUse = new int[Store.SLOT_COUNT];
                for (Store.Env x : envs) slotUse[Math.abs(x.slot) % Store.SLOT_COUNT]++;
                int best = 0;
                for (int i = 1; i < Store.SLOT_COUNT; i++) if (slotUse[i] < slotUse[best]) best = i;
                e.slot = best;
                envs.add(e);
            }
            Store.save(this, envs); render();
            holder[0].dismiss();
            toast(isNew ? "环境已建好" : "已保存");
            if (openAfter) openEnv(e);
        };
        // 保存/取消固定在弹窗顶部右上角，输入法弹起也挡不住
        List<TextView> btns = new ArrayList<>();
        btns.add(ui.headerBtn(this, "取消", 0, v -> holder[0].dismiss()));
        if (isNew) btns.add(ui.headerBtn(this, "只保存", 0, v -> doSave.accept(false)));
        btns.add(ui.headerBtn(this, isNew ? "保存并打开" : "保存", 1,
            v -> doSave.accept(isNew)));
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, isNew ? "新建环境" : "编辑环境", sv,
                btns.toArray(new TextView[0])))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }


    String libNodeName(String link) {
        try {
            android.net.Uri u = android.net.Uri.parse(link.trim());
            String frag = u.getFragment();
            if (frag != null && !frag.isEmpty()) return android.net.Uri.decode(frag);
            org.json.JSONObject o = NodeParser.parse(link.trim());
            return o.optString("type") + " " + o.optString("server") + ":" + o.optInt("server_port");
        } catch (Exception e) { return "节点"; }
    }
    /** 把一批节点链接导入节点库（去重+解析校验），返回 {新增, 重复跳过, 解析失败}。 */
    int[] importToLib(List<String> links, List<Store.LibNode> lib) {
        int added = 0, dup = 0, bad = 0;
        for (String raw : links) {
            String link = raw == null ? "" : raw.trim();
            if (link.isEmpty()) continue;
            boolean exists = false;
            for (Store.LibNode n : lib) if (n.link.equals(link)) exists = true;
            if (exists) { dup++; continue; }
            try { NodeParser.parse(link); }
            catch (Exception ex) { bad++; continue; }
            Store.LibNode n = new Store.LibNode();
            n.id = UUID.randomUUID().toString().substring(0, 8);
            n.link = link; n.name = libNodeName(link);
            lib.add(n); added++;
        }
        if (added > 0) Store.saveLib(this, lib);
        return new int[]{added, dup, bad};
    }
    String importResultText(int[] r) {
        return "导入 " + r[0] + " 个"
            + (r[1] > 0 ? "，重复跳过 " + r[1] : "")
            + (r[2] > 0 ? "，不支持/解析失败 " + r[2] : "");
    }
    /** 节点库：所有环境共用，批量导入、订阅导入、增删、改名；每环境从库里选。 */
    void nodeLibraryDialog() {
        List<Store.LibNode> lib = Store.loadLib(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(ui.bg);
        ui.pad(form, this, 20, 4, 20, 10);
        TextView tip = ui.tv(this,
            "所有环境共用这个节点库。批量粘贴多条链接导入（每行一条，"
            + "整段文本也能自动抽），或填订阅地址拉取导入（地址不保存）。"
            + "编辑环境时从下拉里选当前节点，随时可切换。",
            12.5f, ui.sub);
        tip.setLineSpacing(0, 1.35f);
        form.addView(tip);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rowsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowsLp.topMargin = ui.dp(this, 10); rows.setLayoutParams(rowsLp);
        form.addView(rows);
        Runnable[] renderRows = new Runnable[1];
        renderRows[0] = () -> {
            rows.removeAllViews();
            if (lib.isEmpty()) {
                TextView empty = ui.tv(this, "库里还没有节点，在下面批量导入。", 13, ui.faint);
                empty.setGravity(Gravity.CENTER);
                ui.pad(empty, this, 0, 18, 0, 18);
                rows.addView(empty);
                return;
            }
            for (Store.LibNode n : lib) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(ui.round(ui.card, 14, this));
                ui.pad(row, this, 14, 10, 6, 10);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = ui.dp(this, 8); row.setLayoutParams(rLp);
                LinearLayout mid = new LinearLayout(this);
                mid.setOrientation(LinearLayout.VERTICAL);
                mid.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView nm = ui.bold(this, n.name, 14.5f, ui.text);
                nm.setSingleLine(true); nm.setEllipsize(TextUtils.TruncateAt.END);
                mid.addView(nm);
                String server = "";
                try {
                    org.json.JSONObject o = NodeParser.parse(n.link);
                    server = o.optString("type") + " · " + o.optString("server")
                        + ":" + o.optInt("server_port");
                } catch (Exception ignored) { server = "链接异常"; }
                TextView sv2 = ui.tv(this, server, 11.5f, ui.sub);
                LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                svLp.topMargin = ui.dp(this, 2); sv2.setLayoutParams(svLp);
                mid.addView(sv2);
                row.addView(mid);
                TextView del = ui.tv(this, "删除", 13, ui.danger);
                del.setGravity(Gravity.CENTER);
                del.setBackground(ui.ripple(Color.TRANSPARENT, 12, this));
                ui.pad(del, this, 12, 10, 12, 10);
                del.setOnClickListener(v -> {
                    lib.remove(n); Store.saveLib(this, lib);
                    renderRows[0].run(); toast("已从库里删除「" + n.name + "」");
                });
                row.addView(del);
                ui.pressable(row, 14, this);
                row.setOnClickListener(v -> {
                    EditText rename = new EditText(this);
                    rename.setText(n.name); rename.setSelectAllOnFocus(true);
                    rename.setTextSize(14.5f); rename.setTextColor(ui.text);
                    rename.setBackground(ui.roundStroke(ui.card, ui.line, 12, this));
                    ui.pad(rename, this, 13, 11, 13, 11);
                    LinearLayout renameBox = new LinearLayout(this);
                    renameBox.setOrientation(LinearLayout.VERTICAL);
                    renameBox.setBackgroundColor(ui.bg);
                    ui.pad(renameBox, this, 20, 16, 20, 18);
                    renameBox.addView(rename);
                    AlertDialog[] holder = new AlertDialog[1];
                    AlertDialog dlg = new AlertDialog.Builder(this)
                        .setView(ui.dialogShell(this, "节点改名", renameBox,
                            ui.headerBtn(this, "取消", 0, btn -> holder[0].dismiss()),
                            ui.headerBtn(this, "保存", 1, btn -> {
                                String t = rename.getText().toString().trim();
                                if (!t.isEmpty()) { n.name = t; Store.saveLib(this, lib); renderRows[0].run(); }
                                holder[0].dismiss();
                            })))
                        .create();
                    holder[0] = dlg;
                    ui.showTop(this, dlg);
                    rename.requestFocus();
                });
                rows.addView(row);
            }
        };
        renderRows[0].run();
        EditText importBox = field(form, "批量导入（多条链接一起粘）", "",
            "vless://…\nhy2://…\nss://…");
        importBox.setMinLines(3);
        importBox.setGravity(Gravity.TOP);
        TextView importBtn = ui.bold(this, "批量导入到节点库", 14, ui.accentText);
        importBtn.setGravity(Gravity.CENTER);
        importBtn.setBackground(ui.ripple(ui.accent, 14, this));
        ui.pad(importBtn, this, 12, 12, 12, 12);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.topMargin = ui.dp(this, 10); importBtn.setLayoutParams(iLp);
        importBtn.setOnClickListener(v -> {
            List<String> links = SubscriptionImporter.extractLinks(importBox.getText().toString());
            if (links.isEmpty()) { toast("没识别到节点链接"); return; }
            int[] r = importToLib(links, lib);
            if (r[0] > 0) { renderRows[0].run(); importBox.setText(""); }
            toast(importResultText(r));
        });
        form.addView(importBtn);
        // 订阅导入：填地址拉取一次导入，地址不保存、不自动更新（与电脑版一致）
        EditText subBox = field(form, "订阅导入（地址不保存，导入一次即完）", "",
            "https://…/sub?token=…");
        subBox.setSingleLine(true);
        subBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextView subBtn = ui.bold(this, "拉取订阅并导入节点库", 14, ui.accent);
        subBtn.setGravity(Gravity.CENTER);
        subBtn.setBackground(ui.ripple(ui.accentSoft, 14, this));
        ui.pad(subBtn, this, 12, 12, 12, 12);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = ui.dp(this, 10); subBtn.setLayoutParams(sLp);
        subBtn.setOnClickListener(v -> {
            String url = subBox.getText().toString().trim();
            if (url.isEmpty()) { toast("先填订阅地址"); return; }
            subBtn.setEnabled(false);
            subBtn.setText("正在拉取订阅…");
            new Thread(() -> {
                try {
                    String content = SubscriptionImporter.fetch(url);
                    List<String> links = SubscriptionImporter.extractLinks(content);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        subBtn.setEnabled(true);
                        subBtn.setText("拉取订阅并导入节点库");
                        if (links.isEmpty()) {
                            toast("订阅里没解析到节点链接（格式可能不支持）");
                            return;
                        }
                        int[] r = importToLib(links, lib);
                        if (r[0] > 0) renderRows[0].run();
                        subBox.setText("");
                        toast("订阅" + importResultText(r));
                    });
                } catch (Exception ex) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        subBtn.setEnabled(true);
                        subBtn.setText("拉取订阅并导入节点库");
                        toast(ex.getMessage() == null ? "订阅拉取失败" : ex.getMessage());
                    });
                }
            }).start();
        });
        form.addView(subBtn);
        String clip = clipboardNode();
        if (!clip.isEmpty()) {
            TextView paste = ui.bold(this, "⧉  填入剪贴板里的节点链接", 13, ui.accent);
            paste.setGravity(Gravity.CENTER);
            paste.setBackground(ui.ripple(ui.accentSoft, 12, this));
            ui.pad(paste, this, 12, 10, 12, 10);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.topMargin = ui.dp(this, 8); paste.setLayoutParams(pLp);
            paste.setOnClickListener(v -> importBox.setText(clip));
            form.addView(paste);
        }
        ScrollView sv = new ScrollView(this); sv.addView(form);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (int) (getResources().getDisplayMetrics().heightPixels * 0.74f)));
        AlertDialog[] holder = new AlertDialog[1];
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "节点库（" + lib.size() + " 个）", sv,
                ui.headerBtn(this, "导入", 0, v -> importBtn.performClick()),
                ui.headerBtn(this, "完成", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    @Override public void onBackPressed() {
        // 先清搜索/筛选，再退出，符合直觉
        if (!query.isEmpty() || !"全部".equals(platformFilter)) {
            search.setText(""); platformFilter = "全部"; render();
            return;
        }
        if (immersive) { toggleFullscreen(false); return; }
        super.onBackPressed();
    }

    // ---- IP 风险检测：按平台分别分析共用与时长（Muse 归 Muse、Hark 归 Hark）----
    void ipRiskDialog() {
        envs = Store.load(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setBackgroundColor(ui.bg);
        ui.pad(form, this, 20, 6, 20, 14);
        ScrollView sv = new ScrollView(this); sv.addView(form);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (int) (getResources().getDisplayMetrics().heightPixels * 0.76f)));
        AlertDialog[] holder = new AlertDialog[1];
        TextView refreshBtn = ui.headerBtn(this, "刷新全部", 0, v -> refreshAllIps(form, v));
        AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, "IP 风险检测", sv,
                refreshBtn,
                ui.headerBtn(this, "完成", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        renderRisk(form);
        ui.showTop(this, dlg);
    }
    void renderRisk(LinearLayout form) {
        form.removeAllViews();
        ipSegs = IpRisk.load(this);
        long now = System.currentTimeMillis();
        TextView tip = ui.tv(this,
            "打开环境时自动检测出口 IP 并记录；同平台多个环境共用同一 IP 会标红。"
            + "点右上角「刷新全部」逐个环境重新检测（经各自节点）。", 12.5f, ui.sub);
        tip.setLineSpacing(0, 1.35f);
        form.addView(tip);
        if (envs.isEmpty()) {
            TextView empty = ui.tv(this, "还没有环境。", 13, ui.faint);
            ui.pad(empty, this, 0, 20, 0, 0);
            form.addView(empty);
            return;
        }
        // 按平台分段
        LinkedHashMap<String, List<Store.Env>> byPlat = new LinkedHashMap<>();
        for (String[] plat : PLATFORMS) byPlat.put(plat[0], new ArrayList<>());
        for (Store.Env e : envs) byPlat.get(BrowserActivity.platformOf(e)).add(e);
        boolean anyShared = false;
        for (Map.Entry<String, List<Store.Env>> en : byPlat.entrySet()) {
            List<Store.Env> group = en.getValue();
            if (group.isEmpty()) continue;
            // 只在同类账号内按 IP 分组找共用（自定义按域名再分，跨类别共用不标红）
            Map<String, List<Store.Env>> byIp = new LinkedHashMap<>();
            for (Store.Env e : group)
                if (e.lastIp != null && !e.lastIp.trim().isEmpty())
                    byIp.computeIfAbsent(BrowserActivity.categoryOf(e) + "|" + e.lastIp.trim(),
                        k -> new ArrayList<>()).add(e);
            int sharedGroups = 0;
            for (List<Store.Env> g : byIp.values()) if (g.size() > 1) sharedGroups++;
            if (sharedGroups > 0) anyShared = true;
            TextView head = ui.bold(this, en.getKey() + "（" + group.size() + " 个环境"
                + (sharedGroups > 0 ? " · ⚠ " + sharedGroups + " 组共用 IP" : " · 无共用") + "）",
                15, sharedGroups > 0 ? ui.danger : ui.text);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.topMargin = ui.dp(this, 18); hLp.bottomMargin = ui.dp(this, 6);
            head.setLayoutParams(hLp);
            form.addView(head);
            // 共用组先列
            for (Map.Entry<String, List<Store.Env>> ipEn : byIp.entrySet()) {
                List<Store.Env> g = ipEn.getValue();
                if (g.size() < 2) continue;
                long since = IpRisk.sharedSince(ipSegs, g);
                // 同一账号重点提示
                Set<String> keys = new HashSet<>(); boolean sameAccount = false;
                for (Store.Env e : g) {
                    String k = IpRisk.accountKey(e);
                    if (k != null && !keys.add(k)) sameAccount = true;
                }
                StringBuilder names = new StringBuilder();
                for (Store.Env e : g) {
                    if (names.length() > 0) names.append("、");
                    names.append(e.name);
                    if (!e.account.isEmpty()) names.append("（").append(e.account).append("）");
                }
                TextView warn = ui.tv(this,
                    "⚠ 共用 IP " + g.get(0).lastIp.trim() + "：" + names
                    + (since > 0 ? "\n共用已持续 " + IpRisk.fmtDuration(now - since)
                        + "（自 " + IpRisk.fmtTime(since) + "）" : "")
                    + (sameAccount ? "\n⚠ 其中有同一账号在多个环境共用此 IP，风险最高" : ""),
                    13, ui.danger);
                warn.setLineSpacing(0, 1.4f);
                warn.setBackground(ui.round(ui.dark ? Color.rgb(58,30,28) : Color.rgb(253,232,230), 12, this));
                ui.pad(warn, this, 13, 10, 13, 10);
                LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                wLp.bottomMargin = ui.dp(this, 8); warn.setLayoutParams(wLp);
                form.addView(warn);
            }
            // 每环境一行详情：当前 IP / 持续 / 最近变化 / 频繁变化提示
            for (Store.Env e : group) {
                IpRisk.Seg cur = IpRisk.currentSeg(ipSegs, e.id);
                int changes24 = IpRisk.changesSince(ipSegs, e.id, now - 24L * 3600 * 1000);
                int changes7d = IpRisk.changesSince(ipSegs, e.id, now - 7L * 24 * 3600 * 1000);
                boolean shared = sharedSamePlatform(e).size() > 0;
                StringBuilder line = new StringBuilder();
                line.append(e.name);
                if (!e.account.isEmpty()) line.append(" · ").append(e.account);
                line.append("\n");
                if (e.lastIp == null || e.lastIp.trim().isEmpty())
                    line.append("出口 IP 未检测（打开一次环境或点刷新全部）");
                else {
                    line.append("出口 ").append(e.lastIp.trim());
                    if (cur != null && cur.ip.equals(e.lastIp.trim())) {
                        line.append(" · 已持续 ").append(IpRisk.fmtDuration(now - cur.start));
                        line.append(" · 最近检测 ").append(IpRisk.fmtTime(cur.lastSeen));
                        if (!cur.region.isEmpty()) line.append(" · ").append(cur.region);
                    }
                }
                List<IpRisk.Seg> hist = IpRisk.segsOf(ipSegs, e.id);
                if (hist.size() > 1) {
                    line.append("\n历史 IP ").append(hist.size()).append(" 段：");
                    int from = Math.max(0, hist.size() - 3);
                    for (int i = hist.size() - 1; i >= from; i--) {
                        IpRisk.Seg sg = hist.get(i);
                        if (i < hist.size() - 1) line.append("；");
                        line.append(sg.ip).append("（")
                            .append(IpRisk.fmtDuration(sg.durationMs(now))).append("）");
                    }
                }
                if (changes24 >= 3 || changes7d >= 6)
                    line.append("\n⚠ IP 变化频繁：24 小时换了 ").append(changes24)
                        .append(" 次，7 天换了 ").append(changes7d).append(" 次");
                TextView row = ui.tv(this, line.toString(), 12.5f, shared ? ui.danger : ui.text);
                row.setLineSpacing(0, 1.4f);
                row.setBackground(ui.round(ui.card, 12, this));
                ui.pad(row, this, 13, 10, 13, 10);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = ui.dp(this, 8); row.setLayoutParams(rLp);
                form.addView(row);
            }
        }
        if (!anyShared) {
            TextView ok = ui.tv(this, "✓ 各平台内暂未发现共用出口 IP（基于最近一次检测）。", 13, ui.accent);
            LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            okLp.topMargin = ui.dp(this, 16); ok.setLayoutParams(okLp);
            form.addView(ok);
        }
    }
    /** 逐个环境经各自节点/代理重新检测出口 IP（临时端口起 sing-box，测完即关）。 */
    void refreshAllIps(LinearLayout form, View btn) {
        if (envs.isEmpty()) { toast("没有环境"); return; }
        btn.setEnabled(false);
        toast("正在逐个检测 " + envs.size() + " 个环境…");
        new Thread(() -> {
            int ok = 0, fail = 0;
            List<Store.Env> snapshot = new ArrayList<>(envs);
            for (int i = 0; i < snapshot.size(); i++) {
                Store.Env e = snapshot.get(i);
                try {
                    String[] r = detectEnvIp(e, 18300 + i);
                    IpRisk.record(this, e.id, r[0], r[1]);
                    // 写回 lastIp（重新加载防覆盖其他进程的改动）
                    List<Store.Env> fresh = Store.load(this);
                    for (Store.Env x : fresh) if (x.id.equals(e.id)) x.lastIp = r[0];
                    Store.save(this, fresh);
                    ok++;
                } catch (Exception ex) { fail++; }
            }
            int okF = ok, failF = fail;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                btn.setEnabled(true);
                envs = Store.load(this);
                render();
                renderRisk(form);
                toast("检测完成：成功 " + okF + " 个" + (failF > 0 ? "，失败 " + failF + " 个" : ""));
            });
        }).start();
    }
    /** 经某环境出口查 IP，返回 {ip, region}。绑节点临时起 sing-box。 */
    String[] detectEnvIp(Store.Env e, int port) throws Exception {
        if (e.node != null && !e.node.trim().isEmpty()) {
            String cfg = NodeParser.config(e.node.trim(), port);
            File dir = new File(getFilesDir(), "iprisk_tmp");
            dir.mkdirs();
            File cfgFile = new File(dir, "config_" + port + ".json");
            java.nio.file.Files.write(cfgFile.toPath(),
                cfg.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String bin = getApplicationInfo().nativeLibraryDir + "/libsingbox.so";
            Process proc = new ProcessBuilder(bin, "run", "-c", cfgFile.getAbsolutePath(),
                "-D", dir.getAbsolutePath())
                .redirectErrorStream(true)
                .redirectOutput(new File(dir, "singbox.log")).start();
            try {
                boolean up = false;
                for (int i = 0; i < 40 && !up; i++) {
                    Thread.sleep(250);
                    try (java.net.Socket sk = new java.net.Socket()) {
                        sk.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
                        up = true;
                    } catch (Exception ignored) {}
                }
                if (!up) throw new Exception("节点启动失败");
                IpRisk.Result r = IpRisk.query(new java.net.Proxy(
                    java.net.Proxy.Type.HTTP, new java.net.InetSocketAddress("127.0.0.1", port)));
                return new String[]{r.ip, r.region};
            } finally { proc.destroy(); }
        }
        java.net.Proxy px = null;
        if (e.proxy != null && !e.proxy.trim().isEmpty()) {
            java.net.URI u = new java.net.URI(e.proxy.trim());
            java.net.Proxy.Type t = "socks5".equalsIgnoreCase(u.getScheme())
                || "socks".equalsIgnoreCase(u.getScheme())
                ? java.net.Proxy.Type.SOCKS : java.net.Proxy.Type.HTTP;
            px = new java.net.Proxy(t, new java.net.InetSocketAddress(
                u.getHost(), u.getPort() > 0 ? u.getPort() : 8080));
        }
        IpRisk.Result r = IpRisk.query(px);
        return new String[]{r.ip, r.region};
    }
    /** 点图标回来（冷启动 onCreate / 热启动 onNewIntent）时，最后活跃
        界面是某个环境就恢复那个环境，不落管理台主菜单；明确回过管理台
        的（last_surface=main）不转发。保活关了、环境已删、超过保活时长
        且进程已不在的，也不转发。管理台内部打开（回管理台按钮）无
        ACTION_MAIN，不走这里。 */
    String resumeEnvForLauncher(Intent it) {
        if (it == null || !Intent.ACTION_MAIN.equals(it.getAction())) return null;
        KeepAlive.Settings ks = KeepAlive.loadSettings(this);
        if (ks.minutes == 0) return null;
        KeepAlive.LastSurface ls = KeepAlive.lastSurface(this);
        if (!"env".equals(ls.surface) || ls.envId.isEmpty()) return null;
        boolean exists = false;
        for (Store.Env e : Store.load(this)) if (e.id.equals(ls.envId)) exists = true;
        if (!exists) return null;
        if (ks.minutes > 0 && System.currentTimeMillis() - ls.ts > ks.minutes * 60000L
                && !KeepAlive.isKept(this, ls.envId)) return null;
        return ls.envId;
    }
    @Override protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        pendingResumeEnvId = resumeEnvForLauncher(it);
    }
    @Override protected void onResume() {
        super.onResume();
        if (pendingResumeEnvId != null) {
            String id = pendingResumeEnvId; pendingResumeEnvId = null;
            for (Store.Env e : Store.load(this))
                if (e.id.equals(id)) { startActivity(KeepAlive.envIntent(this, e)); return; }
        }
        KeepAlive.markMain(this); // 管理台真正在前台：图标回来停这里
        KeepAlive.enforce(this, null); // 到期/超量的后台保活回收
        envs = Store.load(this); // 验IP写回的出口IP等
        if (list != null) render();
    }
}
