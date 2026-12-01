package top.niunaijun.blackbox.proxy;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.WhatsAppLoginCompat;

/** WhatsApp me tap kiya hua auth link receive karke virtual guest ko deta hai. */
public class WhatsAppCallbackBridgeActivity extends Activity {
    private static final String TAG = "WhatsAppCallbackBridge";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        relay(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        relay(i);
    }

    private void relay(Intent src) {
        final Uri uri = src != null ? src.getData() : null;
        final String guest = WhatsAppLoginCompat.getGuestPackage(this);
        final int userId = WhatsAppLoginCompat.getUserId(this);
        if (uri == null || guest == null || guest.isEmpty()) {
            Slog.w(TAG, "uri ya guest mapping missing: uri=" + uri + " guest=" + guest);
            finish();
            return;
        }
        final Intent target = new Intent(Intent.ACTION_VIEW, uri);
        target.addCategory(Intent.CATEGORY_DEFAULT);
        target.addCategory(Intent.CATEGORY_BROWSABLE);
        target.setPackage(guest);
        target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        Slog.d(TAG, "Relaying " + uri.getHost() + uri.getPath() + " to guest=" + guest);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                BlackBoxCore.getBActivityManager().startActivity(target, userId);
            } catch (Throwable t) {
                Slog.e(TAG, "relay failed", t);
            } finally {
                WhatsAppLoginCompat.clear(this);
                finish();
            }
        }, 150L);
    }
}
