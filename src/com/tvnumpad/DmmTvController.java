package com.tvnumpad;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DmmTvController {
    private static final String TAG = "TvNumpad";
    public static final String PKG = "com.dmm.app.androidtv";

    private static final String ID_PLAYER_VIEW = "com.dmm.app.androidtv:id/player_view";
    private static final String ID_SPEED_BUTTON = "com.dmm.app.androidtv:id/playback_speed_button";
    private static final String ID_TRACK_RECYCLER = "com.dmm.app.androidtv:id/track_option_recycler_view";
    private static final String ID_ITEM_BUTTON = "com.dmm.app.androidtv:id/item_button";
    private static final String ID_NEXT_EP = "com.dmm.app.androidtv:id/next_episode_button";
    private static final String ID_PLAY_NEXT_EP = "com.dmm.app.androidtv:id/play_next_episode_button";
    private static final String ID_RESTART = "com.dmm.app.androidtv:id/restart_button";

    private static final String DESC_HIDE_CONTROLS = "非表示にする";

    private static final String[] OP_ED_SKIP_IDS = {
            "com.dmm.app.androidtv:id/opening_skip_button",
            "com.dmm.app.androidtv:id/op_skip_button_above_time_bar",
            "com.dmm.app.androidtv:id/opening_skip_button_above_seek_thumbnail",
            "com.dmm.app.androidtv:id/ending_skip_button",
            "com.dmm.app.androidtv:id/ed_skip_button_above_time_bar",
            "com.dmm.app.androidtv:id/ed_skip_button_above_seek_thumbnail"
    };

    private static final float[] SPEEDS = {0.06f, 0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};

    private final TvNumpadAccessibilityService service;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile float lastKnownSpeed = 1.0f;

    public DmmTvController(TvNumpadAccessibilityService service) {
        this.service = service;
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    public void playPause() {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc == null) {
            Log.w(TAG, "DMM playPause: no MediaController");
            return;
        }
        PlaybackState ps = mc.getPlaybackState();
        int state = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) {
            mc.getTransportControls().pause();
            Log.i(TAG, "DMM pause()");
        } else {
            mc.getTransportControls().play();
            Log.i(TAG, "DMM play()");
        }
    }

    public void seekBy(int deltaSec) {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc == null) {
            Log.w(TAG, "DMM seekBy: no MediaController");
            return;
        }
        PlaybackState ps = mc.getPlaybackState();
        long actions = ps != null ? ps.getActions() : 0L;
        long pos = MediaNotificationListener.estimatePositionMs(ps);
        long dur = MediaNotificationListener.getDurationMs(mc);
        if ((actions & PlaybackState.ACTION_SEEK_TO) != 0 && pos >= 0) {
            long target = pos + deltaSec * 1000L;
            if (target < 0) target = 0;
            if (dur > 0 && target > dur) target = Math.max(0, dur - 1000L);
            mc.getTransportControls().seekTo(target);
            Log.i(TAG, "DMM seekTo(" + target + ") delta=" + deltaSec + "s (from " + pos + ", dur=" + dur + ")");
        } else if (deltaSec > 0) {
            mc.getTransportControls().fastForward();
            Log.i(TAG, "DMM fastForward() fallback");
        } else {
            mc.getTransportControls().rewind();
            Log.i(TAG, "DMM rewind() fallback");
        }
    }

    public void speedUp() {
        executor.execute(() -> applySpeedViaUi(true, +1, -1f));
    }

    public void speedDown() {
        executor.execute(() -> applySpeedViaUi(true, -1, -1f));
    }

    public void speedSet(float target) {
        executor.execute(() -> applySpeedViaUi(false, 0, nearestSpeed(target)));
    }

    /**
     * DMM TV v2.62.0 ignores MediaSession.setPlaybackSpeed(), so go straight to the UI dialog.
     * IMPORTANT: item_button (RadioButton) has focusable=false and ignores ACTION_CLICK;
     * its parent FrameLayout owns the real click/focus listener. Selecting an item auto-closes
     * both the dialog and the OSD — never send blind BACK or it exits playback!
     */
    private boolean applySpeedViaUi(boolean relative, int dir, float absoluteTarget) {
        Log.i(TAG, "DMM applySpeedViaUi relative=" + relative + " dir=" + dir + " target=" + absoluteTarget);
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) {
            Log.w(TAG, "DMM applySpeedViaUi: null root");
            return false;
        }

        // Open speed dialog if not already open
        List<AccessibilityNodeInfo> items = root.findAccessibilityNodeInfosByViewId(ID_ITEM_BUTTON);
        if (items == null || items.isEmpty() || findFirstById(root, ID_TRACK_RECYCLER) == null) {
            AccessibilityNodeInfo speedBtn = findVisibleById(root, ID_SPEED_BUTTON);
            if (speedBtn == null) {
                if (!clickFirstById(root, ID_PLAYER_VIEW)) {
                    Log.w(TAG, "DMM applySpeedViaUi: player_view not found");
                    return false;
                }
                SystemClock.sleep(400);
                root = service.getRootInActiveWindow();
                if (root == null) return false;
                speedBtn = findVisibleById(root, ID_SPEED_BUTTON);
            }
            if (speedBtn == null) {
                Log.w(TAG, "DMM applySpeedViaUi: playback_speed_button not found after reveal");
                return false;
            }
            if (!clickNodeOrAncestor(speedBtn)) {
                Log.w(TAG, "DMM applySpeedViaUi: failed clicking playback_speed_button");
                return false;
            }
            SystemClock.sleep(450);
            root = service.getRootInActiveWindow();
            if (root == null) return false;
            items = root.findAccessibilityNodeInfosByViewId(ID_ITEM_BUTTON);
        }

        if (items == null || items.isEmpty()) {
            Log.w(TAG, "DMM applySpeedViaUi: item_button list empty");
            return false;
        }

        int checkedIdx = -1;
        int focusedIdx = -1;
        int targetIdx = -1;
        String targetLabel = relative ? "" : formatDmmSpeed(absoluteTarget);
        for (int i = 0; i < items.size(); i++) {
            AccessibilityNodeInfo item = items.get(i);
            AccessibilityNodeInfo parent = item.getParent();
            if (item.isChecked()) checkedIdx = i;
            if (parent != null && parent.isFocused()) focusedIdx = i;
            if (!relative) {
                CharSequence txt = item.getText();
                String s = txt != null ? txt.toString().trim().toUpperCase(Locale.US) : "";
                if (matchesDmmSpeedLabel(s, absoluteTarget, targetLabel)) {
                    targetIdx = i;
                }
            }
        }

        int curIdx = checkedIdx >= 0 ? checkedIdx : (focusedIdx >= 0 ? focusedIdx : nearestSpeedIndex(getCurrentSpeed()));
        if (relative) {
            // Clamp +/- 0.25x steps to 0.25X..2.0X (indices 1..items.size()-1)
            targetIdx = Math.max(1, Math.min(items.size() - 1, curIdx + dir));
            if (targetIdx < SPEEDS.length) {
                targetLabel = formatDmmSpeed(SPEEDS[targetIdx]);
            }
        }

        if (targetIdx < 0 || targetIdx >= items.size()) {
            Log.w(TAG, "DMM speed dialog target not found (items=" + items.size() + " curIdx=" + curIdx + " target=" + targetLabel + ")");
            closeDialogOnlyIfOpen();
            return false;
        }

        AccessibilityNodeInfo targetItem = items.get(targetIdx);
        AccessibilityNodeInfo targetParent = targetItem.getParent();
        Log.i(TAG, "DMM speed dialog items=" + items.size() + " checkedIdx=" + checkedIdx
                + " focusedIdx=" + focusedIdx + " targetIdx=" + targetIdx + "(" + targetLabel + ")");

        // Primary: ACTION_CLICK on parent FrameLayout (which holds DMM's real OnClickListener)
        boolean clickedParent = false;
        if (targetParent != null && targetParent.isClickable()) {
            clickedParent = targetParent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        Log.i(TAG, "DMM speed parent ACTION_CLICK=" + clickedParent);
        SystemClock.sleep(350);

        // Check if dialog auto-closed; if still open, use DPAD navigation from focusedIdx/checkedIdx + CENTER
        boolean dialogStillOpen = isRecyclerVisible();
        if (dialogStillOpen) {
            int startIdx = focusedIdx >= 0 ? focusedIdx : curIdx;
            int delta = targetIdx - startIdx;
            int navAction = delta > 0
                    ? AccessibilityService.GLOBAL_ACTION_DPAD_DOWN
                    : AccessibilityService.GLOBAL_ACTION_DPAD_UP;
            Log.i(TAG, "DMM speed dialog still open; DPAD fallback startIdx=" + startIdx + " delta=" + delta);
            for (int i = 0; i < Math.abs(delta); i++) {
                service.performGlobalAction(navAction);
                SystemClock.sleep(100);
            }
            SystemClock.sleep(120);
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER);
            SystemClock.sleep(400);
            dialogStillOpen = isRecyclerVisible();
        }

        // Only send BACK if the speed dialog itself is somehow still open (never blind BACK!)
        if (dialogStillOpen) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            SystemClock.sleep(250);
        }

        boolean osdOpen = isOsdVisible();
        if (!dialogStillOpen && osdOpen) {
            hideOsdIfOpen();
            SystemClock.sleep(200);
            osdOpen = isOsdVisible();
        }
        float reported = getCurrentSpeed();
        if (targetIdx >= 0 && targetIdx < SPEEDS.length) {
            lastKnownSpeed = SPEEDS[targetIdx];
        }
        Log.i(TAG, "DMM speed DONE target=" + targetLabel + " dialogOpen=" + dialogStillOpen
                + " osdOpen=" + osdOpen + " mediaSessionSpeed=" + reported);
        return !dialogStillOpen;
    }

    private float getCurrentSpeed() {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc != null && mc.getPlaybackState() != null && mc.getPlaybackState().getPlaybackSpeed() > 0f) {
            float s = mc.getPlaybackState().getPlaybackSpeed();
            lastKnownSpeed = s;
            return s;
        }
        return lastKnownSpeed;
    }

    private boolean isRecyclerVisible() {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        return root != null && findVisibleById(root, ID_TRACK_RECYCLER) != null;
    }

    private boolean isOsdVisible() {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return false;
        if (findVisibleById(root, ID_SPEED_BUTTON) != null) return true;
        AccessibilityNodeInfo pv = findFirstById(root, ID_PLAYER_VIEW);
        if (pv != null && pv.getContentDescription() != null) {
            return pv.getContentDescription().toString().contains(DESC_HIDE_CONTROLS);
        }
        return false;
    }

    private void closeDialogOnlyIfOpen() {
        if (isRecyclerVisible()) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            SystemClock.sleep(200);
        }
    }

    private void hideOsdIfOpen() {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return;
        AccessibilityNodeInfo pv = findFirstById(root, ID_PLAYER_VIEW);
        if (pv != null && pv.getContentDescription() != null
                && pv.getContentDescription().toString().contains(DESC_HIDE_CONTROLS)) {
            clickNodeOrAncestor(pv);
            Log.i(TAG, "DMM hid OSD via player_view click");
        }
    }

    public void opEdSkip() {
        executor.execute(() -> {
            if (tryClickSkip(false)) {
                return;
            }
            boolean osdWasOpen = isOsdVisible();
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (!osdWasOpen && root != null && clickFirstById(root, ID_PLAYER_VIEW)) {
                SystemClock.sleep(400);
                boolean clicked = tryClickSkip(true);
                if (!clicked) {
                    hideOsdIfOpen();
                }
            }
        });
    }

    private boolean tryClickSkip(boolean afterReveal) {
        AccessibilityNodeInfo root = service.getRootInActiveWindow();
        if (root == null) return false;
        for (String id : OP_ED_SKIP_IDS) {
            AccessibilityNodeInfo n = findVisibleById(root, id);
            if (n != null && clickNodeOrAncestor(n)) {
                Log.i(TAG, "DMM opEdSkip clicked id=" + id + " afterReveal=" + afterReveal);
                return true;
            }
        }
        for (String kw : new String[]{"OPスキップ", "EDスキップ"}) {
            List<AccessibilityNodeInfo> found = root.findAccessibilityNodeInfosByText(kw);
            if (found != null) {
                for (AccessibilityNodeInfo n : found) {
                    if (isNodeVisible(n) && clickNodeOrAncestor(n)) {
                        Log.i(TAG, "DMM opEdSkip clicked text=" + kw + " afterReveal=" + afterReveal);
                        return true;
                    }
                }
            }
        }
        Log.i(TAG, "DMM opEdSkip not found (afterReveal=" + afterReveal + ")");
        return false;
    }

    public void nextEpisode() {
        executor.execute(() -> {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root == null) return;
            AccessibilityNodeInfo playNext = findVisibleById(root, ID_PLAY_NEXT_EP);
            if (playNext != null && clickNodeOrAncestor(playNext)) {
                Log.i(TAG, "DMM nextEpisode clicked play_next_episode_button");
                return;
            }
            AccessibilityNodeInfo nextBtn = findVisibleById(root, ID_NEXT_EP);
            if (nextBtn != null && clickNodeOrAncestor(nextBtn)) {
                Log.i(TAG, "DMM nextEpisode clicked next_episode_button");
                return;
            }
            if (clickFirstById(root, ID_PLAYER_VIEW)) {
                SystemClock.sleep(450);
                root = service.getRootInActiveWindow();
                if (root == null) return;
                playNext = findVisibleById(root, ID_PLAY_NEXT_EP);
                if (playNext != null && clickNodeOrAncestor(playNext)) {
                    Log.i(TAG, "DMM nextEpisode clicked play_next_episode_button after reveal");
                    return;
                }
                nextBtn = findVisibleById(root, ID_NEXT_EP);
                if (nextBtn != null && clickNodeOrAncestor(nextBtn)) {
                    Log.i(TAG, "DMM nextEpisode clicked next_episode_button after reveal");
                    return;
                }
            }
            Log.w(TAG, "DMM nextEpisode button not found");
        });
    }

    public void restart() {
        executor.execute(() -> {
            AccessibilityNodeInfo root = service.getRootInActiveWindow();
            if (root == null) return;
            AccessibilityNodeInfo restartBtn = findVisibleById(root, ID_RESTART);
            if (restartBtn != null && clickNodeOrAncestor(restartBtn)) {
                Log.i(TAG, "DMM restart clicked restart_button");
                return;
            }
            if (clickFirstById(root, ID_PLAYER_VIEW)) {
                SystemClock.sleep(450);
                root = service.getRootInActiveWindow();
                if (root == null) return;
                restartBtn = findVisibleById(root, ID_RESTART);
                if (restartBtn != null && clickNodeOrAncestor(restartBtn)) {
                    Log.i(TAG, "DMM restart clicked restart_button after reveal");
                    return;
                }
            }
            MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
            if (mc != null) {
                mc.getTransportControls().seekTo(0L);
                Log.i(TAG, "DMM restart fallback seekTo(0)");
            } else {
                Log.w(TAG, "DMM restart failed: no button or MediaController");
            }
        });
    }

    private static AccessibilityNodeInfo findFirstById(AccessibilityNodeInfo root, String id) {
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByViewId(id);
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    private static AccessibilityNodeInfo findVisibleById(AccessibilityNodeInfo root, String id) {
        List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByViewId(id);
        if (list == null) return null;
        for (AccessibilityNodeInfo n : list) {
            if (isNodeVisible(n)) {
                return n;
            }
        }
        return null;
    }

    private static boolean isNodeVisible(AccessibilityNodeInfo n) {
        if (n == null || !n.isVisibleToUser()) return false;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r.width() > 0 && r.height() > 0;
    }

    private static boolean clickFirstById(AccessibilityNodeInfo root, String id) {
        AccessibilityNodeInfo n = findVisibleById(root, id);
        if (n == null) n = findFirstById(root, id);
        return n != null && clickNodeOrAncestor(n);
    }

    private static boolean clickNodeOrAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; cur != null && depth < 5; depth++) {
            if (cur.isClickable() && cur.isEnabled()) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            cur = cur.getParent();
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static int nearestSpeedIndex(float s) {
        int best = 4; // 1.0f
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < SPEEDS.length; i++) {
            float d = Math.abs(SPEEDS[i] - s);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private static float nearestSpeed(float s) {
        return SPEEDS[nearestSpeedIndex(s)];
    }

    private static String formatDmmSpeed(float s) {
        if (Math.abs(s - 0.06f) < 0.01f) return "0.06X";
        if (Math.abs(s - Math.round(s)) < 0.01f) return String.format(Locale.US, "%.1fX", s);
        if (Math.abs(s * 10f - Math.round(s * 10f)) < 0.01f) return String.format(Locale.US, "%.1fX", s);
        return String.format(Locale.US, "%.2fX", s);
    }

    private static boolean matchesDmmSpeedLabel(String label, float target, String formatted) {
        if (label.equals(formatted)) return true;
        String num = label.replace("X", "").replace("×", "").trim();
        try {
            float v = Float.parseFloat(num);
            return Math.abs(v - target) < 0.02f;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }
}
