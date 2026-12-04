package top.niunaijun.blackbox.fake.delegate;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;
import android.os.RemoteException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import black.android.app.BRIServiceConnectionO;
import top.niunaijun.blackbox.utils.compat.BuildCompat;

public class ServiceConnectionDelegate extends IServiceConnection.Stub {
    private static final Map<IBinder, ServiceConnectionDelegate> sServiceConnectDelegate = new ConcurrentHashMap<>();
    private final IServiceConnection mConn;
    private final ComponentName mComponentName;

    private ServiceConnectionDelegate(IServiceConnection mConn, ComponentName targetComponent) {
        this.mConn = mConn;
        this.mComponentName = targetComponent;
    }

    public static ServiceConnectionDelegate getDelegate(IBinder iBinder) {
        return sServiceConnectDelegate.get(iBinder);
    }

    public static IServiceConnection createProxy(IServiceConnection base, Intent intent) {
        return createProxy(base, intent, null);
    }

    public static IServiceConnection createProxy(IServiceConnection base, Intent intent, ComponentName fallbackComponent) {
        final IBinder iBinder = base.asBinder();
        ServiceConnectionDelegate delegate = sServiceConnectDelegate.get(iBinder);
        if (delegate == null) {
            synchronized (sServiceConnectDelegate) {
                delegate = sServiceConnectDelegate.get(iBinder);
                if (delegate != null) return delegate;
            try {
                iBinder.linkToDeath(new IBinder.DeathRecipient() {
                    @Override
                    public void binderDied() {
                        sServiceConnectDelegate.remove(iBinder);
                        iBinder.unlinkToDeath(this, 0);
                    }
                }, 0);
            } catch (RemoteException e) {
                e.printStackTrace();
            }
            ComponentName target = intent != null && intent.getComponent() != null
                    ? intent.getComponent()
                    : fallbackComponent;
            delegate = new ServiceConnectionDelegate(base, target);
            sServiceConnectDelegate.put(iBinder, delegate);
            }
        }
        return delegate;
    }

    @Override
    public void connected(ComponentName name, IBinder service) throws RemoteException {
        connected(name, service, false);
    }

    public void connected(ComponentName name, IBinder service, boolean dead) throws RemoteException {
        ComponentName resolvedName = mComponentName != null ? mComponentName : name;
        if (BuildCompat.isOreo()) {
            try {
                BRIServiceConnectionO.get(mConn).connected(resolvedName, service, dead);
                return;
            } catch (Throwable t) {
                // Android 17 removed the 3-arg overload; fall back to the 4-arg one (no session)
                if (forwardWithSession(resolvedName, service, null, dead)) return;
                if (t instanceof RemoteException) throw (RemoteException) t;
                throw new RemoteException(String.valueOf(t));
            }
        } else {
            mConn.connected(resolvedName, service);
        }
    }

    /**
     * Android 17+: IServiceConnection.connected(ComponentName, IBinder, IBinderSession, boolean).
     * Without this method the framework's abstract method is unimplemented and the process dies with
     * java.lang.AbstractMethodError as soon as a service connects.
     */
    public void connected(ComponentName name, IBinder service, android.app.IBinderSession session, boolean dead)
            throws RemoteException {
        ComponentName resolvedName = mComponentName != null ? mComponentName : name;
        if (!forwardWithSession(resolvedName, service, session, dead)) {
            connected(resolvedName, service, dead);
        }
    }

    private boolean forwardWithSession(ComponentName resolvedName, IBinder service, Object session, boolean dead) throws RemoteException {
        try {
            Class<?> iface = Class.forName("android.app.IServiceConnection");
            for (Method m : iface.getMethods()) {
                if (!"connected".equals(m.getName())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 4 && p[3] == boolean.class) {
                    m.invoke(mConn, resolvedName, service, session, dead);
                    return true;
                }
            }
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof RemoteException) throw (RemoteException) c;
            if (c instanceof RuntimeException) throw (RuntimeException) c;
        } catch (Throwable ignored) {
        }
        return false;
    }
}
