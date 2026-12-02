package top.niunaijun.blackbox.core.system.pm;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.Signature;
import android.os.Parcel;
import android.os.Process;
import android.util.ArrayMap;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.pm.installer.CopyExecutor;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.PackageParserCompat;


public class Settings {
    public static final String TAG = "Settings";

    final ArrayMap<String, BPackageSettings> mPackages = new ArrayMap<>();
    private final Map<String, Integer> mAppIds = new HashMap<>();
    private final Map<String, SharedUserSetting> mSharedUsers = SharedUserSetting.sSharedUsers;
    private int mCurrUid = 0;

    public Settings() {
        synchronized (mPackages) {
            loadUidLP();
            SharedUserSetting.loadSharedUsers();
        }
    }

    BPackageSettings getPackageLPw(String name, PackageParser.Package aPackage, InstallOption installOption) {
        BPackageSettings pkgSettings;
        BPackageSettings origSettings = new BPackageSettings();
        origSettings.pkg = new BPackage(aPackage);
        origSettings.pkg.installOption = installOption;
        origSettings.installOption = installOption;
        origSettings.pkg.mExtras = origSettings;
        origSettings.pkg.applicationInfo = PackageManagerCompat.generateApplicationInfo(origSettings.pkg, 0, BPackageUserState.create(), 0);
        synchronized (mPackages) {
            pkgSettings = mPackages.get(name);
            if (pkgSettings != null) {
                origSettings.appId = pkgSettings.appId;
                origSettings.userState = pkgSettings.userState;
            } else {
                boolean b = registerAppIdLPw(origSettings);
                if (!b) {
                    throw new RuntimeException("registerAppIdLPw err.");
                }
            }
        }
        return origSettings;
    }

    boolean registerAppIdLPw(BPackageSettings p) {
        boolean createdNew = false;
        String sharedUserId = p.pkg.mSharedUserId;
        SharedUserSetting sharedUserSetting = null;
        if (sharedUserId != null) {
            sharedUserSetting = mSharedUsers.get(sharedUserId);
            if (sharedUserSetting == null) {
                sharedUserSetting = new SharedUserSetting(sharedUserId);
                sharedUserSetting.userId = acquireAndRegisterNewAppIdLPw(p);
                mSharedUsers.put(sharedUserId, sharedUserSetting);
            }
        }
        if (sharedUserSetting != null) {
            p.appId = sharedUserSetting.userId;
            Slog.d(TAG, p.pkg.packageName + " sharedUserId = " + sharedUserId + ", setAppId = " + p.appId);
        }
        if (p.appId == 0) {
            
            p.appId = acquireAndRegisterNewAppIdLPw(p);
        }
        if (p.appId < 0) {
            createdNew = false;




        } else {
            createdNew = true;
        }
        saveUidLP();
        SharedUserSetting.saveSharedUsers();
        return createdNew;
    }

    private int acquireAndRegisterNewAppIdLPw(BPackageSettings obj) {
        
        Integer integer = mAppIds.get(obj.pkg.packageName);
        if (integer != null)
            return integer;

        if (mCurrUid >= Process.LAST_APPLICATION_UID) {
            return -1;
        }
        mCurrUid++;
        mAppIds.put(obj.pkg.packageName, mCurrUid);
        return Process.FIRST_APPLICATION_UID + mCurrUid;
    }

    private void saveUidLP() {
        Parcel parcel = Parcel.obtain();
        FileOutputStream fileOutputStream = null;
        AtomicFile atomicFile = new AtomicFile(BEnvironment.getUidConf());
        try {
            Set<String> pkgName = mPackages.keySet();
            for (String s : new HashSet<>(mAppIds.keySet())) {
                if (!pkgName.contains(s)) {
                    mAppIds.remove(s);
                }
            }
            parcel.writeInt(mCurrUid);
            parcel.writeMap(mAppIds);

            fileOutputStream = atomicFile.startWrite();
            FileUtils.writeParcelToOutput(parcel, fileOutputStream);
            atomicFile.finishWrite(fileOutputStream);
        } catch (Exception e) {
            e.printStackTrace();
            atomicFile.failWrite(fileOutputStream);
        } finally {
            parcel.recycle();
        }
    }

    private void loadUidLP() {
        Parcel parcel = Parcel.obtain();
        try {
            byte[] uidBytes = FileUtils.toByteArray(BEnvironment.getUidConf());
            if (uidBytes == null || uidBytes.length == 0) {
                
                return;
            }
            
            parcel.unmarshall(uidBytes, 0, uidBytes.length);
            parcel.setDataPosition(0);

            mCurrUid = parcel.readInt();
            HashMap hashMap = parcel.readHashMap(HashMap.class.getClassLoader());
            synchronized (mAppIds) {
                mAppIds.clear();
                mAppIds.putAll(hashMap);
            }
        } catch (Exception e) {
            
            try {
                
                BEnvironment.getUidConf().delete();
            } catch (Exception deleteException) {
                
            }
            
            
            mCurrUid = 0;
            synchronized (mAppIds) {
                mAppIds.clear();
            }
        } finally {
            parcel.recycle();
        }
    }

    public void scanPackage() {
        synchronized (mPackages) {
            File appRootDir = BEnvironment.getAppRootDir();
            FileUtils.mkdirs(appRootDir);
            File[] apps = appRootDir.listFiles();
            if (apps == null) return;
            for (File app : apps) {
                if (!app.isDirectory()) {
                    continue;
                }
                scanPackage(app.getName());
            }
        }
    }

    public void scanPackage(String packageName) {
        synchronized (mPackages) {
            updatePackageLPInternal(BEnvironment.getAppDir(packageName));
        }
    }

    public boolean scanPackageAndReportChanged(String packageName) {
        synchronized (mPackages) {
            return updatePackageLPInternal(BEnvironment.getAppDir(packageName));
        }
    }

    public static boolean shouldSyncSystemValues(
            String hostSourceDir,
            String currentBaseCodePath,
            int hostVersionCode,
            int currentVersionCode,
            String hostVersionName,
            String currentVersionName,
            String[] liveSplits,
            String[] cachedSplits
    ) {
        if (hostSourceDir == null) {
            return false;
        }
        if (!Objects.equals(hostSourceDir, currentBaseCodePath)) {
            return true;
        }
        if (hostVersionCode != currentVersionCode) {
            return true;
        }
        if (!Objects.equals(hostVersionName, currentVersionName)) {
            return true;
        }
        return !Arrays.equals(liveSplits, cachedSplits);
    }

    public static boolean shouldSyncSystemPackage(BPackage currentPkg, PackageInfo hostInfo) {
        if (currentPkg == null || hostInfo == null || hostInfo.applicationInfo == null) {
            return false;
        }
        String[] liveSplits = hostInfo.applicationInfo.splitSourceDirs;
        String[] cachedSplits = currentPkg.applicationInfo != null ? currentPkg.applicationInfo.splitSourceDirs : null;
        return shouldSyncSystemValues(
                hostInfo.applicationInfo.sourceDir,
                currentPkg.baseCodePath,
                hostInfo.versionCode,
                currentPkg.mVersionCode,
                hostInfo.versionName,
                currentPkg.mVersionName,
                liveSplits,
                cachedSplits
        );
    }

    private static boolean signaturesCompatible(Signature[] existing, Signature[] incoming) {
        if (existing == null || existing.length == 0 || incoming == null || incoming.length == 0) {
            return true;
        }
        return Arrays.equals(existing, incoming);
    }

    private boolean updatePackageLPInternal(File app) {
        String packageName = app.getName();
        Parcel packageSettingsIn = Parcel.obtain();
        File packageConf = BEnvironment.getPackageConf(packageName);
        BPackageSettings bPackageSettings;
        try {
            byte[] bPackageSettingsBytes = FileUtils.toByteArray(packageConf);
            if (bPackageSettingsBytes == null || bPackageSettingsBytes.length == 0) {
                throw new IllegalStateException("Empty package.conf for " + packageName);
            }
            packageSettingsIn.unmarshall(bPackageSettingsBytes, 0, bPackageSettingsBytes.length);
            packageSettingsIn.setDataPosition(0);
            bPackageSettings = new BPackageSettings(packageSettingsIn);
            if (bPackageSettings.pkg == null) {
                throw new IllegalStateException("Null pkg in package.conf for " + packageName);
            }
            bPackageSettings.pkg.mExtras = bPackageSettings;
        } catch (Throwable e) {
            e.printStackTrace();
            FileUtils.deleteDir(app);
            removePackage(packageName);
            BProcessManagerService.get().killAllByPackageName(packageName);
            BPackageManagerService.get().onPackageUninstalled(packageName, true, BUserHandle.USER_ALL);
            Slog.d(TAG, "bad Package: " + packageName);
            packageSettingsIn.recycle();
            return false;
        } finally {
            packageSettingsIn.recycle();
        }

        boolean updated = false;
        try {
            if (bPackageSettings.installOption != null && bPackageSettings.installOption.isFlag(InstallOption.FLAG_SYSTEM)) {
                PackageInfo packageInfo = BlackBoxCore.getPackageManager().getPackageInfo(packageName, PackageManager.GET_META_DATA);
                if (shouldSyncSystemPackage(bPackageSettings.pkg, packageInfo)) {
                    BProcessManagerService.get().killAllByPackageName(bPackageSettings.pkg.packageName);
                    BPackageSettings newPkg = reInstallBySystem(packageInfo, bPackageSettings.installOption);
                    bPackageSettings.pkg = newPkg.pkg;
                    bPackageSettings.pkg.mExtras = bPackageSettings;
                    updated = true;
                }
            } else {
                PackageInfo hostInfo = null;
                try {
                    hostInfo = BlackBoxCore.getPackageManager().getPackageInfo(packageName, PackageManager.GET_SIGNATURES);
                } catch (PackageManager.NameNotFoundException ignored) {
                }
                if (hostInfo != null && hostInfo.applicationInfo != null
                        && hostInfo.versionCode > bPackageSettings.pkg.mVersionCode
                        && signaturesCompatible(bPackageSettings.pkg.mSignatures, hostInfo.signatures)) {
                    BProcessManagerService.get().killAllByPackageName(packageName);
                    InstallOption storageOption = InstallOption.installByStorage();
                    BPackageSettings refreshed = reInstallBySystem(hostInfo, storageOption);
                    refreshed.appId = bPackageSettings.appId;
                    refreshed.userState = bPackageSettings.userState;
                    if (new CopyExecutor().exec(refreshed, storageOption, -1) == 0) {
                        bPackageSettings.pkg = refreshed.pkg;
                        bPackageSettings.pkg.mExtras = bPackageSettings;
                        bPackageSettings.installOption = storageOption;
                        updated = true;
                    }
                }
                bPackageSettings.pkg.applicationInfo = PackageManagerCompat.generateApplicationInfo(bPackageSettings.pkg, 0, BPackageUserState.create(), 0);
            }
        } catch (PackageManager.NameNotFoundException e) {
            Slog.w(TAG, "Host package not found while syncing " + packageName + ": " + e.getMessage());
        } catch (Throwable e) {
            Slog.w(TAG, "Failed syncing package " + packageName + " with host: " + e.getMessage());
        }

        bPackageSettings.save();
        mPackages.put(bPackageSettings.pkg.packageName, bPackageSettings);
        Slog.d(TAG, "loaded Package: " + packageName + ", updated=" + updated);
        return updated;
    }

    private BPackageSettings reInstallBySystem(PackageInfo systemPackageInfo, InstallOption option) throws Exception {
        Slog.d(TAG, "reInstallBySystem: " + systemPackageInfo.packageName);
        PackageParser.Package aPackage = parserApk(systemPackageInfo.applicationInfo.sourceDir);
        if (aPackage == null) {
            throw new RuntimeException("parser apk error.");
        }
        aPackage.applicationInfo = BlackBoxCore.getPackageManager().getPackageInfo(aPackage.packageName, 0).applicationInfo;
        return getPackageLPw(aPackage.packageName, aPackage, option);
    }

    public void removePackage(String packageName) {
        mPackages.remove(packageName);
    }

    private PackageParser.Package parserApk(String file) {
        try {
            PackageParser parser = PackageParserCompat.createParser(new File(file));
            PackageParser.Package aPackage = PackageParserCompat.parsePackage(parser, new File(file), 0);
            PackageParserCompat.collectCertificates(parser, aPackage, 0);
            return aPackage;
        } catch (Throwable t) {
            t.printStackTrace();
        }
        return null;
    }
}
