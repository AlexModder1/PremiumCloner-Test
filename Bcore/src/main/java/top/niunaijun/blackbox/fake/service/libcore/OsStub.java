package top.niunaijun.blackbox.fake.service.libcore;

import android.os.Process;

import java.lang.reflect.Method;

import black.libcore.io.BRLibcore;
import java.util.Objects;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.RCore;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.hook.ProxyMethods;
import top.niunaijun.blackbox.utils.Reflector;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Created by @RIYAZXERO on 4/9/21.
 * * ∧＿∧
 * (`･ω･∥
 * 丶　つ０
 * しーＪ
 * 此处无Bug
 */
public class OsStub extends ClassInvocationStub {
    public static final String TAG = "OsStub";
    private Object mBase;

    public OsStub() {
        mBase = BRLibcore.get().os();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        BRLibcore.get()._set_os(proxyInvocation);
    }

    @Override
    protected void onBindMethod() {
    }

    @Override
    public boolean isBadEnv() {
        return BRLibcore.get().os() != getProxyInvocation();
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if (args[i] == null)
                    continue;
                if (args[i] instanceof String && ((String) args[i]).startsWith("/")) {
                    String orig = (String) args[i];
                    args[i] = RCore.get().redirectPath(orig);
                }
            }
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable t) {
            logStorageFailure(method, args, t);
            throw t;
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger sFailLogged = new java.util.concurrent.atomic.AtomicInteger();

    /** Diagnostics: which storage path fails with which errno (EACCES/EPERM/ENOENT...) in the game process. */
    private static void logStorageFailure(Method method, Object[] args, Throwable t) {
        try {
            if (args == null || args.length == 0 || !(args[0] instanceof String)) return;
            String path = (String) args[0];
            if (!(path.contains("/storage/") || path.contains("/sdcard") || path.contains("/Android/"))) return;
            String n = method.getName();
            if (!(n.equals("open") || n.equals("mkdir") || n.equals("access") || n.equals("stat")
                    || n.equals("lstat") || n.equals("rename") || n.equals("remove") || n.equals("chmod"))) return;
            Throwable c = t;
            while (c.getCause() != null && c.getCause() != c) c = c.getCause();
            String msg = String.valueOf(c);
            // ENOENT on stat/access is normal probing; only keep it for open/mkdir.
            if (msg.contains("ENOENT") && !(n.equals("open") || n.equals("mkdir"))) return;
            if (sFailLogged.incrementAndGet() > 120) return;
            android.util.Log.w(TAG, "FSFAIL " + n + " " + path + " -> " + msg);
        } catch (Throwable ignored) {
        }
    }

    @ProxyMethod("getuid")
    public static class getuid extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int callUid = (int) method.invoke(who, args);
            return getFakeUid(callUid);
        }
    }

    @ProxyMethod("stat")
    public static class stat extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object invoke = null;
            try {
                invoke = method.invoke(who, args);
            } catch (Throwable e) {
                throw e.getCause();
            }
            Reflector.with(invoke).field("st_uid").set(getFakeUid(-1));
            return invoke;
        }
    }

    private static int getFakeUid(int callUid) {
        if (callUid > 0 && callUid <= Process.FIRST_APPLICATION_UID) return callUid;
        if (BActivityThread.isThreadInit() && BActivityThread.currentActivityThread().isInit()) {
            return BActivityThread.getBAppId();
        } else {
            return BlackBoxCore.getHostUid();
        }
    }
}
