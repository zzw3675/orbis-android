package com.xiaojia.profilebrowser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** 同槽位换环境的中转：旧环境进程必须先死（数据目录后缀每进程
    只能绑一次），它自己没法杀完自己再拉起新环境，所以把启动
    请求交给主进程的这个接收器，延迟等旧进程退出后再打开。
    保活下同槽位两个环境不能同时留着，后开的顶掉先开的。 */
public class EnvLaunchReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.xiaojia.profilebrowser.LAUNCH_ENV";
    @Override public void onReceive(Context c, Intent it) {
        final Bundle extras = it.getExtras();
        if (extras == null || extras.getString("id") == null) return;
        final PendingResult pr = goAsync();
        final Context app = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                Store.Env e = new Store.Env();
                e.id = extras.getString("id", "");
                e.name = extras.getString("name", "");
                e.account = extras.getString("account", "");
                e.node = extras.getString("node", "");
                e.proxy = extras.getString("proxy", "");
                e.url = extras.getString("url", "https://hark.com");
                e.fingerprint = extras.getBoolean("fingerprint", false);
                e.seed = extras.getLong("seed", 1);
                e.slot = extras.getInt("slot", 0);
                app.startActivity(KeepAlive.envIntent(app, e));
            } catch (Exception ex) {
                CrashLog.record(app, "中转打开环境失败", ex);
            } finally {
                pr.finish();
            }
        }, 5500);
    }
    /** 环境进程内调用：把目标环境交给主进程延迟打开，自己随后退出。 */
    static void launchLater(Context c, Intent envIntent) {
        Intent it = new Intent(c, EnvLaunchReceiver.class);
        it.setAction(ACTION);
        if (envIntent.getExtras() != null) it.putExtras(envIntent.getExtras());
        c.sendBroadcast(it);
    }
}
