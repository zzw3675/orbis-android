package com.xiaojia.profilebrowser;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.*;
import android.webkit.*;
import android.Manifest;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.view.ViewGroup;
import android.widget.*;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

// 每环境一个独立进程（Manifest 里 :env0~:env7），进程启动后先
// setDataDirectorySuffix 再创建 WebView，Cookie/登录态按环境隔离。
public class BrowserActivity extends Activity {
    WebView web; Process singbox; String envId, nodeLink, proxy, startUrl;
    boolean fingerprint; long seed; int localPort;
    TextView status; Ui ui; ProgressBar progress; View statusDot;
    TextView verifyBtn; boolean verifying; String envName, envAccount;
    PermissionRequest pendingPerm;
    Runnable pendingDownload; // API26-28 等存储权限的下载
    String blobToken; long blobTokenAt; DownloadHelper.BlobSaver blobSaver; boolean blobToGallery;
    // 页面内保存兜底的上下文：失败后决定走选图/复制链接，不再只报一句 fetch 失败
    String pageSaveUrl, pageSaveName, pageSaveMime; boolean pageSaveLast;
    ValueCallback<Uri[]> fileCallback;
    Uri captureUri;
    View customView; WebChromeClient.CustomViewCallback customCb;
    FrameLayout fullscreenBox;
    View topBar, addrBar, footBar, footLineView; TextView fullBtn;
    boolean immersive;
    // 全屏悬浮「切换环境」按钮：全屏时顶/底栏都藏了，切换按钮单独
    // 悬浮常驻（可拖动，位置按屏幕比例记住，各环境进程共用一份）
    TextView fsSwapBtn;
    int proxyGen; // 切换节点时递增，旧的启动线程结果作废
    int slot; boolean resumed; TextView nameTv, accBtn;
    android.content.BroadcastReceiver evictReceiver;
    // 保活到期自回收：切到后台后按设置时长计时，到期关本环境释放内存
    final Runnable keepAliveExpiry = new Runnable() {
        @Override public void run() {
            if (resumed || isFinishing() || isDestroyed()) return;
            // 设置可能中途改过：按当前时长和切走时间重新核对，没到期就续计时
            int minutes = KeepAlive.loadSettings(BrowserActivity.this).minutes;
            if (minutes < 0) return; // 改成一直保活
            if (minutes > 0) {
                KeepAlive.Entry e = KeepAlive.entry(BrowserActivity.this, envId);
                long last = e == null ? 0 : e.lastActive;
                long remain = last + minutes * 60000L - System.currentTimeMillis();
                if (remain > 1000) {
                    flushHandler.postDelayed(this, remain);
                    return;
                }
            }
            finish();
        }
    };
    // 页面连接看门狗：主框架长时间没加载完就弹重试/切节点，不无限转圈
    boolean pageFinished; String loadingUrl; int connDialogGen = -1;
    final Runnable loadWatchdog = () -> {
        if (pageFinished || isFinishing() || isDestroyed()) return;
        showConnProblem("连接超时",
            "页面 25 秒还没连上，可能是节点出口不通或网络太慢。\n"
            + "可以重试、换个节点，或继续等一会儿。",
            loadingUrl == null ? startUrl : loadingUrl);
    };
    // Muse 云浏览器预览兼容：muse.ai 页面内嵌浏览器任务预览，
    // 靠 WebSocket/SSE 长连接 + iframe。WebView 默认 UA 带 wv 标记、
    // 不支持新窗口、注入钩子都可能让预览一直「正在加载浏览器任务」。
    boolean museCompat; boolean museWarned;
    // 诊断日志：控制台/子资源错误/请求主机以前全被吞，预览卡住无从查起
    final java.util.List<String> diagLog =
        java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    final java.util.Set<String> diagHosts =
        java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    WebView popupWeb; FrameLayout popupBox; String diagJsResult;
    void logDiag(String m) {
        synchronized (diagLog) {
            diagLog.add(new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.ROOT).format(new java.util.Date()) + " " + m);
            while (diagLog.size() > 60) diagLog.remove(0);
        }
    }
    static boolean isMuseUrl(String url) {
        if (url == null) return false;
        try {
            String h = new java.net.URI(url).getHost();
            return h != null && (h.equals("muse.ai") || h.endsWith(".muse.ai"));
        } catch (Exception e) { return url.contains("muse.ai"); }
    }
    final Runnable musePreviewWatchdog = () -> {
        if (!museCompat || museWarned || isFinishing() || isDestroyed() || web == null) return;
        web.evaluateJavascript(
            "(function(){try{var t=document.body?document.body.innerText:'';"
            + "return (t.indexOf('正在加载浏览器任务')>=0||t.indexOf('正在准备浏览器预览')>=0)?'stuck':'ok';}"
            + "catch(e){return 'ok';}})()",
            v -> {
                if (v != null && v.contains("stuck") && !museWarned) {
                    museWarned = true;
                    showConnProblem("云浏览器预览没加载出来",
                        "Muse 页面打开了，但浏览器任务预览 20 秒还没出来。"
                        + "\n换个节点，或重试刷新。还不行点底栏「更多→云浏览器诊断」"
                        + "跑一次，结果复制发给小葭。",
                        web.getUrl() == null ? startUrl : web.getUrl());
                }
            });
    };
    static String suffixEnvId; // 本进程已绑定的数据目录环境（setDataDirectorySuffix 每进程只能调一次）
    static int renderCrashes; // 本进程渲染崩溃次数，防恢复死循环
    static int activityGen; // 本进程 Activity 代次：延迟杀进程前核对，防误杀快速重进的新会话
    int myGen;
    final android.os.Handler flushHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    // SPA 登录常在页面加载完之后才写 Cookie/localStorage，延迟再落一次盘
    final Runnable delayedFlush = this::flushLoginState;
    // 前台定期落盘：防系统回收/闪退时丢刚登录的登录态
    final Runnable periodicFlush = new Runnable() {
        @Override public void run() {
            flushLoginState();
            flushHandler.postDelayed(this, 10000);
        }
    };

    /** 登录态强制落盘。CookieManager.flush() 同步阻塞到写完为止；
        旧版全程没 flush，刚登录就切环境/回管理台，onDestroy 立刻
        killProcess，未落盘的 Cookie 就被冲掉，回来要重登。 */
    void flushLoginState() {
        try { CookieManager.getInstance().flush(); }
        catch (Exception e) { CrashLog.record(this, "Cookie flush 失败", e); }
    }
    /** 离开本环境前：先让 WebView 进入暂停（触发 DOM storage 提交），
        再同步 flush Cookie。只 flush Cookie 不够，Hark 等 SPA 的登录
        token 常在 localStorage/IndexedDB，异步写没落盘就杀进程必掉登录。 */
    void prepareLeave() {
        try { if (web != null && !museCompat) web.onPause(); } catch (Exception ignored) {}
        flushLoginState();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        CrashLog.install(this);
        Intent it = getIntent();
        envId = it.getStringExtra("id"); if (envId == null) envId = "default";
        String name = it.getStringExtra("name");
        nodeLink = it.getStringExtra("node"); proxy = it.getStringExtra("proxy");
        startUrl = it.getStringExtra("url"); if (startUrl == null || startUrl.isEmpty()) startUrl = "https://hark.com";
        fingerprint = it.getBooleanExtra("fingerprint", false);
        seed = it.getLongExtra("seed", 1);
        slot = it.getIntExtra("slot", 0);
        localPort = 18100 + slot;
        // 必须在任何 WebView 创建前调用，且每进程只能调一次。
        // 环境进程被系统缓存复用时（返回管理台再进、深色模式切换重建等）
        // 重复调用会直接 IllegalStateException 闪退，这里守住：
        // 同环境复用直接跳过；不同环境占用同一槽位进程则杀进程冷启动，
        // 保证登录态隔离不串。
        if (suffixEnvId == null) {
            try { WebView.setDataDirectorySuffix("env_" + envId); suffixEnvId = envId; }
            catch (IllegalStateException e) {
                // 数据目录已被别的后缀占用还硬进 = 登录态串号。冷启动重试一次；
                // 已重试过还冲突才放行，避免重启死循环。
                CrashLog.record(this, "setDataDirectorySuffix 冲突", e);
                if (!it.getBooleanExtra("suffixRetry", false)) {
                    Intent again = new Intent(getIntent());
                    again.putExtra("suffixRetry", true);
                    relaunchViaTrampoline(again);
                    return;
                }
                suffixEnvId = envId;
            }
        } else if (!suffixEnvId.equals(envId)) {
            CrashLog.record(this, "环境进程复用冲突 suffix=" + suffixEnvId + " env=" + envId, null);
            relaunchViaTrampoline(new Intent(getIntent()));
            return;
        }

        myGen = ++activityGen;
        ui = new Ui(this);
        ui.statusBar(this);
        envName = (name == null || name.trim().isEmpty()) ? "环境" : name;
        envAccount = it.getStringExtra("account");
        if (envAccount == null) envAccount = "";
        envAccount = envAccount.trim();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);
        // 顶栏：返回管理台 + 头像 + 环境名/状态 + 切换
        LinearLayout bar = new LinearLayout(this); topBar = bar;
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(ui.navBg);
        ui.pad(bar, this, 6, 8, 10, 8);
        TextView back = ui.tv(this, "‹", 30, ui.text);
        back.setGravity(Gravity.CENTER);
        back.setBackground(ui.ripple(Color.TRANSPARENT, 20, this));
        back.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,42), ui.dp(this,44)));
        back.setContentDescription("返回管理台");
        back.setOnClickListener(v -> goManagement());
        bar.addView(back);
        TextView av = ui.bold(this,
            envName.substring(0, 1).toUpperCase(java.util.Locale.ROOT), 15, Color.WHITE);
        av.setGravity(Gravity.CENTER);
        av.setBackground(ui.round(Ui.avatarColor(envName), 11, this));
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(ui.dp(this,36), ui.dp(this,36));
        avLp.rightMargin = ui.dp(this, 10); av.setLayoutParams(avLp);
        bar.addView(av);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        nameTv = ui.bold(this, envName, 15, ui.text);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titles.addView(nameTv);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        statusDot.setBackground(ui.oval(ui.warn));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(ui.dp(this,7), ui.dp(this,7));
        dotLp.rightMargin = ui.dp(this, 5); statusDot.setLayoutParams(dotLp);
        statusRow.addView(statusDot);
        status = new TextView(this);
        status.setTextColor(ui.sub); status.setTextSize(11.5f);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusRow.addView(status);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = ui.dp(this, 2); statusRow.setLayoutParams(srLp);
        titles.addView(statusRow);
        bar.addView(titles);
        if (!envAccount.isEmpty()) {
            accBtn = ui.tv(this, "⧉ " + envAccount, 12, ui.accent);
            accBtn.setSingleLine(true);
            accBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            accBtn.setGravity(Gravity.CENTER);
            accBtn.setBackground(ui.ripple(ui.accentSoft, 16, this));
            ui.pad(accBtn, this, 10, 8, 10, 8);
            LinearLayout.LayoutParams accLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            accLp.rightMargin = ui.dp(this, 8);
            accBtn.setMaxWidth(ui.dp(this, 128));
            accBtn.setLayoutParams(accLp);
            accBtn.setContentDescription("复制账号");
            accBtn.setOnClickListener(v -> copyAccount());
            bar.addView(accBtn);
        }
        TextView fullTop = ui.tv(this, "⛶", 19, ui.accent);
        fullTop.setGravity(Gravity.CENTER);
        fullTop.setBackground(ui.ripple(ui.accentSoft, 20, this));
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(ui.dp(this,42), ui.dp(this,42));
        ftLp.rightMargin = ui.dp(this, 8); fullTop.setLayoutParams(ftLp);
        fullTop.setContentDescription("全屏显示（藏上下栏）");
        fullTop.setOnClickListener(v -> toggleFullscreen(!immersive));
        bar.addView(fullTop);
        // 顶栏切换 = 切换环境（底栏「切IP」是切换节点，两者分工）
        TextView swap = ui.tv(this, "▦", 19, ui.accent);
        swap.setGravity(Gravity.CENTER);
        swap.setBackground(ui.ripple(ui.accentSoft, 20, this));
        swap.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,42), ui.dp(this,42)));
        swap.setContentDescription("切换环境（长按切下一个环境）");
        swap.setOnClickListener(v -> switchEnv());
        swap.setOnLongClickListener(v -> { switchNext(); return true; });
        bar.addView(swap);
        root.addView(bar);
        // 地址栏：后退/前进 + 胶囊地址 + 刷新
        LinearLayout addr = new LinearLayout(this); addrBar = addr;
        addr.setOrientation(LinearLayout.HORIZONTAL);
        addr.setGravity(Gravity.CENTER_VERTICAL);
        addr.setBackgroundColor(ui.navBg);
        ui.pad(addr, this, 8, 2, 10, 10);
        EditText urlBox = new EditText(this);
        urlBox.setText(startUrl); urlBox.setSingleLine(true); urlBox.setTextSize(13.5f);
        urlBox.setTextColor(ui.text); urlBox.setHintTextColor(ui.faint);
        urlBox.setHint("输入网址");
        urlBox.setBackground(ui.round(ui.chip, 20, this));
        ui.pad(urlBox, this, 15, 10, 15, 10);
        urlBox.setSelectAllOnFocus(true);
        urlBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        urlBox.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        addr.addView(toolBtn(ui, "‹", v -> { if (web.canGoBack()) web.goBack(); }));
        addr.addView(toolBtn(ui, "›", v -> { if (web.canGoForward()) web.goForward(); }));
        addr.addView(urlBox);
        addr.addView(toolBtn(ui, "↻", v -> web.reload()));
        root.addView(addr);
        // 加载进度条
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        progress.setProgressBackgroundTintList(
            android.content.res.ColorStateList.valueOf(Color.TRANSPARENT));
        progress.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(this, 2.5f)));
        progress.setVisibility(View.GONE);
        root.addView(progress);
        urlBox.setOnEditorActionListener((v, a, e2) -> {
            String u = urlBox.getText().toString().trim();
            if (!u.startsWith("http")) u = "https://" + u;
            web.loadUrl(u);
            urlBox.clearFocus();
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(urlBox.getWindowToken(), 0);
            return true;
        });

        web = new WebView(this);
        installBlobHookEarly(web);
        web.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true); s.setSupportZoom(true); s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false); s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setLoadsImagesAutomatically(true); s.setBlockNetworkImage(false);
        s.setBlockNetworkLoads(false); s.setGeolocationEnabled(true);
        // ServiceWorker：默认开，但显式放行内容访问+缓存，防预览 SW 被拦
        try {
            android.webkit.ServiceWorkerController swc =
                android.webkit.ServiceWorkerController.getInstance();
            swc.getServiceWorkerWebSettings().setAllowContentAccess(true);
            swc.getServiceWorkerWebSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
            swc.setServiceWorkerClient(new android.webkit.ServiceWorkerClient() {
                @Override public WebResourceResponse shouldInterceptRequest(
                        WebResourceRequest r) {
                    if (r != null && r.getUrl() != null && r.getUrl().getHost() != null)
                        diagHosts.add(r.getUrl().getHost());
                    return null; // 默认网络行为，只记录不拦截
                }
            });
        } catch (Exception e) { logDiag("ServiceWorker 设置失败: " + e.getMessage()); }
        s.setAllowFileAccess(true); s.setAllowContentAccess(true);
        // 新窗口支持：window.open/target=_blank 以前静默失败，
        // Muse 预览/控制浏览器可能走新窗口。onCreateWindow 里同页打开。
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // 混合内容兼容模式（https 页嵌 http/ws 预览资源不直接拦死）
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        try { s.setSafeBrowsingEnabled(false); } catch (Exception ignored) {}
        // UA 去掉 WebView 的 wv/Version 标记，按 Chrome 呈现，
        // 免得站点把 WebView 当低能力客户端降级长连接预览。
        try {
            String ua = s.getUserAgentString();
            if (ua != null) s.setUserAgentString(
                ua.replace("; wv", "").replaceAll("Version/[0-9.]+ ", ""));
        } catch (Exception ignored) {}
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap fav) {
                progress.setVisibility(View.VISIBLE);
                progress.setIndeterminate(true);
                if (!urlBox.hasFocus()) urlBox.setText(url);
                museCompat = isMuseUrl(url);
                if (museCompat) {
                    // muse.ai 兼容：放行混合内容预览资源、第三方 Cookie。
                    // blob 缓存钩子照常注入（v0.4.15/16 关掉它导致 Muse
                    // 图片保存回归：下载 blob 被站点立刻 revoke，fetch/XHR
                    // 全挂）。钩子只是被动缓存 Blob 引用，不改 revoke 语义、
                    // 不碰长连接/iframe，预览不受影响；指纹扰动仍关。
                    v.getSettings().setMixedContentMode(
                        WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                    CookieManager.getInstance().setAcceptThirdPartyCookies(v, true);
                    museWarned = false;
                    injectBlobHook(v);
                } else {
                    v.getSettings().setMixedContentMode(
                        WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                    injectBlobHook(v);
                }
                // 连接看门狗：主框架 25 秒没加载完弹重试/切节点，不无限转圈
                pageFinished = false; loadingUrl = url;
                flushHandler.removeCallbacks(loadWatchdog);
                flushHandler.postDelayed(loadWatchdog, 25000);
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest req,
                    WebResourceError err) {
                if (req != null && !req.isForMainFrame()) {
                    // 子资源失败不弹窗，但记进诊断日志（预览 WS/iframe 资源常死在这）
                    if (museCompat && req.getUrl() != null)
                        logDiag("子资源失败 " + req.getUrl() + " "
                            + (err == null ? "" : err.getDescription()));
                    return;
                }
                if (req == null) return;
                pageFinished = true;
                flushHandler.removeCallbacks(loadWatchdog);
                progress.setVisibility(View.GONE);
                String desc = err == null ? "" : String.valueOf(err.getDescription());
                String url = req.getUrl() == null ? startUrl : req.getUrl().toString();
                showConnProblem("页面连不上",
                    "连接失败" + (desc.isEmpty() || "null".equals(desc) ? "" : "：" + desc)
                    + "\n可能是节点出口不通。可以重试、换个节点，或继续等。",
                    url);
            }
            @Override public WebResourceResponse shouldInterceptRequest(
                    WebView v, WebResourceRequest r) {
                // 只记录请求主机（诊断用，看预览到底连了哪些域名），不拦截
                try {
                    if (r != null && r.getUrl() != null && r.getUrl().getHost() != null)
                        diagHosts.add(r.getUrl().getHost());
                } catch (Exception ignored) {}
                return null;
            }
            @Override public void onReceivedHttpError(WebView v,
                    WebResourceRequest r, WebResourceResponse resp) {
                if (r != null && r.getUrl() != null && resp != null
                        && (r.isForMainFrame() || museCompat))
                    logDiag("HTTP " + resp.getStatusCode() + " " + r.getUrl());
            }
            @Override public void onReceivedSslError(WebView v,
                    android.webkit.SslErrorHandler h, android.net.http.SslError e) {
                logDiag("SSL 错误 " + (e == null ? "" : e.getUrl() + " code=" + e.getPrimaryError()));
                if (h != null) h.cancel();
            }
            // 渲染进程崩溃（内存不足/页面太重最常见）：默认行为是整进程被杀=闪退。
            // 这里接住，保存当前网址后重建本环境页面恢复，不退回桌面。
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                CrashLog.record(BrowserActivity.this,
                    "WebView 渲染进程崩溃 didCrash=" + (d != null && d.didCrash()), null);
                if (isFinishing() || isDestroyed()) return true;
                if (++renderCrashes > 3) {
                    toast("页面反复崩溃，已退出本环境；可回管理台看「说明」里的崩溃日志");
                    finish();
                    return true;
                }
                String cur = null;
                try { cur = v.getUrl(); } catch (Exception ignored) {}
                if (cur != null && !cur.isEmpty()) getIntent().putExtra("url", cur);
                toast("页面崩溃，正在恢复…");
                recreate();
                return true;
            }
            @Override public void onPageFinished(WebView v, String url) {
                pageFinished = true;
                flushHandler.removeCallbacks(loadWatchdog);
                progress.setVisibility(View.GONE);
                if (!urlBox.hasFocus()) urlBox.setText(url);
                if (museCompat) {
                    // 兼容模式关指纹扰动（blob 缓存钩子保留，见上）；
                    // 预览卡住 20 秒给提示
                    injectBlobHook(v);
                    flushHandler.removeCallbacks(musePreviewWatchdog);
                    flushHandler.postDelayed(musePreviewWatchdog, 20000);
                } else {
                    if (fingerprint) v.evaluateJavascript(Fingerprint.script(seed), null);
                    injectBlobHook(v);
                }
                // 登录跳转完成即落盘；SPA 随后写 token 再延迟落一次
                flushLoginState();
                flushHandler.removeCallbacks(delayedFlush);
                flushHandler.postDelayed(delayedFlush, 1500);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView v, int p) {
                if (p >= 100) { progress.setVisibility(View.GONE); return; }
                progress.setVisibility(View.VISIBLE);
                progress.setIndeterminate(false);
                progress.setProgress(p);
            }
            @Override public boolean onCreateWindow(WebView v, boolean dialog,
                    boolean userGesture, android.os.Message resultMsg) {
                // 真弹窗：旧版临时 WebView 同页打开，opener/postMessage 全断，
                // 预览若靠弹窗通信必卡。现在同环境内叠一层真 WebView，
                // 设置与主页面一致，window.close 能关，登录态/节点不变。
                logDiag("onCreateWindow dialog=" + dialog + " gesture=" + userGesture);
                closePopup();
                WebView pop = new WebView(BrowserActivity.this);
                installBlobHookEarly(pop);
                WebSettings ps = pop.getSettings();
                ps.setJavaScriptEnabled(true); ps.setDomStorageEnabled(true);
                ps.setDatabaseEnabled(true); ps.setSupportMultipleWindows(true);
                ps.setJavaScriptCanOpenWindowsAutomatically(true);
                ps.setMediaPlaybackRequiresUserGesture(false);
                ps.setGeolocationEnabled(true);
                ps.setMixedContentMode(museCompat
                    ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    : WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                try { ps.setUserAgentString(web.getSettings().getUserAgentString()); }
                catch (Exception ignored) {}
                CookieManager.getInstance().setAcceptThirdPartyCookies(pop, true);
                pop.setWebViewClient(new WebViewClient() {
                    @Override public WebResourceResponse shouldInterceptRequest(
                            WebView vv, WebResourceRequest r) {
                        try {
                            if (r != null && r.getUrl() != null
                                    && r.getUrl().getHost() != null)
                                diagHosts.add(r.getUrl().getHost());
                        } catch (Exception ignored) {}
                        return null;
                    }
                    @Override public void onReceivedError(WebView vv,
                            WebResourceRequest r, WebResourceError e) {
                        if (r != null && r.getUrl() != null)
                            logDiag("弹窗资源失败 " + r.getUrl() + " "
                                + (e == null ? "" : e.getDescription()));
                    }
                });
                pop.setWebChromeClient(new WebChromeClient() {
                    @Override public void onCloseWindow(WebView vv) { closePopup(); }
                    @Override public boolean onConsoleMessage(ConsoleMessage m) {
                        if (m != null) logDiag("弹窗console[" + m.messageLevel()
                            + "] " + m.message());
                        return true;
                    }
                    @Override public void onGeolocationPermissionsShowPrompt(
                            String origin, GeolocationPermissions.Callback cb) {
                        if (cb != null) cb.invoke(origin, true, false);
                    }
                    @Override public void onPermissionRequest(PermissionRequest r) {
                        runOnUiThread(() -> handlePerm(r));
                    }
                });
                popupWeb = pop;
                popupBox = new FrameLayout(BrowserActivity.this);
                popupBox.setBackgroundColor(Color.BLACK);
                TextView close = ui.bold(BrowserActivity.this, "✕ 关闭弹窗", 14, Color.WHITE);
                close.setGravity(Gravity.CENTER);
                close.setBackground(ui.round(0xFF333333, 18, BrowserActivity.this));
                ui.pad(close, BrowserActivity.this, 14, 8, 14, 8);
                FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.gravity = Gravity.TOP | Gravity.END;
                clp.topMargin = ui.dp(BrowserActivity.this, 10);
                clp.rightMargin = ui.dp(BrowserActivity.this, 10);
                close.setOnClickListener(x -> closePopup());
                popupBox.addView(pop, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                popupBox.addView(close, clp);
                ((ViewGroup) getWindow().getDecorView()).addView(popupBox,
                    new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                updateFsSwapVisibility(); // 全屏时悬浮切换按钮压到弹窗上面
                WebView.WebViewTransport t =
                    (WebView.WebViewTransport) resultMsg.obj;
                t.setWebView(pop);
                resultMsg.sendToTarget();
                return true;
            }
            @Override public void onCloseWindow(WebView v) { closePopup(); }
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                if (m != null && (museCompat
                        || m.messageLevel() == ConsoleMessage.MessageLevel.ERROR))
                    logDiag("console[" + m.messageLevel() + "] " + m.message()
                        + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
            @Override public void onGeolocationPermissionsShowPrompt(
                    String origin, GeolocationPermissions.Callback cb) {
                // 以前没实现=默认拒绝，预览/站点要定位直接死
                if (cb != null) cb.invoke(origin, true, false);
            }
            @Override public void onPermissionRequest(PermissionRequest req) {
                runOnUiThread(() -> handlePerm(req));
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest req) {
                if (pendingPerm == req) pendingPerm = null;
            }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                    FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(buildFileIntent(params), 1001);
                    return true;
                } catch (Exception e) {
                    // 兜底：系统默认 intent 再试一次
                    try {
                        startActivityForResult(params.createIntent(), 1001);
                        return true;
                    } catch (Exception e2) {
                        fileCallback = null; toast("打不开文件选择"); return false;
                    }
                }
            }
            @Override public void onShowCustomView(View view, CustomViewCallback cb) {
                if (customView != null) { cb.onCustomViewHidden(); return; }
                customView = view; customCb = cb;
                fullscreenBox = new FrameLayout(BrowserActivity.this);
                fullscreenBox.setBackgroundColor(Color.BLACK);
                fullscreenBox.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                ((ViewGroup) getWindow().getDecorView()).addView(fullscreenBox,
                    new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                // 网页视频全屏同样单独显示悬浮切换环境按钮
                updateFsSwapVisibility();
            }
            @Override public void onHideCustomView() { exitFullscreen(); }
        });
        // 下载：旧版没设 DownloadListener，点下载链接毫无反应（下载不了）。
        // 自实现下载走本环境代理 + 带本环境 Cookie，出口 IP 与网页一致。
        web.setDownloadListener((url, ua, disposition, mime, len) ->
            startDownload(url, disposition, mime, false));
        web.addJavascriptInterface(new BlobBridge(), "OvaBlob");
        web.addJavascriptInterface(new DiagBridge(), "OvaDiag");
        // 长按图片/链接菜单：保存图片到相册、复制链接、下载链接文件。
        // 只接管图片和链接，其余（选文字等）放行系统默认。
        web.setOnLongClickListener(v -> {
            WebView.HitTestResult hit = web.getHitTestResult();
            if (hit == null) return false;
            int type = hit.getType();
            String extra = hit.getExtra();
            if (type == WebView.HitTestResult.IMAGE_TYPE
                    || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                if (extra == null || extra.isEmpty()) return false;
                // 图片带链接时 extra 是图片地址；链接地址另行取
                final String img = extra;
                if (type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                    android.os.Message msg = web.getHandler().obtainMessage();
                    web.requestFocusNodeHref(msg);
                    String href = msg.getData() != null
                        ? msg.getData().getString("url") : null;
                    imageMenu(img, href);
                } else imageMenu(img, null);
                return true;
            }
            if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE
                    && extra != null && !extra.isEmpty()) {
                linkMenu(extra);
                return true;
            }
            return false;
        });
        root.addView(web);
        // 底栏：验IP / 切IP（切换节点）/ 刷新 / 全屏 / 更多（图标+文字）
        View footLine = new View(this); footLineView = footLine;
        footLine.setBackgroundColor(ui.line);
        footLine.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(this, 0.7f))));
        root.addView(footLine);
        LinearLayout foot = new LinearLayout(this); footBar = foot;
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setBackgroundColor(ui.navBg);
        ui.pad(foot, this, 8, 4, 8, 8);
        verifyBtn = footBtn(ui, "◎", "验IP", v -> verifyIp());
        foot.addView(verifyBtn);
        // 底栏切换 = 切换 IP/节点（顶栏 ▦ 才是切换环境）
        View swapBtn = footBtn(ui, "⇅", "切IP", v -> switchNode());
        swapBtn.setContentDescription("切换 IP / 节点（长按轮换下一个节点）");
        swapBtn.setOnLongClickListener(v -> { rotateNode(); return true; });
        foot.addView(swapBtn);
        foot.addView(footBtn(ui, "↻", "刷新", v -> web.reload()));
        fullBtn = footBtn(ui, "⛶", "全屏", v -> toggleFullscreen(!immersive));
        foot.addView(fullBtn);
        foot.addView(footBtn(ui, "⋯", "更多", v -> moreMenu()));
        root.addView(foot);
        FrameLayout frame = new FrameLayout(this);
        frame.addView(root, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
        createFsSwapBtn();
        setTitle(name == null ? "环境" : name);
        registerEvictReceiver();
        setupProxyAndLoad(startUrl);
    }
    TextView toolBtn(Ui ui, String t, View.OnClickListener l) {
        TextView b = ui.tv(this, t, 21, ui.sub);
        b.setGravity(Gravity.CENTER);
        b.setBackground(ui.ripple(Color.TRANSPARENT, 19, this));
        b.setLayoutParams(new LinearLayout.LayoutParams(ui.dp(this,38), ui.dp(this,40)));
        b.setOnClickListener(l); return b;
    }
    TextView footBtn(Ui ui, String icon, String label, View.OnClickListener l) {
        TextView b = ui.tv(this, icon + "\n" + label, 11, ui.sub);
        b.setGravity(Gravity.CENTER);
        b.setLineSpacing(0, 1.25f);
        b.setBackground(ui.ripple(Color.TRANSPARENT, 14, this));
        ui.pad(b, this, 0, 6, 0, 4);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        b.setOnClickListener(l); return b;
    }
    /** 全屏切换：藏顶栏/地址栏/底栏，网页占满；边缘划屏退出。
        切换环境按钮不跟着藏——全屏时单独悬浮常驻，方便直接换账号。 */
    void toggleFullscreen(boolean on) {
        immersive = on;
        int vis = on ? View.GONE : View.VISIBLE;
        if (topBar != null) topBar.setVisibility(vis);
        if (addrBar != null) addrBar.setVisibility(vis);
        if (footBar != null) footBar.setVisibility(vis);
        if (footLineView != null) footLineView.setVisibility(vis);
        ui.setImmersive(this, on);
        updateFsSwapVisibility();
        if (on) toast("已全屏，点悬浮「切换环境」换账号，边缘划一下退出");
    }
    /** 全屏悬浮切换按钮：只在全屏（藏栏全屏/网页视频全屏）时显示，
        非全屏顶栏本来就有 ▦，不重复占地方。点=选环境，长按=切下一个，
        按住拖动可挪位置（记住，下次全屏还在那）。 */
    void createFsSwapBtn() {
        TextView b = ui.bold(this, "▦ 切换环境", 13.5f, Color.WHITE);
        fsSwapBtn = b;
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        int bg = Color.argb(228, Color.red(ui.accent),
            Color.green(ui.accent), Color.blue(ui.accent));
        b.setBackground(ui.ripple(bg, 24, this));
        ui.pad(b, this, 15, 11, 15, 11);
        b.setMinHeight(ui.dp(this, 44));
        ui.elevate(b, this, 6);
        b.setContentDescription("切换环境（全屏悬浮按钮，长按切下一个环境，可拖动）");
        b.setVisibility(View.GONE);
        b.setOnClickListener(v -> switchEnv());
        b.setOnLongClickListener(v -> { switchNext(); return true; });
        // 拖动与点击/长按自己分拣：挪过阈值算拖动，没挪算点/长按
        final float[] down = new float[4]; // rawX, rawY, startLeft, startTop
        final boolean[] moved = {false}, longFired = {false};
        final Runnable longPress = () -> {
            if (!moved[0]) { longFired[0] = true; b.performLongClick(); }
        };
        b.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX(); down[1] = ev.getRawY();
                    down[2] = v.getLeft(); down[3] = v.getTop();
                    moved[0] = false; longFired[0] = false;
                    flushHandler.postDelayed(longPress, 450);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getRawX() - down[0], dy = ev.getRawY() - down[1];
                    if (!moved[0] && Math.hypot(dx, dy) < ui.dp(this, 8)) return true;
                    if (!moved[0]) { moved[0] = true; flushHandler.removeCallbacks(longPress); }
                    View parent = (View) v.getParent();
                    if (parent == null) return true;
                    int m = ui.dp(this, 4);
                    int left = Math.round(down[2] + dx), top = Math.round(down[3] + dy);
                    left = Math.max(m, Math.min(left, parent.getWidth() - v.getWidth() - m));
                    top = Math.max(m, Math.min(top, parent.getHeight() - v.getHeight() - m));
                    FrameLayout.LayoutParams lp =
                        new FrameLayout.LayoutParams(v.getWidth(), v.getHeight());
                    lp.gravity = Gravity.TOP | Gravity.START;
                    lp.leftMargin = left; lp.topMargin = top;
                    v.setLayoutParams(lp);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    flushHandler.removeCallbacks(longPress);
                    if (moved[0]) saveFsSwapPos();
                    else if (!longFired[0]) v.performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    flushHandler.removeCallbacks(longPress);
                    return true;
            }
            return true;
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        float[] saved = loadFsSwapPos();
        if (saved != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = Math.round(saved[0] * dm.widthPixels);
            lp.topMargin = Math.round(saved[1] * dm.heightPixels);
        } else {
            // 默认右下、抬高避开聊天输入框/发送键
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.rightMargin = ui.dp(this, 12);
            lp.bottomMargin = ui.dp(this, 88);
        }
        ((ViewGroup) getWindow().getDecorView()).addView(b, lp);
    }
    void updateFsSwapVisibility() {
        if (fsSwapBtn == null) return;
        boolean show = immersive || customView != null;
        fsSwapBtn.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            fsSwapBtn.bringToFront();
            fsSwapBtn.post(this::clampFsSwapBtn);
        }
    }
    /** 旋转/换屏后把按钮夹回屏幕内，别留在看不见的地方。 */
    void clampFsSwapBtn() {
        if (fsSwapBtn == null || fsSwapBtn.getParent() == null) return;
        View parent = (View) fsSwapBtn.getParent();
        if (parent.getWidth() <= 0 || fsSwapBtn.getWidth() <= 0) return;
        if (!(fsSwapBtn.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp =
            (FrameLayout.LayoutParams) fsSwapBtn.getLayoutParams();
        if ((lp.gravity & Gravity.HORIZONTAL_GRAVITY_MASK) != Gravity.START
                || (lp.gravity & Gravity.VERTICAL_GRAVITY_MASK) != Gravity.TOP) return;
        int m = ui.dp(this, 4);
        int left = Math.max(m, Math.min(lp.leftMargin,
            parent.getWidth() - fsSwapBtn.getWidth() - m));
        int top = Math.max(m, Math.min(lp.topMargin,
            parent.getHeight() - fsSwapBtn.getHeight() - m));
        if (left != lp.leftMargin || top != lp.topMargin) {
            lp.leftMargin = left; lp.topMargin = top;
            fsSwapBtn.setLayoutParams(lp);
        }
    }
    File fsSwapPosFile() { return new File(getFilesDir(), "fs_swap_btn.json"); }
    float[] loadFsSwapPos() {
        try {
            File f = fsSwapPosFile();
            if (!f.exists()) return null;
            org.json.JSONObject o = new org.json.JSONObject(new String(
                java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            float x = (float) o.optDouble("x", -1), y = (float) o.optDouble("y", -1);
            if (x < 0 || x > 1 || y < 0 || y > 1) return null;
            return new float[]{x, y};
        } catch (Exception e) { return null; }
    }
    void saveFsSwapPos() {
        try {
            View parent = (View) fsSwapBtn.getParent();
            if (parent == null || parent.getWidth() <= 0 || parent.getHeight() <= 0) return;
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("x", (double) fsSwapBtn.getLeft() / parent.getWidth());
            o.put("y", (double) fsSwapBtn.getTop() / parent.getHeight());
            Store.writeAtomic(fsSwapPosFile(), o.toString());
        } catch (Exception ignored) {}
    }
    @Override public void onConfigurationChanged(
            android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        if (fsSwapBtn != null) fsSwapBtn.post(this::clampFsSwapBtn);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        // 拖悬浮按钮不算边缘划屏退出，别拖着拖着把全屏退了
        boolean onFsBtn = fsSwapBtn != null
            && fsSwapBtn.getVisibility() == View.VISIBLE
            && ev.getX() >= fsSwapBtn.getLeft() && ev.getX() <= fsSwapBtn.getRight()
            && ev.getY() >= fsSwapBtn.getTop() && ev.getY() <= fsSwapBtn.getBottom();
        if (!onFsBtn) ui.handleSwipeExitTouch(this, ev, immersive,
            () -> { if (immersive) toggleFullscreen(false); });
        return super.dispatchTouchEvent(ev);
    }
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has && immersive && customView == null) ui.setImmersive(this, true);
    }
    void copyAccount() {
        if (envAccount == null || envAccount.isEmpty()) { toast("这个环境没填账号备注"); return; }
        android.content.ClipboardManager cm =
            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(
            android.content.ClipData.newPlainText("account", envAccount));
        toast("账号已复制，登录时粘贴即可");
    }
    void closePopup() {
        if (popupBox != null) {
            try { ((ViewGroup) getWindow().getDecorView()).removeView(popupBox); }
            catch (Exception ignored) {}
            popupBox = null;
        }
        if (popupWeb != null) {
            try { popupWeb.stopLoading(); popupWeb.destroy(); }
            catch (Exception ignored) {}
            popupWeb = null;
        }
        updateFsSwapVisibility();
    }
    /** 云浏览器诊断：当前环境一键测 WS/WebRTC/Cookie/SW/特性+请求主机+控制台，
        结果可复制发回。预览卡住时在卡住的页面上跑最准。 */
    void runDiagnostics() {
        toast("诊断中，约 10 秒…");
        diagJsResult = null;
        String js = "(function(){var out=[];function L(k,v){out.push(k+': '+v);}"
            + "L('页面',location.href);L('UA',navigator.userAgent);"
            + "L('安全上下文',window.isSecureContext);"
            + "L('WebSocket',typeof WebSocket);L('EventSource',typeof EventSource);"
            + "L('RTCPeerConnection',typeof RTCPeerConnection);"
            + "L('ServiceWorker','serviceWorker' in navigator);"
            + "L('Worker',typeof Worker);L('SharedWorker',typeof SharedWorker);"
            + "L('VideoDecoder(WebCodecs)',typeof VideoDecoder);"
            + "L('OffscreenCanvas',typeof OffscreenCanvas);"
            + "L('mediaDevices',!!(navigator.mediaDevices&&navigator.mediaDevices.getUserMedia));"
            + "try{L('UA品牌',(navigator.userAgentData?navigator.userAgentData.brands.map(function(b){return b.brand+'/'+b.version;}).join(','):'无'));}catch(e){L('UA品牌','err '+e);}"
            + "try{document.cookie='ova_diag=1;path=/;SameSite=Lax';"
            + "L('Cookie读写',document.cookie.indexOf('ova_diag=1')>=0?'正常':'失败');}catch(e){L('Cookie读写','err '+e);}"
            + "try{localStorage.setItem('ova_diag','1');L('localStorage',localStorage.getItem('ova_diag')==='1'?'正常':'失败');}catch(e){L('localStorage','err '+e);}"
            + "try{var f=[].slice.call(document.querySelectorAll('iframe')).map(function(x){return x.src||'(无src)';});"
            + "L('iframe('+f.length+')',f.join(' | ')||'无');}catch(e){}"
            + "try{var hs={};performance.getEntriesByType('resource').forEach(function(r){try{hs[new URL(r.name).host]=1;}catch(e){}});"
            + "L('页面资源主机',Object.keys(hs).join(', ')||'无');}catch(e){}"
            + "var done=0;function fin(){if(++done>=3){try{OvaDiag.report(out.join('\\n'));}catch(e){}}}"
            + "function wsTest(url){var t0=Date.now(),fin1=false;"
            + "try{var ws=new WebSocket(url);"
            + "var to=setTimeout(function(){if(!fin1){fin1=true;L('WS '+url,'超时8s');try{ws.close();}catch(e){}fin();}},8000);"
            + "ws.onopen=function(){if(!fin1){fin1=true;clearTimeout(to);"
            + "L('WS '+url,'连通 '+(Date.now()-t0)+'ms');try{ws.close();}catch(e){}fin();}};"
            + "ws.onerror=function(){if(!fin1){fin1=true;clearTimeout(to);"
            + "L('WS '+url,'失败 '+(Date.now()-t0)+'ms');fin();}};"
            + "}catch(e){L('WS '+url,'异常 '+e);fin();}}"
            + "wsTest('wss://echo.websocket.org/');"
            + "wsTest('wss://ws.postman-echo.com/raw');"
            + "(function(){try{var pc=new RTCPeerConnection({iceServers:[{urls:'stun:stun.l.google.com:19302'}]});"
            + "var types={},fin1=false;pc.createDataChannel('d');"
            + "pc.onicecandidate=function(e){if(e.candidate){var m=/typ (\\w+)/.exec(e.candidate.candidate);"
            + "if(m)types[m[1]]=1;}else if(!fin1){fin1=true;"
            + "L('WebRTC ICE候选',Object.keys(types).join(',')||'无');fin();}};"
            + "pc.createOffer().then(function(o){return pc.setLocalDescription(o);})"
            + ".catch(function(e){if(!fin1){fin1=true;L('WebRTC ICE','异常 '+e);fin();}});"
            + "setTimeout(function(){if(!fin1){fin1=true;"
            + "L('WebRTC ICE候选(6s)',Object.keys(types).join(',')||'无(UDP可能不通)');fin();}},6000);"
            + "}catch(e){L('WebRTC ICE','异常 '+e);fin();}})();"
            + "return 'started';})()";
        try { web.evaluateJavascript(js, null); }
        catch (Exception e) { logDiag("诊断JS注入失败 " + e.getMessage()); }
        new Thread(() -> {
            StringBuilder nb = new StringBuilder();
            try {
                android.content.pm.PackageInfo wv =
                    WebView.getCurrentWebViewPackage();
                nb.append("WebView内核: ").append(wv == null ? "未知"
                    : wv.packageName + " " + wv.versionName).append("\n");
            } catch (Exception ignored) {}
            nb.append("环境: ").append(envName).append(" 节点: ")
              .append(nodeLink != null && !nodeLink.trim().isEmpty()
                  ? currentNodeLabel() : (proxy != null && !proxy.trim().isEmpty()
                      ? "手填代理" : "直连")).append("\n");
            String err = probeOne("https://muse.ai/", envProxy());
            nb.append("原生探 muse.ai: ").append(err == null ? "通" : "失败 " + err).append("\n");
            try {
                IpRisk.Result r = IpRisk.query(envProxy());
                nb.append("出口IP: ").append(r.ip).append(" ").append(r.region).append("\n");
            } catch (Exception e) { nb.append("出口IP: 查询失败\n"); }
            // 等 JS 结果（WS/ICE 最长约 8 秒）
            for (int i = 0; i < 30 && diagJsResult == null; i++) {
                try { Thread.sleep(500); } catch (Exception ignored) {}
            }
            StringBuilder all = new StringBuilder(nb);
            all.append(diagJsResult == null
                ? "页面内检测: 无结果（页面JS可能已卡死）\n" : diagJsResult + "\n");
            synchronized (diagHosts) {
                all.append("请求过的主机: ")
                   .append(diagHosts.isEmpty() ? "无记录" : String.join(", ", diagHosts))
                   .append("\n");
            }
            synchronized (diagLog) {
                all.append("最近日志:\n");
                if (diagLog.isEmpty()) all.append("(无)\n");
                else for (String l : diagLog) all.append(l).append("\n");
            }
            String text = all.toString();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                TextView tv = ui.tv(this, text, 12.5f, ui.text);
                tv.setLineSpacing(0, 1.4f); tv.setTextIsSelectable(true);
                ui.pad(tv, this, 18, 12, 18, 16);
                ScrollView sv = new ScrollView(this); sv.addView(tv);
                new android.app.AlertDialog.Builder(this)
                    .setTitle("云浏览器诊断结果")
                    .setView(sv)
                    .setPositiveButton("复制结果", (d, w) -> {
                        android.content.ClipboardManager cm =
                            (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("diag", text));
                        toast("诊断结果已复制，发给小葭看");
                    })
                    .setNegativeButton("关闭", null)
                    .show();
            });
        }).start();
    }
    public class DiagBridge {
        @android.webkit.JavascriptInterface
        public void report(String text) { diagJsResult = text; }
    }
    void moreMenu() {
        String[] items = envAccount.isEmpty()
            ? new String[]{"切换 IP / 节点", "切换环境", "全屏 / 退出全屏", "清缓存（保留登录态）", "云浏览器诊断", "复制当前网址", "系统下载记录", "回管理台（保活）", "关闭本环境（释放保活）"}
            : new String[]{"复制账号", "切换 IP / 节点", "切换环境", "全屏 / 退出全屏", "清缓存（保留登录态）", "云浏览器诊断", "复制当前网址", "系统下载记录", "回管理台（保活）", "关闭本环境（释放保活）"};
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, envName,
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(items, (d, w) -> {
                String item = items[w];
                if ("复制账号".equals(item)) copyAccount();
                else if ("切换 IP / 节点".equals(item)) switchNode();
                else if ("切换环境".equals(item)) switchEnv();
                else if ("全屏 / 退出全屏".equals(item)) toggleFullscreen(!immersive);
                else if ("清缓存（保留登录态）".equals(item)) { web.clearCache(true); toast("缓存已清（登录态保留）"); }
                else if ("云浏览器诊断".equals(item)) runDiagnostics();
                else if ("复制当前网址".equals(item)) {
                    android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(
                        android.content.ClipData.newPlainText("url", web.getUrl()));
                    toast("网址已复制");
                } else if ("系统下载记录".equals(item)) {
                    try { startActivity(new Intent(
                        android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)); }
                    catch (Exception e) { toast("打不开系统下载记录，文件在相册或 Download/Ova 里"); }
                } else if ("关闭本环境（释放保活）".equals(item)) {
                    KeepAlive.markMain(this); finish();
                }
                else goManagement();
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    /** 长按切换：直接切到列表里的下一个环境，一步到位。 */
    void switchNext() {
        java.util.List<Store.Env> envs = Store.load(this);
        if (envs.size() < 2) { toast("没有其他环境"); return; }
        int idx = 0;
        for (int i = 0; i < envs.size(); i++) if (envs.get(i).id.equals(envId)) idx = i;
        Store.Env e = envs.get((idx + 1) % envs.size());
        toast("切换到「" + e.name + "」");
        openOther(e);
    }
    /** 切到别的环境：本环境保活留着（进程/WebView/页面状态都不销毁），
        切回来直接恢复不刷新；保活关了才按旧行为切走即关。
        同槽位的目标环境会走 onNewIntent 顶掉本环境（槽位进程只能绑一个）。 */
    void openOther(Store.Env e) {
        prepareLeave(); // 切环境前先落盘
        startActivity(KeepAlive.envIntent(this, e));
        if (!KeepAlive.enabled(this)) finish();
    }
    /** 回管理台：本环境保活留着，下次点进来页面原样恢复。 */
    void goManagement() {
        KeepAlive.markMain(this); // 明确回管理台：图标回来停管理台，不硬拉回环境
        prepareLeave();
        startActivity(KeepAlive.mainIntent(this));
        if (!KeepAlive.enabled(this)) finish();
    }
    /** 同槽位换环境/数据目录冲突：旧进程必须先死，交给主进程中转延迟打开。 */
    void relaunchViaTrampoline(Intent target) {
        prepareLeave();
        EnvLaunchReceiver.launchLater(this, target);
        finish();
        // 给 localStorage/IndexedDB 异步提交留足时间；旧版 300ms 就杀，
        // 刚登录一切换 token 还没落盘，回来必掉登录。
        new android.os.Handler(getMainLooper()).postDelayed(
            () -> android.os.Process.killProcess(android.os.Process.myPid()), 5000);
    }
    void registerEvictReceiver() {
        if (evictReceiver != null) return;
        evictReceiver = new android.content.BroadcastReceiver() {
            @Override public void onReceive(android.content.Context c, Intent it) {
                // 保活到期/超量/内存紧张被回收：只关后台的自己，前台不误伤
                if (envId != null && envId.equals(it.getStringExtra("id"))
                        && !resumed && !isFinishing() && !isDestroyed())
                    finish();
            }
        };
        android.content.IntentFilter f =
            new android.content.IntentFilter(KeepAlive.ACTION_EVICT);
        if (android.os.Build.VERSION.SDK_INT >= 33)
            registerReceiver(evictReceiver, f, android.content.Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(evictReceiver, f);
    }
    /** 保活实例被拉回前台：同环境不重载页面（这正是保活的意义）；
        管理台里改过节点/起始网址才按新设置走；同槽位换了别的环境
        则顶掉本进程冷启动新环境。 */
    @Override protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        String newId = it.getStringExtra("id");
        if (newId == null || !newId.equals(envId)) {
            relaunchViaTrampoline(new Intent(it));
            return;
        }
        String oldStart = startUrl, oldNode = nodeLink, oldProxy = proxy;
        setIntent(it);
        envName = it.getStringExtra("name");
        if (envName == null || envName.trim().isEmpty()) envName = "环境";
        envAccount = it.getStringExtra("account");
        if (envAccount == null) envAccount = "";
        envAccount = envAccount.trim();
        nodeLink = it.getStringExtra("node"); proxy = it.getStringExtra("proxy");
        startUrl = it.getStringExtra("url");
        if (startUrl == null || startUrl.isEmpty()) startUrl = "https://hark.com";
        fingerprint = it.getBooleanExtra("fingerprint", false);
        seed = it.getLongExtra("seed", 1);
        if (nameTv != null) nameTv.setText(envName);
        setTitle(envName);
        if (accBtn != null) {
            accBtn.setText("⧉ " + envAccount);
            accBtn.setVisibility(envAccount.isEmpty() ? View.GONE : View.VISIBLE);
        }
        boolean nodeChanged = !eq(oldNode, nodeLink) || !eq(oldProxy, proxy);
        if (nodeChanged) {
            // 管理台改了节点：停旧 sing-box 按新节点重连当前页
            flushLoginState();
            proxyGen++;
            if (singbox != null) { singbox.destroy(); singbox = null; }
            String cur = web == null ? null : web.getUrl();
            setupProxyAndLoad(cur == null || cur.isEmpty() ? startUrl : cur);
        } else if (!eq(oldStart, startUrl)) {
            setupProxyAndLoad(startUrl);
        }
        // 否则什么都不做：页面原样恢复，不刷新
    }
    static boolean eq(String a, String b) {
        return (a == null ? "" : a.trim()).equals(b == null ? "" : b.trim());
    }
    void setStatus(String text, int dotColor) {
        status.setText(text);
        if (statusDot != null) statusDot.setBackground(ui.oval(dotColor));
    }
    void exitFullscreen() {
        if (customView == null) return;
        if (fullscreenBox != null)
            ((ViewGroup) getWindow().getDecorView()).removeView(fullscreenBox);
        fullscreenBox = null; customView = null;
        if (customCb != null) { customCb.onCustomViewHidden(); customCb = null; }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updateFsSwapVisibility(); // 还在藏栏全屏就留着，否则一起藏
    }
    void handlePerm(PermissionRequest req) {
        java.util.List<String> need = new java.util.ArrayList<>();
        for (String r : req.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.CAMERA);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.RECORD_AUDIO);
        }
        if (need.isEmpty()) {
            try { req.grant(req.getResources()); }
            catch (Exception e) { CrashLog.record(this, "PermissionRequest.grant 失败", e); }
            return;
        }
        pendingPerm = req;
        requestPermissions(need.toArray(new String[0]), 1002);
    }
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(code, perms, grants);
        if (code == 1003) { // API26-28 存储权限：给了才继续刚才的下载
            boolean ok = grants.length > 0
                && grants[0] == PackageManager.PERMISSION_GRANTED;
            Runnable r = pendingDownload; pendingDownload = null;
            if (ok && r != null) r.run();
            else if (!ok) toast("没给存储权限，图片/文件存不进去；可在系统设置里给本应用开存储权限");
            return;
        }
        if (code == 1004) return; // 通知权限：给了有进度通知，不给靠 toast，不挡下载
        if (code != 1002 || pendingPerm == null) return;
        boolean ok = grants.length > 0;
        for (int g : grants) if (g != PackageManager.PERMISSION_GRANTED) ok = false;
        try {
            if (ok) pendingPerm.grant(pendingPerm.getResources());
            else pendingPerm.deny();
        } catch (Exception e) { CrashLog.record(this, "权限回调 grant/deny 失败", e); }
        if (!ok) {
            toast("摄像头/麦克风权限被拒，通话用不了；可在系统设置里给本应用开权限");
        }
        pendingPerm = null;
    }
    /** 文件/图片选择：规范化 accept（扩展名转 MIME）、多选、拍照入口。
        旧版直接用 params.createIntent() 且只读 data.getData()：
        accept 是 .png 这类扩展名时类型无效打不开；多选或部分相册
        只回 ClipData 时被当成取消，表现为不能发图片。 */
    Intent buildFileIntent(WebChromeClient.FileChooserParams params) {
        java.util.List<String> mimes = new java.util.ArrayList<>();
        boolean wantImage = false;
        String[] accept = params.getAcceptTypes();
        if (accept != null) for (String a : accept) {
            if (a == null) continue;
            for (String t : a.split(",")) {
                t = t.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.isEmpty()) continue;
                if (t.startsWith(".")) {
                    String m = android.webkit.MimeTypeMap.getSingleton()
                        .getMimeTypeFromExtension(t.substring(1));
                    if (m != null) t = m; else continue;
                }
                if (!t.contains("/")) continue;
                if (t.startsWith("image/") || t.equals("*/*")) wantImage = true;
                if (!mimes.contains(t)) mimes.add(t);
            }
        }
        if (mimes.isEmpty()) { mimes.add("*/*"); wantImage = true; }
        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        if (mimes.size() == 1) pick.setType(mimes.get(0));
        else {
            pick.setType("*/*");
            pick.putExtra(Intent.EXTRA_MIME_TYPES,
                mimes.toArray(new String[0]));
        }
        if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
            pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // 拍照入口（accept 含图片时）：照片先落 MediaStore，回调给该 Uri
        captureUri = null;
        if (wantImage) {
            try {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                    "ova_" + System.currentTimeMillis() + ".jpg");
                cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                captureUri = getContentResolver().insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            } catch (Exception e) { captureUri = null; }
            if (captureUri != null) {
                Intent cam = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                cam.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, captureUri);
                cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                Intent chooser = Intent.createChooser(pick, "选择图片或文件");
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cam});
                return chooser;
            }
        }
        return pick;
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == 1001 && fileCallback != null) {
            Uri[] uris = null;
            if (result == RESULT_OK) {
                java.util.List<Uri> list = new java.util.ArrayList<>();
                if (data != null && data.getClipData() != null) {
                    android.content.ClipData cd = data.getClipData();
                    for (int i = 0; i < cd.getItemCount(); i++)
                        if (cd.getItemAt(i).getUri() != null)
                            list.add(cd.getItemAt(i).getUri());
                }
                if (list.isEmpty() && data != null && data.getData() != null)
                    list.add(data.getData());
                // 拍照返回时 data 常为空，用预先建好的 MediaStore Uri
                if (list.isEmpty() && captureUri != null) list.add(captureUri);
                if (!list.isEmpty()) {
                    for (Uri u : list) {
                        try { getContentResolver().takePersistableUriPermission(u,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                        catch (Exception e) { /* 临时授权足够上传 */ }
                    }
                    uris = list.toArray(new Uri[0]);
                }
            }
            if (uris == null && captureUri != null) {
                try { getContentResolver().delete(captureUri, null, null); }
                catch (Exception e) {}
            }
            captureUri = null;
            ValueCallback<Uri[]> cb = fileCallback;
            fileCallback = null;
            try { cb.onReceiveValue(uris); }
            catch (Exception e) { CrashLog.record(this, "文件选择回调失败", e); }
        }
    }

    /** 统一下载入口，多级兜底（v0.4.10 修 Muse 图片保存失败）：
        blob: 站点下载按钮常在点击后立刻 revokeObjectURL，旧版再 fetch
        就 TypeError: Failed to fetch。现在页面加载时就钩住
        createObjectURL 缓存 Blob 本体，revoke 后仍可读；缓存没有再走
        canvas 导出页面已显示的图片 → fetch(credentials) 各种模式 → XHR；
        还失败就弹页面图片列表让用户选一张存。
        http(s): 先原生走环境代理带 Cookie 直抓（原图字节、401/403 降级
        重试），失败再页面内 canvas/fetch/XHR，最后给原因+复制链接。 */
    void startDownload(String url, String disposition, String mime, boolean toGallery) {
        startDownload(url, disposition, mime, toGallery, false);
    }
    void startDownload(String url, String disposition, String mime, boolean toGallery,
            boolean lastResort) {
        if (url == null || url.isEmpty()) { toast("这个链接下载不了"); return; }
        askNotifPerm();
        Runnable go = () -> {
            if (url.startsWith("blob:")) {
                saveViaPage(url, disposition, mime, toGallery, lastResort); return;
            }
            if (url.startsWith("data:")) {
                DownloadHelper.saveDataUrl(this, url, disposition, mime, toGallery,
                    (ok, name, uri, m, err) -> {
                        if (!ok) runOnUiThread(() ->
                            saveFailedDialog(url, err, toGallery, lastResort));
                    });
                return;
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast("这种链接下载不了：" + url.substring(0, Math.min(40, url.length())));
                return;
            }
            // 图片域名和页面域名不同时，两边的 Cookie 都带上（CDN 鉴权常用）
            String cookie = mergedCookie(url);
            DownloadHelper.downloadHttp(this, url,
                web == null ? null : web.getSettings().getUserAgentString(),
                disposition, mime, web == null ? null : web.getUrl(), cookie,
                envProxy(), toGallery, true, (ok, name, uri, m, err) -> {
                    if (!ok) runOnUiThread(() -> {
                        toast("直抓失败，改从页面里保存…");
                        saveViaPage(url, disposition, mime, toGallery, lastResort);
                    });
                });
        };
        // API29+ MediaStore 免权限；API26-28 写公共目录要存储权限
        if (android.os.Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
            pendingDownload = go;
            requestPermissions(
                new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1003);
            return;
        }
        go.run();
    }
    String mergedCookie(String url) {
        try {
            CookieManager cm = CookieManager.getInstance();
            String a = cm.getCookie(url);
            String page = web == null ? null : web.getUrl();
            String b = (page == null || page.equals(url)) ? null : cm.getCookie(page);
            if (a == null || a.isEmpty()) return b;
            if (b == null || b.isEmpty() || a.contains(b)) return a;
            return a + "; " + b;
        } catch (Exception e) { return null; }
    }
    void askNotifPerm() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(
                new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1004);
            } catch (Exception ignored) {}
        }
    }
    /** blob 缓存钩子脚本：钩住 URL.createObjectURL 缓存 Blob 本体。
        站点下载流程常是 create → a.click() → 立刻 revoke，DownloadListener
        拿到 blob 地址时它已经死了，fetch 必挂；缓存里留着 Blob 引用，
        revoke 后照样能读。只缓存不改站点语义，revoke 照常执行，
        不碰 WebSocket/iframe，Muse 云浏览器预览不受影响。
        淘汰策略：上限 60 个，优先淘汰非图片（预览截图/临时 blob 很多，
        别把要保存的图片挤掉），图片最后才淘汰。 */
    static final String BLOB_HOOK_JS = "(function(){try{"
        + "if(window.__ovaHooked)return;window.__ovaHooked=1;"
        + "window.__ovaBlobs=new Map();"
        + "var co=URL.createObjectURL.bind(URL);"
        + "URL.createObjectURL=function(o){var u=co(o);try{"
        + "if(o&&o.size>0&&o.size<314572800){window.__ovaBlobs.set(u,o);"
        + "while(window.__ovaBlobs.size>60){var del=null;"
        + "for(var e of window.__ovaBlobs){"
        + "if(!e[1].type||e[1].type.indexOf('image/')!==0){del=e[0];break;}}"
        + "if(del===null)del=window.__ovaBlobs.keys().next().value;"
        + "window.__ovaBlobs.delete(del);}}}catch(e){}return u;};"
        + "}catch(e){}})();";
    /** 文档最开始就装钩子（页面脚本跑之前），SPA 里任何时候 create 的
        blob 都能缓存到；只靠 onPageStarted/Finished 注入有竞态，
        页面先 create 的图片 blob 会漏。内核不支持时退回注入方式。 */
    void installBlobHookEarly(WebView v) {
        try {
            if (WebViewFeature.isFeatureSupported(
                    WebViewFeature.DOCUMENT_START_SCRIPT))
                WebViewCompat.addDocumentStartJavaScript(v, BLOB_HOOK_JS,
                    java.util.Collections.singleton("*"));
        } catch (Exception e) { logDiag("blob 钩子早装失败: " + e.getMessage()); }
    }
    void injectBlobHook(WebView v) {
        try { v.evaluateJavascript(BLOB_HOOK_JS, null); }
        catch (Exception ignored) {}
    }
    /** 页面内保存：缓存 Blob → canvas 导出已显示图片 → fetch 多模式 →
        XHR，分块 base64 经 JS 桥落盘。桥用一次性 token 守门。 */
    void saveViaPage(String url, String disposition, String mime, boolean toGallery,
            boolean lastResort) {
        blobToken = java.util.UUID.randomUUID().toString();
        blobTokenAt = System.currentTimeMillis();
        blobToGallery = toGallery;
        pageSaveUrl = url; pageSaveMime = mime; pageSaveLast = lastResort;
        String name = "";
        try {
            String n = URLUtil.guessFileName(url, disposition, mime);
            if (n != null && !"downloadfile.bin".equals(n)) name = n;
        } catch (Exception ignored) {}
        pageSaveName = name;
        String q = org.json.JSONObject.quote(url);
        String js = "(async()=>{const U=" + q + ";const errs=[];let b=null;"
            + "const good=(x,stage)=>{if(!x||!x.size)throw new Error(stage+'空文件');"
            + (toGallery
                ? "if(x.type&&x.type.indexOf('text/html')===0)"
                  + "throw new Error(stage+'返回网页不是图片');"
                : "")
            + "return x;};"
            // 1) createObjectURL 缓存（revoke 后仍可读，Muse 下载按钮走这条）
            + "try{if(window.__ovaBlobs&&window.__ovaBlobs.has(U))"
            + "b=good(window.__ovaBlobs.get(U),'缓存');}catch(e){errs.push('缓存:'+e.message);}"
            // 2) canvas 导出页面里已显示的这张图（同源/blob 不污染；跨域污染跳过）
            + "if(!b){try{const imgs=[...document.images];"
            + "const path=u=>{try{return new URL(u,location.href).pathname;}catch(e){return u;}};"
            + "let im=imgs.find(i=>(i.currentSrc||i.src)===U)"
            + "||imgs.find(i=>path(i.currentSrc||i.src)===path(U)&&i.naturalWidth>0);"
            + "if(im&&im.naturalWidth>0){const c=document.createElement('canvas');"
            + "c.width=im.naturalWidth;c.height=im.naturalHeight;"
            + "c.getContext('2d').drawImage(im,0,0);"
            + "b=good(await new Promise(r=>c.toBlob(r,'image/png')),'canvas');}"
            + "else errs.push('canvas:页面里没找到这张图');"
            + "}catch(e){errs.push('canvas:'+e.message);}}"
            // 2b) 跨域图 canvas 被污染时，带 CORS 重新加载一份再导出
            + "if(!b&&U.indexOf('http')===0){try{"
            + "b=good(await new Promise((res,rej)=>{const im=new Image();"
            + "im.crossOrigin='anonymous';"
            + "im.onload=()=>{try{const c=document.createElement('canvas');"
            + "c.width=im.naturalWidth;c.height=im.naturalHeight;"
            + "c.getContext('2d').drawImage(im,0,0);"
            + "c.toBlob(x=>x?res(x):rej(new Error('导出空')),'image/png');"
            + "}catch(e){rej(e);}};"
            + "im.onerror=()=>rej(new Error('CORS 加载失败'));"
            + "im.src=U+(U.indexOf('?')>=0?'&':'?')+'ova_cors=1';}),'cors图');"
            + "}catch(e){errs.push('cors图:'+e.message);}}"
            // 3) fetch：带登录态优先，模式逐级降级（CORS 拦时换模式再试）
            + "if(!b){const opts=[{credentials:'include',mode:'cors'},"
            + "{credentials:'include'},{credentials:'same-origin'},"
            + "{credentials:'include',mode:'no-cors'}];"
            + "for(const o of opts){try{const r=await fetch(U,o);"
            + "const x=await r.blob();"
            + "if(x&&x.size>0&&(r.ok||r.type==='opaque')){b=good(x,'fetch');break;}"
            + "errs.push('fetch:HTTP '+r.status);"
            + "}catch(e){errs.push('fetch:'+e.message);}}}"
            // 4) XHR 带登录态
            + "if(!b){try{b=good(await new Promise((res,rej)=>{"
            + "const x=new XMLHttpRequest();x.open('GET',U,true);"
            + "x.responseType='blob';x.withCredentials=true;x.timeout=60000;"
            + "x.onload=()=>{(x.status>=200&&x.status<300)?res(x.response)"
            + ":rej(new Error('HTTP '+x.status));};"
            + "x.onerror=()=>rej(new Error('网络错误'));"
            + "x.ontimeout=()=>rej(new Error('超时'));x.send();}),'XHR');"
            + "}catch(e){errs.push('XHR:'+e.message);}}"
            + "if(!b)throw new Error(errs.join('；'));"
            + "OvaBlob.begin(" + org.json.JSONObject.quote(blobToken) + ","
            + org.json.JSONObject.quote(name) + ",b.type||"
            + org.json.JSONObject.quote(mime == null ? "" : mime) + ");"
            + "const buf=new Uint8Array(await b.arrayBuffer());"
            + "const CH=393216;"
            + "for(let i=0;i<buf.length;i+=CH){let s='';const sub=buf.subarray(i,i+CH);"
            + "for(let j=0;j<sub.length;j+=32768)"
            + "s+=String.fromCharCode.apply(null,sub.subarray(j,j+32768));"
            + "OvaBlob.chunk(" + org.json.JSONObject.quote(blobToken) + ",btoa(s));}"
            + "OvaBlob.end(" + org.json.JSONObject.quote(blobToken) + ");"
            + "})().catch(e=>{try{OvaBlob.fail("
            + org.json.JSONObject.quote(blobToken) + ",''+(e&&e.message||e));}catch(_){}});";
        toast("正在保存…");
        web.evaluateJavascript(js, null);
    }
    public class BlobBridge {
        boolean check(String token) {
            return token != null && token.equals(blobToken)
                && System.currentTimeMillis() - blobTokenAt < 180000;
        }
        @JavascriptInterface public void begin(String token, String name, String mime) {
            if (!check(token)) return;
            try { blobSaver = new DownloadHelper.BlobSaver(BrowserActivity.this, name, mime); }
            catch (Exception e) {
                CrashLog.record(BrowserActivity.this, "blob 保存建临时文件失败", e);
                runOnUiThread(() -> saveFailedDialog(pageSaveUrl,
                    "建临时文件失败：" + e.getMessage(), blobToGallery, pageSaveLast));
            }
        }
        @JavascriptInterface public void chunk(String token, String b64) {
            if (!check(token) || blobSaver == null) return;
            try { blobSaver.chunk(b64); }
            catch (Exception e) {
                CrashLog.record(BrowserActivity.this, "blob 分块写入失败", e);
                blobSaver.abort(e.getMessage(), true); blobSaver = null;
                runOnUiThread(() -> saveFailedDialog(pageSaveUrl,
                    "写入失败：" + e.getMessage(), blobToGallery, pageSaveLast));
            }
        }
        @JavascriptInterface public void end(String token) {
            if (!check(token) || blobSaver == null) return;
            DownloadHelper.BlobSaver s = blobSaver; blobSaver = null; blobToken = null;
            s.finish(blobToGallery, (ok, name, uri, m, err) -> {
                if (!ok) runOnUiThread(() -> saveFailedDialog(pageSaveUrl, err,
                    blobToGallery, pageSaveLast));
            });
        }
        @JavascriptInterface public void fail(String token, String err) {
            if (!check(token)) return;
            if (blobSaver != null) { blobSaver.abort(err, true); blobSaver = null; }
            blobToken = null;
            String url = pageSaveUrl; boolean gal = blobToGallery, last = pageSaveLast;
            runOnUiThread(() -> saveFailedDialog(url, err, gal, last));
        }
    }
    /** 保存全链路失败：给具体原因 + 复制链接 + 选页面图片兜底，
        不再只弹一句 TypeError。blob 链接复制了多半已失效，如实说明。 */
    void saveFailedDialog(String url, String err, boolean toGallery, boolean lastResort) {
        if (isFinishing() || isDestroyed()) return;
        String reason = (err == null || err.isEmpty()) ? "未知原因" : err;
        if (reason.length() > 300) reason = reason.substring(0, 300) + "…";
        boolean isBlob = url != null && url.startsWith("blob:");
        String msg = "原因：" + reason
            + (isBlob ? "\n\n这是网页临时生成的链接，可能已被站点撤销。"
                      : "\n\n链接可能已过期，或站点拦了下载。");
        android.app.AlertDialog.Builder bd = new android.app.AlertDialog.Builder(this)
            .setTitle("保存失败")
            .setMessage(msg)
            .setNegativeButton("关闭", null);
        if (url != null && !url.isEmpty())
            bd.setNeutralButton("复制链接", (d, w) -> copyText(url, "链接已复制"));
        if (!lastResort)
            bd.setPositiveButton("选页面图片保存", (d, w) -> pickPageImage());
        android.app.AlertDialog dlg = bd.create();
        ui.showTop(this, dlg);
    }
    /** 兜底选图：列出页面里的大图（尺寸+域名），用户选一张走完整保存链路。
        站点下载按钮的 blob 已死时，图本身通常还显示在页面里。 */
    void pickPageImage() {
        if (web == null) return;
        String js = "(function(){try{const seen={};const out=[];"
            + "for(const i of document.images){const u=i.currentSrc||i.src;"
            + "if(!u||seen[u])continue;seen[u]=1;"
            + "const w=i.naturalWidth||0,h=i.naturalHeight||0;"
            + "if(w<80||h<80)continue;"
            + "out.push({u:u,w:w,h:h});}"
            + "out.sort((a,b)=>b.w*b.h-a.w*a.h);"
            + "return JSON.stringify(out.slice(0,12));"
            + "}catch(e){return '[]';}})();";
        web.evaluateJavascript(js, value -> {
            try {
                String json = new org.json.JSONTokener(value).nextValue().toString();
                org.json.JSONArray arr = new org.json.JSONArray(json);
                if (arr.length() == 0) { toast("页面里没找到可保存的图片"); return; }
                String[] items = new String[arr.length()];
                String[] urls = new String[arr.length()];
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.getJSONObject(i);
                    urls[i] = o.getString("u");
                    String host = urls[i].startsWith("blob:") ? "页面生成图"
                        : urls[i].startsWith("data:") ? "内嵌图"
                        : android.net.Uri.parse(urls[i]).getHost();
                    items[i] = "图片 " + (i + 1) + " · " + o.getInt("w") + "×"
                        + o.getInt("h") + (host == null ? "" : " · " + host);
                }
                android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
                android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                    .setCustomTitle(ui.dialogHeader(this, "选一张保存到相册",
                        ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
                    .setItems(items, (d, w) ->
                        startDownload(urls[w], null, null, true, true)).create();
                holder[0] = dlg;
                ui.showTop(this, dlg);
            } catch (Exception e) {
                CrashLog.record(this, "列页面图片失败", e);
                toast("列不出页面图片");
            }
        });
    }
    void imageMenu(String img, String href) {
        java.util.List<String> items = new java.util.ArrayList<>();
        items.add("保存图片到相册");
        items.add("复制图片链接");
        items.add("打开图片");
        if (href != null && !href.isEmpty() && !href.equals(img)) items.add("打开图片所在链接");
        String[] arr = items.toArray(new String[0]);
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, "图片",
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(arr, (d, w) -> {
                String item = arr[w];
                if ("保存图片到相册".equals(item)) startDownload(img, null, null, true);
                else if ("复制图片链接".equals(item)) copyText(img, "图片链接已复制");
                else if ("打开图片".equals(item)) web.loadUrl(img);
                else if (href != null) web.loadUrl(href);
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void linkMenu(String link) {
        String[] arr = {"打开链接", "复制链接", "下载链接文件"};
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, "链接",
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(arr, (d, w) -> {
                if (w == 0) web.loadUrl(link);
                else if (w == 1) copyText(link, "链接已复制");
                else startDownload(link, null, null, false);
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void copyText(String text, String msg) {
        android.content.ClipboardManager cm =
            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(
            android.content.ClipData.newPlainText("url", text));
        toast(msg);
    }
    void switchEnv() {
        java.util.List<Store.Env> envs = Store.load(this);
        java.util.List<Store.Env> others = new java.util.ArrayList<>();
        for (Store.Env e : envs) if (!e.id.equals(envId)) others.add(e);
        if (others.isEmpty()) { toast("没有其他环境"); return; }
        String[] names = new String[others.size()];
        for (int i = 0; i < others.size(); i++) {
            Store.Env e = others.get(i);
            names[i] = e.name + (e.account.isEmpty() ? "" : " · " + e.account)
                + (KeepAlive.isKept(this, e.id) ? "（保活中，切回不刷新）" : "");
        }
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, "切换到哪个环境？",
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(names, (d, w) -> openOther(others.get(w))).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void toast(String m) { Toast.makeText(getApplicationContext(), m, Toast.LENGTH_SHORT).show(); }

    /** 当前节点在节点库里的名字；直连/手填代理/库外节点给对应说法。 */
    String currentNodeLabel() {
        if (nodeLink != null && !nodeLink.trim().isEmpty()) {
            for (Store.LibNode n : Store.loadLib(this))
                if (n.link.trim().equals(nodeLink.trim())) return n.name;
            return "库外节点";
        }
        if (proxy != null && !proxy.trim().isEmpty()) return "手填代理";
        return "直连";
    }
    /** 底栏「切IP」：从全局节点库选节点，选中即切换本环境节点并重连。 */
    void switchNode() {
        java.util.List<Store.LibNode> lib = Store.loadLib(this);
        if (lib.isEmpty()) {
            infoDialog("切换 IP / 节点",
                "节点库还是空的。回管理台底部「节点库」批量粘贴导入节点链接，"
                + "导入后这里就能选节点切 IP。");
            return;
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<String> links = new java.util.ArrayList<>(); // null = 直连
        boolean direct = (nodeLink == null || nodeLink.trim().isEmpty())
            && (proxy == null || proxy.trim().isEmpty());
        labels.add((direct ? "✓ " : "　") + "直连（不绑节点）");
        links.add(null);
        if (proxy != null && !proxy.trim().isEmpty()
                && (nodeLink == null || nodeLink.trim().isEmpty())) {
            labels.add("✓ 当前：手填代理 " + proxy.trim());
            links.add(""); // 选它 = 不动
        }
        for (Store.LibNode n : lib) {
            boolean cur = nodeLink != null && n.link.trim().equals(nodeLink.trim());
            labels.add((cur ? "✓ " : "　") + n.name);
            links.add(n.link);
        }
        String[] items = labels.toArray(new String[0]);
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setCustomTitle(ui.dialogHeader(this, "切换 IP / 节点（当前：" + currentNodeLabel() + "）",
                ui.headerBtn(this, "关闭", 0, v -> holder[0].dismiss())))
            .setItems(items, (d, w) -> {
                String link = links.get(w);
                if ("".equals(link)) return; // 手填代理现状，不动
                applyNode(link);
            }).create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    /** 长按底栏「切IP」：直接轮换到节点库里的下一个节点。 */
    void rotateNode() {
        java.util.List<Store.LibNode> lib = Store.loadLib(this);
        if (lib.isEmpty()) { toast("节点库是空的，先回管理台导入节点"); return; }
        int idx = -1;
        for (int i = 0; i < lib.size(); i++)
            if (nodeLink != null && lib.get(i).link.trim().equals(nodeLink.trim())) idx = i;
        Store.LibNode next = lib.get((idx + 1) % lib.size());
        toast("切到节点「" + next.name + "」");
        applyNode(next.link);
    }
    /** 应用新节点：落盘到本环境、停旧 sing-box、重连、刷新当前页、自动验IP查共用。 */
    void applyNode(String link) {
        String cur = nodeLink == null ? "" : nodeLink.trim();
        String nxt = link == null ? "" : link.trim();
        if (cur.equals(nxt) && (proxy == null || proxy.trim().isEmpty())) {
            toast("已经是这个节点了"); return;
        }
        nodeLink = nxt; proxy = "";
        try {
            java.util.List<Store.Env> envs = Store.load(this);
            for (Store.Env e : envs) if (e.id.equals(envId)) { e.node = nxt; e.proxy = ""; }
            Store.save(this, envs);
        } catch (Exception ignored) {}
        flushLoginState(); // 切 IP 重载前先落盘
        proxyGen++; // 作废可能在跑的旧启动线程
        if (singbox != null) { singbox.destroy(); singbox = null; }
        String curUrl = web.getUrl();
        setupProxyAndLoad(curUrl == null || curUrl.isEmpty() ? startUrl : curUrl);
    }

    /** 按当前 nodeLink/proxy 建出口并打开 targetUrl；切节点后也走这里重连。 */
    void setupProxyAndLoad(String targetUrl) {
        final int gen = proxyGen;
        if (nodeLink != null && !nodeLink.trim().isEmpty()) {
            final String link = nodeLink.trim();
            setStatus("节点「" + currentNodeLabel() + "」启动中…", ui.warn);
            new Thread(() -> {
                try {
                    // 切节点时旧 sing-box 刚被 destroy，等端口释放再起新的
                    for (int i = 0; i < 20; i++) {
                        try (java.net.Socket sk = new java.net.Socket()) {
                            sk.connect(new java.net.InetSocketAddress("127.0.0.1", localPort), 200);
                            Thread.sleep(200);
                        } catch (Exception e) { break; }
                    }
                    if (gen != proxyGen) return;
                    startSingbox(link);
                    if (gen != proxyGen) { // 启动期间又切了节点，刚起的这个作废
                        Process p = singbox; singbox = null;
                        if (p != null) p.destroy();
                        return;
                    }
                    // 等本地端口起来
                    boolean up = false;
                    for (int i = 0; i < 40; i++) {
                        Thread.sleep(250);
                        try (java.net.Socket sk = new java.net.Socket()) {
                            sk.connect(new java.net.InetSocketAddress("127.0.0.1", localPort), 300);
                            up = true; break;
                        } catch (Exception ignored) {}
                    }
                    boolean ok = up;
                    runOnUiThread(() -> {
                        if (gen != proxyGen || isFinishing()) return;
                        if (ok) {
                            // 本地端口起来 ≠ 节点出口通。先等代理设置
                            // 真正生效，再探出口，通了才加载页面。
                            setStatus("节点「" + currentNodeLabel() + "」检测出口…", ui.warn);
                            applyProxyThen("http://127.0.0.1:" + localPort, gen,
                                () -> probeThenLoad(targetUrl, gen));
                        } else {
                            setStatus("节点启动失败", ui.danger);
                            showConnProblem("节点启动失败",
                                "节点「" + currentNodeLabel() + "」没启动起来。"
                                + "\n可以重试，或换个节点。",
                                targetUrl);
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (gen != proxyGen || isFinishing()) return;
                        setStatus("节点错误: " + e.getMessage(), ui.danger);
                        showConnProblem("节点错误",
                            "节点「" + currentNodeLabel() + "」出错：" + e.getMessage()
                            + "\n可以重试，或换个节点。",
                            targetUrl);
                    });
                }
            }).start();
        } else if (proxy != null && !proxy.trim().isEmpty()) {
            setStatus("代理检测出口…", ui.warn);
            applyProxyThen(proxy.trim(), gen, () -> probeThenLoad(targetUrl, gen));
        } else {
            applyProxyThen(null, gen, () -> {
                setStatus("直连（未绑节点）", ui.faint);
                web.loadUrl(targetUrl);
                autoVerifyIp();
            });
        }
    }
    /** 设置/清除 WebView 代理并等它真正生效后再继续。
        旧版 setProxyOverride 是异步的却立刻 loadUrl，页面可能沿用旧代理
        或在代理生效前就开始连，表现为一直「正在连接」。回调不来时
        3 秒兜底放行，不卡死。 */
    void applyProxyThen(String rule, int gen, Runnable next) {
        java.util.concurrent.atomic.AtomicBoolean once =
            new java.util.concurrent.atomic.AtomicBoolean(false);
        Runnable go = () -> runOnUiThread(() -> {
            if (!once.compareAndSet(false, true)) return;
            if (gen != proxyGen || isFinishing() || isDestroyed() || web == null) return;
            next.run();
        });
        flushHandler.postDelayed(go, 3000); // 回调丢失兜底
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (rule != null) toast("此 WebView 版本不支持代理设置");
            go.run(); return;
        }
        try {
            if (rule == null) {
                ProxyController.getInstance().clearProxyOverride(
                    command -> new Thread(command).start(), go);
            } else {
                ProxyConfig cfg = new ProxyConfig.Builder().addProxyRule(rule).build();
                ProxyController.getInstance().setProxyOverride(cfg,
                    command -> new Thread(command).start(), go);
            }
        } catch (Exception e) {
            CrashLog.record(this, "设置 WebView 代理失败", e);
            go.run();
        }
    }
    /** 加载前探一次出口：经本环境代理请求目标站（任何 HTTP 状态都算通），
        不通再探一个 IP 查询服务兜底（防目标站单独拦探测）。都失败就
        弹窗让用户重试/切节点，不再把页面扔进无限「正在连接」。 */
    void probeThenLoad(String targetUrl, int gen) {
        new Thread(() -> {
            String err = probeExit(targetUrl);
            runOnUiThread(() -> {
                if (gen != proxyGen || isFinishing() || isDestroyed() || web == null) return;
                if (err == null) {
                    setStatus(nodeLink != null && !nodeLink.trim().isEmpty()
                        ? "节点「" + currentNodeLabel() + "」已连接"
                        : "代理 " + (proxy == null ? "" : proxy.trim()), ui.accent);
                    web.loadUrl(targetUrl);
                    autoVerifyIp();
                } else {
                    setStatus("节点出口不通", ui.danger);
                    showConnProblem("节点出口不通",
                        "经当前节点连不上目标站（" + err + "），节点可能已失效。"
                        + "\n换个节点再试，或重试一次。",
                        targetUrl);
                }
            });
        }).start();
    }
    /** 返回 null=出口通；否则返回失败原因。只在后台线程调用。 */
    String probeExit(String targetUrl) {
        java.net.Proxy px = envProxy();
        String err = probeOne(targetUrl, px);
        if (err == null) return null;
        String err2 = probeOne("https://api.ipify.org?format=json", px);
        return err2 == null ? null : err;
    }
    String probeOne(String url, java.net.Proxy px) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) (px == null
                ? new java.net.URL(url).openConnection()
                : new java.net.URL(url).openConnection(px));
            c.setConnectTimeout(5000); c.setReadTimeout(5000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) Ova");
            int code = c.getResponseCode(); // 拿到任何状态码 = 出口通
            return code > 0 ? null : "无响应";
        } catch (Exception e) {
            String m = e.getMessage();
            if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
            return m.length() > 60 ? m.substring(0, 60) : m;
        } finally { if (c != null) c.disconnect(); }
    }
    /** 连接出问题统一弹窗：重试（重启节点重连）/ 切节点 / 继续等或仍打开。
        同一轮加载只弹一次，防看门狗与错误回调重复弹。 */
    void showConnProblem(String title, String msg, String targetUrl) {
        if (isFinishing() || isDestroyed()) return;
        if (connDialogGen == proxyGen && pageFinished) return;
        connDialogGen = proxyGen;
        progress.setVisibility(View.GONE);
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("重试", (d, w) -> {
                connDialogGen = -1;
                proxyGen++;
                if (singbox != null) { singbox.destroy(); singbox = null; }
                setupProxyAndLoad(targetUrl == null ? startUrl : targetUrl);
            })
            .setNeutralButton("切节点", (d, w) -> { connDialogGen = -1; switchNode(); })
            .setNegativeButton("继续等", null)
            .create();
        ui.showTop(this, dlg);
    }
    void startSingbox(String link) throws Exception {
        String cfg = NodeParser.config(link, localPort);
        File dir = new File(getFilesDir(), "singbox_" + envId);
        dir.mkdirs();
        File cfgFile = new File(dir, "config.json");
        java.nio.file.Files.write(cfgFile.toPath(), cfg.getBytes(StandardCharsets.UTF_8));
        String bin = getApplicationInfo().nativeLibraryDir + "/libsingbox.so";
        ProcessBuilder pb = new ProcessBuilder(bin, "run", "-c", cfgFile.getAbsolutePath(), "-D", dir.getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File(dir, "singbox.log"));
        singbox = pb.start();
    }
    // 打开环境时自动验一次出口 IP（静默记录，不弹窗；共用 IP 才 toast 警示）
    void autoVerifyIp() {
        new Thread(() -> {
            try {
                IpRisk.Result r = IpRisk.query(envProxy());
                IpRisk.record(this, envId, r.ip, r.region);
                saveLastIp(r.ip);
                String warn = sharedWarning(r.ip);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || status == null) return;
                    status.setText(status.getText() + " · 出口 " + r.ip);
                    if (warn != null) toast(warn);
                });
            } catch (Exception ignored) { /* 自动检测失败静默，手动验IP可看原因 */ }
        }).start();
    }
    /** 只提醒同类账号（同平台/同类别）共用出口 IP；跨类别共用不提醒，返回 null。 */
    String sharedWarning(String ip) {
        java.util.List<Store.Env> envs = Store.load(this);
        Store.Env me = null;
        for (Store.Env e : envs) if (e.id.equals(envId)) me = e;
        String myCategory = me == null ? "" : categoryOf(me);
        java.util.List<String> sameCategory = new java.util.ArrayList<>();
        for (Store.Env e : envs) {
            if (e.id.equals(envId) || e.lastIp == null || !ip.equals(e.lastIp.trim())) continue;
            if (categoryOf(e).equals(myCategory)) sameCategory.add(e.name);
        }
        if (!sameCategory.isEmpty())
            return "⚠ 与同平台环境共用出口 IP：" + String.join("、", sameCategory);
        return null;
    }
    /** 账号类别：已知平台按平台名；自定义站点按域名分开，不同站点不算同类。 */
    static String categoryOf(Store.Env e) {
        String plat = platformOf(e);
        if (!"自定义".equals(plat)) return plat;
        String host = "";
        try { host = new java.net.URI(e.url).getHost(); } catch (Exception ignored) {}
        return "自定义:" + (host == null ? "" : host.toLowerCase(java.util.Locale.ROOT));
    }
    static String platformOf(Store.Env e) {
        String host = "";
        try { host = new java.net.URI(e.url).getHost(); } catch (Exception ignored) {}
        if (host == null) return "自定义";
        host = host.toLowerCase(java.util.Locale.ROOT);
        if (host.contains("hark.com")) return "Hark";
        if (host.contains("muse.ai")) return "Muse";
        if (host.contains("chatgpt.com") || host.contains("openai.com")) return "ChatGPT";
        if (host.contains("claude.ai")) return "Claude";
        if (host.contains("gemini.google.com")) return "Gemini";
        if (host.contains("grok.com")) return "Grok";
        if (host.contains("doubao.com")) return "豆包";
        if (host.contains("cue.im")) return "Cue";
        return "自定义";
    }
    // 验IP：多服务轮换兜底，请求走本环境代理出口；结果记入 IP 历史并查共用。
    void verifyIp() {
        if (verifying) return;
        verifying = true;
        verifyBtn.setText("◌\n验IP中");
        verifyBtn.setTextColor(ui.faint);
        new Thread(() -> {
            java.net.Proxy px = envProxy();
            try {
                IpRisk.Result r = IpRisk.query(px);
                IpRisk.Seg seg = IpRisk.record(this, envId, r.ip, r.region);
                saveLastIp(r.ip);
                String warn = sharedWarning(r.ip);
                long now = System.currentTimeMillis();
                String msg = "出口 IP：" + r.ip
                    + (r.region.isEmpty() ? "" : "\n地区：" + r.region)
                    + "\n来源：" + r.service
                    + (px == null ? "\n（直连，未绑节点）" : "\n（经本环境节点/代理）")
                    + (seg != null ? "\n当前 IP 已持续：" + IpRisk.fmtDuration(now - seg.start)
                        + "（自 " + IpRisk.fmtTime(seg.start) + "）" : "")
                    + (warn != null ? "\n\n" + warn : "\n\n未发现同平台环境共用此 IP");
                runOnUiThread(() -> { resetVerifyBtn(); infoDialog("验IP", msg); });
            } catch (Exception e) {
                String msg = "全部查询服务都失败了，可能是节点没连通或被限流。\n" + e.getMessage();
                runOnUiThread(() -> { resetVerifyBtn(); infoDialog("验IP失败", msg); });
            }
        }).start();
    }
    void infoDialog(String title, String msg) {
        if (isFinishing() || isDestroyed()) return; // 异步结果回来时页面已关，弹窗会 BadToken 闪退
        TextView tv = ui.tv(this, msg, 14, ui.text);
        tv.setLineSpacing(0, 1.45f);
        ui.pad(tv, this, 20, 14, 20, 18);
        android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setView(ui.dialogShell(this, title, tv,
                ui.headerBtn(this, "好", 1, v -> holder[0].dismiss())))
            .create();
        holder[0] = dlg;
        ui.showTop(this, dlg);
    }
    void resetVerifyBtn() {
        verifying = false;
        if (verifyBtn != null) { verifyBtn.setText("◎\n验IP"); verifyBtn.setTextColor(ui.sub); }
    }
    void saveLastIp(String ip) {
        try {
            java.util.List<Store.Env> envs = Store.load(this);
            for (Store.Env e : envs) if (e.id.equals(envId)) e.lastIp = ip;
            Store.save(this, envs);
        } catch (Exception ignored) {}
    }
    // 本环境出口代理：绑节点走 sing-box 本地转发；手填代理按 scheme 解析；直连返回 null
    java.net.Proxy envProxy() {
        if (nodeLink != null && !nodeLink.trim().isEmpty())
            return new java.net.Proxy(java.net.Proxy.Type.HTTP,
                new java.net.InetSocketAddress("127.0.0.1", localPort));
        if (proxy != null && !proxy.trim().isEmpty()) {
            try {
                java.net.URI u = new java.net.URI(proxy.trim());
                java.net.Proxy.Type t = "socks5".equalsIgnoreCase(u.getScheme())
                    || "socks".equalsIgnoreCase(u.getScheme())
                    ? java.net.Proxy.Type.SOCKS : java.net.Proxy.Type.HTTP;
                int port = u.getPort() > 0 ? u.getPort() : 8080;
                return new java.net.Proxy(t,
                    new java.net.InetSocketAddress(u.getHost(), port));
            } catch (Exception ignored) {}
        }
        return null;
    }
    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_BACK && popupWeb != null) { closePopup(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && customView != null) { exitFullscreen(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) { web.goBack(); return true; }
        if (code == KeyEvent.KEYCODE_BACK && immersive) { toggleFullscreen(false); return true; }
        // 退到管理台但保活本环境，切回来不刷新（保活关了 goManagement 内会关）
        if (code == KeyEvent.KEYCODE_BACK) { goManagement(); return true; }
        return super.onKeyDown(code, e);
    }
    /** 所有退出路径（返回管理台/更多菜单/系统返回键/切环境）统一先落盘。 */
    @Override public void finish() {
        prepareLeave();
        super.finish();
    }
    @Override protected void onPause() {
        // 切到别的账号/回管理台/切后台：先落盘（登录态不受保活影响）。
        // 保活开着时不 web.onPause()：页面 JS/连接保持，切回来原样
        // 恢复不刷新；保活关了按旧行为暂停 WebView。
        // 看门狗同步暂停计时，免得回来误报连接超时。
        resumed = false;
        flushLoginState();
        flushHandler.removeCallbacks(periodicFlush);
        flushHandler.removeCallbacks(loadWatchdog);
        // muse.ai 长连接预览：切后台也不暂停 JS，免得回来预览僵住
        if (web != null && !KeepAlive.enabled(this) && !museCompat) {
            try { web.onPause(); } catch (Exception ignored) {}
        }
        super.onPause();
    }
    @Override protected void onStop() {
        super.onStop();
        if (isFinishing() || isDestroyed()) return;
        // 登记保活并按设置时长计时，到期自回收释放内存
        KeepAlive.registerBackground(this, envId, slot);
        flushHandler.removeCallbacks(keepAliveExpiry);
        int minutes = KeepAlive.loadSettings(this).minutes;
        if (minutes > 0)
            flushHandler.postDelayed(keepAliveExpiry, minutes * 60000L);
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (resumed || isFinishing()) return;
        // 系统内存紧张：保活让路。严重时全回收；一般紧张只留最近用的一个。
        if (level >= TRIM_MEMORY_MODERATE) finish();
        else if (level >= TRIM_MEMORY_BACKGROUND
                && KeepAlive.backgroundRank(this, envId) > 0) finish();
    }
    @Override public void onLowMemory() {
        super.onLowMemory();
        if (!resumed && !isFinishing()
                && KeepAlive.backgroundRank(this, envId) > 0) finish();
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        flushHandler.removeCallbacks(keepAliveExpiry);
        KeepAlive.registerForeground(this, envId, slot);
        KeepAlive.markEnv(this, envId); // 切出软件后点图标回来恢复本环境
        try { // 最近任务卡片显示环境名，不是一堆分不清的 Ova
            if (android.os.Build.VERSION.SDK_INT >= 28)
                setTaskDescription(new android.app.ActivityManager.TaskDescription(
                    envName, R.mipmap.ic_launcher, 0xFF0D4A3C));
            else
                setTaskDescription(new android.app.ActivityManager.TaskDescription(
                    envName, null, 0xFF0D4A3C));
        } catch (Exception ignored) {}
        KeepAlive.enforce(this, envId); // 超量/到期的后台保活回收最旧的
        // 必须与 onPause 的 web.onPause() 成对恢复，否则页面 JS 定时器
        // 一直停着，SPA 会永远停在「正在连接」。
        if (web != null) { try { web.onResume(); } catch (Exception ignored) {} }
        flushHandler.removeCallbacks(periodicFlush);
        flushHandler.postDelayed(periodicFlush, 10000);
        if (!pageFinished && loadingUrl != null) {
            flushHandler.removeCallbacks(loadWatchdog);
            flushHandler.postDelayed(loadWatchdog, 25000);
        }
    }
    @Override protected void onDestroy() {
        flushLoginState();
        flushHandler.removeCallbacks(keepAliveExpiry);
        KeepAlive.unregister(this, envId);
        if (evictReceiver != null) {
            try { unregisterReceiver(evictReceiver); } catch (Exception ignored) {}
            evictReceiver = null;
        }
        flushHandler.removeCallbacks(delayedFlush);
        flushHandler.removeCallbacks(periodicFlush);
        flushHandler.removeCallbacks(loadWatchdog);
        flushHandler.removeCallbacks(musePreviewWatchdog);
        proxyGen++; // 作废在跑的启动线程
        if (fileCallback != null) {
            try { fileCallback.onReceiveValue(null); } catch (Exception ignored) {}
            fileCallback = null;
        }
        if (pendingPerm != null) {
            try { pendingPerm.deny(); } catch (Exception ignored) {}
            pendingPerm = null;
        }
        closePopup();
        if (singbox != null) { singbox.destroy(); singbox = null; }
        if (web != null) {
            try {
                web.stopLoading();
                ViewGroup parent = (ViewGroup) web.getParent();
                if (parent != null) parent.removeView(web);
                web.removeAllViews();
                web.destroy();
            } catch (Exception e) { CrashLog.record(this, "WebView destroy 异常", e); }
            web = null;
        }
        flushLoginState(); // WebView destroy 后再落一次
        boolean finishing = isFinishing();
        super.onDestroy();
        // 环境进程用完即退：释放 WebView/sing-box 内存，也避免下次进环境时
        // 进程被缓存复用导致数据目录后缀冲突。重建（recreate/配置变化）不杀。
        // 延迟 15 秒再杀：给 localStorage/DOM storage 的异步写留落盘时间
        // （Cookie 已同步 flush，localStorage 没有同步落盘接口）；
        // 代次核对：期间快速重进同一环境（新 Activity 已建）就不杀。
        if (finishing && !isChangingConfigurations()) {
            final int gen = myGen;
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (activityGen == gen)
                    android.os.Process.killProcess(android.os.Process.myPid());
            }, 15000);
        }
    }
}
