package top.niunaijun.blackbox.core.system.notification;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.Log;
import android.widget.RemoteViews;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import black.android.app.BRNotificationChannel;
import black.android.app.BRNotificationChannelGroup;
import black.android.app.BRNotificationM;
import black.android.app.BRNotificationO;
import black.android.app.NotificationChannelContext;
import black.android.app.NotificationChannelGroupContext;
import black.android.app.NotificationMContext;
import black.android.app.NotificationOContext;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class BNotificationManagerService extends IBNotificationManagerService.Stub implements ISystemService {
    private final static BNotificationManagerService sService = new BNotificationManagerService();
    public static final String CHANNEL_BLACK = "@black-";
    public static final String GROUP_BLACK = "@black-group-";

    private NotificationChannelManager mNotificationChannelManager;
    private final Map<String, NotificationRecord> mNotificationRecords = new HashMap<>();

    private final NotificationManager mRealNotificationManager =
            (NotificationManager) BlackBoxCore.getContext().getSystemService(Context.NOTIFICATION_SERVICE);

    private long mCachedMetaMtime = -1L;
    private final Properties mCachedMetaProps = new Properties();
    private final Object mMetaLock = new Object();

    private String readMetadataProperty(String propKey) {
        try {
            File metaFile = new File(BlackBoxCore.getContext().getFilesDir(), "clone_metadata.properties");
            if (!metaFile.isFile()) return null;
            synchronized (mMetaLock) {
                long mtime = metaFile.lastModified();
                if (mtime != mCachedMetaMtime) {
                    mCachedMetaProps.clear();
                    try (FileInputStream fis = new FileInputStream(metaFile)) {
                        mCachedMetaProps.load(fis);
                    }
                    mCachedMetaMtime = mtime;
                }
                String val = mCachedMetaProps.getProperty(propKey);
                return val != null ? val.trim() : null;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public boolean isPackageNotificationEnabled(String packageName, int userId) {
        if (TextUtils.isEmpty(packageName)) return true;
        String val = readMetadataProperty("notif." + userId + "." + packageName);
        return !"false".equalsIgnoreCase(val);
    }

    @Override
    public void cancelAllNotifications(String packageName, int userId) {
        if (TextUtils.isEmpty(packageName)) return;
        NotificationRecord notificationRecord = getNotificationRecord(packageName, userId);
        synchronized (notificationRecord.mIds) {
            for (Integer id : notificationRecord.mIds) {
                if (id != null) {
                    mRealNotificationManager.cancel(id);
                }
            }
            notificationRecord.mIds.clear();
        }
    }

    public static BNotificationManagerService get() {
        return sService;
    }

    @Override
    public void systemReady() {
        mNotificationChannelManager = NotificationChannelManager.get();
    }


    private NotificationRecord getNotificationRecord(String packageName, int userId) {
        String key = packageName + "-" + userId;
        synchronized (mNotificationRecords) {
            NotificationRecord notificationRecord = mNotificationRecords.get(key);
            if (notificationRecord == null) {
                notificationRecord = new NotificationRecord();
                mNotificationRecords.put(key, notificationRecord);
            }
            return notificationRecord;
        }
    }

    private void removeNotificationRecord(String packageName, int userId) {
        String key = packageName + "-" + userId;
        synchronized (mNotificationRecords) {
            mNotificationRecords.remove(key);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public NotificationChannel getNotificationChannel(String channelId, int userId) throws RemoteException {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null)
            return null;
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannels) {
            return notificationRecord.mNotificationChannels.get(channelId);
        }
    }

    @Override
    public List<NotificationChannel> getNotificationChannels(String packageName, int userId) throws RemoteException {
        NotificationRecord notificationRecord = getNotificationRecord(packageName, userId);
        synchronized (notificationRecord.mNotificationChannels) {
            return new ArrayList<>(notificationRecord.mNotificationChannels.values());
        }
    }

    @Override
    public List<NotificationChannelGroup> getNotificationChannelGroups(String packageName, int userId) throws RemoteException {
        NotificationRecord notificationRecord = getNotificationRecord(packageName, userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            return new ArrayList<>(notificationRecord.mNotificationChannelGroups.values());
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void createNotificationChannel(NotificationChannel notificationChannel, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null || notificationChannel == null)
            return;
        handleNotificationChannel(notificationChannel, userId);
        try {
            // Clear foreign package sound URI that Android SystemUI would reject for host package
            Uri sound = notificationChannel.getSound();
            if (sound != null && "android.resource".equals(sound.getScheme())
                    && !BlackBoxCore.getHostPkg().equals(sound.getAuthority())) {
                notificationChannel.setSound(
                        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                        notificationChannel.getAudioAttributes());
            }
            // Ensure group exists before creating channel; otherwise Android throws IllegalArgumentException
            String groupId = notificationChannel.getGroup();
            if (!TextUtils.isEmpty(groupId) && !hasRealChannelGroup(groupId)) {
                notificationChannel.setGroup(null);
            }
            // Promote default/low cloned message channels to HIGH so MIUI/HyperOS shows popups
            if (notificationChannel.getImportance() == NotificationManager.IMPORTANCE_DEFAULT
                    || notificationChannel.getImportance() == NotificationManager.IMPORTANCE_LOW) {
                notificationChannel.setImportance(NotificationManager.IMPORTANCE_HIGH);
            }
            mRealNotificationManager.createNotificationChannel(notificationChannel);
        } catch (Throwable t) {
            Log.w("BNotificationMgr", "createNotificationChannel fallback: " + t.getMessage());
            try {
                notificationChannel.setGroup(null);
                mRealNotificationManager.createNotificationChannel(notificationChannel);
            } catch (Throwable ignored) {
            }
        }

        resetNotificationChannel(notificationChannel);
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannels) {
            notificationRecord.mNotificationChannels.put(notificationChannel.getId(), notificationChannel);
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private boolean hasRealChannelGroup(String groupId) {
        try {
            List<NotificationChannelGroup> groups = mRealNotificationManager.getNotificationChannelGroups();
            if (groups != null) {
                for (NotificationChannelGroup g : groups) {
                    if (g != null && groupId.equals(g.getId())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void deleteNotificationChannel(String channelId, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null)
            return;
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannels) {
            NotificationChannel remove = notificationRecord.mNotificationChannels.remove(channelId);
            if (remove != null) {
                String blackChannelId = getBlackChannelId(remove.getId(), userId);
                mRealNotificationManager.deleteNotificationChannel(blackChannelId);
            }
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void createNotificationChannelGroup(NotificationChannelGroup notificationChannelGroup, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null)
            return;
        handleNotificationGroup(notificationChannelGroup, userId);
        mRealNotificationManager.createNotificationChannelGroup(notificationChannelGroup);

        resetNotificationGroup(notificationChannelGroup);
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            notificationRecord.mNotificationChannelGroups.put(notificationChannelGroup.getId(), notificationChannelGroup);
        }
    }

    @Override
    @TargetApi(Build.VERSION_CODES.O)
    public void deleteNotificationChannelGroup(String groupId, int userId) {
        int callingPid = getCallingPid();
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(callingPid);
        if (processByPid == null)
            return;
        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mNotificationChannelGroups) {
            NotificationChannelGroup remove = notificationRecord.mNotificationChannelGroups.remove(groupId);
            if (remove != null) {
                String blackGroupId = getBlackGroupId(remove.getId(), userId);
                mRealNotificationManager.deleteNotificationChannelGroup(blackGroupId);
            }
        }
    }

    @Override
    public void enqueueNotificationWithTag(int id, String tag, Notification notification, int userId) {
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        if (processByPid == null || notification == null)
            return;
        String pkg = processByPid.getPackageName();
        if (!isPackageNotificationEnabled(pkg, userId)) {
            return;
        }
        Context hostCtx = BlackBoxCore.getContext();
        int notificationId = getNotificationId(userId, id, pkg);
        String customLabel = readMetadataProperty("label." + userId + "." + pkg);
        String spaceTag = !TextUtils.isEmpty(customLabel) ? customLabel : ("Space " + (userId + 1));
        String blackChannelId = null;

        if (BuildCompat.isOreo()) {
            NotificationOContext notificationOContext = BRNotificationO.get(notification);
            String origChannel = notificationOContext._check_mChannelId() != null
                    ? notificationOContext.mChannelId()
                    : null;
            if (TextUtils.isEmpty(origChannel)) {
                origChannel = "maxcloner_default";
            }
            blackChannelId = getBlackChannelId(origChannel, userId);
            notificationOContext._set_mChannelId(blackChannelId);

            // If the mirrored channel was created/blocked with IMPORTANCE_NONE,
            // the notification would silently vanish; route to a fallback channel.
            if (blackChannelId != null) {
                android.app.NotificationChannel existing =
                        mRealNotificationManager.getNotificationChannel(blackChannelId);
                if (existing != null
                        && existing.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    blackChannelId = getBlackChannelId("maxcloner_default", userId);
                    notificationOContext._set_mChannelId(blackChannelId);
                }
            }
            if (blackChannelId != null && mRealNotificationManager.getNotificationChannel(blackChannelId) == null) {
                try {
                    NotificationChannel fallbackChannel = new NotificationChannel(
                            blackChannelId,
                            spaceTag,
                            NotificationManager.IMPORTANCE_HIGH
                    );
                    fallbackChannel.enableVibration(true);
                    mRealNotificationManager.createNotificationChannel(fallbackChannel);
                } catch (Throwable ignored) {
                }
            }

            if (notificationOContext._check_mGroupKey() != null) {
                String blackGroupId = getBlackGroupId(notificationOContext.mGroupKey(), userId);
                notificationOContext._set_mGroupKey(blackGroupId);
            }
        }

        int hostSmallIconRes = resolveHostSmallIconRes(hostCtx);
        tryAutoApproveNotificationAction(hostCtx, notification);
        sanitizeNotificationForHost(notification, hostCtx, hostSmallIconRes, pkg, userId, spaceTag);

        NotificationRecord notificationRecord = getNotificationRecord(pkg, userId);
        synchronized (notificationRecord.mIds) {
            notificationRecord.mIds.add(notificationId);
        }

        try {
            mRealNotificationManager.notify(notificationId, notification);
        } catch (Throwable primaryErr) {
            Log.w("BNotificationMgr", "Primary notify failed for " + pkg + ": " + primaryErr.getMessage());
            // Bulletproof fallback: rebuild a clean host Notification carrying the clone's title/text
            try {
                Notification rebuilt = buildFallbackNotification(
                        hostCtx, blackChannelId, hostSmallIconRes, notification, pkg, userId, spaceTag);
                if (rebuilt != null) {
                    mRealNotificationManager.notify(notificationId, rebuilt);
                }
            } catch (Throwable fallbackErr) {
                Log.e("BNotificationMgr", "Fallback notify failed for " + pkg + ": " + fallbackErr.getMessage());
            }
        }
    }

    private int resolveHostSmallIconRes(Context hostCtx) {
        if (hostCtx == null) return 0;
        int iconRes = hostCtx.getResources().getIdentifier(
                "ic_bubble_switch", "drawable", BlackBoxCore.getHostPkg());
        if (iconRes == 0) {
            iconRes = hostCtx.getApplicationInfo().icon;
        }
        return iconRes;
    }

    @SuppressWarnings("deprecation")
    private void sanitizeNotificationForHost(
            Notification notification,
            Context hostCtx,
            int hostSmallIconRes,
            String pkg,
            int userId,
            String spaceTag
    ) {
        String hostPkg = BlackBoxCore.getHostPkg();

        // 1. Replace foreign smallIcon & sanitize foreign largeIcon
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && hostCtx != null) {
            try {
                NotificationMContext mCtx = BRNotificationM.get(notification);
                Icon smallIcon = mCtx._check_mSmallIcon() != null ? mCtx.mSmallIcon() : null;
                boolean needsHostSmall = smallIcon == null
                        || (smallIcon.getType() == Icon.TYPE_RESOURCE && !hostPkg.equals(smallIcon.getResPackage()));
                if (needsHostSmall && hostSmallIconRes != 0) {
                    mCtx._set_mSmallIcon(Icon.createWithResource(hostCtx, hostSmallIconRes));
                    notification.icon = hostSmallIconRes;
                }
                Icon largeIcon = mCtx._check_mLargeIcon() != null ? mCtx.mLargeIcon() : null;
                if (largeIcon != null && largeIcon.getType() == Icon.TYPE_RESOURCE
                        && !hostPkg.equals(largeIcon.getResPackage())) {
                    mCtx._set_mLargeIcon(null);
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Clear foreign RemoteViews that SystemUI cannot inflate under hostPkg
        try {
            if (isForeignRemoteViews(notification.contentView, hostPkg)) {
                notification.contentView = null;
            }
            if (isForeignRemoteViews(notification.bigContentView, hostPkg)) {
                notification.bigContentView = null;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                    && isForeignRemoteViews(notification.headsUpContentView, hostPkg)) {
                notification.headsUpContentView = null;
            }
        } catch (Throwable ignored) {
        }

        // 3. Clear foreign resource sound URIs
        try {
            if (notification.sound != null
                    && "android.resource".equals(notification.sound.getScheme())
                    && !hostPkg.equals(notification.sound.getAuthority())) {
                notification.sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            }
        } catch (Throwable ignored) {
        }

        // 4. Sanitize action icons from foreign packages
        try {
            if (notification.actions != null && hostSmallIconRes != 0) {
                for (Notification.Action action : notification.actions) {
                    if (action != null) {
                        action.icon = hostSmallIconRes;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // 5. Ensure tapping notification opens the exact cloned app if contentIntent is missing
        try {
            if (notification.contentIntent == null && hostCtx != null) {
                notification.contentIntent = buildCloneLaunchPendingIntent(hostCtx, pkg, userId);
            }
        } catch (Throwable ignored) {
        }

        // 6. Add space/clone label badge in subText & sanitize foreign extras that SystemUI drops
        try {
            if (notification.extras == null) {
                notification.extras = new Bundle();
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Object largeObj = notification.extras.get(Notification.EXTRA_LARGE_ICON);
                if (largeObj instanceof Icon && ((Icon) largeObj).getType() == Icon.TYPE_RESOURCE
                        && !hostPkg.equals(((Icon) largeObj).getResPackage())) {
                    notification.extras.remove(Notification.EXTRA_LARGE_ICON);
                }
                Object bigLargeObj = notification.extras.get(Notification.EXTRA_LARGE_ICON_BIG);
                if (bigLargeObj instanceof Icon && ((Icon) bigLargeObj).getType() == Icon.TYPE_RESOURCE
                        && !hostPkg.equals(((Icon) bigLargeObj).getResPackage())) {
                    notification.extras.remove(Notification.EXTRA_LARGE_ICON_BIG);
                }
                Object picObj = notification.extras.get(Notification.EXTRA_PICTURE_ICON);
                if (picObj instanceof Icon && ((Icon) picObj).getType() == Icon.TYPE_RESOURCE
                        && !hostPkg.equals(((Icon) picObj).getResPackage())) {
                    notification.extras.remove(Notification.EXTRA_PICTURE_ICON);
                }
            }
            // MessagingStyle with foreign Person icons can cause SystemUI to drop the notification silently
            String template = notification.extras.getString(Notification.EXTRA_TEMPLATE);
            if (template != null && template.contains("MessagingStyle")) {
                notification.extras.remove(Notification.EXTRA_TEMPLATE);
                notification.extras.remove("android.messagingUser");
                notification.extras.remove("android.messages");
            }
            if (TextUtils.isEmpty(notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))) {
                notification.extras.putString(Notification.EXTRA_SUB_TEXT, spaceTag);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * When YOLO / Auto-Approve is enabled, if a cloned app posts an approval notification
     * that includes an Allow/Approve/Izinkan action button, execute that action in background
     * without requiring the user to open the app.
     */
    private void tryAutoApproveNotificationAction(Context hostCtx, Notification notification) {
        if (hostCtx == null || notification == null || notification.actions == null || notification.actions.length == 0) {
            return;
        }
        try {
            android.content.SharedPreferences prefs = hostCtx.getSharedPreferences(
                    "MaxClonerApprovalPrefs", Context.MODE_PRIVATE);
            if (!prefs.getBoolean("approval_panel_enabled", true)) return;
            boolean yoloAll = prefs.getBoolean("auto_approve_unknown", false)
                    && prefs.getBoolean("auto_approve_other", false);
            if (!yoloAll) return;

            for (Notification.Action action : notification.actions) {
                if (action == null || action.title == null || action.actionIntent == null) continue;
                String t = action.title.toString().trim().toLowerCase(java.util.Locale.US);
                if (t.equals("allow") || t.equals("approve") || t.equals("allow once")
                        || t.equals("allow always") || t.equals("izinkan")
                        || t.equals("izinkan sekali") || t.equals("selalu izinkan")
                        || t.equals("setujui")) {
                    action.actionIntent.send();
                    Log.d("BNotificationMgr", "Background YOLO auto-approved notification action: " + t);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isForeignRemoteViews(RemoteViews rv, String hostPkg) {
        if (rv == null) return false;
        String rvPkg = rv.getPackage();
        return !TextUtils.isEmpty(rvPkg) && !hostPkg.equals(rvPkg);
    }

    private PendingIntent buildCloneLaunchPendingIntent(Context hostCtx, String pkg, int userId) {
        Intent launch = new Intent("com.maxcloner.app.ACTION_LAUNCH_CLONE");
        launch.setPackage(BlackBoxCore.getHostPkg());
        launch.putExtra("pkg", pkg);
        launch.putExtra("userId", userId);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(hostCtx, getNotificationId(userId, 0, pkg), launch, flags);
    }

    @SuppressWarnings("deprecation")
    private Notification buildFallbackNotification(
            Context hostCtx,
            String channelId,
            int hostSmallIconRes,
            Notification original,
            String pkg,
            int userId,
            String spaceTag
    ) {
        if (hostCtx == null) return null;
        Bundle extras = original.extras != null ? original.extras : new Bundle();
        CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (TextUtils.isEmpty(title)) {
            title = spaceTag;
        }
        if (TextUtils.isEmpty(text)) {
            text = !TextUtils.isEmpty(bigText) ? bigText : original.tickerText;
        }

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(hostCtx, !TextUtils.isEmpty(channelId) ? channelId : "maxcloner_default@black-" + userId)
                : new Notification.Builder(hostCtx);

        if (hostSmallIconRes != 0) {
            builder.setSmallIcon(hostSmallIconRes);
        }
        builder.setContentTitle(title);
        if (!TextUtils.isEmpty(text)) {
            builder.setContentText(text);
        }
        if (!TextUtils.isEmpty(bigText)) {
            builder.setStyle(new Notification.BigTextStyle().bigText(bigText));
        }
        builder.setSubText(spaceTag);
        builder.setAutoCancel(true);
        builder.setWhen(original.when > 0 ? original.when : System.currentTimeMillis());
        builder.setContentIntent(buildCloneLaunchPendingIntent(hostCtx, pkg, userId));
        return builder.build();
    }

    @Override
    public void cancelNotificationWithTag(int id, String tag, int userId) throws RemoteException {
        ProcessRecord processByPid = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        if (processByPid == null)
            return;
        int notificationId = getNotificationId(userId, id, processByPid.getPackageName());
        mRealNotificationManager.cancel(notificationId);

        NotificationRecord notificationRecord = getNotificationRecord(processByPid.getPackageName(), userId);
        synchronized (notificationRecord.mIds) {
            notificationRecord.mIds.remove(notificationId);
        }
    }

    @TargetApi(Build.VERSION_CODES.O)
    private void handleNotificationChannel(NotificationChannel notificationChannel, int userId) {
        NotificationChannelContext channelContext = BRNotificationChannel.get(notificationChannel);
        String channelId = channelContext.mId();
        String blackChannelId = getBlackChannelId(channelId, userId);
        channelContext._set_mId(blackChannelId);

        notificationChannel.setGroup(getBlackGroupId(notificationChannel.getGroup(), userId));
    }

    private void resetNotificationChannel(NotificationChannel notificationChannel) {
        NotificationChannelContext channelContext = BRNotificationChannel.get(notificationChannel);
        String channelId = channelContext.mId();
        String realChannelId = getRealChannelId(channelId);
        channelContext._set_mId(realChannelId);
    }

    private void handleNotificationGroup(NotificationChannelGroup notificationChannelGroup, int userId) {
        NotificationChannelGroupContext groupContext = BRNotificationChannelGroup.get(notificationChannelGroup);
        String groupId = groupContext.mId();
        String blackGroupId = getBlackGroupId(groupId, userId);
        groupContext._set_mId(blackGroupId);

        List<NotificationChannel> notificationChannels = groupContext.mChannels();
        if (notificationChannels != null) {
            for (NotificationChannel notificationChannel : notificationChannels) {
                createNotificationChannel(notificationChannel, userId);
            }
        }
    }

    private void resetNotificationGroup(NotificationChannelGroup notificationChannelGroup) {
        NotificationChannelGroupContext groupContext = BRNotificationChannelGroup.get(notificationChannelGroup);
        String groupId = groupContext.mId();
        String realGroupId = getRealGroupId(groupId);
        groupContext._set_mId(realGroupId);

        List<NotificationChannel> notificationChannels = groupContext.mChannels();
        if (notificationChannels != null) {
            for (NotificationChannel notificationChannel : notificationChannels) {
                resetNotificationChannel(notificationChannel);
            }
        }
    }

    @SuppressLint("NewApi")
    public void deletePackageNotification(String packageName, int userId) {
        NotificationRecord notificationRecord = getNotificationRecord(packageName, userId);
        if (BuildCompat.isOreo()) {
            for (NotificationChannelGroup value : notificationRecord.mNotificationChannelGroups.values()) {
                String blackGroupId = getBlackGroupId(value.getId(), userId);
                mRealNotificationManager.deleteNotificationChannelGroup(blackGroupId);
            }
            for (NotificationChannel value : notificationRecord.mNotificationChannels.values()) {
                String blackChannelId = getBlackChannelId(value.getId(), userId);
                mRealNotificationManager.deleteNotificationChannel(blackChannelId);
            }
        }
        for (Integer id : notificationRecord.mIds) {
            mRealNotificationManager.cancel(id);
        }
        removeNotificationRecord(packageName, userId);
    }

    private String getBlackChannelId(String channelId, int userId) {
        if (channelId == null || channelId.contains(CHANNEL_BLACK)) {
            return channelId;
        }
        return channelId + CHANNEL_BLACK + userId;
    }

    private String getRealChannelId(String channelId) {
        if (channelId == null || !channelId.contains(CHANNEL_BLACK)) {
            return channelId;
        }
        return channelId.split(CHANNEL_BLACK)[0];
    }

    private String getBlackGroupId(String groupId, int userId) {
        if (groupId == null || groupId.contains(GROUP_BLACK))
            return groupId;
        return groupId + GROUP_BLACK + userId;
    }

    private String getRealGroupId(String groupId) {
        if (groupId == null || !groupId.contains(GROUP_BLACK))
            return groupId;
        return groupId.split(GROUP_BLACK)[0];
    }

    public static int getNotificationId(int userId, int notificationId, String packageName) {
        return (packageName + userId + notificationId).hashCode();
    }
}
