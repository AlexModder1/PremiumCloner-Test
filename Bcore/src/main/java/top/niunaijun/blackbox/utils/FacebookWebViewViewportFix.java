package top.niunaijun.blackbox.utils;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps Facebook/IMSDK verification usable inside the virtual guest.
 *
 * Important: this class never solves, clicks or bypasses a CAPTCHA. It only
 * adjusts orientation, viewport, zoom and scrolling so the normal verification
 * controls remain reachable by the user.
 */
public final class FacebookWebViewViewportFix {
    private static final String TAG = "FacebookViewportFix";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Map<WebView, Boolean> BASE_CONFIGURED =
            Collections.synchronizedMap(new WeakHashMap<WebView, Boolean>());
    private static final Map<WebView, Long> LAST_FORCE_SCALE =
            Collections.synchronizedMap(new WeakHashMap<WebView, Long>());
    private static final Map<WebView, Boolean> STALL_CHECKED =
            Collections.synchronizedMap(new WeakHashMap<WebView, Boolean>());
    private static final Map<Activity, Boolean> PORTRAIT_APPLIED =
            Collections.synchronizedMap(new WeakHashMap<Activity, Boolean>());

    // Facebook can replace/reload the challenge iframe well after Activity creation.
    // Re-scan for a while so late-loaded verification UI also gets the viewport fix.
    private static final long[] RESCAN_DELAYS = new long[]{
            0L, 150L, 350L, 700L, 1100L, 1700L, 2600L, 3800L,
            5500L, 8000L, 12000L, 18000L, 26000L, 38000L,
            52000L, 70000L, 90000L
    };

    private FacebookWebViewViewportFix() {
    }

    public static void applyIfNeeded(final Activity activity) {
        if (activity == null || !isLoginActivity(activity)) {
            return;
        }

        // The game itself remains landscape. Only the Facebook/browser-style
        // login Activity is held in portrait so the full CAPTCHA can fit.
        forcePortraitForVerification(activity);

        try {
            activity.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            activity.getWindow().setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
        } catch (Throwable ignored) {
        }

        for (final long delay : RESCAN_DELAYS) {
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (activity.isFinishing() || activity.isDestroyed()) {
                            return;
                        }
                        forcePortraitForVerification(activity);
                        fitDialogWindows(activity, delay == 700L || delay == 2600L || delay == 8000L);
                        scanActivity(activity);
                        scanWindowManagerRoots(activity);
                    } catch (Throwable e) {
                        Slog.w(TAG, "scan failed: " + e.getMessage());
                    }
                }
            }, delay);
        }
    }

    private static boolean isLoginActivity(Activity activity) {
        String name = activity.getClass().getName();
        if (name == null) return false;
        String lower = name.toLowerCase();
        return lower.contains("facebookactivity")
                || lower.contains("imsdkproxyactivity")
                || lower.contains("customtabmainactivity")
                || lower.contains("customtabactivity");
    }

    /**
     * Force only the actual Facebook / Custom-Tab UI to portrait. IMSDKProxyActivity
     * is deliberately left alone so the game-side bridge keeps its original
     * orientation and result routing behavior.
     */
    private static void forcePortraitForVerification(Activity activity) {
        String name = activity.getClass().getName();
        if (name == null) return;
        String lower = name.toLowerCase();
        boolean shouldPortrait = lower.contains("facebookactivity")
                || lower.contains("customtabmainactivity")
                || lower.contains("customtabactivity");
        if (!shouldPortrait) return;

        synchronized (PORTRAIT_APPLIED) {
            if (Boolean.TRUE.equals(PORTRAIT_APPLIED.get(activity))) {
                return;
            }
            PORTRAIT_APPLIED.put(activity, Boolean.TRUE);
        }

        try {
            // Allows normal and reverse portrait when the phone's sensor changes,
            // but prevents the guest game's landscape lock from clipping CAPTCHA UI.
            activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
            Slog.d(TAG, "portrait verification enabled for " + name);
        } catch (Throwable e) {
            Slog.w(TAG, "portrait request failed: " + e.getMessage());
        }
    }


    private static Activity unwrapActivity(android.content.Context ctx) {
        int guard = 0;
        while (ctx != null && guard++ < 10) {
            if (ctx instanceof Activity) return (Activity) ctx;
            if (ctx instanceof android.content.ContextWrapper) {
                ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
            } else {
                break;
            }
        }
        return null;
    }

    /**
     * Facebook WebDialog sizes its own window from the display metrics at the moment
     * it is created. That happens right after we request portrait, while the display
     * is still landscape (3168x1280), so the dialog window ends up with a landscape
     * size inside a portrait activity. Re-size such dialog windows to MATCH_PARENT.
     */
    @SuppressWarnings("unchecked")
    private static void fitDialogWindows(Activity activity, boolean dump) {
        try {
            View activityDecor = activity.getWindow().getDecorView();
            int aw = activityDecor.getWidth();
            int ah = activityDecor.getHeight();
            if (aw <= 0 || ah <= 0) return;

            Class<?> clazz = Class.forName("android.view.WindowManagerGlobal");
            Method getInstance = clazz.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object global = getInstance.invoke(null);
            Field viewsField = clazz.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object value = viewsField.get(global);
            if (!(value instanceof List)) return;

            for (Object item : new java.util.ArrayList<Object>((List<Object>) value)) {
                if (!(item instanceof View)) continue;
                View v = (View) item;
                if (v == activityDecor) continue;
                if (unwrapActivity(v.getContext()) != activity) continue;

                ViewGroup.LayoutParams p = v.getLayoutParams();
                if (p instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams lp = (WindowManager.LayoutParams) p;
                    boolean lpLandscape = lp.width > 0 && lp.height > 0 && lp.width > lp.height;
                    boolean actLandscape = aw > ah;
                    boolean tooBig = lp.width > aw || lp.height > ah;
                    boolean wrongOrientation = lp.width > 0 && lp.height > 0 && lpLandscape != actLandscape;
                    if (tooBig || wrongOrientation) {
                        Slog.d(TAG, "dialog window resized from " + lp.width + "x" + lp.height
                                + " to match parent (activity " + aw + "x" + ah + ")");
                        lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                        lp.height = WindowManager.LayoutParams.MATCH_PARENT;
                        try {
                            activity.getWindowManager().updateViewLayout(v, lp);
                        } catch (Throwable e) {
                            Slog.w(TAG, "updateViewLayout failed: " + e.getMessage());
                        }
                        v.requestLayout();
                    }
                }
                if (dump) {
                    Slog.d(TAG, "ROOT " + v.getClass().getSimpleName() + " " + v.getWidth() + "x"
                            + v.getHeight() + " lp=" + v.getLayoutParams());
                    dumpTree(v, 1);
                }
            }
            if (dump) {
                Slog.d(TAG, "ACTIVITY decor " + aw + "x" + ah);
                dumpTree(activityDecor, 1);
            }
        } catch (Throwable e) {
            Slog.w(TAG, "fitDialogWindows failed: " + e.getMessage());
        }
    }

    private static void dumpTree(View v, int depth) {
        if (v == null || depth > 7) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(v.getClass().getName()).append(' ')
                .append(v.getWidth()).append('x').append(v.getHeight())
                .append(" @").append(v.getLeft()).append(',').append(v.getTop())
                .append(" vis=").append(v.getVisibility())
                .append(" alpha=").append(v.getAlpha());
        if (v instanceof WebView) {
            try {
                sb.append(" url=").append(((WebView) v).getUrl())
                        .append(" progress=").append(((WebView) v).getProgress())
                        .append(" scale=").append(((WebView) v).getScale());
            } catch (Throwable ignored) {
            }
        }
        Slog.d(TAG, sb.toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) dumpTree(g.getChildAt(i), depth + 1);
        }
    }

    private static void scanActivity(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            configureTree(decor, isLandscape(activity));
        } catch (Throwable e) {
            Slog.w(TAG, "activity root scan failed: " + e.getMessage());
        }
    }

    /**
     * Facebook WebDialog can own a separate Window. Scan WindowManager roots too
     * so the login WebView is found even when it is outside Activity decorView.
     */
    @SuppressWarnings("unchecked")
    private static void scanWindowManagerRoots(Activity activity) {
        try {
            Class<?> clazz = Class.forName("android.view.WindowManagerGlobal");
            Method getInstance = clazz.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object global = getInstance.invoke(null);

            Field viewsField = clazz.getDeclaredField("mViews");
            viewsField.setAccessible(true);
            Object value = viewsField.get(global);
            if (value instanceof List) {
                boolean landscape = isLandscape(activity);
                for (Object item : (List<Object>) value) {
                    if (item instanceof View) {
                        configureTree((View) item, landscape);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Hidden API access can be blocked by some ROMs. Activity scan still works.
        }
    }

    private static boolean isLandscape(Activity activity) {
        try {
            return activity.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        } catch (Throwable ignored) {
            return false;
        }
    }


    /**
     * If the login page is still stuck (progress < 100) a few seconds after the WebView
     * was found, log it and reload once so the new settings (Safe Browsing off) apply
     * to a fresh navigation. The WebDialog URL is a plain GET, so reloading is safe.
     */
    private static void scheduleStallWatchdog(final WebView webView) {
        final long[] checks = new long[]{2500L, 6000L};
        for (int i = 0; i < checks.length; i++) {
            final boolean doReload = (i == 0);
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!webView.isAttachedToWindow()) return;
                        int progress = webView.getProgress();
                        String url = webView.getUrl();
                        Slog.d(TAG, "stall check: progress=" + progress + " visibility="
                                + webView.getVisibility() + " url=" + (url == null ? "null"
                                : url.substring(0, Math.min(url.length(), 80))));
                        if (progress < 100 && doReload && url != null
                                && !Boolean.TRUE.equals(STALL_CHECKED.get(webView))) {
                            STALL_CHECKED.put(webView, Boolean.TRUE);
                            Slog.d(TAG, "login page stalled at " + progress + "%, reloading once");
                            webView.reload();
                        }
                    } catch (Throwable e) {
                        Slog.w(TAG, "stall watchdog failed: " + e.getMessage());
                    }
                }
            }, checks[i]);
        }
    }

    private static void configureTree(View view, boolean landscape) {
        if (view == null) return;

        if (view instanceof WebView) {
            boolean wvLandscape = landscape;
            try {
                View root = view.getRootView();
                if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                    wvLandscape = root.getWidth() > root.getHeight();
                }
            } catch (Throwable ignored) {
            }
            configureWebView((WebView) view, wvLandscape);
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                configureTree(group.getChildAt(i), landscape);
            }
        }
    }

    private static void configureWebView(final WebView webView, final boolean landscape) {
        if (webView == null) return;

        boolean firstTime;
        synchronized (BASE_CONFIGURED) {
            firstTime = !BASE_CONFIGURED.containsKey(webView);
            if (firstTime) {
                BASE_CONFIGURED.put(webView, Boolean.TRUE);
            }
        }

        try {
            if (firstTime) {
                WebSettings settings = webView.getSettings();
                if (settings != null) {
                    settings.setUseWideViewPort(true);
                    settings.setLoadWithOverviewMode(true);
                    settings.setSupportZoom(true);
                    settings.setBuiltInZoomControls(true);
                    settings.setDisplayZoomControls(false);
                }

                // GMS is blocked in the guest, so the Safe Browsing check can never
                // answer and the navigation may sit at 10% forever. Facebook's WebDialog
                // keeps the WebView INVISIBLE until onPageFinished, so a stuck load shows
                // up as an empty dim screen.
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    try {
                        settings.setSafeBrowsingEnabled(false);
                        Slog.d(TAG, "safe browsing disabled for login WebView");
                    } catch (Throwable e) {
                        Slog.w(TAG, "setSafeBrowsingEnabled failed: " + e.getMessage());
                    }
                }
                scheduleStallWatchdog(webView);

                webView.setVerticalScrollBarEnabled(true);
                webView.setHorizontalScrollBarEnabled(false);
                webView.setScrollbarFadingEnabled(false);
                webView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
                webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
                webView.setNestedScrollingEnabled(true);

                // Fallback while rotation is still settling. Portrait uses a mild
                // fit so the Verify button stays on-screen without making text tiny.
                webView.setInitialScale(landscape ? 55 : 85);
            }

            // Keep the host document scrollable. Cross-origin CAPTCHA contents are
            // not read, modified, solved or clicked.
            try {
                String initialScale = landscape ? "0.55" : "0.85";
                webView.evaluateJavascript(
                        "(function(){try{" +
                        "var h=document.documentElement,b=document.body;" +
                        "if(h){h.style.setProperty('overflow-y','auto','important');" +
                        "h.style.setProperty('height','auto','important');" +
                        "h.style.setProperty('min-height','100vh','important');}" +
                        "if(b){b.style.setProperty('overflow-y','auto','important');" +
                        "b.style.setProperty('height','auto','important');" +
                        "b.style.setProperty('min-height','100vh','important');}" +
                        "var m=document.querySelector('meta[name=viewport]');" +
                        "if(!m){m=document.createElement('meta');m.name='viewport';" +
                        "document.head&&document.head.appendChild(m);}" +
                        "if(m){m.setAttribute('content','width=device-width, initial-scale=" + initialScale +
                        ", maximum-scale=5.0, user-scalable=yes');}" +
                        "}catch(e){}})();", null);
            } catch (Throwable ignored) {
            }

            // setInitialScale is only applied on navigation. Force the current
            // scale too because CAPTCHA challenges can replace their iframe later.
            final long now = android.os.SystemClock.uptimeMillis();
            Long last = LAST_FORCE_SCALE.get(webView);
            if (last == null || now - last >= 3000L) {
                LAST_FORCE_SCALE.put(webView, now);
                webView.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            boolean currentlyLandscape = webView.getResources()
                                    .getConfiguration().orientation
                                    == Configuration.ORIENTATION_LANDSCAPE;
                            float current = webView.getScale();
                            final float target = currentlyLandscape ? 0.55f : 0.85f;
                            final float tolerance = currentlyLandscape ? 0.61f : 0.92f;
                            if (current > tolerance) {
                                float factor = target / current;
                                if (factor < 0.01f) factor = 0.01f;
                                if (factor > 100.0f) factor = 100.0f;
                                webView.zoomBy(factor);
                                Slog.d(TAG, "verification fit: " + current + " -> " + target);
                            }
                        } catch (Throwable e) {
                            Slog.w(TAG, "dynamic zoom failed: " + e.getMessage());
                        }
                    }
                });
            }

            Slog.d(TAG, "verification viewport refreshed; landscape=" + landscape);
        } catch (Throwable e) {
            Slog.w(TAG, "WebView configure failed: " + e.getMessage());
        }
    }
}
