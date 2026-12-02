package top.niunaijun.blackbox.fake.service;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;


public class AndroidIdProxy extends ClassInvocationStub {
    public static final String TAG = "AndroidIdProxy";
    private static final String IDENTITY_FILE_NAME = ".maxcloner_device_identity";
    private static volatile String sCachedIdentity;
    private static final Object IDENTITY_LOCK = new Object();

    public AndroidIdProxy() {
        super();
    }

    @Override
    protected Object getWho() {
        return null;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getAndroidId")
    public static class GetAndroidId extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Slog.d(TAG, "AndroidId: Handling getAndroidId call");
                Object result = method.invoke(who, args);
                String candidate = result != null ? result.toString() : null;
                return getOrPersistAndroidId(candidate);
            } catch (Exception e) {
                Slog.w(TAG, "AndroidId: GetAndroidId error, returning persisted/mock ID", e);
                return getOrPersistAndroidId(null);
            }
        }
    }

    @ProxyMethod("getString")
    public static class GetString extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Slog.d(TAG, "AndroidId: Handling getString call");
                Object result = method.invoke(who, args);
                if (isAndroidIdKey(args)) {
                    String candidate = result != null ? result.toString() : null;
                    return getOrPersistAndroidId(candidate);
                }
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "AndroidId: GetString error, returning original result", e);
                return method.invoke(who, args);
            }
        }
    }

    @ProxyMethod("getLong")
    public static class GetLong extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Slog.d(TAG, "AndroidId: Handling getLong call");
                Object result = method.invoke(who, args);
                if (isAndroidIdKey(args)) {
                    String candidateHex = (result instanceof Number && ((Number) result).longValue() != 0L)
                            ? Long.toHexString(((Number) result).longValue()).toUpperCase()
                            : null;
                    String persisted = getOrPersistAndroidId(candidateHex);
                    return parsePositiveLong(persisted);
                }
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "AndroidId: GetLong error, returning original result", e);
                return method.invoke(who, args);
            }
        }
    }

    @ProxyMethod("get")
    public static class Get extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Slog.d(TAG, "AndroidId: Handling get call");
                Object result = method.invoke(who, args);
                if (isAndroidIdKey(args)) {
                    String candidate = result != null ? result.toString() : null;
                    return getOrPersistAndroidId(candidate);
                }
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "AndroidId: Get error, returning original result", e);
                return method.invoke(who, args);
            }
        }
    }

    @ProxyMethod("read")
    public static class Read extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            try {
                Slog.d(TAG, "AndroidId: Handling read call");
                Object result = method.invoke(who, args);
                if (isAndroidIdKey(args)) {
                    String candidate = result != null ? result.toString() : null;
                    return getOrPersistAndroidId(candidate);
                }
                return result;
            } catch (Exception e) {
                Slog.w(TAG, "AndroidId: Read error, returning original result", e);
                return method.invoke(who, args);
            }
        }
    }

    private static boolean isAndroidIdKey(Object[] args) {
        if (args == null) return false;
        for (Object arg : args) {
            if (arg instanceof String) {
                String key = (String) arg;
                if (key.contains("android_id") || key.contains("ANDROID_ID")
                        || key.contains("secure_id") || key.contains("device_id")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isValidId(String value) {
        return value != null && !value.trim().isEmpty() && !"0".equals(value.trim());
    }

    public static String getOrPersistAndroidId(String hostCandidate) {
        String cached = sCachedIdentity;
        if (isValidId(cached)) {
            return cached;
        }
        synchronized (IDENTITY_LOCK) {
            if (isValidId(sCachedIdentity)) {
                return sCachedIdentity;
            }
            File markerFile = resolveIdentityMarkerFile();
            if (markerFile != null && markerFile.isFile()) {
                try {
                    String existing = FileUtils.readToString(markerFile.getAbsolutePath()).trim();
                    if (isValidId(existing)) {
                        sCachedIdentity = existing;
                        return existing;
                    }
                } catch (Throwable ignored) {
                }
            }
            String resolved = isValidId(hostCandidate) ? hostCandidate.trim() : generateMockAndroidId();
            if (markerFile != null) {
                try {
                    File parent = markerFile.getParentFile();
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }
                    FileUtils.writeToFile(resolved.getBytes(StandardCharsets.UTF_8), markerFile);
                } catch (Throwable ignored) {
                }
            }
            sCachedIdentity = resolved;
            return resolved;
        }
    }

    private static File resolveIdentityMarkerFile() {
        try {
            if (!BlackBoxCore.isThreadInit()) {
                return null;
            }
            String pkg = BActivityThread.getAppPackageName();
            if (pkg == null || pkg.isEmpty()) {
                return null;
            }
            return new File(BEnvironment.getDataDir(pkg, BActivityThread.getUserId()), IDENTITY_FILE_NAME);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Long parsePositiveLong(String hexOrId) {
        try {
            String trimmed = hexOrId != null ? hexOrId.trim() : "";
            if (trimmed.length() > 15) {
                trimmed = trimmed.substring(0, 15);
            }
            return Long.parseLong(trimmed, 16);
        } catch (Throwable ignored) {
            return generateMockAndroidIdLong();
        }
    }

    private static String generateMockAndroidId() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            sb.append(Integer.toHexString((int) (Math.random() * 16)));
        }
        String mockId = sb.toString().toUpperCase();
        Slog.d(TAG, "AndroidId: Generated mock Android ID: " + mockId);
        return mockId;
    }

    private static Long generateMockAndroidIdLong() {
        long mockId = (long) (Math.random() * Long.MAX_VALUE);
        Slog.d(TAG, "AndroidId: Generated mock Android ID long: " + mockId);
        return mockId;
    }
}
