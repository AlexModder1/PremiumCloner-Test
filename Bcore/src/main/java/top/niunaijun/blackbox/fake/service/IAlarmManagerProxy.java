package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.WorkSource;

import java.lang.reflect.Method;

import black.android.app.BRIAlarmManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Created by @RIYAZXERO on 4/3/21.
 * * ∧＿∧
 * (`･ω･∥
 * 丶　つ０
 * しーＪ
 * 此处无Bug
 */
public class IAlarmManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IAlarmManagerProxy";

    public IAlarmManagerProxy() {
        super(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIAlarmManagerStub.get().asInterface(BRServiceManager.get().getService(Context.ALARM_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.ALARM_SERVICE);
    }

    @ProxyMethod("set")
    public static class Set extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null) {
                if (args.length > 0 && args[0] instanceof String) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
                for (int i = 0; i < args.length; i++) {
                    if (args[i] instanceof WorkSource) {
                        args[i] = null;
                    }
                }
            }
            try {
                Slog.d(TAG, "set: pkg=" + (args != null && args.length > 0 ? args[0] : null) + ", trigger=" + (args != null && args.length > 2 ? args[2] : null));
                return method.invoke(who, args);
            } catch (Throwable t) {
                Slog.w(TAG, "set failed", t);
                return null;
            }
        }
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
