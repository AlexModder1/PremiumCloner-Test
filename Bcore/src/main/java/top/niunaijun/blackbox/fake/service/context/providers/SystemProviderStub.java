package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.Bundle;
import android.os.IInterface;
import android.text.TextUtils;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.util.UUID;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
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

	private static String getOrCreateVirtualAndroidId() {
		try {
			String pkg = BActivityThread.getAppPackageName();
			int userId = BActivityThread.getUserId();
			if (!TextUtils.isEmpty(pkg)) {
				File dataDir = BEnvironment.getDataDir(pkg, userId);
				if (dataDir != null) {
					if (!dataDir.exists()) dataDir.mkdirs();
					File idFile = new File(dataDir, ".virtual_android_id");
					if (idFile.exists()) {
						try (BufferedReader br = new BufferedReader(new FileReader(idFile))) {
							String saved = br.readLine();
							if (!TextUtils.isEmpty(saved)) {
								return saved.trim();
							}
						}
					}
					String fresh = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
					try (FileWriter fw = new FileWriter(idFile, false)) {
						fw.write(fresh);
					}
					return fresh;
				}
			}
		} catch (Throwable ignored) {
		}
		return Md5Utils.md5(BlackBoxCore.getHostPkg() + ":android_id").substring(0, 16);
	}

	@Override
	public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
		if ("asBinder".equals(method.getName())) {
			return method.invoke(mBase, args);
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
				b.putString("value", getOrCreateVirtualAndroidId());
			}
		}
		return result;
	}
}
