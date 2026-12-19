package top.niunaijun.blackbox.fake.service;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Properties;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.fake.provider.FileProviderHandler;
import top.niunaijun.blackbox.utils.ComponentUtils;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.BuildCompat;
import top.niunaijun.blackbox.utils.compat.StartActivityCompat;

import static android.content.pm.PackageManager.GET_META_DATA;


public class ActivityManagerCommonProxy {
    public static final String TAG = "CommonStub";

    @ProxyMethod("startActivity")
    public static class StartActivity extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            MethodParameterUtils.replaceFirstAppPkg(args);
            Intent intent = getIntent(args);
            Slog.d(TAG, "Hook in : " + intent);
            assert intent != null;
            
            
            if (intent.getParcelableExtra("_B_|_target_") != null) {
                return method.invoke(who, args);
            }
            if (ComponentUtils.isRequestInstall(intent)) {
                File file = FileProviderHandler.convertFile(BActivityThread.getApplication(), intent.getData());
                
                
                if (file != null && file.exists()) {
                    try {
                        PackageInfo packageInfo = BlackBoxCore.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
                        if (packageInfo != null) {
                            String packageName = packageInfo.packageName;
                            String hostPackageName = BlackBoxCore.getHostPkg();
                            if (packageName.equals(hostPackageName)) {
                                Slog.w(TAG, "Blocked attempt to install BlackBox app from within BlackBox: " + packageName);
                                
                                return 0;
                            }
                        }
                    } catch (Exception e) {
                        Slog.w(TAG, "Could not verify if this is BlackBox app: " + e.getMessage());
                    }
                }
                
                if (BlackBoxCore.get().requestInstallPackage(file, BActivityThread.getUserId())) {
                    return 0;
                }
                intent.setData(FileProviderHandler.convertFileUri(BActivityThread.getApplication(), intent.getData()));
                return method.invoke(who, args);
            }
            String dataString = intent.getDataString();
            if (dataString != null && dataString.equals("package:" + BActivityThread.getAppPackageName())) {
                intent.setData(Uri.parse("package:" + BlackBoxCore.getHostPkg()));
            }

            ResolveInfo resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                    intent,
                    GET_META_DATA,
                    StartActivityCompat.getResolvedType(args),
                    BActivityThread.getUserId());
            if (resolveInfo == null) {
                String origPackage = intent.getPackage();
                if (intent.getPackage() == null && intent.getComponent() == null) {
                    intent.setPackage(BActivityThread.getAppPackageName());
                } else {
                    origPackage = intent.getPackage();
                }
                resolveInfo = BlackBoxCore.getBPackageManager().resolveActivity(
                        intent,
                        GET_META_DATA,
                        StartActivityCompat.getResolvedType(args),
                        BActivityThread.getUserId());
                if (resolveInfo == null) {
                    intent.setPackage(origPackage);
                    if (shouldRouteThroughOAuthBridge(intent)) {
                        String oauthMode = readOAuthLoginMode();
                        if ("host_browser".equals(oauthMode)) {
                            recordPendingOAuthTarget(
                                    BActivityThread.getAppPackageName(),
                                    BActivityThread.getUserId()
                            );
                            Slog.d(TAG, "Allowing host browser OAuth with callback relay for "
                                    + BActivityThread.getAppPackageName() + " u" + BActivityThread.getUserId());
                            return method.invoke(who, args);
                        }
                        boolean isolated = "in_app_isolated".equals(oauthMode);
                        Intent bridgeIntent = buildOAuthBridgeIntent(intent, isolated);
                        replaceIntentArg(args, bridgeIntent);
                        Slog.d(TAG, "Routing OAuth/CustomTab intent via OAuthBridgeActivity (isolated="
                                + isolated + ") for " + BActivityThread.getAppPackageName()
                                + " u" + BActivityThread.getUserId());
                        return method.invoke(who, args);
                    }
                    return method.invoke(who, args);
                }
            }


            intent.setExtrasClassLoader(who.getClass().getClassLoader());
            intent.setComponent(new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name));
            BlackBoxCore.getBActivityManager().startActivityAms(BActivityThread.getUserId(),
                    StartActivityCompat.getIntent(args),
                    StartActivityCompat.getResolvedType(args),
                    StartActivityCompat.getResultTo(args),
                    StartActivityCompat.getResultWho(args),
                    StartActivityCompat.getRequestCode(args),
                    StartActivityCompat.getFlags(args),
                    StartActivityCompat.getOptions(args));
            return 0;
        }

        private Intent getIntent(Object[] args) {
            int index;
            if (BuildCompat.isR()) {
                index = 3;
            } else {
                index = 2;
            }
            if (args[index] instanceof Intent) {
                return (Intent) args[index];
            }
            for (Object arg : args) {
                if (arg instanceof Intent) {
                    return (Intent) arg;
                }
            }
            return null;
        }

        private void replaceIntentArg(Object[] args, Intent replacement) {
            int index = BuildCompat.isR() ? 3 : 2;
            if (index < args.length && args[index] instanceof Intent) {
                args[index] = replacement;
                return;
            }
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof Intent) {
                    args[i] = replacement;
                    return;
                }
            }
        }

        private boolean shouldRouteThroughOAuthBridge(Intent intent) {
            if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
                return false;
            }
            Uri data = intent.getData();
            if (data == null) {
                return false;
            }
            String scheme = data.getScheme();
            if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                return false;
            }
            // Any Chrome Custom Tab opened by a cloned app (AppAuth, Firebase Auth, Google/Discord/etc. SSO)
            if (intent.hasExtra("android.support.customtabs.extra.SESSION")) {
                return true;
            }
            String host = data.getHost() != null ? data.getHost().toLowerCase(Locale.US) : "";
            String full = data.toString().toLowerCase(Locale.US);
            if (host.equals("accounts.google.com")
                    || host.equals("appleid.apple.com")
                    || host.equals("login.microsoftonline.com")
                    || host.equals("oauth.telegram.org")
                    || host.startsWith("auth.")
                    || host.startsWith("oauth.")
                    || host.startsWith("sso.")) {
                return true;
            }
            return full.contains("redirect_uri=")
                    || full.contains("oauth2")
                    || full.contains("/oauth/")
                    || full.contains("/authorize")
                    || (full.contains("client_id=") && full.contains("response_type="));
        }

        private String readOAuthLoginMode() {
            try {
                File f = new File(BlackBoxCore.getContext().getFilesDir(), "oauth_prefs.properties");
                if (!f.exists()) return "in_app_shared";
                Properties props = new Properties();
                try (FileInputStream fis = new FileInputStream(f)) {
                    props.load(fis);
                }
                String mode = props.getProperty("mode");
                return (mode != null && !mode.isEmpty()) ? mode : "in_app_shared";
            } catch (Throwable ignored) {
                return "in_app_shared";
            }
        }

        private void recordPendingOAuthTarget(String pkg, int userId) {
            if (pkg == null || pkg.isEmpty()) return;
            try {
                File f = new File(BlackBoxCore.getContext().getFilesDir(), "oauth_pending.properties");
                Properties props = new Properties();
                props.setProperty("pending_pkg", pkg);
                props.setProperty("pending_user", String.valueOf(userId));
                props.setProperty("pending_ts", String.valueOf(System.currentTimeMillis()));
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    props.store(fos, "Pending OAuth callback target");
                }
            } catch (Throwable ignored) {
            }
        }

        private Intent buildOAuthBridgeIntent(Intent original, boolean isolated) {
            Intent bridge = new Intent();
            bridge.setComponent(new ComponentName(
                    BlackBoxCore.getHostPkg(),
                    "top.niunaijun.blackboxa.view.web.OAuthBridgeActivity"
            ));
            bridge.putExtra("mc_oauth_url", original.getDataString());
            bridge.putExtra("mc_oauth_source_pkg", BActivityThread.getAppPackageName());
            bridge.putExtra("mc_oauth_user_id", BActivityThread.getUserId());
            bridge.putExtra("mc_oauth_isolated", isolated);
            if ((original.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0) {
                bridge.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            return bridge;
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
            
            if (!ComponentUtils.isSelf(intents)) {
                return method.invoke(who, args);
            }

            for (Intent intent : intents) {
                intent.setExtrasClassLoader(who.getClass().getClassLoader());
            }
            return BlackBoxCore.getBActivityManager().startActivities(BActivityThread.getUserId(),
                    intents, resolvedTypes, resultTo, options);
        }

        public int getIntents() {
            if (BuildCompat.isR()) {
                return 3;
            }
            return 2;
        }
    }

    @ProxyMethod("startIntentSenderForResult")
    public static class StartIntentSenderForResult extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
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
