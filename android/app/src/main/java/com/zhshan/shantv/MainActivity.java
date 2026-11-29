package com.zhshan.shantv;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.widget.Toast;


/** 山影视主界面：内置本地服务器 + WebView；电视自动进入 TV 桌面 */
public class MainActivity extends Activity {

    private static final String BASE = "http://127.0.0.1:17891";
    private static final String PREFS = "shan_tv_prefs";
    private static final String KEY_FORCE_MODE = "force_mode"; // tv / phone / (空)=自动

    private WebView webView;
    private LocalServer server;
    private boolean isTv = false;
    private long lastBackPress = 0;
    private volatile boolean typing = false;

    /** 输入法面板是否占用了屏幕。系统软键盘弹出时，按键必须先交给输入法。 */
    private boolean keyboardVisible() {
        try {
            android.graphics.Rect r = new android.graphics.Rect();
            getWindow().getDecorView().getWindowVisibleDisplayFrame(r);
            int h = getWindow().getDecorView().getHeight();
            return (h - r.bottom) > h / 5;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        isTv = "tv".equals(getForceMode()) || (!"phone".equals(getForceMode()) && detectTv());

        webView = new WebView(this);
        setContentView(webView);
        webView.setBackgroundColor(0xFF08080E);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " ShanTV/1.0");

        // 纯 TV 版：所有请求走内置本地代理（tv.html 已注入免密 auth），
        // 不再劫持 config.js 切到 Cloudflare —— 老电视 WebView 对跨域 CF 代理兼容性差，
        // 本地 /proxy/ 更稳定，且豆瓣图片已带 Referer。
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void switchMode(String mode) {
                runOnUiThread(() -> MainActivity.this.switchMode(mode));
            }
            @android.webkit.JavascriptInterface
            public void setTyping(boolean v) {
                typing = v;
            }
        }, "ShanTV");

        try {
            server = new LocalServer(this);
            server.start();
        } catch (Exception e) {
            e.printStackTrace();
        }
        // 纯 TV 版：无条件进入电视桌面，不再依赖 detectTv（国产盒子常误判为手机）
        isTv = true;
        webView.loadUrl(BASE + "/tv.html");
    }

    /**
     * 遥控器按键处理：电视盒子的 DPAD 按键不会可靠地转成网页 keydown，
     * 因此在原生层拦截，转成对 TV 页 JS 函数的调用。
     * 只在 TV 首页拦截；播放器页面放行，保留其原生播放控制。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int action = event.getAction();
        int code = event.getKeyCode();
        String url = webView != null ? webView.getUrl() : null;
        boolean onTvPage = url != null && url.contains("/tv.html");
        boolean onPlayerPage = url != null && url.contains("/tvplayer.html");

        // 输入法面板弹出时，方向键要留给候选词选择、OK 要留给候选词上屏。
        // 这里如果继续转成 tvMove/tvEnter，输入法收不到确认键，候选词无法上屏，
        // 网页拿到的 input.value 是空的，表现为“一搜就清空”。
        if (typing && !keyboardVisible()) typing = false;
        if (onTvPage && (typing || keyboardVisible())) {
            return super.dispatchKeyEvent(event);
        }

        if (action == KeyEvent.ACTION_DOWN) {
            final String js;
            if (onPlayerPage) {
                /* TV 播放器：OK 播放/暂停，左右 10 秒，上下 60 秒 */
                switch (code) {
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:      js = "window.tvpToggle&&tvpToggle()"; break;
                    case KeyEvent.KEYCODE_DPAD_LEFT:  js = "window.tvpSeek&&tvpSeek(-10)"; break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT: js = "window.tvpSeek&&tvpSeek(10)"; break;
                    case KeyEvent.KEYCODE_DPAD_UP:    js = "window.tvpSeek&&tvpSeek(60)"; break;
                    case KeyEvent.KEYCODE_DPAD_DOWN:  js = "window.tvpSeek&&tvpSeek(-60)"; break;
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                    case KeyEvent.KEYCODE_MEDIA_PAUSE: js = "window.tvpToggle&&tvpToggle()"; break;
                    case KeyEvent.KEYCODE_BACK:       js = null; break;
                    default: return super.dispatchKeyEvent(event);
                }
            } else if (onTvPage) {
                switch (code) {
                    case KeyEvent.KEYCODE_DPAD_UP:    js = "window.tvMove&&tvMove('up')"; break;
                    case KeyEvent.KEYCODE_DPAD_DOWN:  js = "window.tvMove&&tvMove('down')"; break;
                    case KeyEvent.KEYCODE_DPAD_LEFT:  js = "window.tvMove&&tvMove('left')"; break;
                    case KeyEvent.KEYCODE_DPAD_RIGHT: js = "window.tvMove&&tvMove('right')"; break;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:      js = "window.tvEnter&&tvEnter()"; break;
                    case KeyEvent.KEYCODE_BACK:       js = null; break;
                    default: return super.dispatchKeyEvent(event);
                }
            } else {
                return super.dispatchKeyEvent(event);
            }
            if (js != null) {
                webView.evaluateJavascript(js, null);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** 手动切换显示模式，供 TV 首页按钮调用 */
    public void switchMode(final String mode) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_FORCE_MODE, mode).apply();
        Toast.makeText(this, "已切换" + ("tv".equals(mode) ? "电视版" : "手机版") + "，正在重启…", Toast.LENGTH_SHORT).show();
        webView.postDelayed(new Runnable() {
            @Override public void run() { recreate(); }
        }, 500);
    }

    private String getForceMode() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_FORCE_MODE, "");
    }

    /** 多重判断：系统电视模式 / leanback 特性 / 大屏高分辨率 */
    private boolean detectTv() {
        try {
            UiModeManager um = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (um != null && um.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        } catch (Exception ignore) { }
        try {
            if (getPackageManager().hasSystemFeature("android.software.leanback")) return true;
        } catch (Exception ignore) { }
        try {
            DisplayMetrics m = new DisplayMetrics();
            getWindowManager().getDefaultDisplay().getMetrics(m);
            float widthDp = m.widthPixels / m.density;
            float heightDp = m.heightPixels / m.density;
            // 电视/盒子的逻辑屏幕通常 >= 960dp 宽
            if (widthDp >= 960 && heightDp >= 540) return true;
        } catch (Exception ignore) { }
        return false;
    }

    @Override
    public void onBackPressed() {
        String url = webView != null ? webView.getUrl() : null;
        boolean onTvPage = url != null && url.contains("/tv.html");
        boolean onPlayerPage = url != null && url.contains("/tvplayer.html");
        // TV 播放器：返回键直接退出播放，回到选集页
        if (onPlayerPage) {
            webView.evaluateJavascript("window.tvpBack&&tvpBack()", null);
            return;
        }
        // TV 页：让网页自己处理逐层返回（设置/选集→结果→首页）
        if (onTvPage) {
            webView.evaluateJavascript(
                "(function(){if(typeof tvBack==='function'){return tvBack()?'1':'0';}return '0';})()",
                value -> {
                    boolean consumed = value != null && value.contains("1");
                    if (!consumed) confirmExit();
                });
            return;
        }
        if (webView.canGoBack()) {
            webView.goBack();
            return;
        }
        confirmExit();
    }

    private void confirmExit() {
        final long now = System.currentTimeMillis();
        if (now - lastBackPress < 2500) {
            super.onBackPressed();
        } else {
            lastBackPress = now;
            Toast.makeText(this, "再按一次退出山影视", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.stop();
        super.onDestroy();
    }
}
