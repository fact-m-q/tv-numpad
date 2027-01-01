package com.tvnumpad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.media.AudioManager;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TvNumpadAccessibilityService extends AccessibilityService {
    private static final String TAG = "TvNumpad";
    public static final String ACTION_CMD = "com.tvnumpad.ACTION";
    public static final String ACTION_STATUS = "com.tvnumpad.STATUS";

    private static final int IGNORED_VID = 0x18d1;
    private static final int IGNORED_PID = 0x9451;
    private static final String[] IGNORED_DEVICE_NAMES = {
            "Google TV Remote Keyboard",
            "virtual-remote",
            "hdmipower",
            "odm:gpio_keys",
            "WOBLE_INPUT_DEVICE"
    };

    private static final long NUMPAD_0_DEBOUNCE_MS = 150L;

    private DmmTvController dmmController;
    private YouTubeTvController ytController;
    private AudioManager audioManager;
    private volatile String lastForegroundPackage = "";
    private long lastNumpad0Ms = 0L;
    private final Set<Long> consumedKeys = new HashSet<>();
    private boolean receiverRegistered = false;

    private final BroadcastReceiver commandReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (ACTION_STATUS.equals(action)) {
                handleStatusBroadcast();
            } else if (ACTION_CMD.equals(action)) {
                String cmd = intent.getStringExtra("cmd");
                int sec = intent.getIntExtra("sec", 10);
                float value = intent.getFloatExtra("value", 1.0f);
                Log.i(TAG, "BROADCAST ACTION cmd=" + cmd + " sec=" + sec + " value=" + value);
                executeAction(cmd, sec, value);
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        dmmController = new DmmTvController(this);
        ytController = new YouTubeTvController(this);
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_CMD);
        filter.addAction(ACTION_STATUS);
        registerReceiver(commandReceiver, filter, Context.RECEIVER_EXPORTED);
        receiverRegistered = true;

        Log.i(TAG, "TvNumpadAccessibilityService connected. dpadSupported=" + hasDpadGlobalActions());
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(commandReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiverRegistered = false;
        }
        if (dmmController != null) dmmController.shutdown();
        if (ytController != null) ytController.shutdown();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null) {
                String p = pkg.toString();
                if (!isIgnoredPackage(p)) {
                    lastForegroundPackage = p;
                }
            }
        }
    }

    @Override
    public void onInterrupt() {
        Log.i(TAG, "TvNumpadAccessibilityService interrupted");
    }

    private static boolean isIgnoredPackage(String p) {
        return p.isEmpty()
                || "com.android.systemui".equals(p)
                || "android".equals(p)
                || "com.tvnumpad".equals(p);
    }

    public String getForegroundPackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString();
                if (!isIgnoredPackage(p)) {
                    lastForegroundPackage = p;
                    return p;
                }
            }
        } catch (Exception ignored) {
        }
        return lastForegroundPackage;
    }

    public boolean hasDpadGlobalActions() {
        List<AccessibilityNodeInfo.AccessibilityAction> actions = getSystemActions();
        if (actions == null) return false;
        boolean up = false, down = false, left = false, right = false, center = false;
        for (AccessibilityNodeInfo.AccessibilityAction a : actions) {
            int id = a.getId();
            if (id == GLOBAL_ACTION_DPAD_UP) up = true;
            else if (id == GLOBAL_ACTION_DPAD_DOWN) down = true;
            else if (id == GLOBAL_ACTION_DPAD_LEFT) left = true;
            else if (id == GLOBAL_ACTION_DPAD_RIGHT) right = true;
            else if (id == GLOBAL_ACTION_DPAD_CENTER) center = true;
        }
        return up && down && left && right && center;
    }

    private boolean isIgnoredDevice(InputDevice dev, int deviceId) {
        if (deviceId <= 0 || dev == null) return true;
        if (dev.isVirtual()) return true;
        if (dev.getVendorId() == IGNORED_VID && dev.getProductId() == IGNORED_PID) return true;
        String name = dev.getName();
        if (name == null) return true;
        for (String ignored : IGNORED_DEVICE_NAMES) {
            if (name.equalsIgnoreCase(ignored) || name.toLowerCase().contains(ignored.toLowerCase())) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int deviceId = event.getDeviceId();
        InputDevice dev = event.getDevice();
        if (isIgnoredDevice(dev, deviceId)) {
            return false;
        }
        // Only inspect external keyboard-like devices
        if ((dev.getSources() & InputDevice.SOURCE_KEYBOARD) == 0) {
            return false;
        }

        int keyCode = event.getKeyCode();
        long token = (((long) deviceId) << 32) | (keyCode & 0xFFFFFFFFL);

        if (event.getAction() == KeyEvent.ACTION_UP) {
            return consumedKeys.remove(token);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return false;
        }

        // Log every ACTION_DOWN from non-ignored external keyboard devices
        Log.i(TAG, String.format("KEY dev='%s' id=%d vid=0x%04x pid=0x%04x key=%s(%d) scan=%d meta=0x%x rep=%d",
                dev.getName(), deviceId, dev.getVendorId(), dev.getProductId(),
                KeyEvent.keyCodeToString(keyCode), keyCode, event.getScanCode(),
                event.getMetaState(), event.getRepeatCount()));

        // Do not consume NumLock toggle
        if (keyCode == KeyEvent.KEYCODE_NUM_LOCK) {
            return false;
        }

        String fg = getForegroundPackage();
        boolean inVideoApp = DmmTvController.PKG.equals(fg) || YouTubeTvController.PKG.equals(fg);
        boolean isRepeat = event.getRepeatCount() > 0;

        // If outside video apps, pass plain DPAD arrows through so user can navigate menus
        if (!inVideoApp && isPlainDpadKey(keyCode)) {
            return false;
        }

        boolean handled = dispatchKeyCode(keyCode, isRepeat);
        if (handled) {
            consumedKeys.add(token);
        }
        return handled;
    }

    private static boolean isPlainDpadKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    private boolean dispatchKeyCode(int keyCode, boolean isRepeat) {
        switch (keyCode) {
            // 5: play/pause
            case KeyEvent.KEYCODE_NUMPAD_5:
            case KeyEvent.KEYCODE_CLEAR:
                if (!isRepeat) executeAction("play_pause", 0, 1.0f);
                return true;

            // 4 / 6: seek -10s / +10s
            case KeyEvent.KEYCODE_NUMPAD_4:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!isRepeat) executeAction("seek_rew", 10, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_6:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!isRepeat) executeAction("seek_fwd", 10, 1.0f);
                return true;

            // 1 / 3: seek -30s / +30s
            case KeyEvent.KEYCODE_NUMPAD_1:
            case KeyEvent.KEYCODE_MOVE_END:
                if (!isRepeat) executeAction("seek_rew", 30, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_3:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (!isRepeat) executeAction("seek_fwd", 30, 1.0f);
                return true;

            // 2 / 8: seek -90s / +90s (OP/ED manual fallback)
            case KeyEvent.KEYCODE_NUMPAD_2:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!isRepeat) executeAction("seek_rew", 90, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_8:
            case KeyEvent.KEYCODE_DPAD_UP:
                if (!isRepeat) executeAction("seek_fwd", 90, 1.0f);
                return true;

            // + / -: speed up / down
            case KeyEvent.KEYCODE_NUMPAD_ADD:
                if (!isRepeat) executeAction("speed_up", 0, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                if (!isRepeat) executeAction("speed_down", 0, 1.0f);
                return true;

            // * / /: speed 1.0x / 2.0x
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY:
                if (!isRepeat) executeAction("speed_set", 0, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE:
                if (!isRepeat) executeAction("speed_set", 0, 2.0f);
                return true;

            // 0 (debounced 150ms for TK-TDM017BK '00' key): speed 1.5x
            case KeyEvent.KEYCODE_NUMPAD_0:
            case KeyEvent.KEYCODE_INSERT:
                if (!isRepeat) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastNumpad0Ms < NUMPAD_0_DEBOUNCE_MS) {
                        Log.i(TAG, "NUMPAD_0 debounced (00 key guard)");
                        return true;
                    }
                    lastNumpad0Ms = now;
                    executeAction("speed_set", 0, 1.5f);
                }
                return true;

            // Enter: DMM OP/ED skip (YT: play/pause)
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (!isRepeat) executeAction("op_ed_skip", 0, 1.0f);
                return true;

            // Tab: next episode / next video
            case KeyEvent.KEYCODE_TAB:
                if (!isRepeat) executeAction("next", 0, 1.0f);
                return true;

            // BS: back
            case KeyEvent.KEYCODE_DEL:
                if (!isRepeat) executeAction("back", 0, 1.0f);
                return true;

            // 7 / 9: volume down / up
            case KeyEvent.KEYCODE_NUMPAD_7:
            case KeyEvent.KEYCODE_MOVE_HOME:
                executeAction("vol_down", 0, 1.0f);
                return true;
            case KeyEvent.KEYCODE_NUMPAD_9:
            case KeyEvent.KEYCODE_PAGE_UP:
                executeAction("vol_up", 0, 1.0f);
                return true;

            // . : DMM restart / YT prev video
            case KeyEvent.KEYCODE_NUMPAD_DOT:
            case KeyEvent.KEYCODE_FORWARD_DEL:
                if (!isRepeat) executeAction("restart", 0, 1.0f);
                return true;

            default:
                return false;
        }
    }

    public void executeAction(String cmd, int sec, float value) {
        if (cmd == null) return;
        String fg = getForegroundPackage();
        Log.i(TAG, "EXEC cmd=" + cmd + " fg=" + fg + " sec=" + sec + " value=" + value);

        // Global commands first
        switch (cmd) {
            case "vol_up":
                adjustVolume(AudioManager.ADJUST_RAISE);
                return;
            case "vol_down":
                adjustVolume(AudioManager.ADJUST_LOWER);
                return;
            case "back":
                boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                Log.i(TAG, "GLOBAL_ACTION_BACK -> " + ok);
                return;
            case "probe_dpad":
                runProbeDpad();
                return;
            case "probe_gesture":
                runProbeGesture();
                return;
            default:
                break;
        }

        boolean isDmm = DmmTvController.PKG.equals(fg);
        boolean isYt = YouTubeTvController.PKG.equals(fg);

        if (isDmm) {
            switch (cmd) {
                case "play_pause": dmmController.playPause(); return;
                case "seek_fwd": dmmController.seekBy(Math.abs(sec)); return;
                case "seek_rew": dmmController.seekBy(-Math.abs(sec)); return;
                case "speed_up": dmmController.speedUp(); return;
                case "speed_down": dmmController.speedDown(); return;
                case "speed_set": dmmController.speedSet(value); return;
                case "op_ed_skip": dmmController.opEdSkip(); return;
                case "next": dmmController.nextEpisode(); return;
                case "prev": dmmController.restart(); return;
                case "restart": dmmController.restart(); return;
                default: Log.w(TAG, "Unknown cmd for DMM: " + cmd); return;
            }
        }

        if (isYt) {
            switch (cmd) {
                case "play_pause": ytController.playPause(); return;
                case "op_ed_skip": ytController.playPause(); return;
                case "seek_fwd": ytController.seekBy(Math.abs(sec)); return;
                case "seek_rew": ytController.seekBy(-Math.abs(sec)); return;
                case "speed_up": ytController.speedUp(); return;
                case "speed_down": ytController.speedDown(); return;
                case "speed_set": ytController.speedSet(value); return;
                case "next": ytController.nextVideo(); return;
                case "prev": ytController.prevVideo(); return;
                case "restart": ytController.prevVideo(); return;
                default: Log.w(TAG, "Unknown cmd for YT: " + cmd); return;
            }
        }

        // Generic MediaSession fallback for any other app
        MediaController mc = MediaNotificationListener.getBestController(this, fg);
        if (mc == null) {
            Log.w(TAG, "Generic cmd=" + cmd + " ignored: no active MediaController (fg=" + fg + ")");
            return;
        }
        PlaybackState ps = mc.getPlaybackState();
        switch (cmd) {
            case "play_pause":
            case "op_ed_skip":
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                    mc.getTransportControls().pause();
                } else {
                    mc.getTransportControls().play();
                }
                break;
            case "seek_fwd":
                mc.getTransportControls().fastForward();
                break;
            case "seek_rew":
                mc.getTransportControls().rewind();
                break;
            case "next":
                mc.getTransportControls().skipToNext();
                break;
            case "prev":
            case "restart":
                mc.getTransportControls().skipToPrevious();
                break;
            default:
                Log.w(TAG, "Generic cmd=" + cmd + " unsupported for pkg=" + mc.getPackageName());
                break;
        }
    }

    private void adjustVolume(int direction) {
        if (audioManager == null) return;
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        Log.i(TAG, "VOLUME dir=" + direction + " -> " + cur + "/" + max);
    }

    private void runProbeDpad() {
        new Thread(() -> {
            Bitmap before = ytController.takeScreenshotBlocking(3000);
            String beforeSum = before != null ? ScreenAnalyzer.statusSample(before) : "null";
            boolean ok = performGlobalAction(GLOBAL_ACTION_DPAD_UP);
            Log.i(TAG, "PROBE_DPAD performGlobalAction(DPAD_UP=16) returned=" + ok + " before=" + beforeSum);
            SystemClock.sleep(800);
            Bitmap after = ytController.takeScreenshotBlocking(3000);
            String afterSum = after != null ? ScreenAnalyzer.statusSample(after) : "null";
            float mad = ScreenAnalyzer.meanAbsDiff(before, after);
            if (before != null) before.recycle();
            if (after != null) after.recycle();
            Log.i(TAG, "PROBE_DPAD after=" + afterSum + " mad=" + String.format("%.2f", mad));
        }).start();
    }

    private void runProbeGesture() {
        new Thread(() -> {
            Bitmap before = ytController.takeScreenshotBlocking(3000);
            String beforeSum = before != null ? ScreenAnalyzer.statusSample(before) : "null";
            Path p = new Path();
            p.moveTo(960f, 540f);
            GestureDescription gd = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 80))
                    .build();
            boolean dispatched = dispatchGesture(gd, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    Log.i(TAG, "PROBE_GESTURE callback=onCompleted");
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    Log.i(TAG, "PROBE_GESTURE callback=onCancelled");
                }
            }, null);
            Log.i(TAG, "PROBE_GESTURE dispatchGesture returned=" + dispatched + " before=" + beforeSum);
            SystemClock.sleep(900);
            Bitmap after = ytController.takeScreenshotBlocking(3000);
            String afterSum = after != null ? ScreenAnalyzer.statusSample(after) : "null";
            float mad = ScreenAnalyzer.meanAbsDiff(before, after);
            if (before != null) before.recycle();
            if (after != null) after.recycle();
            Log.i(TAG, "PROBE_GESTURE after=" + afterSum + " mad=" + String.format("%.2f", mad));
        }).start();
    }

    private void handleStatusBroadcast() {
        String fg = getForegroundPackage();
        List<AccessibilityNodeInfo.AccessibilityAction> sysActions = getSystemActions();
        StringBuilder sa = new StringBuilder();
        if (sysActions != null) {
            for (AccessibilityNodeInfo.AccessibilityAction a : sysActions) {
                if (sa.length() > 0) sa.append(",");
                sa.append(a.getId());
            }
        }
        Log.i(TAG, "STATUS fg=" + fg + " dpadSupported=" + hasDpadGlobalActions()
                + " sysActionIds=[" + sa + "]");

        List<MediaController> sessions = MediaNotificationListener.getActiveSessions(this);
        Log.i(TAG, "STATUS sessions.size=" + sessions.size());
        for (MediaController mc : sessions) {
            PlaybackState ps = mc.getPlaybackState();
            int st = ps != null ? ps.getState() : -1;
            float sp = ps != null ? ps.getPlaybackSpeed() : -1f;
            long pos = ps != null ? ps.getPosition() : -1L;
            long estPos = MediaNotificationListener.estimatePositionMs(ps);
            long acts = ps != null ? ps.getActions() : 0L;
            Log.i(TAG, "SESSION pkg=" + mc.getPackageName()
                    + " tag=" + mc.getTag()
                    + " state=" + st
                    + " speed=" + sp
                    + " pos=" + pos
                    + " estPos=" + estPos
                    + " actions=" + acts);
        }

        // Run screenshot capability test asynchronously
        new Thread(() -> {
            Bitmap bmp = ytController.takeScreenshotBlocking(3000);
            if (bmp == null) {
                Log.e(TAG, "STATUS screenshot=FAILED");
            } else {
                String info = ScreenAnalyzer.statusSample(bmp);
                bmp.recycle();
                Log.i(TAG, "STATUS screenshot=OK " + info);
            }
        }).start();
    }
}
