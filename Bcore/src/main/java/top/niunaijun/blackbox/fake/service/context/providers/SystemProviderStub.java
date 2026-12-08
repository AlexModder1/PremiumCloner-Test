package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.Bundle;
import android.os.IInterface;
import android.text.TextUtils;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.Md5Utils;
import top.niunaijun.blackbox.utils.compat.ContextCompat;

/**
 * Created by @RIYAZXERO on 4/8/21.
 * * ∧＿∧
 * (`･ω･∥
 * 丶　つ０
 * しーＪ
 * 此处无Bug
 */
public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
	private IInterface mBase;

	@Override
	public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
		mBase = contentProviderProxy;
		injectHook();
		return (IInterface) getProxyInvocation();
	}

	@Override
	protected Object getWho() {
		return mBase;
	}

	@Override
	protected void inject(Object baseInvocation, Object proxyInvocation) {}

	@Override
	protected void onBindMethod() {}

	@Override
	public boolean isBadEnv() {
		return false;
	}

	@Override
	public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
		if ("asBinder".equals(method.getName())) {
			Object result = method.invoke(mBase, args);
		if ("call".equals(method.getName()) && result instanceof Bundle && args != null) {
			boolean isAndroidId = false;
			for (Object arg : args) {
				if ("android_id".equals(arg)) {
					isAndroidId = true;
					break;
				}
			}
			if (isAndroidId) {
				Bundle b = (Bundle) result;
				String val = b.getString("value");
				if (TextUtils.isEmpty(val) || "0".equals(val)) {
					String fallback = Md5Utils.md5(BlackBoxCore.getHostPkg() + ":android_id").substring(0, 16);
					b.putString("value", fallback);
				}
			}
		}
		return result;
		}
		if (args != null && args.length > 0) {
			if (args[0] instanceof String) {
				args[0] = BlackBoxCore.getHostPkg();
			}
			Class<?> attrSourceClass = BRAttributionSource.getRealClass();
			if (attrSourceClass != null) {
				String attrSourceName = attrSourceClass.getName();
				for (Object arg : args) {
					if (arg != null && arg.getClass().getName().equals(attrSourceName)) {
						ContextCompat.fixAttributionSourceState(arg, BlackBoxCore.getHostUid());
					}
				}
			}
		}
		Object result = method.invoke(mBase, args);
		if ("call".equals(method.getName()) && result instanceof Bundle && args != null) {
			boolean isAndroidId = false;
			for (Object arg : args) {
				if ("android_id".equals(arg)) {
					isAndroidId = true;
					break;
				}
			}
			if (isAndroidId) {
				Bundle b = (Bundle) result;
				String val = b.getString("value");
				if (TextUtils.isEmpty(val) || "0".equals(val)) {
					String fallback = Md5Utils.md5(BlackBoxCore.getHostPkg() + ":android_id").substring(0, 16);
					b.putString("value", fallback);
				}
			}
		}
		return result;
	}
}
