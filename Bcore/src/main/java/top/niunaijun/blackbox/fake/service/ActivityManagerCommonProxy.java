package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;

import top.niunaijun.blackbox.core.env.BEnvironment;
import java.io.File;
import java.lang.reflect.Method;
import top.niunaijun.blackbox.utils.WhatsAppLoginCompat;
import top.niunaijun.blackbox.utils.FacebookLoginCompat;
import top.niunaijun.blackbox.utils.TwitterLoginCompat;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.provider.FileProviderHandler;
import top.niunaijun.blackbox.utils.ComponentUtils;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.StartActivityCompat;
import static android.content.pm.PackageManager.GET_META_DATA;
import org.lsposed.lsparanoid.Obfuscate;
/**
 * Created by @RIYAZXERO on 3/30/21.
 * * ∧＿∧
 * (`･ω･∥
 * 丶　つ０
 * しーＪ
 * 此处无Bug
 */
@Obfuscate
public class ActivityManagerCommonProxy {
    
    public static final String TAG = "ActivityManagerCommonProxy";

    @ProxyMethod("startActivity")
    public static class StartActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            Intent intent = getIntent(args);
            Slog.d(TAG, "Hook in : " + intent);
            if (intent != null && intent.getComponent() != null
                    && "com.google.android.gms.common.api.GoogleApiActivity".equals(intent.getComponent().getClassName())) {
                try {
                    Bundle extras = intent.getExtras();
                    if (extras != null) {
                        Object pi = extras.get("pending_intent");
                        String piInfo = "null";
                        if (pi instanceof android.app.PendingIntent) {
                            android.app.PendingIntent p = (android.app.PendingIntent) pi;
                            piInfo = p + " creator=" + p.getCreatorPackage() + ":" + p.getCreatorUid();
                        }
                        Slog.d(TAG, "GoogleApiActivity extras: error_code=" + extras.get("error_code")
                                + ", failing_client_id=" + extras.get("failing_client_id")
                                + ", pending_intent=" + piInfo);
                    }
                } catch (Throwable ignored) {}
            }
            
            // NULL CHECK - FIX CRASH
            if (intent == null) {
                Slog.e(TAG, "Intent is null, calling original method");
                return method.invoke(who, args);
            }

            // WhatsApp login fix: WhatsApp khulte waqt guest ko arm karo (null check ke baad, baaki logic se pehle)
            WhatsAppLoginCompat.prepareExternalLogin(intent);
            FacebookLoginCompat.prepareExternalLogin(intent);
            TwitterLoginCompat.prepareExternalLogin(intent);
            if (intent.getParcelableExtra("_G_|_target_") != null) {
                return method.invoke(who, args);
            }
            if (ComponentUtils.isRequestInstall(intent)) {
                File file = FileProviderHandler.convertFile(BActivityThread.getApplication(), intent.getData());
                if (BlackBoxCore.get().requestInstallPackage(file)) {
                    // FIX: Don't return 0, let system handle it
                    intent.setData(FileProviderHandler.convertFileUri(BActivityThread.getApplication(), intent.getData()));
                    return method.invoke(who, args);
                }
                intent.setData(FileProviderHandler.convertFileUri(BActivityThread.getApplication(), intent.getData()));
                return method.invoke(who, args);
            }
            String dataString = intent.getDataString();
            if (dataString != null && dataString.equals("package:" + BActivityThread.getAppPackageName())) {
                intent.setData(Uri.parse("package:" + BlackBoxCore.getHostPkg()));
            }
            
            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(intent, FileUtils.FileMode.MODE_IWUSR, StartActivityCompat.getResolvedType(args), BActivityThread.getUserId());
            if (resolveInfo == null) {
                String origPackage = intent.getPackage();
                if (intent.getPackage() == null && intent.getComponent() == null) {
                    intent.setPackage(BActivityThread.getAppPackageName());
                } else {
                    origPackage = intent.getPackage();
                }
                resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(intent, FileUtils.FileMode.MODE_IWUSR, StartActivityCompat.getResolvedType(args), BActivityThread.getUserId());
                if (resolveInfo == null) {
                    intent.setPackage(origPackage);
                    return method.invoke(who, args);
                }
            }

            intent.setExtrasClassLoader(who.getClass().getClassLoader());
            intent.setComponent(new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name));
            BlackBoxCore.getBActivityManager().startActivityAms(BActivityThread.getUserId(),StartActivityCompat.getIntent(args),StartActivityCompat.getResolvedType(args),StartActivityCompat.getResultTo(args),
		    StartActivityCompat.getResultWho(args),StartActivityCompat.getRequestCode(args),StartActivityCompat.getFlags(args),StartActivityCompat.getOptions(args));
            return 0;
        }

        private Intent getIntent(Object[] args) {
            // FIX: Add null check
            if (args == null) return null;
            
            int index;
            if (BuildCompat.isR()) {
                index = 3;
            } else {
                index = 2;
            }
            if (index < args.length && args[index] instanceof Intent) {
                return (Intent) args[index];
            }
            for (Object arg : args) {
                if (arg instanceof Intent) {
                    return (Intent) arg;
                }
            }
            return null;
        }
    }

    @ProxyMethod("startActivities")
    public static class StartActivities extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int index = getIntents();
            Intent[] intents = (Intent[]) args[index++];
            String[] resolvedTypes = (String[]) args[index++];
            IBinder resultTo = (IBinder) args[index++];
            Bundle options = (Bundle) args[index];
            // todo ??
            if (!ComponentUtils.isSelf(intents)) {
                return method.invoke(who, args);
            }

            for (Intent intent : intents) {
                intent.setExtrasClassLoader(who.getClass().getClassLoader());
            }
            return BlackBoxCore.getBActivityManager().startActivities(BActivityThread.getUserId(),intents, resolvedTypes, resultTo, options);
        }

        public int getIntents() {
            if (BuildCompat.isR()) {
                return 3;
            }
            return 2;
        }
    }

    private static Object startVirtualIntentSender(Object who, Method method, Object[] args) throws Throwable {
        Slog.d(TAG, "startVirtualIntentSender: " + method.getName() + ", argsLen=" + (args == null ? -1 : args.length));
        if (args != null && args.length >= 11 && args[1] instanceof IInterface) {
            IBinder targetBinder = ((IInterface) args[1]).asBinder();
            Intent savedIntent = BlackBoxCore.getBActivityManager().getIntentSenderTarget(targetBinder);
            Slog.d(TAG, "startVirtualIntentSender: binder=" + targetBinder + ", savedIntent=" + savedIntent);
            if (savedIntent != null) {
                ClassLoader cl = BActivityThread.getApplication() != null
                        ? BActivityThread.getApplication().getClassLoader()
                        : who.getClass().getClassLoader();
                Intent targetIntent = new Intent(savedIntent);
                targetIntent.setExtrasClassLoader(cl);
                Intent fillInIntent = args[3] instanceof Intent ? (Intent) args[3] : null;
                if (fillInIntent != null) {
                    fillInIntent.setExtrasClassLoader(cl);
                    targetIntent.fillIn(fillInIntent, 0);
                }
                String resolvedType = args[4] instanceof String ? (String) args[4] : null;
                IBinder resultTo = args[5] instanceof IBinder ? (IBinder) args[5] : null;
                String resultWho = args[6] instanceof String ? (String) args[6] : null;
                int requestCode = args[7] instanceof Integer ? (int) args[7] : -1;
                Bundle options = args[10] instanceof Bundle ? (Bundle) args[10] : null;

                ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                        targetIntent, FileUtils.FileMode.MODE_IWUSR, resolvedType, BActivityThread.getUserId());
                if (resolveInfo == null && targetIntent.getPackage() == null && targetIntent.getComponent() == null) {
                    targetIntent.setPackage(BActivityThread.getAppPackageName());
                    resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                            targetIntent, FileUtils.FileMode.MODE_IWUSR, resolvedType, BActivityThread.getUserId());
                }
                Slog.d(TAG, "startVirtualIntentSender: resolveInfo=" + resolveInfo + ", fillIn=" + fillInIntent);
                if (resolveInfo != null) {
                    targetIntent.setExtrasClassLoader(cl);
                    targetIntent.setComponent(new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name));
                    return BlackBoxCore.getBActivityManager().startActivityAms(
                            BActivityThread.getUserId(), targetIntent, resolvedType, resultTo, resultWho, requestCode, 0, options);
                }
            }
        }
        return method.invoke(who, args);
    }

    @ProxyMethod("startActivityIntentSender")
    public static class StartActivityIntentSender extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return startVirtualIntentSender(who, method, args);
        }
    }

    @ProxyMethod("startIntentSenderForResult")
    public static class StartIntentSenderForResult extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return startVirtualIntentSender(who, method, args);
        }
    }

    @ProxyMethod("activityResumed")
    public static class ActivityResumed extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onActivityResumed((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("activityDestroyed")
    public static class ActivityDestroyed extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onActivityDestroyed((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("finishActivity")
    public static class FinishActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            BlackBoxCore.getBActivityManager().onFinishActivity((IBinder) args[0]);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getAppTasks")
    public static class GetAppTasks extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("getCallingPackage")
    public static class getCallingPackage extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BlackBoxCore.getBActivityManager().getCallingPackage((IBinder) args[0], BActivityThread.getUserId());
        }
    }

    @ProxyMethod("getCallingActivity")
    public static class getCallingActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BlackBoxCore.getBActivityManager().getCallingActivity((IBinder) args[0], BActivityThread.getUserId());
        }
    }
}
