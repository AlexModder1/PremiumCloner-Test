package top.niunaijun.blackbox.proxy;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.TwitterLoginCompat;

/**
 * Dedicated in-host WebView for iMSDK Twitter login (in-comm1.globh.com/web/prod/twitterlogin.html).
 * Intercepts the itop100211259835:// callback inside WebViewClient before Android OS can route
 * it to an externally installed copy of the guest app, and relays it directly to the virtual guest.
 */
public class TwitterWebLoginActivity extends Activity {
    private static final String TAG = "TwitterWebLogin";
    public static final String EXTRA_URL = "twitter_login_url";
    public static final String EXTRA_GUEST_PKG = "twitter_guest_pkg";
    public static final String EXTRA_USER_ID = "twitter_user_id";

    private WebView webView;
    private ProgressBar progressBar;
    private String guestPackage;
    private int userId;
    private boolean relayed = false;
    private boolean launchedNativeApp = false;
    private static java.lang.ref.WeakReference<TwitterWebLoginActivity> activeInstance;

    public static void finishIfActive() {
        TwitterWebLoginActivity act = activeInstance != null ? activeInstance.get() : null;
        if (act != null && !act.isFinishing()) {
            act.runOnUiThread(act::finish);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new java.lang.ref.WeakReference<>(this);

        Intent src = getIntent();
        String url = src != null ? src.getStringExtra(EXTRA_URL) : null;
        guestPackage = src != null ? src.getStringExtra(EXTRA_GUEST_PKG) : null;
        userId = src != null ? src.getIntExtra(EXTRA_USER_ID, 0) : 0;

        if (url == null || url.isEmpty() || guestPackage == null || guestPackage.isEmpty()) {
            Slog.w(TAG, "Missing url or guestPackage; finishing");
            finish();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Top bar with close button
        FrameLayout topBar = new FrameLayout(this);
        topBar.setBackgroundColor(Color.parseColor("#1DA1F2"));
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        topBar.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("X / Twitter Login");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16f);
        FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
        topBar.addView(title, titleLp);

        ImageButton closeBtn = new ImageButton(this);
        closeBtn.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
        closeBtn.setBackgroundColor(Color.TRANSPARENT);
        closeBtn.setColorFilter(Color.WHITE);
        closeBtn.setOnClickListener(v -> finish());
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
        topBar.addView(closeBtn, closeLp);

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        root.addView(progressBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (3 * getResources().getDisplayMetrics().density)));

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        String ua = settings.getUserAgentString();
        if (ua != null) {
            settings.setUserAgentString(ua.replace("; wv", ""));
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar != null) {
                    progressBar.setProgress(newProgress);
                    progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                return handleUri(uri);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String urlStr) {
                return handleUri(urlStr != null ? Uri.parse(urlStr) : null);
            }
        });

        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        Slog.d(TAG, "Loading Twitter login URL in host WebView for guest=" + guestPackage);
        webView.loadUrl(url);
    }

    private boolean tryLaunchNativeTwitterApp(Uri uri) {
        String host = uri.getHost();
        String path = uri.getPath();
        if (host == null || path == null) return false;
        String lowerHost = host.toLowerCase(java.util.Locale.ROOT);
        String lowerPath = path.toLowerCase(java.util.Locale.ROOT);
        boolean isTwitterHost = "api.twitter.com".equals(lowerHost)
                || "twitter.com".equals(lowerHost)
                || "mobile.twitter.com".equals(lowerHost)
                || "x.com".equals(lowerHost)
                || "mobile.x.com".equals(lowerHost);
        if (!isTwitterHost) return false;
        if (!lowerPath.contains("oauth") && !lowerPath.contains("authorize")) return false;

        String[] pkgs = {"com.twitter.android", "com.x.android"};
        Uri[] candidates = "api.twitter.com".equals(lowerHost)
                ? new Uri[]{uri, uri.buildUpon().authority("twitter.com").build()}
                : new Uri[]{uri};

        for (String pkg : pkgs) {
            for (Uri candidate : candidates) {
                Intent appIntent = new Intent(Intent.ACTION_VIEW, candidate);
                appIntent.addCategory(Intent.CATEGORY_DEFAULT);
                appIntent.addCategory(Intent.CATEGORY_BROWSABLE);
                appIntent.setPackage(pkg);
                appIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (getPackageManager().resolveActivity(appIntent, 0) != null) {
                    try {
                        Slog.d(TAG, "Handing off Twitter OAuth to native app=" + pkg + " host=" + candidate.getHost());
                        startActivity(appIntent);
                        launchedNativeApp = true;
                        return true;
                    } catch (Throwable t) {
                        Slog.w(TAG, "Failed to launch native Twitter app=" + pkg + ": " + t.getMessage());
                    }
                }
            }
        }
        return false;
    }

    private boolean handleUri(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            if (!launchedNativeApp && tryLaunchNativeTwitterApp(uri)) {
                return true;
            }
            return false;
        }
        if (relayed) {
            return true;
        }
        relayed = true;

        Slog.d(TAG, "Intercepted callback scheme=" + scheme + " host=" + uri.getHost()
                + " -> relaying to virtual guest=" + guestPackage);

        Intent target = new Intent(Intent.ACTION_VIEW, uri);
        target.addCategory(Intent.CATEGORY_DEFAULT);
        target.addCategory(Intent.CATEGORY_BROWSABLE);
        target.setPackage(guestPackage);
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        Handler mainHandler = new Handler(Looper.getMainLooper());
        mainHandler.post(() -> {
            try {
                BlackBoxCore.getBActivityManager().startActivity(target, userId);
            } catch (Throwable t) {
                Slog.e(TAG, "Failed to relay Twitter callback to virtual guest", t);
                finish();
                return;
            }
            mainHandler.postDelayed(this::finish, 120L);
        });
        return true;
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        TwitterLoginCompat.stopKeepAlive(this);
        TwitterLoginCompat.clearSession(this);
        if (webView != null) {
            try {
                webView.destroy();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }
}
