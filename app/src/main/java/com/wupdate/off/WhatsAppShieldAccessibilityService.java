package com.wupdate.off;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public class WhatsAppShieldAccessibilityService extends AccessibilityService {

    private static final String TAG = "WUpdateShield";
    private static final String OUR_PACKAGE = "com.wupdate.off";
    private static final String PKG_WHATSAPP = "com.whatsapp";
    private static final String PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b";

    public static WhatsAppShieldAccessibilityService SharedInstance = null;
    public static volatile boolean isBlockingEnabled = true;
    public static volatile boolean isScrollBlockingEnabled = true;
    public static volatile boolean isOverlayVisible = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread scannerThread;
    private Handler scannerHandler;

    private volatile String currentActivity = "";
    private volatile long lastBlockedToastTime = 0L;
    private volatile long lastHoldHintToastTime = 0L;
    private volatile long lastStateScanTime = 0L;
    private volatile long lastDeepScanTime = 0L;
    private volatile long lastWhatsAppActiveTime = 0L;
    private volatile long lastWhatsAppClickTime = 0L;
    private volatile long lastConversationOpenTime = 0L;
    private volatile long lastPagerScrollTime = 0L;
    private volatile long lastActiveBackTime = 0L;
    private volatile long lastChatsClickTime = 0L;
    private volatile boolean isLastKnownSafeChat = false;
    private volatile boolean isScreenOn = true;
    private PowerManager powerManager;
    private BroadcastReceiver screenOffReceiver;

    // Guard & Zero-Flash Engine timings (FocusGuard architecture)
    private static final long GUARD_DURATION_MS = 1800L;
    private static final long GUARD_MAX_BURST_MS = 4000L;
    private static final long BACK_COOLDOWN_MS = 110L;
    private static final long SCAN_THROTTLE_MS = 35L;
    private static final long DEEP_SCAN_INTERVAL_MS = 150L;
    private static final long HOLD_DISMISS_MS = 10_000L;

    private volatile long guardUntil = 0L;
    private volatile long guardMaxEndTime = 0L;
    private volatile long guardStartTime = 0L;
    private volatile long flashCurtainCooldownUntil = 0L;
    private volatile long holdDownTime = 0L;
    private volatile int safeClearCount = 0;
    private volatile boolean isGuardActiveFlag = false;
    private volatile boolean isDeferredScanScheduled = false;
    private volatile boolean wasBlockedThreatVisible = false;

    // Follower Count Regex Pattern (e.g. "12M followers", "450k followers", "100 followers", "১.২M ফলোয়ার")
    private static final Pattern FOLLOWER_PATTERN = Pattern.compile(
        "(?i)\\b\\d+([.,]\\d+)?\\s*[kKmMbB]?\\s*(followers?|ফলোয়ার|ফলোয়ার|ফলোয়ার্স)\\b"
    );

    // Known WhatsApp Channel / Newsletter / Status Activity Keywords (0ms match)
    private static final String[] BLOCKED_ACTIVITY_KEYWORDS = {
        "newsletter",
        "statusplayback",
        "status_playback",
        "mystatuses",
        "statusprivacy",
        "statusviewer",
        "status_viewer",
        "directoryactivity",
        "channel"
    };

    // Direct View ID suffixes for Channels & Newsletters
    private static final String[] CHANNEL_VIEW_ID_SUFFIXES = {
        "channel_name",
        "channel_subtitle",
        "channel_description",
        "channel_header",
        "channels_list",
        "channel_row",
        "channel_view",
        "channel_info",
        "newsletter_name",
        "newsletter_title",
        "newsletter_subtitle",
        "newsletter_description",
        "newsletter_header",
        "newsletter_follow_button",
        "newsletter_info",
        "newsletter_action",
        "newsletter_reactions",
        "newsletter_mute",
        "newsletter_forward",
        "newsletters_list",
        "newsletter_row",
        "newsletter_directory_list",
        "newsletter_quick_forwarding_pill_container_key",
        "newsletter_quick_forwarding_arrow_key",
        "newsletter_forward_counter_text_key",
        "menu_follow",
        "menu_unfollow",
        "menu_mute_newsletter",
        "action_follow",
        "action_unfollow",
        "follow_button",
        "unfollow_button",
        "directory_toolbar",
        "directory_search_view",
        "directory_categories_view"
    };

    // View ID substrings to detect channel screens via contains() check (for IDs that vary)
    private static final String[] CHANNEL_VIEW_ID_SUBSTRINGS = {
        "newsletter_quick_forwarding",
        "newsletter_forward_counter",
        "newsletter_",
        "channel_header",
        "channel_name",
        "channel_info",
        "follow_button",
        "unfollow_button"
    };

    // Direct View ID suffixes for Status Viewer / Status List
    private static final String[] STATUS_VIEW_ID_SUFFIXES = {
        "status_playback",
        "status_progress_bars",
        "status_header",
        "status_container",
        "status_reply",
        "playback_views",
        "statuses_list",
        "my_status",
        "status_privacy",
        "add_status",
        "fab_status_text",
        "fab_status_camera"
    };

    // Strong Channel screen phrases (safe against normal chat message false positives)
    private static final String[] CHANNEL_SCREEN_PHRASES = {
        "public channel", "private channel", "channel info",
        "explore channels", "find channels", "create channel",
        "whatsapp channel", "added privacy for your profile",
        "this channel has added privacy", "channels are public",
        "only admins can send messages", "stay updated on topics you care about",
        "find channels to follow",
        "পাবলিক চ্যানেল", "প্রাইভেট চ্যানেল", "চ্যানেল ইনফো",
        "চ্যানেল খুঁজুন", "চ্যানেল তৈরি করুন", "হোয়াটসঅ্যাপ চ্যানেল",
        "শুধু অ্যাডমিনরাই বার্তা পাঠাতে পারবেন"
    };

    // Strong Status screen phrases
    private static final String[] STATUS_SCREEN_PHRASES = {
        "my status", "tap to add status update", "recent updates",
        "viewed updates", "muted updates", "status privacy",
        "who can see my status updates", "reply to status",
        "আমার স্ট্যাটাস", "স্ট্যাটাস আপডেট যোগ করতে ট্যাপ করুন",
        "সাম্প্রতিক আপডেট", "দেখা আপডেট", "মিউট করা আপডেট",
        "স্ট্যাটাস প্রাইভেসি", "কে আমার স্ট্যাটাস আপডেট দেখতে পারবে"
    };

    private boolean isWhatsAppPackage(String pkgName) {
        return PKG_WHATSAPP.equals(pkgName) || PKG_WHATSAPP_BUSINESS.equals(pkgName);
    }

    private String getPkgIdPrefix(AccessibilityNodeInfo root) {
        if (root != null && root.getPackageName() != null) {
            String p = root.getPackageName().toString();
            if (PKG_WHATSAPP_BUSINESS.equals(p)) return PKG_WHATSAPP_BUSINESS + ":id/";
        }
        return PKG_WHATSAPP + ":id/";
    }

    private synchronized Handler getScannerHandler() {
        if (scannerThread == null || !scannerThread.isAlive()) {
            scannerThread = new HandlerThread("WhatsAppShieldScanner");
            scannerThread.start();
            scannerHandler = new Handler(scannerThread.getLooper());
        }
        return scannerHandler;
    }

    private synchronized void shutdownScannerThread() {
        if (scannerHandler != null) {
            scannerHandler.removeCallbacksAndMessages(null);
            scannerHandler = null;
        }
        if (scannerThread != null) {
            scannerThread.quitSafely();
            scannerThread = null;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        SharedInstance = this;
        isOverlayVisible = false;

        SharedPreferences prefs = getSharedPreferences("ShieldPrefs", MODE_PRIVATE);
        isBlockingEnabled = prefs.getBoolean("block_whatsapp_updates", true);
        isScrollBlockingEnabled = prefs.getBoolean("block_updates_scrolling", true);
        Log.d(TAG, "onServiceConnected: isBlockingEnabled=" + isBlockingEnabled +
                   " isScrollBlockingEnabled=" + isScrollBlockingEnabled);

        // Screen-off detection: skip all processing when screen is off (biggest battery saver)
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        isScreenOn = (powerManager != null && powerManager.isInteractive());
        screenOffReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    isScreenOn = false;
                } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    isScreenOn = true;
                    // Resume scanning when screen turns back on
                    if (isShieldActive()) {
                        scheduleDeferredScan(50L);
                    }
                }
            }
        };
        IntentFilter screenFilter = new IntentFilter();
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        screenFilter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenOffReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenOffReceiver, screenFilter);
        }

        getScannerHandler();
        stopGuardLoop();
        destroyUpdatesIntercept();
        dismissZeroFlashCurtain();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        unregisterScreenReceiver();
        stopGuardLoop();
        dismissZeroFlashCurtain();
        destroyUpdatesIntercept();
        shutdownScannerThread();
        if (SharedInstance == this) {
            SharedInstance = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        unregisterScreenReceiver();
        stopGuardLoop();
        dismissZeroFlashCurtain();
        destroyUpdatesIntercept();
        shutdownScannerThread();
        if (SharedInstance == this) {
            SharedInstance = null;
        }
        super.onDestroy();
    }

    private void unregisterScreenReceiver() {
        if (screenOffReceiver != null) {
            try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) {}
            screenOffReceiver = null;
        }
    }

    @Override
    public void onInterrupt() {
        stopGuardLoop();
        dismissZeroFlashCurtain();
        destroyUpdatesIntercept();
    }

    public void disableService() {
        stopGuardLoop();
        dismissZeroFlashCurtain();
        destroyUpdatesIntercept();
        if (SharedInstance == this) {
            SharedInstance = null;
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            disableSelf();
        }
    }

    public void onBlockingStateChanged() {
        if (!isShieldActive()) {
            stopGuardLoop();
            dismissZeroFlashCurtain();
            hideUpdatesIntercept();
        } else {
            scheduleInterceptProbe();
            scheduleDeferredScan(0L);
        }
    }

    private boolean isShieldActive() {
        return isBlockingEnabled || isScrollBlockingEnabled;
    }

    public void postRedirectToChatsTab(long delayMs) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                clickChatsTabNode(null);
            }
        }, delayMs);
    }

    // =========================================================================
    // ACCESSIBILITY EVENT PIPELINE
    // =========================================================================

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;

        // Skip ALL processing when screen is off — single biggest battery saver
        if (!isScreenOn) return;

        if (!isShieldActive()) {
            if (isUpdatesInterceptVisible || isFlashCurtainAttached || isGuardActiveFlag) {
                stopGuardLoop();
                dismissZeroFlashCurtain();
                hideUpdatesIntercept();
            }
            return;
        }

        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String pkgName = pkg.toString().toLowerCase();

        if (OUR_PACKAGE.equals(pkgName)) return;

        int eventType = event.getEventType();

        // 1. ISOLATION & LEAVE DETECTION (Zero lingering overlays outside WhatsApp)
        if (!isWhatsAppPackage(pkgName)) {
            if (isUpdatesInterceptVisible || isFlashCurtainAttached || isGuardActiveFlag || isInterceptMonitorActive) {
                if (hasLeftWhatsAppToAnotherApp(event, eventType, pkgName)) {
                    Log.d(TAG, "Left WhatsApp to pkg=" + pkgName + "; hiding overlays");
                    lastWhatsAppActiveTime = 0L;
                    lastWhatsAppClickTime = 0L;
                    stopGuardLoop();
                    dismissZeroFlashCurtain();
                    hideUpdatesIntercept();
                }
            }
            return;
        }

        lastWhatsAppActiveTime = SystemClock.uptimeMillis();
        handleWhatsAppEvent(event, eventType);
    }

    private void handleWhatsAppEvent(AccessibilityEvent event, int eventType) {
        long now = SystemClock.uptimeMillis();

        // 1. 0ms WINDOW STATE ACTIVITY CHECK (StatusPlayback, Newsletter, Directory, Channel)
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            isLastKnownSafeChat = false; // Any window change → re-evaluate
            CharSequence cls = event.getClassName();
            if (cls != null) {
                currentActivity = cls.toString();
                if (isBlockedActivity(currentActivity)) {
                    Log.d(TAG, "0ms BLOCKED ACTIVITY MATCH: " + currentActivity);
                    triggerInstantGuardAndBack(false);
                    return;
                }
                // Conversation activity opens for BOTH normal chats AND channels.
                // Schedule aggressive burst scans to detect channel once views load.
                String lower = currentActivity.toLowerCase();
                if (lower.contains("conversation") || lower.contains("com.whatsapp.conversation")) {
                    lastConversationOpenTime = now;
                    Log.d(TAG, "Conversation activity opened, scheduling channel detection burst");
                    scheduleBurstScans();
                }
            }
        }

        // Ignore transient floating text-selection toolbars unless clicked
        if (eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            CharSequence cls = event.getClassName();
            if (cls != null) {
                String clsStr = cls.toString();
                if (clsStr.contains("ActionMode") || clsStr.contains("FloatingToolbar")) {
                    return;
                }
            }
        }

        // 2. 0ms PRE-ENTRY CLICK INTERCEPTION
        if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            lastWhatsAppClickTime = now;
            isLastKnownSafeChat = false; // Any click → re-evaluate
            AccessibilityNodeInfo source = event.getSource();
            if (source != null) {
                try {
                    if (isUpdatesNodeOrTab(source)) {
                        Log.d(TAG, "0ms UPDATES TAB CLICK BLOCKED");
                        hideUpdatesIntercept();
                        showZeroFlashCurtain();
                        startGuardLoop();
                        instantRedirectFromUpdatesClick(source);
                        showBlockedToast();
                        scheduleDeferredScan(20L);
                        return;
                    }
                    // PRE-EMPTIVE: ANY click inside updates_list → instant block
                    // (Channel rows use generic contact_row_container, indistinguishable from chats at click time)
                    if (isClickInsideUpdatesList(source)) {
                        Log.d(TAG, "0ms PRE-EMPTIVE UPDATES_LIST CLICK BLOCKED");
                        hideUpdatesIntercept();
                        showZeroFlashCurtain();
                        startGuardLoop();
                        showBlockedToast();
                        scheduleBurstScans();
                        return;
                    }
                    if (isChannelOrStatusClick(source, event)) {
                        Log.d(TAG, "0ms CHANNEL/STATUS ENTRY CLICK BLOCKED");
                        hideUpdatesIntercept();
                        showZeroFlashCurtain();
                        startGuardLoop();
                        showBlockedToast();
                        scheduleDeferredScan(20L);
                        return;
                    }
                } finally {
                    source.recycle();
                }
            } else if (fastPayloadMatchesChannelOrStatus(event)) {
                Log.d(TAG, "0ms EVENT PAYLOAD CLICK BLOCKED");
                hideUpdatesIntercept();
                showZeroFlashCurtain();
                startGuardLoop();
                showBlockedToast();
                scheduleDeferredScan(20L);
                return;
            }

            scheduleInterceptProbe();
            // Only burst scan when click is near bottom nav area or we're in a threat-active state.
            // Normal chatting doesn't need expensive burst scans.
            if (isGuardActiveFlag || isFlashCurtainAttached) {
                scheduleBurstScans();
            } else {
                scheduleDeferredScan(10L);
            }
            return;
        }

        // 3. FAST ACCESSIBILITY FOCUS / SELECTION CHECK (e.g. keyboard/TalkBack/tab switch)
        if (eventType == AccessibilityEvent.TYPE_VIEW_SELECTED ||
            eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
            eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) {
            AccessibilityNodeInfo source = event.getSource();
            if (source != null) {
                try {
                    if (isUpdatesNodeOrTab(source)) {
                        hideUpdatesIntercept();
                        showZeroFlashCurtain();
                        startGuardLoop();
                        instantRedirectFromUpdatesClick(source);
                        showBlockedToast();
                        scheduleDeferredScan(20L);
                        return;
                    }
                } finally {
                    source.recycle();
                }
            }
        }

        // 4. WINDOW TRANSITIONS: Probe Updates button overlay immediately & scan
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (!currentActivity.toLowerCase().contains("conversation")) {
                scheduleInterceptProbe();
            }
            if (isDeferredScanScheduled) {
                isDeferredScanScheduled = false;
                getScannerHandler().removeCallbacks(deferredScanRunnable);
            }
            scheduleDeferredScan(0L);
            return;
        }

        // 5. COALESCE CONTENT & SCROLL FLOODS TO BACKGROUND SCANNER THREAD
        //    FAST PATH: ViewPager horizontal swipe or recent click/guard -> immediate scan
        if (eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            CharSequence cls = event.getClassName();
            boolean isPager = (cls != null && cls.toString().toLowerCase().contains("viewpager"));
            if (!isPager) {
                AccessibilityNodeInfo source = event.getSource();
                if (source != null) {
                    try {
                        String vid = source.getViewIdResourceName();
                        if (vid != null && vid.toLowerCase().contains("pager")) {
                            isPager = true;
                        }
                    } finally {
                        source.recycle();
                    }
                }
            }
            if (isPager) {
                lastPagerScrollTime = now;
                if (isDeferredScanScheduled) {
                    isDeferredScanScheduled = false;
                    getScannerHandler().removeCallbacks(deferredScanRunnable);
                }
                scheduleDeferredScan(0L);
                return;
            }
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            long elapsed = now - lastStateScanTime;
            long clickElapsed = now - lastWhatsAppClickTime;
            long convElapsed = now - lastConversationOpenTime;
            long pagerElapsed = now - lastPagerScrollTime;
            // After a recent click, pager swipe, or Conversation open, scan aggressively
            // Smart throttling: aggressive only when needed, relaxed during safe chatting
            long effectiveThrottle;
            if (clickElapsed < 450L || convElapsed < 1200L || pagerElapsed < 800L || isGuardActiveFlag) {
                effectiveThrottle = 4L;
            } else if (isLastKnownSafeChat) {
                effectiveThrottle = 200L; // Safe state: relax to 200ms
            } else {
                effectiveThrottle = SCAN_THROTTLE_MS;
            }
            long delay = (elapsed < effectiveThrottle) ? (effectiveThrottle - elapsed) : 0L;
            scheduleDeferredScan(delay);
        }
    }

    private void triggerInstantGuardAndBack(boolean isUpdatesTab) {
        hideUpdatesIntercept();
        wasBlockedThreatVisible = true;
        safeClearCount = 0;
        showZeroFlashCurtain();
        startGuardLoop();
        if (isUpdatesTab) {
            if (!clickChatsTabNode(null)) {
                performActiveBack(true);
            }
        } else {
            performActiveBack(true);
        }
        showBlockedToast();
        scheduleDeferredScan(20L);
    }

    // =========================================================================
    // BACKGROUND SCANNER & ACTIVE GUARD LOOP (ZERO-DROP, ZERO-FLASH)
    // =========================================================================

    private final Runnable deferredScanRunnable = new Runnable() {
        @Override
        public void run() {
            isDeferredScanScheduled = false;
            if (!isShieldActive()) return;

            long now = SystemClock.uptimeMillis();
            List<AccessibilityNodeInfo> roots = collectWhatsAppRoots();
            try {
                lastStateScanTime = now;
                if (roots.isEmpty()) return;

                boolean allowDeepWalk = isGuardActive() ||
                                        (now - lastWhatsAppClickTime < 350L) ||
                                        (now - lastDeepScanTime >= DEEP_SCAN_INTERVAL_MS);
                if (allowDeepWalk) lastDeepScanTime = now;

                int threat = detectThreatType(roots, allowDeepWalk);
                if (threat != THREAT_NONE) {
                    handleDetectedThreat(roots, threat);
                    return;
                }

                if (!isFlashCurtainAttached) {
                    updateUpdatesIntercept(roots);
                }
            } finally {
                recycleNodeList(roots);
            }
        }
    };

    private static final int THREAT_NONE = 0;
    private static final int THREAT_UPDATES_TAB = 1;
    private static final int THREAT_CHANNEL = 2;
    private static final int THREAT_STATUS = 3;

    private final Runnable guardRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isGuardActiveFlag) return;
            long now = SystemClock.uptimeMillis();

            if (!isShieldActive()) {
                stopGuardLoop();
                dismissZeroFlashCurtain();
                return;
            }

            List<AccessibilityNodeInfo> roots = collectWhatsAppRoots();
            int threat = THREAT_NONE;
            try {
                if (!roots.isEmpty()) {
                    threat = detectThreatType(roots, true);
                } else if (isBlockedActivity(currentActivity)) {
                    threat = THREAT_CHANNEL;
                }

                if (threat != THREAT_NONE) {
                    boolean newlyAppeared = !wasBlockedThreatVisible;
                    wasBlockedThreatVisible = true;
                    safeClearCount = 0;
                    hideUpdatesIntercept();
                    showZeroFlashCurtain();
                    if (threat == THREAT_UPDATES_TAB) {
                        boolean clicked = clickChatsTabNode(roots, true);
                        // If Chats click didn't exit Updates (e.g., mid-drag/animation), also issue Back after 80ms
                        if (!clicked || (!newlyAppeared && (now - guardStartTime) >= 80L)) {
                            performActiveBack(newlyAppeared);
                        }
                    } else {
                        performActiveBack(newlyAppeared);
                    }
                    showBlockedToast();
                    guardUntil = Math.min(guardMaxEndTime, Math.max(guardUntil, now + 900L));
                } else {
                    wasBlockedThreatVisible = false;
                    if (!roots.isEmpty()) {
                        safeClearCount++;
                        // Once safely back on Chats / Chat / Calls / Communities for 3 consecutive checks, lift curtain
                        if (safeClearCount >= 3) {
                            Log.d(TAG, "guardRunnable safeClearCount=3 -> dismissing curtain");
                            currentActivity = "";
                            stopGuardLoop();
                            dismissZeroFlashCurtain();
                            updateUpdatesIntercept(roots);
                            return;
                        }
                    }
                }
            } finally {
                recycleNodeList(roots);
            }

            // NEVER drop the black curtain while a threat is still visible on screen!
            if (threat == THREAT_NONE && (now >= guardMaxEndTime || now >= guardUntil)) {
                stopGuardLoop();
                dismissZeroFlashCurtain();
                scheduleInterceptProbe();
                return;
            }

            long elapsed = now - guardStartTime;
            long nextDelay = (now >= guardMaxEndTime) ? 140L : ((elapsed < 400L) ? 20L : (elapsed < 800L ? 40L : 80L));
            getScannerHandler().postDelayed(this, nextDelay);
        }
    };

    private void handleDetectedThreat(List<AccessibilityNodeInfo> roots, int threat) {
        Log.d(TAG, "handleDetectedThreat: threat=" + threat);
        isLastKnownSafeChat = false; // Reset safe state on any threat
        hideUpdatesIntercept();
        boolean newlyAppeared = !wasBlockedThreatVisible;
        wasBlockedThreatVisible = true;
        safeClearCount = 0;
        showZeroFlashCurtain();
        startGuardLoop();
        if (threat == THREAT_UPDATES_TAB) {
            if (!clickChatsTabNode(roots, true)) {
                performActiveBack(newlyAppeared);
            }
        } else {
            performActiveBack(newlyAppeared);
        }
        showBlockedToast();
    }

    private boolean isGuardActive() {
        return isGuardActiveFlag && SystemClock.uptimeMillis() < guardUntil;
    }

    private void startGuardLoop() {
        long now = SystemClock.uptimeMillis();
        guardMaxEndTime = now + GUARD_MAX_BURST_MS;
        guardUntil = Math.min(guardMaxEndTime, Math.max(guardUntil, now + GUARD_DURATION_MS));
        if (!isGuardActiveFlag) {
            isGuardActiveFlag = true;
            guardStartTime = now;
            Handler sh = getScannerHandler();
            sh.removeCallbacks(guardRunnable);
            sh.postDelayed(guardRunnable, 20L);
        }
    }

    private final List<Runnable> pendingBurstScans = new ArrayList<>();

    private void stopGuardLoop() {
        isGuardActiveFlag = false;
        guardUntil = 0L;
        guardMaxEndTime = 0L;
        wasBlockedThreatVisible = false;
        safeClearCount = 0;
        isDeferredScanScheduled = false;
        cancelBurstScans();
        Handler sh = scannerHandler;
        if (sh != null) {
            sh.removeCallbacks(guardRunnable);
            sh.removeCallbacks(deferredScanRunnable);
        }
    }

    private void scheduleBurstScans() {
        cancelBurstScans();
        Handler sh = getScannerHandler();
        final long startMs = SystemClock.uptimeMillis();
        // Reduced burst schedule (8 instead of 12) — still catches Channel/Conversation instantly
        long[] delays = {0L, 15L, 40L, 80L, 150L, 300L, 500L, 800L};
        for (final long d : delays) {
            Runnable scan = new Runnable() {
                @Override
                public void run() {
                    synchronized (pendingBurstScans) {
                        pendingBurstScans.remove(this);
                    }
                    if (!isShieldActive() || (isGuardActiveFlag && isFlashCurtainAttached)) return;
                    long now = SystemClock.uptimeMillis();
                    List<AccessibilityNodeInfo> roots = collectWhatsAppRoots();
                    try {
                        lastStateScanTime = now;
                        if (roots.isEmpty()) return;
                        lastDeepScanTime = now;
                        int threat = detectThreatType(roots, true);
                        if (threat != THREAT_NONE) {
                            Log.d(TAG, "Burst +" + (now - startMs) + "ms detected threat=" + threat);
                            handleDetectedThreat(roots, threat);
                        }
                    } finally {
                        recycleNodeList(roots);
                    }
                }
            };
            synchronized (pendingBurstScans) {
                pendingBurstScans.add(scan);
            }
            sh.postDelayed(scan, d);
        }
    }

    private void cancelBurstScans() {
        Handler sh = scannerHandler;
        synchronized (pendingBurstScans) {
            if (sh != null) {
                for (Runnable r : pendingBurstScans) {
                    sh.removeCallbacks(r);
                }
            }
            pendingBurstScans.clear();
        }
    }

    private void scheduleDeferredScan(long delayMs) {
        if (isDeferredScanScheduled) return;
        isDeferredScanScheduled = true;
        getScannerHandler().postDelayed(deferredScanRunnable, Math.max(0L, delayMs));
    }

    private void performActiveBack(boolean forceImmediate) {
        long now = SystemClock.uptimeMillis();
        if (forceImmediate || (now - lastActiveBackTime >= BACK_COOLDOWN_MS)) {
            lastActiveBackTime = now;
            performGlobalAction(GLOBAL_ACTION_BACK);
        }
    }

    private void showBlockedToast() {
        long now = System.currentTimeMillis();
        if (now - lastBlockedToastTime > 2200L) {
            lastBlockedToastTime = now;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(
                        WhatsAppShieldAccessibilityService.this,
                        "আপডেট, চ্যানেল এবং স্ট্যাটাস ব্লক করা আছে",
                        Toast.LENGTH_SHORT
                    ).show();
                }
            });
        }
    }

    // =========================================================================
    // TARGETED UPDATES BUTTON INTERCEPT OVERLAY (ZERO-GAP FOCUSGUARD PATTERN)
    // =========================================================================

    private final List<View> activeInterceptViews = new ArrayList<>();
    private volatile View updatesInterceptView = null;
    private WindowManager.LayoutParams updatesInterceptParams = null;
    private volatile boolean isUpdatesInterceptAttached = false;
    private volatile boolean isUpdatesInterceptVisible = false;
    private Runnable interceptMonitorRunnable = null;
    private volatile boolean isInterceptMonitorActive = false;
    private volatile long interceptMonitorStartTime = 0L;
    private volatile int interceptMissCount = 0;
    private final List<Runnable> pendingInterceptProbes = new ArrayList<>();
    private volatile Rect cachedUpdatesBounds = null;

    private void scheduleInterceptProbe() {
        cancelInterceptProbes();
        Handler sh = getScannerHandler();
        long[] delays = {10L, 50L, 150L, 400L};
        for (long d : delays) {
            Runnable probe = new Runnable() {
                @Override
                public void run() {
                    synchronized (pendingInterceptProbes) {
                        pendingInterceptProbes.remove(this);
                    }
                    if (!isShieldActive() || isFlashCurtainAttached) return;
                    List<AccessibilityNodeInfo> roots = collectWhatsAppRoots();
                    try {
                        if (roots.isEmpty()) return;
                        int threat = detectThreatType(roots, false);
                        if (threat != THREAT_NONE) {
                            handleDetectedThreat(roots, threat);
                            return;
                        }
                        updateUpdatesIntercept(roots);
                    } finally {
                        recycleNodeList(roots);
                    }
                }
            };
            synchronized (pendingInterceptProbes) {
                pendingInterceptProbes.add(probe);
            }
            sh.postDelayed(probe, d);
        }
    }

    private void cancelInterceptProbes() {
        Handler sh = scannerHandler;
        synchronized (pendingInterceptProbes) {
            if (sh != null) {
                for (Runnable r : pendingInterceptProbes) {
                    sh.removeCallbacks(r);
                }
            }
            pendingInterceptProbes.clear();
        }
    }

    private void updateUpdatesIntercept(List<AccessibilityNodeInfo> roots) {
        if (isFlashCurtainAttached || !isShieldActive()) {
            hideUpdatesIntercept();
            return;
        }
        Rect btnBounds = findUpdatesButtonBounds(roots);
        if (btnBounds != null) {
            interceptMissCount = 0;
            cachedUpdatesBounds = new Rect(btnBounds);
            positionUpdatesIntercept(btnBounds);
            startInterceptMonitor();
        } else if (isUpdatesInterceptVisible || isUpdatesInterceptAttached) {
            // Hide immediately if user entered a Chat conversation, Settings, or Search;
            // otherwise allow a 2-miss tolerance for transient layout frames on Home.
            boolean nonHome = isNonHomeScreenActive(roots);
            interceptMissCount++;
            if (nonHome || interceptMissCount >= 2) {
                hideUpdatesIntercept();
            }
        }
    }

    private void startInterceptMonitor() {
        if (isInterceptMonitorActive) return;
        isInterceptMonitorActive = true;
        interceptMonitorStartTime = SystemClock.uptimeMillis();
        interceptMonitorRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isInterceptMonitorActive) return;
                if (!isShieldActive() || isFlashCurtainAttached) {
                    hideUpdatesIntercept();
                    return;
                }
                List<AccessibilityNodeInfo> roots = collectWhatsAppRoots();
                try {
                    if (roots.isEmpty()) {
                        // WhatsApp no longer visible
                        hideUpdatesIntercept();
                        return;
                    }
                    int threat = detectThreatType(roots, false);
                    if (threat != THREAT_NONE) {
                        handleDetectedThreat(roots, threat);
                        return;
                    }
                    Rect bounds = findUpdatesButtonBounds(roots);
                    if (bounds != null) {
                        interceptMissCount = 0;
                        cachedUpdatesBounds = new Rect(bounds);
                        positionUpdatesIntercept(bounds);
                    } else {
                        boolean nonHome = isNonHomeScreenActive(roots);
                        interceptMissCount++;
                        if (nonHome || interceptMissCount >= 2) {
                            hideUpdatesIntercept();
                            return;
                        }
                    }
                } finally {
                    recycleNodeList(roots);
                }
                if (isInterceptMonitorActive) {
                    long elapsed = SystemClock.uptimeMillis() - interceptMonitorStartTime;
                    // Ramp up interval: 60ms initial → 250ms → 800ms when stable (saves CPU)
                    long nextInterval = elapsed < 400L ? 60L : (elapsed < 1500L ? 250L : 800L);
                    getScannerHandler().postDelayed(this, nextInterval);
                }
            }
        };
        getScannerHandler().postDelayed(interceptMonitorRunnable, 45L);
    }

    private void stopInterceptMonitor() {
        isInterceptMonitorActive = false;
        interceptMissCount = 0;
        if (interceptMonitorRunnable != null) {
            Handler sh = scannerHandler;
            if (sh != null) sh.removeCallbacks(interceptMonitorRunnable);
            interceptMonitorRunnable = null;
        }
    }

    private void positionUpdatesIntercept(final Rect rect) {
        if (rect == null || rect.isEmpty() || rect.width() <= 0 || rect.height() <= 0) return;

        Runnable r = new Runnable() {
            @Override
            public void run() {
                try {
                    if (isFlashCurtainAttached || !isShieldActive()) {
                        hideUpdatesIntercept();
                        return;
                    }
                    WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                    if (wm == null) return;

                    int x = Math.max(0, rect.left);
                    int y = Math.max(0, rect.top);
                    int width = rect.width();
                    int height = rect.height();

                    if (updatesInterceptView == null) {
                        if (!activeInterceptViews.isEmpty()) {
                            removeInterceptViewsFromWindowManager(wm);
                        }
                        View shield = new View(WhatsAppShieldAccessibilityService.this);
                        // Alpha=1 (0.4% opacity, visually invisible) ensures Android InputDispatcher doesn't treat it as 0-alpha passthrough
                        shield.setBackgroundColor(Color.argb(1, 0, 0, 0));
                        shield.setClickable(true);
                        shield.setFocusable(false);

                        shield.setOnTouchListener(new View.OnTouchListener() {
                            @Override
                            public boolean onTouch(View v, MotionEvent event) {
                                int action = event.getActionMasked();
                                if (action == MotionEvent.ACTION_DOWN) {
                                    Log.d(TAG, "updatesInterceptView ACTION_DOWN blocked");
                                    showBlockedToast();
                                    return true;
                                }
                                return true;
                            }
                        });

                        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                            width,
                            height,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.TRANSLUCENT
                        );
                        params.gravity = Gravity.TOP | Gravity.START;
                        params.x = x;
                        params.y = y;

                        wm.addView(shield, params);
                        updatesInterceptView = shield;
                        updatesInterceptParams = params;
                        activeInterceptViews.add(shield);
                        isUpdatesInterceptAttached = true;
                        isUpdatesInterceptVisible = true;
                        Log.d(TAG, "updatesInterceptView added at " + x + "," + y + " " + width + "x" + height);
                    } else if (updatesInterceptParams != null && isUpdatesInterceptAttached) {
                        int targetFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                                          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
                        boolean changed = (updatesInterceptParams.x != x ||
                                           updatesInterceptParams.y != y ||
                                           updatesInterceptParams.width != width ||
                                           updatesInterceptParams.height != height ||
                                           updatesInterceptParams.flags != targetFlags);
                        if (changed) {
                            updatesInterceptParams.x = x;
                            updatesInterceptParams.y = y;
                            updatesInterceptParams.width = width;
                            updatesInterceptParams.height = height;
                            updatesInterceptParams.flags = targetFlags;
                            wm.updateViewLayout(updatesInterceptView, updatesInterceptParams);
                        }
                        isUpdatesInterceptVisible = true;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "positionUpdatesIntercept error", e);
                    destroyUpdatesInterceptImmediate();
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.postAtFrontOfQueue(r);
        }
    }

    /**
     * Move the intercept overlay off-screen (y = -10000, untouchable) instead of destroying it.
     * Avoids the destroy/create gap that can let touches slip through (FocusGuard v2.2 pattern).
     */
    private void hideUpdatesIntercept() {
        stopInterceptMonitor();
        cancelInterceptProbes();
        isUpdatesInterceptVisible = false;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                if (updatesInterceptView == null || updatesInterceptParams == null || !isUpdatesInterceptAttached) {
                    return;
                }
                try {
                    WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                    if (wm != null && updatesInterceptView.isAttachedToWindow()) {
                        int hiddenFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                                          WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE |
                                          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
                        if (updatesInterceptParams.y != -10000 ||
                            updatesInterceptParams.width != 1 ||
                            updatesInterceptParams.flags != hiddenFlags) {
                            updatesInterceptParams.x = 0;
                            updatesInterceptParams.y = -10000;
                            updatesInterceptParams.width = 1;
                            updatesInterceptParams.height = 1;
                            updatesInterceptParams.flags = hiddenFlags;
                            wm.updateViewLayout(updatesInterceptView, updatesInterceptParams);
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "hideUpdatesIntercept error", e);
                    destroyUpdatesInterceptImmediate();
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.postAtFrontOfQueue(r);
        }
    }

    private void removeInterceptViewsFromWindowManager(WindowManager wm) {
        List<View> toRemove = new ArrayList<>(activeInterceptViews);
        if (updatesInterceptView != null && !toRemove.contains(updatesInterceptView)) {
            toRemove.add(updatesInterceptView);
        }
        for (View v : toRemove) {
            if (v == null) continue;
            try {
                if (v.isAttachedToWindow()) {
                    wm.removeViewImmediate(v);
                } else {
                    wm.removeView(v);
                }
            } catch (IllegalArgumentException ignored) {
            } catch (Exception e) {
                Log.w(TAG, "Failed removing intercept view", e);
            }
        }
        activeInterceptViews.clear();
        updatesInterceptView = null;
        updatesInterceptParams = null;
        isUpdatesInterceptAttached = false;
        isUpdatesInterceptVisible = false;
    }

    private void destroyUpdatesInterceptImmediate() {
        if (updatesInterceptView == null && activeInterceptViews.isEmpty() && !isUpdatesInterceptAttached) {
            return;
        }
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm != null) {
            removeInterceptViewsFromWindowManager(wm);
        } else {
            activeInterceptViews.clear();
            updatesInterceptView = null;
            updatesInterceptParams = null;
            isUpdatesInterceptAttached = false;
            isUpdatesInterceptVisible = false;
        }
    }

    private void destroyUpdatesIntercept() {
        stopInterceptMonitor();
        cancelInterceptProbes();
        cachedUpdatesBounds = null;
        isUpdatesInterceptVisible = false;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                destroyUpdatesInterceptImmediate();
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.postAtFrontOfQueue(r);
        }
    }

    // =========================================================================
    // ZERO-FLASH BLACK CURTAIN (0ms Screen Shield, 10s Hold Emergency Hatch)
    // =========================================================================

    private final List<View> activeCurtainViews = new ArrayList<>();
    private volatile View flashCurtainView = null;
    private volatile boolean isFlashCurtainAttached = false;

    private final Runnable holdDismissRunnable = new Runnable() {
        @Override
        public void run() {
            flashCurtainCooldownUntil = SystemClock.uptimeMillis() + 500L;
            stopGuardLoop();
            dismissZeroFlashCurtain();
            scheduleInterceptProbe();
            Toast.makeText(WhatsAppShieldAccessibilityService.this, "পর্দা সরানো হয়েছে", Toast.LENGTH_SHORT).show();
        }
    };

    private void showHoldHintToast() {
        long now = System.currentTimeMillis();
        if (now - lastHoldHintToastTime > 3000L) {
            lastHoldHintToastTime = now;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(
                        WhatsAppShieldAccessibilityService.this,
                        "আপডেট ও চ্যানেল ব্লক করা আছে (১০ সেকেন্ড চেপে ধরলে পর্দা সরবে)",
                        Toast.LENGTH_SHORT
                    ).show();
                }
            });
        }
    }

    private void removeAllCurtainsFromWindowManager(WindowManager wm) {
        List<View> toRemove = new ArrayList<>(activeCurtainViews);
        if (flashCurtainView != null && !toRemove.contains(flashCurtainView)) {
            toRemove.add(flashCurtainView);
        }
        for (View v : toRemove) {
            if (v == null) continue;
            try {
                if (v.isAttachedToWindow()) {
                    wm.removeViewImmediate(v);
                } else {
                    wm.removeView(v);
                }
            } catch (IllegalArgumentException ignored) {
            } catch (Exception e) {
                Log.w(TAG, "Failed removing flash curtain view", e);
            }
        }
        activeCurtainViews.clear();
        flashCurtainView = null;
        isFlashCurtainAttached = false;
        isOverlayVisible = false;
        Log.d(TAG, "dismissZeroFlashCurtain removed");
    }

    private void showZeroFlashCurtain() {
        long now = SystemClock.uptimeMillis();
        if (isFlashCurtainAttached || flashCurtainView != null) return;
        if (now < flashCurtainCooldownUntil) return;

        Runnable r = new Runnable() {
            @Override
            public void run() {
                try {
                    if (isFlashCurtainAttached || flashCurtainView != null) return;
                    WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                    if (wm == null) return;

                    if (!activeCurtainViews.isEmpty() || flashCurtainView != null) {
                        removeAllCurtainsFromWindowManager(wm);
                    }

                    View curtain = new View(WhatsAppShieldAccessibilityService.this);
                    curtain.setBackgroundColor(Color.BLACK);
                    curtain.setVisibility(View.VISIBLE);
                    curtain.setClickable(true);
                    curtain.setFocusable(false);

                    curtain.setOnTouchListener(new View.OnTouchListener() {
                        @Override
                        public boolean onTouch(View v, MotionEvent event) {
                            int action = event.getActionMasked();
                            if (action == MotionEvent.ACTION_DOWN) {
                                holdDownTime = SystemClock.uptimeMillis();
                                mainHandler.removeCallbacks(holdDismissRunnable);
                                mainHandler.postDelayed(holdDismissRunnable, HOLD_DISMISS_MS);
                            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                                mainHandler.removeCallbacks(holdDismissRunnable);
                                if (isFlashCurtainAttached &&
                                    (SystemClock.uptimeMillis() - holdDownTime) < HOLD_DISMISS_MS) {
                                    showHoldHintToast();
                                }
                            }
                            return true;
                        }
                    });

                    WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN |
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    );
                    wm.addView(curtain, params);
                    flashCurtainView = curtain;
                    activeCurtainViews.add(curtain);
                    isFlashCurtainAttached = true;
                    isOverlayVisible = true;
                    Log.d(TAG, "showZeroFlashCurtain attached");
                } catch (Exception e) {
                    Log.w(TAG, "showZeroFlashCurtain error", e);
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.postAtFrontOfQueue(r);
        }
    }

    private void dismissZeroFlashCurtain() {
        mainHandler.removeCallbacks(holdDismissRunnable);
        Runnable r = new Runnable() {
            @Override
            public void run() {
                if (flashCurtainView == null && activeCurtainViews.isEmpty() && !isFlashCurtainAttached) {
                    return;
                }
                WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                if (wm != null) {
                    removeAllCurtainsFromWindowManager(wm);
                } else {
                    activeCurtainViews.clear();
                    flashCurtainView = null;
                    isFlashCurtainAttached = false;
                    isOverlayVisible = false;
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            mainHandler.postAtFrontOfQueue(r);
        }
    }

    // =========================================================================
    // UPDATES BUTTON BOUNDS FINDER (FOR OVERLAY PLACEMENT)
    // =========================================================================

    private Rect findUpdatesButtonBounds(List<AccessibilityNodeInfo> roots) {
        if (roots == null || roots.isEmpty()) return null;

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;

        // Only inspect the main active WhatsApp window (first root = active window)
        AccessibilityNodeInfo root = roots.get(0);
        if (root == null) return null;

        // Never attach Updates button overlay when inside a Chat conversation
        if (isChatConversationOpen(root)) {
            return null;
        }

        String idPrefix = getPkgIdPrefix(root);

        // 0. Fast-path: WhatsApp 2.26+ Material bottom_nav (1 IPC call!)
        Rect fastNavBounds = findUpdatesTabInBottomNav(root, idPrefix, sw, sh);
        if (fastNavBounds != null) {
            return fastNavBounds;
        }

        // Legacy fallback: verify Home nav bar exists
        if (!hasHomeNavigationBarSignal(root)) {
            return null;
        }

        // 1. Direct View ID lookup
        String[] updatesTabIds = {
            idPrefix + "updates_tab",
            idPrefix + "navigation_updates",
            idPrefix + "tab_updates",
            idPrefix + "updates",
            idPrefix + "status_tab"
        };
        for (String id : updatesTabIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
                if (nodes != null && !nodes.isEmpty()) {
                    Rect match = extractValidTabBounds(nodes, sw, sh);
                    recycleNodeList(nodes);
                    if (match != null) return match;
                }
            } catch (Exception ignored) {}
        }

        // 2. Semantic text / contentDescription lookup (strictly verified inside nav bar!)
        String[] updatesLabels = {"Updates", "আপডেট", "Status", "স্ট্যাটাস"};
        for (String label : updatesLabels) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(label);
                if (nodes != null && !nodes.isEmpty()) {
                    Rect match = null;
                    for (AccessibilityNodeInfo n : nodes) {
                        if (n != null && n.isVisibleToUser() && isNodeInNavBar(n, sw, sh)) {
                            CharSequence t = n.getText();
                            CharSequence d = n.getContentDescription();
                            if (isExactOrBadgeTabLabel(t, label) || isExactOrBadgeTabLabel(d, label)) {
                                Rect r = getClickableTabBounds(n, sw, sh);
                                if (isValidTabRect(r, sw, sh)) {
                                    match = r;
                                    break;
                                }
                            }
                        }
                    }
                    recycleNodeList(nodes);
                    if (match != null) return match;
                }
            } catch (Exception ignored) {}
        }

        // 3. Structural lookup via Chats tab sibling (bottom navigation bar index 1)
        Rect siblingBounds = findUpdatesTabViaChatsSibling(root, idPrefix, sw, sh);
        if (siblingBounds != null) return siblingBounds;

        return null;
    }

    private Rect findUpdatesTabInBottomNav(AccessibilityNodeInfo root, String idPrefix, int sw, int sh) {
        try {
            List<AccessibilityNodeInfo> navs = root.findAccessibilityNodeInfosByViewId(idPrefix + "bottom_nav");
            if (navs == null || navs.isEmpty()) return null;
            Rect match = null;
            for (AccessibilityNodeInfo nav : navs) {
                if (nav != null && nav.isVisibleToUser()) {
                    match = findUpdatesChildBoundsRecursive(nav, 0, sw, sh);
                    if (match != null) break;
                }
            }
            recycleNodeList(navs);
            return match;
        } catch (Exception ignored) {}
        return null;
    }

    private Rect findUpdatesChildBoundsRecursive(AccessibilityNodeInfo node, int depth, int sw, int sh) {
        if (node == null || depth > 3) return null;
        int count = node.getChildCount();
        if (count >= 3 && count <= 5) {
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    boolean matches = isDirectUpdatesSignal(child) || hasUpdatesChildSignal(child, 0);
                    if (!matches && i == 1 && !isChatsNode(child) && !isCallsOrCommunitiesNode(child)) {
                        matches = true;
                    }
                    if (matches && child.isVisibleToUser()) {
                        Rect r = getClickableTabBounds(child, sw, sh);
                        if (isValidTabRect(r, sw, sh)) {
                            child.recycle();
                            return r;
                        }
                    }
                    child.recycle();
                }
            }
        }
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                Rect r = findUpdatesChildBoundsRecursive(child, depth + 1, sw, sh);
                child.recycle();
                if (r != null) return r;
            }
        }
        return null;
    }

    private Rect extractValidTabBounds(List<AccessibilityNodeInfo> nodes, int sw, int sh) {
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && n.isVisibleToUser()) {
                Rect r = getClickableTabBounds(n, sw, sh);
                if (isValidTabRect(r, sw, sh)) {
                    return r;
                }
            }
        }
        return null;
    }

    private Rect findUpdatesTabViaChatsSibling(AccessibilityNodeInfo root, String idPrefix, int sw, int sh) {
        List<AccessibilityNodeInfo> chatNodes = new ArrayList<>();
        String[] chatIds = {idPrefix + "chats_tab", idPrefix + "navigation_chats", idPrefix + "tab_chats"};
        for (String cid : chatIds) {
            try {
                List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByViewId(cid);
                if (found != null) chatNodes.addAll(found);
            } catch (Exception ignored) {}
        }
        if (chatNodes.isEmpty()) {
            String[] chatLabels = {"Chats", "চ্যাট"};
            for (String cl : chatLabels) {
                try {
                    List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(cl);
                    if (found != null) chatNodes.addAll(found);
                } catch (Exception ignored) {}
            }
        }

        Rect result = null;
        for (AccessibilityNodeInfo cn : chatNodes) {
            if (cn == null || !cn.isVisibleToUser() || isNewChatOrFab(cn)) continue;
            if (!isNodeInNavBar(cn, sw, sh)) continue;

            // Walk up to the parent container holding 3-5 tabs
            AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(cn);
            for (int depth = 0; depth < 3 && curr != null; depth++) {
                AccessibilityNodeInfo parent = curr.getParent();
                if (parent != null) {
                    int count = parent.getChildCount();
                    if (count >= 3 && count <= 5) {
                        for (int i = 0; i < count; i++) {
                            AccessibilityNodeInfo sib = parent.getChild(i);
                            if (sib != null) {
                                boolean matchesUpdates = isDirectUpdatesSignal(sib) || hasUpdatesChildSignal(sib, 0);
                                if (!matchesUpdates && i == 1 && !isChatsNode(sib) && !isCallsOrCommunitiesNode(sib)) {
                                    matchesUpdates = true;
                                }
                                if (matchesUpdates && sib.isVisibleToUser()) {
                                    Rect r = getClickableTabBounds(sib, sw, sh);
                                    if (isValidTabRect(r, sw, sh)) {
                                        result = r;
                                    }
                                }
                                sib.recycle();
                                if (result != null) break;
                            }
                        }
                    }
                    curr.recycle();
                    curr = parent;
                    if (result != null) break;
                } else {
                    break;
                }
            }
            if (curr != null) curr.recycle();
            if (result != null) break;
        }
        recycleNodeList(chatNodes);
        return result;
    }

    private boolean isExactOrBadgeTabLabel(CharSequence cs, String target) {
        if (cs == null) return false;
        String s = cs.toString().trim().toLowerCase();
        String t = target.toLowerCase();
        return s.equals(t) || s.startsWith(t + ",") || s.startsWith(t + " ") || s.contains(t + " tab");
    }

    private boolean isNodeInNavBar(AccessibilityNodeInfo node, int sw, int sh) {
        if (node == null) return false;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        // Bottom nav bar (bottom 22% of screen) or Top tab strip (top 22% of screen)
        boolean inBarZone = (r.top >= (int) (sh * 0.78f)) || (r.bottom <= (int) (sh * 0.24f) && r.top >= (int) (sh * 0.05f));
        if (!inBarZone) return false;

        // Check that it's inside a horizontal multi-tab container (3-5 children) or has tab view id
        String id = node.getViewIdResourceName();
        if (id != null) {
            String low = id.toLowerCase();
            if (low.contains("tab") || low.contains("navigation")) return true;
        }
        AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
        boolean foundBar = false;
        for (int depth = 0; depth < 4 && curr != null; depth++) {
            AccessibilityNodeInfo parent = curr.getParent();
            if (parent != null) {
                int c = parent.getChildCount();
                if (c >= 3 && c <= 5) {
                    Rect pb = new Rect();
                    parent.getBoundsInScreen(pb);
                    if (pb.width() >= (int) (sw * 0.75f) && pb.height() <= dpToPx(120)) {
                        foundBar = true;
                        parent.recycle();
                        break;
                    }
                }
                curr.recycle();
                curr = parent;
            } else {
                break;
            }
        }
        if (curr != null) curr.recycle();
        return foundBar;
    }

    private Rect getClickableTabBounds(AccessibilityNodeInfo node, int sw, int sh) {
        Rect out = new Rect();
        if (node == null) return out;
        node.getBoundsInScreen(out);

        AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
        int depth = 0;
        while (curr != null && depth < 4) {
            Rect r = new Rect();
            curr.getBoundsInScreen(r);
            // Stop before expanding to the full navigation bar
            if (r.width() > (int) (sw * 0.45f) || r.height() > dpToPx(115)) {
                curr.recycle();
                break;
            }
            if (curr.isClickable() && isValidTabRect(r, sw, sh)) {
                out.set(r);
            }
            AccessibilityNodeInfo parent = curr.getParent();
            curr.recycle();
            curr = parent;
            depth++;
        }
        if (curr != null) curr.recycle();

        out.left = Math.max(0, out.left);
        out.top = Math.max(0, out.top);
        out.right = Math.min(sw, out.right);
        out.bottom = Math.min(sh, out.bottom);
        return out;
    }

    private boolean isValidTabRect(Rect r, int sw, int sh) {
        if (r == null || r.isEmpty()) return false;
        int w = r.width();
        int h = r.height();
        return isRectOnScreen(r, sw, sh, dpToPx(28), dpToPx(24)) &&
               w <= (int) (sw * 0.45f) &&
               h <= dpToPx(115);
    }

    // =========================================================================
    // THREAT DETECTION: UPDATES TAB, ALL CHANNELS, AND STATUS
    // =========================================================================

    private static final int NAV_NONE = 0;
    private static final int NAV_SAFE_HOME = 1;
    private static final int NAV_UPDATES = 2;

    private int detectThreatType(List<AccessibilityNodeInfo> roots, boolean allowDeepWalk) {
        if (roots == null || roots.isEmpty()) {
            if (isBlockedActivity(currentActivity)) {
                if (currentActivity.toLowerCase().contains("status")) return THREAT_STATUS;
                return THREAT_CHANNEL;
            }
            return THREAT_NONE;
        }

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;

        // First inspect live window hierarchy (authoritative over possibly stale currentActivity)
        int firstNavState = NAV_NONE;
        boolean firstHasComposer = false;
        boolean firstIsForwardPickerUi = false;
        for (int rIdx = 0; rIdx < roots.size(); rIdx++) {
            AccessibilityNodeInfo root = roots.get(rIdx);
            if (root == null) continue;

            // 1 IPC: check bottom_nav state once for this root
            int navState = getBottomNavState(root, sw, sh);
            boolean hasComposer = isChatConversationOpen(root);

            // 1. Updates tab selected on bottom_nav OR updates_list sliding onto screen -> immediate curtain + Chats switch
            if (navState == NAV_UPDATES || isUpdatesListVisibleOnScreen(root, sw, sh)) {
                return THREAT_UPDATES_TAB;
            }

            // 2. Status playback / viewer (highest priority, checked unconditionally)
            if (hasStatusPlaybackSignal(root)) {
                return THREAT_STATUS;
            }

            int pickerState = 0;
            if (navState == NAV_NONE && !hasComposer) {
                pickerState = detectForwardPickerState(root, sw, sh);
            }
            boolean isForwardPicker = (pickerState != 0);
            if (rIdx == 0) {
                firstNavState = navState;
                firstHasComposer = hasComposer;
                firstIsForwardPickerUi = (pickerState == 2);
            }

            // 3. Status list / My Statuses / Status Privacy
            if (isStatusScreenDetected(root, allowDeepWalk, navState, hasComposer, isForwardPicker)) {
                return THREAT_STATUS;
            }

            // 4. Channels / Newsletters / Channel Directory / Channel Info (runs fast 3-IPC toolbar check even during transitions!)
            if (isChannelScreenDetected(root, allowDeepWalk, navState, hasComposer, isForwardPicker, sw, sh)) {
                return THREAT_CHANNEL;
            }

            // 5. Fallback: Updates tab active via headers
            if (navState == NAV_NONE && !hasComposer && !isForwardPicker && isUpdatesTabScreenActive(root)) {
                return THREAT_UPDATES_TAB;
            }
        }

        // If live roots show we are safely on Chats/Calls/Communities, a normal chat, or Forward/ContactPicker,
        // clear any stale blocked activity name so we don't loop BACK.
        if (firstNavState == NAV_SAFE_HOME || firstHasComposer || firstIsForwardPickerUi) {
            currentActivity = "";
            if (firstNavState == NAV_SAFE_HOME || firstHasComposer) {
                isLastKnownSafeChat = true; // Enable relaxed throttling
            }
            return THREAT_NONE;
        }

        if (isBlockedActivity(currentActivity)) {
            if (currentActivity.toLowerCase().contains("status")) return THREAT_STATUS;
            return THREAT_CHANNEL;
        }
        return THREAT_NONE;
    }

    private int getBottomNavState(AccessibilityNodeInfo root, int sw, int sh) {
        if (root == null) return NAV_NONE;
        String prefix = getPkgIdPrefix(root);
        try {
            List<AccessibilityNodeInfo> navs = root.findAccessibilityNodeInfosByViewId(prefix + "bottom_nav");
            if (navs == null || navs.isEmpty()) return NAV_NONE;
            int state = NAV_NONE;
            Rect nb = new Rect();
            for (AccessibilityNodeInfo nav : navs) {
                if (nav != null && nav.isVisibleToUser()) {
                    nav.getBoundsInScreen(nb);
                    if (isRectOnScreen(nb, sw, sh, (int) (sw * 0.5f), dpToPx(24))) {
                        state = inspectNavContainerSelection(nav, 0);
                        if (state != NAV_NONE) break;
                    }
                }
            }
            recycleNodeList(navs);
            return state;
        } catch (Exception ignored) {}
        return NAV_NONE;
    }

    private int inspectNavContainerSelection(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 3) return NAV_NONE;
        int count = node.getChildCount();
        if (count >= 3 && count <= 5) {
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    boolean sel = child.isSelected();
                    if (sel) {
                        boolean isUpd = isDirectUpdatesSignal(child) || hasUpdatesChildSignal(child, 0);
                        if (!isUpd && i == 1 && !isChatsNode(child) && !isCallsOrCommunitiesNode(child)) {
                            isUpd = true;
                        }
                        child.recycle();
                        return isUpd ? NAV_UPDATES : NAV_SAFE_HOME;
                    }
                    child.recycle();
                }
            }
        }
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                int s = inspectNavContainerSelection(child, depth + 1);
                child.recycle();
                if (s != NAV_NONE) return s;
            }
        }
        return NAV_NONE;
    }

    private boolean isUpdatesListVisibleOnScreen(AccessibilityNodeInfo root, int sw, int sh) {
        String prefix = getPkgIdPrefix(root);
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + "updates_list");
            if (nodes != null && !nodes.isEmpty()) {
                Rect b = new Rect();
                int minVisW = dpToPx(6);
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser()) {
                        n.getBoundsInScreen(b);
                        // Trigger as soon as Updates RecyclerView enters [0, sw] even by a few pixels during a swipe!
                        int visLeft = Math.max(0, b.left);
                        int visRight = Math.min(sw, b.right);
                        if ((visRight - visLeft) >= minVisW && (b.bottom - b.top) >= (int) (sh * 0.25f)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean isBlockedActivity(String act) {
        if (act == null || act.isEmpty()) return false;
        String lower = act.toLowerCase();
        // Exclude generic Android/WhatsApp widgets or safe activities
        if (lower.contains("homeactivity") || lower.contains("conversation") ||
            lower.contains("settings") || lower.contains("mediapicker") ||
            lower.contains("contactpicker") || lower.contains("forwardpicker")) {
            return false;
        }
        for (String kw : BLOCKED_ACTIVITY_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private boolean hasStatusPlaybackSignal(AccessibilityNodeInfo root) {
        if (root == null) return false;
        String prefix = getPkgIdPrefix(root);
        // Status Viewer / Playback IDs (can launch over anything)
        String[] playbackIds = {
            "status_playback", "status_progress_bars", "status_header", "status_reply"
        };
        for (String suffix : playbackIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + suffix);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private int detectForwardPickerState(AccessibilityNodeInfo root, int sw, int sh) {
        if (isForwardOrContactPickerUi(root, sw, sh)) {
            return 2; // Confirmed by live UI hierarchy
        }
        String actLower = currentActivity != null ? currentActivity.toLowerCase() : "";
        if (actLower.contains("contactpicker") || actLower.contains("forwardpicker")) {
            return 1; // Confirmed by ContactPicker activity (e.g. during search with filtered results)
        }
        return 0;
    }

    private boolean isForwardOrContactPickerUi(AccessibilityNodeInfo root, int sw, int sh) {
        if (root == null) return false;
        int maxToolbarBottom = (int) (sh * 0.18f);
        String[] toolbarPrefixes = {
            "forward to", "send to", "share with",
            "ফরওয়ার্ড", "যাকে ফরওয়ার্ড", "যাকে পাঠাবেন"
        };
        for (String prefixTerm : toolbarPrefixes) {
            if (hasVisibleToolbarPrefixText(root, prefixTerm, sw, sh, maxToolbarBottom)) {
                return true;
            }
        }
        String[] sectionHeaders = {
            "Frequently contacted", "Recent chats", "Contacts on WhatsApp",
            "সাম্প্রতিক চ্যাট", "বারবার যোগাযোগ করা হয়েছে", "প্রায়ই যোগাযোগ করা হয়"
        };
        for (String header : sectionHeaders) {
            if (hasVisibleExactText(root, header)) {
                return true;
            }
        }
        return false;
    }

    private boolean isStatusScreenDetected(AccessibilityNodeInfo root, boolean allowDeepWalk,
                                           int navState, boolean hasComposer, boolean isForwardPicker) {
        if (root == null) return false;
        String prefix = getPkgIdPrefix(root);

        // If inside a normal Home tab (Chats / Calls / Communities), a Chat conversation,
        // or the Forward / Send-to contact picker (which displays a "My status" row at top),
        // ignore background ViewPager status list nodes and "My status" picker rows.
        if (hasComposer || navState == NAV_SAFE_HOME || isForwardPicker) {
            return false;
        }
        if (navState == NAV_NONE && (isChatsTabActive(root) || isCallsTabActive(root) || isCommunitiesTabActive(root))) {
            return false;
        }

        for (String suffix : STATUS_VIEW_ID_SUFFIXES) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + suffix);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) return true;
                }
            } catch (Exception ignored) {}
        }

        if (allowDeepWalk) {
            for (String phrase : STATUS_SCREEN_PHRASES) {
                if (hasVisibleTextIgnoreCase(root, phrase)) {
                    return true;
                }
            }
            return inspectTreeForStatusOrChannel(root, 0, 18, new int[]{0}, 160, true);
        }
        return false;
    }

    private boolean isChannelScreenDetected(AccessibilityNodeInfo root, boolean allowDeepWalk,
                                            int navState, boolean hasComposer, boolean isForwardPicker,
                                            int sw, int sh) {
        if (root == null) return false;
        String prefix = getPkgIdPrefix(root);

        // 1. Ultra-fast Channel detection inside Conversation/Channel screen (3 IPCs total!)
        //    Works EVEN during fragment transitions when Home tabs may still report selected.
        if (hasFollowerInContactStatus(root, prefix, sw, sh)) {
            Log.d(TAG, "Channel detected via conversation_contact_status follower text");
            return true;
        }

        String[] highSignalChannelIds = {
            "newsletter_quick_forwarding_pill_container_key",
            "newsletter_follow_button",
            "newsletter_header",
            "channel_header",
            "follow_button"
        };
        for (String suffix : highSignalChannelIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + suffix);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) {
                        Log.d(TAG, "Channel detected via ViewId: " + suffix);
                        return true;
                    }
                }
            } catch (Exception ignored) {}
        }

        // 1b. Top 16% ActionBar/Toolbar check (2 IPCs for follower + 2 IPCs for follow button)
        if (hasIndexedFollowerMatch(root, sw, sh, true, 0.16f) ||
            hasFollowButtonInToolbar(root, sw, sh, 0.16f)) {
            Log.d(TAG, "Channel detected via toolbar follower/follow check (16%)");
            return true;
        }

        // Fast bail-out if safely on Chats / Calls / Communities Home tab or Forward contact picker
        if (navState == NAV_SAFE_HOME || isForwardPicker) {
            return false;
        }
        if (navState == NAV_NONE && (isChatsTabActive(root) || isCallsTabActive(root) || isCommunitiesTabActive(root))) {
            return false;
        }

        // 2. Indexed lookup for Follower count ("12K followers", etc.) in top 25% (or full screen if no composer)
        if (hasIndexedFollowerMatch(root, sw, sh, hasComposer, 0.25f)) {
            Log.d(TAG, "Channel detected via follower match (25%)");
            return true;
        }

        // Fast bail-out if normal chat composer ("entry") is present — we already checked contact_status,
        // 16%/25% toolbar followers, follow buttons, and newsletter_quick_forwarding_*
        if (hasComposer) {
            return false;
        }

        // 3. Non-Home, Non-Composer screens (Channel Directory, Channel Info, unfollowed Channel):
        if (hasFollowButtonInToolbar(root, sw, sh, 0.25f)) {
            Log.d(TAG, "Channel detected via follow button in toolbar (25%)");
            return true;
        }

        String[] secondaryChannelIds = {
            "channels_list", "newsletters_list", "newsletter_directory_list",
            "directory_toolbar", "channel_info", "newsletter_info"
        };
        for (String suffix : secondaryChannelIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + suffix);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) {
                        Log.d(TAG, "Channel detected via secondary ViewId: " + suffix);
                        return true;
                    }
                }
            } catch (Exception ignored) {}
        }

        // 4. Fallback deep walk + phrases (only on deep scan)
        if (allowDeepWalk) {
            int[] visited = {0};
            if (scanToolbarForChannelSignal(root, 0, visited, sw, sh, (int) (sh * 0.25f))) {
                Log.d(TAG, "Channel detected via toolbar signal scan");
                return true;
            }
            for (String phrase : CHANNEL_SCREEN_PHRASES) {
                if (hasVisibleTextIgnoreCase(root, phrase)) {
                    Log.d(TAG, "Channel detected via phrase: " + phrase);
                    return true;
                }
            }
            if (inspectTreeForChannelSubstring(root, 0, 18, new int[]{0}, 180)) {
                Log.d(TAG, "Channel detected via deep tree walk (newsletter_ substring)");
                return true;
            }
        }

        return false;
    }

    /**
     * Check conversation_contact_status for follower pattern text.
     * Channel screens inside Conversation activity show "12K followers" in this view.
     */
    private boolean hasFollowerInContactStatus(AccessibilityNodeInfo root, String prefix, int sw, int sh) {
        try {
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(prefix + "conversation_contact_status");
            if (nodes != null && !nodes.isEmpty()) {
                Rect b = new Rect();
                for (AccessibilityNodeInfo n : nodes) {
                    if (n != null && n.isVisibleToUser()) {
                        n.getBoundsInScreen(b);
                        if (isRectOnScreen(b, sw, sh, 4, 4)) {
                            CharSequence txt = n.getText();
                            if (txt != null && FOLLOWER_PATTERN.matcher(txt.toString()).find()) {
                                recycleNodeList(nodes);
                                return true;
                            }
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Deep tree walk that checks view IDs using substring matching (contains).
     * Catches newsletter_quick_forwarding_pill_container_key etc.
     */
    private boolean inspectTreeForChannelSubstring(AccessibilityNodeInfo node, int depth, int maxDepth,
                                                   int[] visited, int maxNodes) {
        if (node == null || depth > maxDepth || visited[0] >= maxNodes) return false;
        visited[0]++;

        if (node.isVisibleToUser()) {
            String vid = node.getViewIdResourceName();
            if (vid != null) {
                String low = vid.toLowerCase();
                for (String sub : CHANNEL_VIEW_ID_SUBSTRINGS) {
                    if (low.contains(sub)) return true;
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count && visited[0] < maxNodes; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = inspectTreeForChannelSubstring(child, depth + 1, maxDepth, visited, maxNodes);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean hasIndexedFollowerMatch(AccessibilityNodeInfo root, int sw, int sh,
                                            boolean toolbarOnly, float toolbarRatio) {
        // Android's findAccessibilityNodeInfosByText is case-insensitive substring match:
        // "follower" matches "12K followers" & "1 follower"; "ফলো" matches all Bangla follower forms.
        String[] followerTerms = {"follower", "ফলো"};
        int maxToolbarBottom = (int) (sh * toolbarRatio);
        for (String term : followerTerms) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(term);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo n : nodes) {
                        if (n != null && n.isVisibleToUser()) {
                            Rect b = new Rect();
                            n.getBoundsInScreen(b);
                            if (isRectOnScreen(b, sw, sh, 4, 4) &&
                                (!toolbarOnly || b.bottom <= maxToolbarBottom)) {
                                CharSequence txt = n.getText();
                                CharSequence desc = n.getContentDescription();
                                if ((txt != null && FOLLOWER_PATTERN.matcher(txt.toString()).find()) ||
                                    (desc != null && FOLLOWER_PATTERN.matcher(desc.toString()).find())) {
                                    recycleNodeList(nodes);
                                    return true;
                                }
                            }
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private boolean hasFollowButtonInToolbar(AccessibilityNodeInfo root, int sw, int sh, float toolbarRatio) {
        int maxToolbarBottom = (int) (sh * toolbarRatio);
        // "follow" matches Follow / Following / Unfollow; "ফলো" matches all Bangla Follow labels
        String[] followTerms = {"follow", "ফলো"};
        for (String term : followTerms) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(term);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo n : nodes) {
                        if (n != null && n.isVisibleToUser()) {
                            Rect b = new Rect();
                            n.getBoundsInScreen(b);
                            if (isRectOnScreen(b, sw, sh, 4, 4) && b.bottom <= maxToolbarBottom) {
                                CharSequence t = n.getText();
                                CharSequence d = n.getContentDescription();
                                String ts = t != null ? t.toString().trim().toLowerCase() : "";
                                String ds = d != null ? d.toString().trim().toLowerCase() : "";
                                if (ts.equals("follow") || ts.equals("following") || ts.equals("unfollow") ||
                                    ts.equals("ফলো") || ts.equals("ফলো করুন") || ts.equals("ফলো করছেন") || ts.equals("আনফলো") ||
                                    ds.equals("follow") || ds.equals("following") || ds.equals("unfollow")) {
                                    recycleNodeList(nodes);
                                    return true;
                                }
                            }
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private boolean hasChannelHeaderInToolbar(AccessibilityNodeInfo root, int sw, int sh) {
        if (hasFollowButtonInToolbar(root, sw, sh, 0.25f)) {
            return true;
        }
        int maxToolbarBottom = (int) (sh * 0.25f);
        int[] visited = {0};
        return scanToolbarForChannelSignal(root, 0, visited, sw, sh, maxToolbarBottom);
    }

    private boolean scanToolbarForChannelSignal(AccessibilityNodeInfo node, int depth, int[] visited,
                                                 int sw, int sh, int maxBottom) {
        if (node == null || depth > 22 || visited[0] >= 180) return false;
        visited[0]++;

        if (node.isVisibleToUser()) {
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            if (isRectOnScreen(b, sw, sh, 4, 4) && b.top < maxBottom) {
                CharSequence txt = node.getText();
                if (txt != null && isStrictChannelHeaderText(txt)) return true;
                CharSequence desc = node.getContentDescription();
                if (desc != null && isStrictChannelHeaderText(desc)) return true;
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count && visited[0] < 180; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = scanToolbarForChannelSignal(child, depth + 1, visited, sw, sh, maxBottom);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean inspectTreeForStatusOrChannel(AccessibilityNodeInfo node, int depth, int maxDepth,
                                                  int[] visited, int maxNodes, boolean checkStatus) {
        if (node == null || depth > maxDepth || visited[0] >= maxNodes) return false;
        visited[0]++;

        if (node.isVisibleToUser()) {
            String vid = node.getViewIdResourceName();
            if (vid != null) {
                String low = vid.toLowerCase();
                if (checkStatus) {
                    if (low.contains("status_playback") || low.contains("status_progress") ||
                        low.contains("statuses_list") || low.contains("my_status")) {
                        return true;
                    }
                } else {
                    if (low.contains("newsletter") || low.contains("channel_header") ||
                        low.contains("channel_name") || low.contains("channel_info") ||
                        low.contains("follow_button") || low.contains("unfollow_button") ||
                        low.contains("directory_toolbar")) {
                        return true;
                    }
                }
            }
            if (!checkStatus) {
                CharSequence txt = node.getText();
                if (txt != null && isStrictChannelHeaderText(txt)) return true;
                CharSequence desc = node.getContentDescription();
                if (desc != null && isStrictChannelHeaderText(desc)) return true;
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count && visited[0] < maxNodes; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = inspectTreeForStatusOrChannel(child, depth + 1, maxDepth, visited, maxNodes, checkStatus);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean isStrictChannelHeaderText(CharSequence cs) {
        if (cs == null) return false;
        String str = cs.toString().trim();
        if (str.isEmpty()) return false;
        if (FOLLOWER_PATTERN.matcher(str).find()) return true;
        String lower = str.toLowerCase();
        for (String phrase : CHANNEL_SCREEN_PHRASES) {
            if (lower.contains(phrase)) return true;
        }
        return false;
    }

    private boolean isUpdatesTabScreenActive(AccessibilityNodeInfo root) {
        if (root == null) return false;
        if (isChatsTabActive(root) || isCallsTabActive(root) || isCommunitiesTabActive(root)) {
            return false;
        }
        if (isChatConversationOpen(root)) {
            return false;
        }

        String prefix = getPkgIdPrefix(root);
        String[] updatesTabIds = {
            prefix + "updates_tab",
            prefix + "navigation_updates",
            prefix + "tab_updates",
            prefix + "status_tab"
        };
        for (String tabId : updatesTabIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(tabId);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (isTabSelected(node)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }

        String[] updatesTexts = {"Updates", "আপডেট"};
        for (String text : updatesTexts) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (isTabSelected(node)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }

        boolean hasStatusHeader = hasVisibleExactText(root, "Status") || hasVisibleExactText(root, "স্ট্যাটাস");
        boolean hasChannelsHeader = hasVisibleExactText(root, "Channels") || hasVisibleExactText(root, "চ্যানেল");
        boolean hasFindChannels = hasVisibleExactText(root, "Find channels") || hasVisibleExactText(root, "চ্যানেল খুঁজুন");
        return (hasStatusHeader && hasChannelsHeader) || (hasChannelsHeader && hasFindChannels);
    }

    // =========================================================================
    // CLICK-TIME ENTRY POINT DETECTION (CHANNELS, STATUS, UPDATES)
    // =========================================================================

    private boolean isClickInsideUpdatesList(AccessibilityNodeInfo node) {
        if (node == null) return false;
        AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
        for (int depth = 0; depth < 12 && curr != null; depth++) {
            String vid = curr.getViewIdResourceName();
            if (vid != null) {
                String low = vid.toLowerCase();
                if (low.contains("bottom_nav")) {
                    curr.recycle();
                    return false;
                }
                if (low.contains("updates_list") ||
                    low.contains("channels_list") ||
                    low.contains("newsletters_list") ||
                    low.contains("newsletter_directory") ||
                    low.contains("statuses_list") ||
                    low.contains("status_row_container") ||
                    low.contains("my_status_row_container")) {
                    curr.recycle();
                    return true;
                }
            }
            AccessibilityNodeInfo parent = curr.getParent();
            curr.recycle();
            curr = parent;
        }
        if (curr != null) curr.recycle();
        return false;
    }

    private boolean isChannelOrStatusClick(AccessibilityNodeInfo node, AccessibilityEvent event) {
        if (node == null) return false;

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;

        AccessibilityNodeInfo curr = AccessibilityNodeInfo.obtain(node);
        for (int depth = 0; depth < 3 && curr != null; depth++) {
            CharSequence cls = curr.getClassName();
            if (cls != null) {
                String c = cls.toString().toLowerCase();
                if (c.contains("recyclerview") || c.contains("listview") || c.contains("viewpager")) {
                    curr.recycle();
                    break;
                }
            }
            Rect b = new Rect();
            curr.getBoundsInScreen(b);
            boolean isWideRow = b.width() > (int) (sw * 0.72f);
            boolean isNotFullScreen = b.height() > 0 && b.height() <= (int) (sh * 0.85f);
            if (hasChannelOrStatusEntrySignal(curr, depth == 0 && !isWideRow)) {
                curr.recycle();
                return true;
            }
            if (depth <= 1 && isNotFullScreen && hasChannelDescendantSignal(curr, 0, 4, new int[]{0}, 28)) {
                curr.recycle();
                return true;
            }
            AccessibilityNodeInfo parent = curr.getParent();
            curr.recycle();
            curr = parent;
        }
        if (curr != null) curr.recycle();

        return fastPayloadMatchesChannelOrStatus(event);
    }

    private boolean hasChannelDescendantSignal(AccessibilityNodeInfo node, int depth, int maxDepth,
                                               int[] visited, int maxNodes) {
        if (node == null || depth > maxDepth || visited[0] >= maxNodes) return false;
        visited[0]++;

        String vid = node.getViewIdResourceName();
        if (vid != null) {
            String low = vid.toLowerCase();
            if (low.contains("newsletter") || low.contains("channel_row") ||
                low.contains("channel_view") || low.contains("channel_header") ||
                low.contains("follow_button") || low.contains("unfollow_button")) {
                return true;
            }
            // Skip normal chat list message preview text to avoid false positives on chat previews
            if (low.contains("single_msg_tv") || low.contains("msg_from_tv") || low.contains("conversations_row_date")) {
                return false;
            }
        }

        if (depth > 0) {
            if (matchesChannelOnlyText(node.getText(), node.isClickable()) ||
                matchesChannelOnlyText(node.getContentDescription(), node.isClickable())) {
                return true;
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count && visited[0] < maxNodes; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = hasChannelDescendantSignal(child, depth + 1, maxDepth, visited, maxNodes);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean matchesChannelOnlyText(CharSequence cs, boolean isClickableNode) {
        if (cs == null) return false;
        String str = cs.toString().trim();
        if (str.isEmpty()) return false;
        if (FOLLOWER_PATTERN.matcher(str).find()) return true;
        String lower = str.toLowerCase();
        if (lower.equals("view channel") || lower.equals("follow channel") ||
            lower.equals("explore channels") || lower.equals("find channels") ||
            lower.equals("channel info") || lower.contains("whatsapp.com/channel/") ||
            str.equals("চ্যানেল দেখুন") || str.equals("চ্যানেল ফলো করুন") ||
            str.equals("চ্যানেল খুঁজুন")) {
            return true;
        }
        if (isClickableNode) {
            return lower.equals("follow") || lower.equals("following") ||
                   str.equals("ফলো") || str.equals("ফলো করুন");
        }
        return false;
    }

    private boolean hasChannelOrStatusEntrySignal(AccessibilityNodeInfo node, boolean checkChildren) {
        if (node == null) return false;
        String vid = node.getViewIdResourceName();
        if (vid != null) {
            String low = vid.toLowerCase();
            if (low.contains("newsletter") || low.contains("channel_row") ||
                low.contains("channel_view") || low.contains("channel_header") ||
                low.contains("follow_button") || low.contains("status_ring") ||
                low.contains("status_row") || low.contains("my_status") ||
                low.contains("add_status")) {
                return true;
            }
        }
        if (matchesEntryText(node.getText()) || matchesEntryText(node.getContentDescription())) {
            return true;
        }
        if (checkChildren) {
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) {
                    boolean match = matchesEntryText(child.getText()) || matchesEntryText(child.getContentDescription());
                    child.recycle();
                    if (match) return true;
                }
            }
        }
        return false;
    }

    private boolean matchesEntryText(CharSequence cs) {
        if (cs == null) return false;
        String str = cs.toString().trim();
        if (str.isEmpty()) return false;
        String lower = str.toLowerCase();

        if (FOLLOWER_PATTERN.matcher(str).find()) return true;

        return lower.equals("view channel") || lower.equals("follow channel") ||
               lower.equals("explore channels") || lower.equals("find channels") ||
               lower.equals("channel info") || lower.equals("view status") ||
               lower.equals("my status") || lower.equals("status privacy") ||
               lower.contains("whatsapp.com/channel/") ||
               lower.contains("view status") || lower.contains("has unread status") ||
               str.equals("চ্যানেল দেখুন") || str.equals("চ্যানেল ফলো করুন") ||
               str.equals("চ্যানেল খুঁজুন") || str.equals("স্ট্যাটাস দেখুন") ||
               str.equals("আমার স্ট্যাটাস") || str.equals("স্ট্যাটাস প্রাইভেসি");
    }

    private boolean fastPayloadMatchesChannelOrStatus(AccessibilityEvent event) {
        if (event == null) return false;
        CharSequence cls = event.getClassName();
        if (cls != null && isBlockedActivity(cls.toString())) return true;

        List<CharSequence> texts = event.getText();
        if (texts != null) {
            for (CharSequence t : texts) {
                if (matchesEntryText(t)) return true;
            }
        }
        return matchesEntryText(event.getContentDescription());
    }

    // =========================================================================
    // HOME SCREEN & CHAT CONVERSATION HELPERS
    // =========================================================================

    private boolean isChatConversationOpen(AccessibilityNodeInfo root) {
        if (root == null) return false;
        String prefix = getPkgIdPrefix(root);
        // Check message composer ("entry" = 1 IPC call; voice_note_btn only if entry missing)
        String[] chatIds = {
            prefix + "entry",
            prefix + "voice_note_btn"
        };
        for (String id : chatIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private boolean isNonHomeScreenActive(List<AccessibilityNodeInfo> roots) {
        if (roots == null || roots.isEmpty()) return true;
        AccessibilityNodeInfo root = roots.get(0);
        if (root == null) return true;
        if (isChatConversationOpen(root)) return true;

        // If a search input, settings screen, or modal dialog/menu window is active without home nav bar
        return !hasHomeNavigationBarSignal(root);
    }

    private boolean hasHomeNavigationBarSignal(AccessibilityNodeInfo root) {
        if (root == null) return false;
        String prefix = getPkgIdPrefix(root);
        String[] navIds = {
            prefix + "chats_tab", prefix + "navigation_chats", prefix + "tab_chats",
            prefix + "calls_tab", prefix + "navigation_calls", prefix + "tab_calls",
            prefix + "communities_tab", prefix + "navigation_communities",
            prefix + "updates_tab", prefix + "navigation_updates", prefix + "tab_updates"
        };
        for (String id : navIds) {
            try {
                List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(id);
                if (nodes != null && !nodes.isEmpty()) {
                    boolean vis = hasVisibleNode(nodes);
                    recycleNodeList(nodes);
                    if (vis) return true;
                }
            } catch (Exception ignored) {}
        }

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;
        return hasVisibleNavLabel(root, "Chats", sw, sh) || hasVisibleNavLabel(root, "চ্যাট", sw, sh) ||
               hasVisibleNavLabel(root, "Calls", sw, sh) || hasVisibleNavLabel(root, "কল", sw, sh);
    }

    private boolean hasVisibleNavLabel(AccessibilityNodeInfo rootNode, String text, int sw, int sh) {
        if (rootNode == null || text == null) return false;
        try {
            List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(text);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo node : nodes) {
                    if (node != null && node.isVisibleToUser()) {
                        CharSequence cs = node.getText();
                        if (cs != null && cs.toString().trim().equalsIgnoreCase(text) && isNodeInNavBar(node, sw, sh)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean isChatsTabActive(AccessibilityNodeInfo rootNode) {
        return isSpecificTabActive(rootNode,
            new String[]{"chats_tab", "navigation_chats", "tab_chats"},
            new String[]{"Chats", "চ্যাট"});
    }

    private boolean isCommunitiesTabActive(AccessibilityNodeInfo rootNode) {
        return isSpecificTabActive(rootNode,
            new String[]{"communities_tab", "navigation_communities", "tab_communities"},
            new String[]{"Communities", "কমিউনিটি"});
    }

    private boolean isCallsTabActive(AccessibilityNodeInfo rootNode) {
        return isSpecificTabActive(rootNode,
            new String[]{"calls_tab", "navigation_calls", "tab_calls"},
            new String[]{"Calls", "কল"});
    }

    private boolean isSpecificTabActive(AccessibilityNodeInfo rootNode, String[] idSuffixes, String[] labels) {
        if (rootNode == null) return false;
        String prefix = getPkgIdPrefix(rootNode);
        for (String suffix : idSuffixes) {
            try {
                List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByViewId(prefix + suffix);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (node.isVisibleToUser() && isTabSelected(node)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;
        for (String text : labels) {
            try {
                List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(text);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (node.isVisibleToUser() && !isNewChatOrFab(node) &&
                            isNodeInNavBar(node, sw, sh) && isTabSelected(node)) {
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    public boolean clickChatsTabNode(List<AccessibilityNodeInfo> cachedRoots) {
        return clickChatsTabNode(cachedRoots, false);
    }

    public boolean clickChatsTabNode(List<AccessibilityNodeInfo> cachedRoots, boolean forceClick) {
        long now = SystemClock.uptimeMillis();
        if (now - lastChatsClickTime < 60L) return true;

        AccessibilityNodeInfo rootNode = null;
        boolean needRecycleRoot = false;
        if (cachedRoots != null && !cachedRoots.isEmpty()) {
            rootNode = cachedRoots.get(0);
        } else {
            rootNode = getRootInActiveWindow();
            needRecycleRoot = true;
        }
        if (rootNode == null) return false;

        try {
            if (!forceClick && isChatsTabActive(rootNode)) {
                return true;
            }
            String prefix = getPkgIdPrefix(rootNode);
            // 1. Try bottom_nav direct tab lookup (WhatsApp 2.26+ Material NavigationBar)
            try {
                List<AccessibilityNodeInfo> navs = rootNode.findAccessibilityNodeInfosByViewId(prefix + "bottom_nav");
                if (navs != null && !navs.isEmpty()) {
                    for (AccessibilityNodeInfo nav : navs) {
                        if (clickChatsInsideNavContainer(nav)) {
                            lastChatsClickTime = now;
                            recycleNodeList(navs);
                            return true;
                        }
                    }
                    recycleNodeList(navs);
                }
            } catch (Exception ignored) {}

            // 2. Try known Chats tab IDs
            String[] chatsTabIds = {prefix + "chats_tab", prefix + "navigation_chats", prefix + "tab_chats"};
            for (String tabId : chatsTabIds) {
                List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByViewId(tabId);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (!isNewChatOrFab(node) && performClickOnNodeOrParent(node)) {
                            lastChatsClickTime = now;
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            }

            // 3. Find by Text inside nav bar
            int sw = getResources().getDisplayMetrics().widthPixels;
            int sh = getResources().getDisplayMetrics().heightPixels;
            if (sw <= 0) sw = 720;
            if (sh <= 0) sh = 1600;
            String[] chatTexts = {"Chats", "চ্যাট"};
            for (String chatText : chatTexts) {
                List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(chatText);
                if (nodes != null && !nodes.isEmpty()) {
                    for (AccessibilityNodeInfo node : nodes) {
                        if (isNewChatOrFab(node) || !isNodeInNavBar(node, sw, sh)) continue;
                        CharSequence text = node.getText();
                        CharSequence desc = node.getContentDescription();
                        boolean matchesText = (text != null && text.toString().trim().equalsIgnoreCase(chatText));
                        boolean matchesDesc = (desc != null && (desc.toString().trim().equalsIgnoreCase(chatText)
                            || desc.toString().toLowerCase().trim().startsWith("chats,")
                            || desc.toString().trim().startsWith("চ্যাট,")));
                        if ((matchesText || matchesDesc) && performClickOnNodeOrParent(node)) {
                            lastChatsClickTime = now;
                            recycleNodeList(nodes);
                            return true;
                        }
                    }
                    recycleNodeList(nodes);
                }
            }
        } finally {
            if (needRecycleRoot) rootNode.recycle();
        }
        return false;
    }

    private boolean clickChatsInsideNavContainer(AccessibilityNodeInfo node) {
        return clickChatsInsideNavContainer(node, 0);
    }

    private boolean clickChatsInsideNavContainer(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 4) return false;
        if (isChatsNode(node) && performClickOnNodeOrParent(node)) {
            return true;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean clicked = clickChatsInsideNavContainer(child, depth + 1);
                child.recycle();
                if (clicked) return true;
            }
        }
        return false;
    }

    private boolean instantRedirectFromUpdatesClick(AccessibilityNodeInfo source) {
        if (source == null) return clickChatsTabNode(null);

        AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain(source);
        for (int depth = 0; depth < 4 && current != null; depth++) {
            AccessibilityNodeInfo parent = current.getParent();
            if (parent != null) {
                int childCount = parent.getChildCount();
                if (childCount >= 3 && childCount <= 5) {
                    for (int i = 0; i < childCount; i++) {
                        AccessibilityNodeInfo child = parent.getChild(i);
                        if (child != null) {
                            if (isChatsNode(child) && performClickOnNodeOrParent(child)) {
                                lastChatsClickTime = SystemClock.uptimeMillis();
                                child.recycle();
                                parent.recycle();
                                current.recycle();
                                return true;
                            }
                            child.recycle();
                        }
                    }
                    AccessibilityNodeInfo first = parent.getChild(0);
                    if (first != null) {
                        boolean clicked = performClickOnNodeOrParent(first);
                        first.recycle();
                        if (clicked) {
                            lastChatsClickTime = SystemClock.uptimeMillis();
                            parent.recycle();
                            current.recycle();
                            return true;
                        }
                    }
                }
                current.recycle();
                current = parent;
            } else {
                break;
            }
        }
        if (current != null) current.recycle();
        return clickChatsTabNode(null);
    }

    private boolean isUpdatesNodeOrTab(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (isDirectUpdatesSignal(node)) return true;

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = isDirectUpdatesSignal(child);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean hasUpdatesChildSignal(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 3) return false;
        if (isDirectUpdatesSignal(node)) return true;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean match = hasUpdatesChildSignal(child, depth + 1);
                child.recycle();
                if (match) return true;
            }
        }
        return false;
    }

    private boolean isDirectUpdatesSignal(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence vid = node.getViewIdResourceName();
        if (vid != null) {
            String id = vid.toString().toLowerCase();
            if (id.contains("updates_tab") || id.contains("navigation_updates") ||
                id.contains("tab_updates") || id.contains("status_tab")) {
                return true;
            }
        }
        if (isUpdatesTabLabel(node.getText()) || isUpdatesTabLabel(node.getContentDescription())) {
            int sw = getResources().getDisplayMetrics().widthPixels;
            int sh = getResources().getDisplayMetrics().heightPixels;
            if (sw <= 0) sw = 720;
            if (sh <= 0) sh = 1600;
            return isNodeInNavBar(node, sw, sh);
        }
        return false;
    }

    private boolean isUpdatesTabLabel(CharSequence cs) {
        if (cs == null) return false;
        String s = cs.toString().trim().toLowerCase();
        return s.equals("updates") || s.startsWith("updates,") || s.contains("updates tab") ||
               s.equals("আপডেট") || s.startsWith("আপডেট,") ||
               s.equals("status") || s.startsWith("status,") ||
               s.equals("স্ট্যাটাস") || s.startsWith("স্ট্যাটাস,");
    }

    private boolean isChatsNode(AccessibilityNodeInfo node) {
        if (node == null || isNewChatOrFab(node)) return false;
        CharSequence vid = node.getViewIdResourceName();
        if (vid != null) {
            String id = vid.toString().toLowerCase();
            if (id.endsWith(":id/chats_tab") || id.endsWith(":id/navigation_chats") || id.endsWith(":id/tab_chats")) {
                return true;
            }
        }
        CharSequence text = node.getText();
        if (text != null && (text.toString().trim().equalsIgnoreCase("chats") || text.toString().trim().equals("চ্যাট"))) {
            return true;
        }
        CharSequence desc = node.getContentDescription();
        if (desc != null) {
            String s = desc.toString().trim().toLowerCase();
            if (s.equals("chats") || s.equals("চ্যাট") || s.startsWith("chats,") || s.startsWith("চ্যাট,")) {
                return true;
            }
        }
        return false;
    }

    private boolean isCallsOrCommunitiesNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence vid = node.getViewIdResourceName();
        if (vid != null) {
            String id = vid.toString().toLowerCase();
            if (id.contains("calls") || id.contains("communit")) return true;
        }
        CharSequence t = node.getText();
        if (t != null) {
            String s = t.toString().trim().toLowerCase();
            if (s.equals("calls") || s.equals("communities") || s.equals("কল") || s.equals("কমিউনিটি")) {
                return true;
            }
        }
        return false;
    }

    private boolean isNewChatOrFab(AccessibilityNodeInfo node) {
        if (node == null) return false;
        CharSequence vid = node.getViewIdResourceName();
        if (vid != null) {
            String id = vid.toString().toLowerCase();
            if (id.contains("fab") || id.contains("floating") || id.contains("contact_picker") || id.contains("new_chat")) {
                return true;
            }
        }
        CharSequence text = node.getText();
        if (text != null) {
            String s = text.toString().trim().toLowerCase();
            if (s.contains("new chat") || s.contains("নতুন চ্যাট") || s.contains("start chat")) {
                return true;
            }
        }
        CharSequence desc = node.getContentDescription();
        if (desc != null) {
            String s = desc.toString().trim().toLowerCase();
            if (s.contains("new chat") || s.contains("নতুন চ্যাট") || s.contains("start chat") || s.contains("compose") || s.contains("contact picker")) {
                return true;
            }
        }
        return false;
    }

    private boolean performClickOnNodeOrParent(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        AccessibilityNodeInfo temp = node.getParent();
        int depth = 0;
        while (temp != null && depth < 4) {
            if (temp.isClickable()) {
                boolean clicked = temp.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                temp.recycle();
                return clicked;
            }
            AccessibilityNodeInfo next = temp.getParent();
            temp.recycle();
            temp = next;
            depth++;
        }
        if (temp != null) temp.recycle();
        return false;
    }

    private boolean isTabSelected(AccessibilityNodeInfo node) {
        if (node == null) return false;
        AccessibilityNodeInfo temp = AccessibilityNodeInfo.obtain(node);
        int depth = 0;
        while (temp != null && depth <= 3) {
            if (temp.isSelected()) {
                temp.recycle();
                return true;
            }
            AccessibilityNodeInfo parent = temp.getParent();
            temp.recycle();
            temp = parent;
            depth++;
        }
        if (temp != null) temp.recycle();
        return false;
    }

    // =========================================================================
    // WINDOW COLLECTION & LEAVE TRACKING (FOCUSGUARD PATTERN)
    // =========================================================================

    private List<AccessibilityNodeInfo> collectWhatsAppRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        Set<Integer> seenWindowIds = new HashSet<>();
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;

        try {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            addIfWhatsAppRoot(activeRoot, seenWindowIds, roots);
        } catch (Exception ignored) {}

        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                Rect wb = new Rect();
                for (AccessibilityWindowInfo w : windows) {
                    if (roots.size() >= 3) break;
                    collectWhatsAppWindowRecursive(w, seenWindowIds, roots, sw, sh, wb);
                }
            }
        } catch (Exception ignored) {}

        return roots;
    }

    private void collectWhatsAppWindowRecursive(AccessibilityWindowInfo w, Set<Integer> seenIds,
                                                List<AccessibilityNodeInfo> out, int sw, int sh, Rect wb) {
        if (w == null || out.size() >= 3) return;
        int type = w.getType();
        if (type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
            type != AccessibilityWindowInfo.TYPE_SYSTEM &&
            type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
            try {
                w.getBoundsInScreen(wb);
                if (isRectOnScreen(wb, sw, sh, 20, 20)) {
                    AccessibilityNodeInfo wRoot = w.getRoot();
                    addIfWhatsAppRoot(wRoot, seenIds, out);
                }
            } catch (Exception ignored) {}
        }
        int childCount = w.getChildCount();
        for (int i = 0; i < childCount && out.size() < 3; i++) {
            try {
                collectWhatsAppWindowRecursive(w.getChild(i), seenIds, out, sw, sh, wb);
            } catch (Exception ignored) {}
        }
    }

    private void addIfWhatsAppRoot(AccessibilityNodeInfo root, Set<Integer> seenIds, List<AccessibilityNodeInfo> out) {
        if (root == null) return;
        CharSequence pkg = root.getPackageName();
        if (pkg == null || !isWhatsAppPackage(pkg.toString().toLowerCase())) {
            root.recycle();
            return;
        }
        int winId = root.getWindowId();
        if (winId >= 0 && !seenIds.add(winId)) {
            root.recycle();
            return;
        }
        out.add(root);
    }

    private boolean hasLeftWhatsAppToAnotherApp(AccessibilityEvent event, int eventType, String pkgName) {
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            return false;
        }
        boolean isImeOrSystemWindow = "android".equals(pkgName) ||
                                      pkgName.contains("inputmethod") ||
                                      pkgName.contains("honeyboard") ||
                                      pkgName.contains("gboard") ||
                                      pkgName.contains("latin") ||
                                      pkgName.contains("keyboard");
        if (isImeOrSystemWindow) return false;

        boolean isSystemUi = pkgName.contains("systemui");
        if (isSystemUi && eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            return false;
        }

        try {
            AccessibilityNodeInfo activeRoot = getRootInActiveWindow();
            if (activeRoot != null) {
                try {
                    CharSequence activePkg = activeRoot.getPackageName();
                    if (activePkg != null && isWhatsAppPackage(activePkg.toString().toLowerCase())) {
                        return false;
                    }
                } finally {
                    activeRoot.recycle();
                }
            }
        } catch (Exception ignored) {}

        boolean hasActiveOtherAppWindow = false;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    if (!w.isActive() && !w.isFocused()) continue;
                    AccessibilityNodeInfo wRoot = null;
                    try {
                        wRoot = w.getRoot();
                        if (wRoot != null) {
                            CharSequence wPkg = wRoot.getPackageName();
                            if (wPkg != null) {
                                String wp = wPkg.toString().toLowerCase();
                                if (isWhatsAppPackage(wp)) {
                                    return false;
                                }
                                if (!wp.contains("systemui")) {
                                    hasActiveOtherAppWindow = true;
                                }
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (wRoot != null) {
                            try { wRoot.recycle(); } catch (Exception ignored) {}
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        return hasActiveOtherAppWindow;
    }

    // =========================================================================
    // UTILITY HELPERS
    // =========================================================================

    private int dpToPx(int dp) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(dp * (density > 0 ? density : 2.0f));
    }

    private boolean isRectOnScreen(Rect r, int sw, int sh, int minW, int minH) {
        if (r == null || r.isEmpty()) return false;
        int left = Math.max(0, r.left);
        int top = Math.max(0, r.top);
        int right = Math.min(sw, r.right);
        int bottom = Math.min(sh, r.bottom);
        return (right - left) >= minW && (bottom - top) >= minH;
    }

    private boolean hasVisibleNode(List<AccessibilityNodeInfo> nodes) {
        if (nodes == null) return false;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;
        Rect b = new Rect();
        for (AccessibilityNodeInfo n : nodes) {
            if (n != null && n.isVisibleToUser()) {
                n.getBoundsInScreen(b);
                if (isRectOnScreen(b, sw, sh, 2, 2)) return true;
            }
        }
        return false;
    }

    private boolean hasVisibleToolbarPrefixText(AccessibilityNodeInfo rootNode, String prefixLower,
                                                int sw, int sh, int maxToolbarBottom) {
        if (rootNode == null || prefixLower == null) return false;
        Rect b = new Rect();
        try {
            List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(prefixLower);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo node : nodes) {
                    if (node != null && node.isVisibleToUser()) {
                        node.getBoundsInScreen(b);
                        if (isRectOnScreen(b, sw, sh, 2, 2) && b.bottom <= maxToolbarBottom) {
                            CharSequence cs = node.getText();
                            if (cs != null && cs.toString().trim().toLowerCase().startsWith(prefixLower)) {
                                recycleNodeList(nodes);
                                return true;
                            }
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean hasVisibleExactText(AccessibilityNodeInfo rootNode, String text) {
        if (rootNode == null || text == null) return false;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;
        Rect b = new Rect();
        try {
            List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(text);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo node : nodes) {
                    if (node != null && node.isVisibleToUser()) {
                        node.getBoundsInScreen(b);
                        if (isRectOnScreen(b, sw, sh, 2, 2)) {
                            CharSequence cs = node.getText();
                            if (cs != null && cs.toString().trim().equalsIgnoreCase(text)) {
                                recycleNodeList(nodes);
                                return true;
                            }
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean hasVisibleTextIgnoreCase(AccessibilityNodeInfo rootNode, String term) {
        if (rootNode == null || term == null) return false;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        if (sw <= 0) sw = 720;
        if (sh <= 0) sh = 1600;
        Rect b = new Rect();
        try {
            List<AccessibilityNodeInfo> nodes = rootNode.findAccessibilityNodeInfosByText(term);
            if (nodes != null && !nodes.isEmpty()) {
                for (AccessibilityNodeInfo node : nodes) {
                    if (node != null && node.isVisibleToUser()) {
                        node.getBoundsInScreen(b);
                        if (isRectOnScreen(b, sw, sh, 2, 2)) {
                            CharSequence cs = node.getText();
                            CharSequence desc = node.getContentDescription();
                            if ((cs != null && cs.toString().toLowerCase().contains(term.toLowerCase())) ||
                                (desc != null && desc.toString().toLowerCase().contains(term.toLowerCase()))) {
                                recycleNodeList(nodes);
                                return true;
                            }
                        }
                    }
                }
                recycleNodeList(nodes);
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void recycleNodeList(List<AccessibilityNodeInfo> list) {
        if (list == null) return;
        for (AccessibilityNodeInfo node : list) {
            if (node != null) {
                try { node.recycle(); } catch (Exception ignored) {}
            }
        }
        list.clear();
    }
}
