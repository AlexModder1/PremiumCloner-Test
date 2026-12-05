package top.niunaijun.blackbox.utils.compat;

import android.content.ContentProvider;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Binder;

import black.android.app.BRContextImpl;
import black.android.app.BRContextImplKitkat;
import black.android.content.AttributionSourceStateContext;
import black.android.content.BRAttributionSource;
import black.android.content.BRAttributionSourceState;
import black.android.content.BRContentResolver;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
/**
 * Created by @RIYAZXERO on 3/31/21.
 * * ∧＿∧
 * (`･ω･∥
 * 丶　つ０
 * しーＪ
 * 此处无Bug
 */
public class ContextCompat {
	public static final String TAG = "ContextCompat";

	public static void fixAttributionSourceState(Object obj, int uid) {
		fixAttributionSourceState(obj, uid, 0);
	}

	public static void fixAttributionSourceState(Object obj, int uid, int depth) {
		if (obj == null || depth >= 10) return;
		Object mAttributionSourceState = BRAttributionSource.get(obj)._check_mAttributionSourceState() != null
				? BRAttributionSource.get(obj).mAttributionSourceState()
				: null;
		if (mAttributionSourceState == null) {
			try {
				mAttributionSourceState = top.niunaijun.blackbox.utils.Reflector.with(obj).field("mAttributionSourceState").get();
			} catch (Throwable ignored) {}
		}
		if (mAttributionSourceState != null) {
			AttributionSourceStateContext attributionSourceStateContext = BRAttributionSourceState.get(mAttributionSourceState);
			attributionSourceStateContext._set_packageName(BlackBoxCore.getHostPkg());
			attributionSourceStateContext._set_uid(uid);
			try {
				top.niunaijun.blackbox.utils.Reflector.with(mAttributionSourceState).field("uid").set(uid);
				top.niunaijun.blackbox.utils.Reflector.with(mAttributionSourceState).field("packageName").set(BlackBoxCore.getHostPkg());
			} catch (Throwable ignored) {}
			fixAttributionSourceState(BRAttributionSource.get(obj).getNext(), uid, depth + 1);
		}
	}

	public static void fix(Context context) {
        if (context == null) return;
		try {
			int deep = 0;
			while (context instanceof ContextWrapper) {
				context = ((ContextWrapper) context).getBaseContext();
				deep++;
				if (deep >= 10) {
					return;
				}
			}
			try {
				top.niunaijun.blackbox.utils.ExternalDirsCompat.patchContextImpl(context, BActivityThread.getAppPackageName());
			} catch (Throwable ignored) {
			}
			BRContextImpl.get(context)._set_mPackageManager(null);
			try {
				context.getPackageManager();
			} catch (Throwable e) {
				e.printStackTrace();
			}

			BRContextImpl.get(context)._set_mBasePackageName(BlackBoxCore.getHostPkg());
			BRContextImplKitkat.get(context)._set_mOpPackageName(BlackBoxCore.getHostPkg());
			BRContentResolver.get(context.getContentResolver())._set_mPackageName(BlackBoxCore.getHostPkg());

			if (BuildCompat.isS()) {
				fixAttributionSourceState(BRContextImpl.get(context).getAttributionSource(), BlackBoxCore.getHostUid());
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}
}
