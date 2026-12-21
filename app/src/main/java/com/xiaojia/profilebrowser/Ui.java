package com.xiaojia.profilebrowser;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

// 统一设计令牌：配色 / 圆角 / 间距 / 触控反馈，跟随系统深色模式。
// 主色取克制的绿色（与叠号一类成熟产品的质感对齐，只借鉴组织与质感）。
public class Ui {
    public final boolean dark;
    public final int bg, card, text, sub, faint, accent, accentText, accentSoft,
            line, chip, chipOn, danger, warn, pressed, navBg;
    public Ui(Context c) {
        dark = (c.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = Color.rgb(16, 18, 17); card = Color.rgb(30, 34, 31);
            text = Color.rgb(242, 245, 242); sub = Color.rgb(160, 170, 162);
            faint = Color.rgb(116, 126, 118);
            accent = Color.rgb(52, 199, 123); accentText = Color.WHITE;
            accentSoft = Color.rgb(28, 58, 42);
            line = Color.rgb(44, 50, 45); chip = Color.rgb(38, 43, 39);
            chipOn = accent; danger = Color.rgb(255, 107, 96);
            warn = Color.rgb(255, 183, 77); pressed = Color.rgb(44, 50, 45);
            navBg = Color.rgb(24, 27, 25);
        } else {
            bg = Color.rgb(245, 246, 248); card = Color.WHITE;
            text = Color.rgb(20, 27, 23); sub = Color.rgb(102, 112, 105);
            faint = Color.rgb(150, 158, 152);
            accent = Color.rgb(9, 158, 88); accentText = Color.WHITE;
            accentSoft = Color.rgb(228, 246, 236);
            line = Color.rgb(233, 236, 233); chip = Color.rgb(238, 241, 238);
            chipOn = accent; danger = Color.rgb(217, 64, 52);
            warn = Color.rgb(217, 138, 20); pressed = Color.rgb(237, 240, 237);
            navBg = Color.WHITE;
        }
    }
    public int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
    public GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(c, radiusDp));
        return d;
    }
    public GradientDrawable roundStroke(int color, int stroke, float radiusDp, Context c) {
        GradientDrawable d = round(color, radiusDp, c);
        d.setStroke(Math.max(1, dp(c, 0.7f)), stroke);
        return d;
    }
    public GradientDrawable oval(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL); d.setColor(color);
        return d;
    }
    public GradientDrawable ovalStroke(int color, int stroke, Context c) {
        GradientDrawable d = oval(color);
        d.setStroke(dp(c, 2), stroke);
        return d;
    }
    /** 圆角底 + 水波纹触控反馈。 */
    public RippleDrawable ripple(int color, float radiusDp, Context c) {
        int rippleColor = dark ? Color.argb(52, 255, 255, 255)
                               : Color.argb(36, 20, 40, 28);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                round(color, radiusDp, c), round(Color.WHITE, radiusDp, c));
    }
    /** 给已有背景的 View 叠一层水波纹前景。 */
    public void pressable(View v, float radiusDp, Context c) {
        int rippleColor = dark ? Color.argb(52, 255, 255, 255)
                               : Color.argb(36, 20, 40, 28);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(rippleColor),
                null, round(Color.WHITE, radiusDp, c)));
        v.setClickable(true);
    }
    public void elevate(View v, Context c, float dpv) {
        v.setElevation(dp(c, dpv));
        if (Build.VERSION.SDK_INT >= 28)
            v.setOutlineAmbientShadowColor(Color.argb(28, 20, 35, 25));
    }
    public TextView tv(Context c, String s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }
    public TextView bold(Context c, String s, float size, int color) {
        TextView t = tv(c, s, size, color);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }
    // 头像色：按名字取一组柔和色
    public static int avatarColor(String name) {
        int[] cs = {0xFF1F9D66,0xFF3E7CB1,0xFF8E5EA2,0xFFC26D3D,0xFF1F8A8C,0xFFB04A6B,0xFF6B8E2E,0xFF6B5CA5};
        int h = name == null ? 0 : Math.abs(name.hashCode());
        return cs[h % cs.length];
    }
    public void pad(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(dp(c,l), dp(c,t), dp(c,r), dp(c,b));
    }

    public void statusBar(android.app.Activity a) {
        a.getWindow().setStatusBarColor(bg);
        a.getWindow().setNavigationBarColor(navBg);
        View decor = a.getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (!dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        else flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        decor.setSystemUiVisibility(flags);
    }


    /** 全屏：只藏 App 自己的上下栏（由各 Activity 控制），
        手机状态栏和导航栏保留显示，不进系统沉浸模式。 */
    public void setImmersive(android.app.Activity a, boolean on) {
        View decor = a.getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) c.show(android.view.WindowInsets.Type.systemBars());
        }
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        statusBar(a);
    }
    // 划屏退出手势状态（每个 Activity 一个 Ui 实例，互不干扰）
    private float swipeDownX, swipeDownY;
    private long swipeDownTime;
    /** 全屏划屏退出：状态栏常显，靠边缘手势——
        从屏幕上边缘往下划、或下边缘往上划，退出全屏。
        在 Activity.dispatchTouchEvent 里调用，不拦截触摸（返回后照常分发）。 */
    public void handleSwipeExitTouch(android.app.Activity a,
            android.view.MotionEvent ev, boolean immersive, Runnable onExit) {
        if (!immersive) return;
        int h = a.getWindow().getDecorView().getHeight();
        if (h <= 0) return;
        float edge = dp(a, 56), need = dp(a, 48);
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                swipeDownX = ev.getX(); swipeDownY = ev.getY();
                swipeDownTime = ev.getEventTime();
                break;
            case android.view.MotionEvent.ACTION_UP: {
                float dy = ev.getY() - swipeDownY;
                float dx = Math.abs(ev.getX() - swipeDownX);
                long dt = ev.getEventTime() - swipeDownTime;
                boolean fromTop = swipeDownY <= edge && dy >= need;
                boolean fromBottom = swipeDownY >= h - edge && dy <= -need;
                if ((fromTop || fromBottom) && dx < Math.abs(dy) && dt < 800)
                    onExit.run();
                break;
            }
        }
    }

    /** 弹窗顶部按钮：保存/取消/完成/关闭都放右上角，输入法弹起也挡不住。
        style: 0=次要(灰底) 1=主要(绿底) 2=危险(红底) */
    public TextView headerBtn(Context c, String s, int style, View.OnClickListener l) {
        TextView b = bold(c, s, 13.5f, style == 0 ? sub : Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setBackground(ripple(style == 1 ? accent : style == 2 ? danger : chip, 16, c));
        pad(b, c, 13, 8, 13, 8);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(c, 8);
        b.setLayoutParams(lp);
        b.setContentDescription(s);
        b.setOnClickListener(l);
        return b;
    }
    /** 弹窗标题栏：标题在左，操作按钮在右上角（固定，不随内容滚动）。 */
    public LinearLayout dialogHeader(Context c, String title, TextView... btns) {
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(bg);
        pad(head, c, 20, 14, 14, 10);
        TextView t = bold(c, title, 16.5f, text);
        t.setLayoutParams(new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(t);
        for (TextView b : btns) head.addView(b);
        return head;
    }
    /** 带顶部按钮栏的弹窗内容：标题栏 + 分割线 + 内容区（内容自己滚动）。 */
    public LinearLayout dialogShell(Context c, String title, View content, TextView... btns) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.addView(dialogHeader(c, title, btns));
        View divider = new View(c);
        divider.setBackgroundColor(line);
        divider.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.7f))));
        root.addView(divider);
        ViewGroup.LayoutParams lp = content.getLayoutParams();
        if (lp == null) lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(content, lp);
        return root;
    }
    /** 弹窗靠上显示 + 键盘弹起时压缩内容区，顶部按钮始终可见可点。 */
    public void showTop(Context c, android.app.AlertDialog dlg) {
        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            WindowManager.LayoutParams a = w.getAttributes();
            a.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            a.y = dp(c, 36);
            w.setAttributes(a);
        }
    }
}
