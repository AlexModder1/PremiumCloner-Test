package top.niunaijun.blackbox.proxy;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.TwitterLoginCompat;

/** Receives the browser/app Twitter/iMSDK OAuth callback and relays it to the virtual guest. */
public class TwitterCallbackBridgeActivity extends Activity {
    private static final String TAG = "TwitterCallbackBridge";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        relay(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        relay(intent);
    }

    private void relay(Intent source) {
        final Uri callback = source != null ? source.getData() : null;
        final String guestPackage = TwitterLoginCompat.getGuestPackage(this);
        final int userId = TwitterLoginCompat.getUserId(this);

        if (callback == null || guestPackage == null || guestPackage.length() == 0) {
            Slog.w(TAG, "Missing callback URI or guest mapping; cannot relay");
            TwitterLoginCompat.stopKeepAlive(this);
            finish();
            return;
        }

        Uri guestUri = callback;
        if (getPackageName().equalsIgnoreCase(callback.getScheme())) {
            guestUri = callback.buildUpon().scheme(guestPackage).build();
        }

        final Intent target = new Intent(Intent.ACTION_VIEW, guestUri);
        target.addCategory(Intent.CATEGORY_DEFAULT);
        target.addCategory(Intent.CATEGORY_BROWSABLE);
        target.setPackage(guestPackage);
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        Slog.d(TAG, "Relaying Twitter callback to virtual guest=" + guestPackage
                + " scheme=" + callback.getScheme() + " host=" + callback.getHost());

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                BlackBoxCore.getBActivityManager().startActivity(target, userId);
            } catch (Throwable first) {
                Slog.w(TAG, "Direct Twitter callback relay failed, retrying: " + first.getMessage());
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    try {
                        BlackBoxCore.getBActivityManager().startActivity(target, userId);
                    } catch (Throwable second) {
                        Slog.e(TAG, "Twitter callback relay failed", second);
                    } finally {
                        finishBridge();
                    }
                }, 350L);
                return;
            }
            finishBridge();
        }, 150L);
    }

    private void finishBridge() {
        TwitterWebLoginActivity.finishIfActive();
        TwitterLoginCompat.stopKeepAlive(this);
        TwitterLoginCompat.clearSession(this);
        finish();
    }
}
