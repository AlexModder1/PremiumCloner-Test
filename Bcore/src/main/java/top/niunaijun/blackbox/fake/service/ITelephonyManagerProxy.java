package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

import black.android.os.BRServiceManager;
import black.com.android.internal.telephony.BRITelephonyStub;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.location.BCell;
import top.niunaijun.blackbox.fake.frameworks.BLocationManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Md5Utils;

public class ITelephonyManagerProxy extends BinderInvocationStub {
	public static final String TAG = "ITelephonyManagerProxy";

	public ITelephonyManagerProxy() {
		super(BRServiceManager.get().getService(Context.TELEPHONY_SERVICE));
	}

	@Override
	protected Object getWho() {
		IBinder telephony = BRServiceManager.get().getService(Context.TELEPHONY_SERVICE);
		return BRITelephonyStub.get().asInterface(telephony);
	}

	@Override
	protected void inject(Object baseInvocation, Object proxyInvocation) {
		replaceSystemService(Context.TELEPHONY_SERVICE);
	}

	@Override
	public boolean isBadEnv() {
		return false;
	}

	@Override
	public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
		try {
			return super.invoke(proxy, method, args);
		} catch (Throwable t) {
			Throwable cause = t instanceof InvocationTargetException && t.getCause() != null
					? t.getCause()
					: t;
			if (cause instanceof SecurityException) {
				Log.w(TAG, "Returning fallback for " + method.getName() + ": " + cause.getMessage());
				Class<?> returnType = method.getReturnType();
				if (returnType == boolean.class || returnType == Boolean.class) {
					return false;
				}
				if (returnType == int.class || returnType == Integer.class) {
					return 0;
				}
				if (returnType == long.class || returnType == Long.class) {
					return 0L;
				}
				return null;
			}
			throw cause;
		}
	}

	private static String generateValidImei() {
		String hash = Md5Utils.md5(BlackBoxCore.getHostPkg());
		StringBuilder sb = new StringBuilder("35824005");
		for (int i = 0; i < 6; i++) {
			int val = Character.digit(hash.charAt(i % hash.length()), 16);
			sb.append(Math.abs(val) % 10);
		}
		int sum = 0;
		for (int i = 0; i < 14; i++) {
			int d = sb.charAt(i) - '0';
			if (i % 2 == 1) {
				d *= 2;
				if (d > 9) {
					d -= 9;
				}
			}
			sum += d;
		}
		int checkDigit = (10 - (sum % 10)) % 10;
		sb.append(checkDigit);
		return sb.toString();
	}

	private static String generateValidMeid() {
		String hash = Md5Utils.md5(BlackBoxCore.getHostPkg());
		return hash.substring(0, 14).toUpperCase(java.util.Locale.ROOT);
	}

	private static String generateValidImsi() {
		String hash = Md5Utils.md5(BlackBoxCore.getHostPkg());
		StringBuilder sb = new StringBuilder("310260");
		for (int i = 0; i < 9; i++) {
			int val = Character.digit(hash.charAt((i + 6) % hash.length()), 16);
			sb.append(Math.abs(val) % 10);
		}
		return sb.toString();
	}

	@ProxyMethod("getDeviceId")
	public static class GetDeviceId extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return generateValidImei();
		}
	}

	@ProxyMethod("getImeiForSlot")
	public static class getImeiForSlot extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return generateValidImei();
		}
	}

	@ProxyMethod("getMeidForSlot")
	public static class GetMeidForSlot extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return generateValidMeid();
		}
	}

	@ProxyMethod("isUserDataEnabled")
	public static class IsUserDataEnabled extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return true;
		}
	}

	@ProxyMethod("getLine1NumberForDisplay")
	public static class getLine1NumberForDisplay extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return null;
		}
	}

	@ProxyMethod("getSubscriberId")
	public static class GetSubscriberId extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return generateValidImsi();
		}
	}

	@ProxyMethod("getDeviceIdWithFeature")
	public static class GetDeviceIdWithFeature extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			return generateValidImei();
		}
	}

	@ProxyMethod("getCellLocation")
	public static class GetCellLocation extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			Log.d(TAG, "getCellLocation");
			if (BLocationManager.isFakeLocationEnable()) {
				BCell cell = BLocationManager.get().getCell(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
				if (cell != null) {
					// TODO Transfer BCell to CdmaCellLocation/GsmCellLocation
					return null;
				}
			}
			return method.invoke(who, args);
		}
	}

	@ProxyMethod("getAllCellInfo")
	public static class GetAllCellInfo extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			if (BLocationManager.isFakeLocationEnable()) {
				List<BCell> cell = BLocationManager.get().getAllCell(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
				// TODO Transfer BCell to CdmaCellLocation/GsmCellLocation
				return cell;
			}
			try {
				return method.invoke(who, args);
			} catch (Throwable e) {
				return null;
			}
		}
	}

	@ProxyMethod("getNetworkOperator")
	public static class GetNetworkOperator extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			Log.d(TAG, "getNetworkOperator");
			return method.invoke(who, args);
		}
	}

	@ProxyMethod("getNetworkTypeForSubscriber")
	public static class GetNetworkTypeForSubscriber extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			try {
				return method.invoke(who, args);
			} catch (Throwable e) {
				return 0;
			}
		}
	}

	@ProxyMethod("getNeighboringCellInfo")
	public static class GetNeighboringCellInfo extends MethodHook {
		@Override
		protected Object hook(Object who, Method method, Object[] args) throws Throwable {
			Log.d(TAG, "getNeighboringCellInfo");
			if (BLocationManager.isFakeLocationEnable()) {
				List<BCell> cell = BLocationManager.get().getNeighboringCell(BActivityThread.getUserId(), BActivityThread.getAppPackageName());
				// TODO Transfer BCell to CdmaCellLocation/GsmCellLocation
				return null;
			}
			return method.invoke(who, args);
		}
	}
}
