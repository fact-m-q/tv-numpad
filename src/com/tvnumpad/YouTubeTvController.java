package com.tvnumpad;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class YouTubeTvController {
    private static final String TAG = "TvNumpad";
    public static final String PKG = "com.google.android.youtube.tv";

    // Fixed 8-row speed submenu order on YouTube TV
    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
    private static final long MIN_SCREENSHOT_INTERVAL_MS = 1050L;

    private final TvNumpadAccessibilityService service;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService screenshotCallbackExecutor = Executors.newSingleThreadExecutor();

    private volatile int cachedSpeedIdx = 3; // 1.0x (標準)
    private volatile long lastScreenshotMs = 0L;

    public YouTubeTvController(TvNumpadAccessibilityService service) {
        this.service = service;
    }

    public void shutdown() {
        executor.shutdownNow();
        screenshotCallbackExecutor.shutdownNow();
    }

    public void playPause() {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc == null) {
            Log.w(TAG, "YT playPause: no MediaController");
            return;
        }
        PlaybackState ps = mc.getPlaybackState();
        int state = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
        if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING) {
            mc.getTransportControls().pause();
            Log.i(TAG, "YT pause()");
        } else {
            mc.getTransportControls().play();
            Log.i(TAG, "YT play()");
        }
    }

    public void nextVideo() {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc != null) {
            mc.getTransportControls().skipToNext();
            Log.i(TAG, "YT skipToNext()");
        } else {
            Log.w(TAG, "YT nextVideo: no MediaController");
        }
    }

    public void prevVideo() {
        MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
        if (mc != null) {
            mc.getTransportControls().skipToPrevious();
            Log.i(TAG, "YT skipToPrevious()");
        } else {
            Log.w(TAG, "YT prevVideo: no MediaController");
        }
    }

    public void seekBy(int deltaSec) {
        executor.execute(() -> {
            MediaController mc = MediaNotificationListener.getControllerForPackage(service, PKG);
            if (mc == null) {
                Log.w(TAG, "YT seekBy: no MediaController");
                return;
            }
            PlaybackState ps = mc.getPlaybackState();
            int beforeState = ps != null ? ps.getState() : PlaybackState.STATE_NONE;
            long actions = ps != null ? ps.getActions() : 0L;
            long estPos = MediaNotificationListener.estimatePositionMs(ps);
            long dur = MediaNotificationListener.getDurationMs(mc);
            boolean wasPlaying = (beforeState == PlaybackState.STATE_PLAYING
                    || beforeState == PlaybackState.STATE_BUFFERING);

            if ((actions & PlaybackState.ACTION_SEEK_TO) != 0 && estPos > 0) {
                long target = estPos + deltaSec * 1000L;
                if (target < 0) target = 0;
                if (dur > 0 && target > dur) target = Math.max(0, dur - 1000L);
                mc.getTransportControls().seekTo(target);
                SystemClock.sleep(450);
                PlaybackState after = mc.getPlaybackState();
                int afterState = after != null ? after.getState() : -1;
                long afterPos = MediaNotificationListener.estimatePositionMs(after);
                if (wasPlaying && afterState == PlaybackState.STATE_PAUSED) {
                    mc.getTransportControls().play();
                    Log.i(TAG, "YT seekTo resumed playback after pause");
                }
                Log.i(TAG, "YT seekTo(" + target + ") delta=" + deltaSec + "s from=" + estPos
                        + " dur=" + dur + " state=" + beforeState + "->" + afterState
                        + " afterPos=" + afterPos);
                return;
            }

            // Fallback when estPos <= 0 or ACTION_SEEK_TO unavailable
            int steps = Math.max(1, Math.round(Math.abs(deltaSec) / 10f));
            boolean forward = deltaSec >= 0;
            for (int i = 0; i < steps; i++) {
                if (forward) {
                    mc.getTransportControls().fastForward();
                } else {
                    mc.getTransportControls().rewind();
                }
                if (i < steps - 1) {
                    SystemClock.sleep(160);
                }
            }
            if (wasPlaying) {
                SystemClock.sleep(220);
                PlaybackState after = mc.getPlaybackState();
                if (after != null && after.getState() == PlaybackState.STATE_PAUSED) {
                    mc.getTransportControls().play();
                    Log.i(TAG, "YT seekBy fallback resumed playback after pause");
                }
            }
            Log.i(TAG, "YT seekBy(" + deltaSec + "s) fastForward/rewind fallback steps=" + steps
                    + " beforeEstPos=" + estPos + " wasPlaying=" + wasPlaying);
        });
    }

    public void speedUp() {
        executor.execute(() -> changeSpeed(true, +1, -1f));
    }

    public void speedDown() {
        executor.execute(() -> changeSpeed(true, -1, -1f));
    }

    public void speedSet(float target) {
        executor.execute(() -> changeSpeed(false, 0, target));
    }

    private void changeSpeed(boolean relative, int deltaSteps, float targetSpeed) {
        Log.i(TAG, "YT changeSpeed start relative=" + relative + " delta=" + deltaSteps + " target=" + targetSpeed);

        // Step 1: Capture initial state
        Bitmap bmp0 = takeScreenshotBlocking(3000);
        if (bmp0 == null) {
            Log.e(TAG, "YT changeSpeed ABORT: initial takeScreenshot failed");
            return;
        }
        ScreenAnalyzer.SidebarState st0 = ScreenAnalyzer.analyze(bmp0);
        bmp0.recycle();
        Log.i(TAG, "YT initial: " + st0.summary);

        boolean openedSidebar = false;
        ScreenAnalyzer.SidebarState settingsSt = st0;

        if (!st0.open) {
            // Show OSD only if not already visible
            if (!st0.osdBottomVisible) {
                boolean okUp = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_UP);
                if (!okUp) {
                    Log.e(TAG, "YT changeSpeed ABORT: GLOBAL_ACTION_DPAD_UP returned false");
                    return;
                }
                SystemClock.sleep(500);
            }
            // Clamp right-most gear icon (設定)
            for (int i = 0; i < 12; i++) {
                if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT)) {
                    Log.e(TAG, "YT changeSpeed ABORT: GLOBAL_ACTION_DPAD_RIGHT returned false at i=" + i);
                    return;
                }
                SystemClock.sleep(70);
            }
            SystemClock.sleep(200);
            if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER)) {
                Log.e(TAG, "YT changeSpeed ABORT: GLOBAL_ACTION_DPAD_CENTER returned false");
                return;
            }
            SystemClock.sleep(750);
            openedSidebar = true;

            settingsSt = waitForSidebarState(true, false, 2);
            if (settingsSt == null) {
                Log.e(TAG, "YT changeSpeed ABORT: post-open screenshot failed");
                return;
            }
            Log.i(TAG, "YT after open settings: " + settingsSt.summary);
        }

        if (!settingsSt.isSettingsMenu || settingsSt.rowCount < 6 || settingsSt.focusedRow < 0) {
            Log.e(TAG, "YT changeSpeed ABORT: 設定 sidebar not detected cleanly (" + settingsSt.summary + ")");
            if (openedSidebar && settingsSt.open) {
                safeCloseFromVerifiedSidebar(true);
            }
            return;
        }

        // Wait: verify whether this is 設定 (rowCount typically 8 or 9)
        int speedRowOffset = settingsSt.rowCount - 5;
        int speedRow = settingsSt.firstRowIndex + speedRowOffset;
        Log.i(TAG, "YT navigating in settings: rowCount=" + settingsSt.rowCount
                + " first=" + settingsSt.firstRowIndex
                + " cur=" + settingsSt.focusedRow
                + " targetSpeedRow=" + speedRow
                + " cbBelow=" + settingsSt.hasCheckboxBelowFocused);

        int deltaRows = speedRow - settingsSt.focusedRow;
        int navAction = deltaRows > 0
                ? AccessibilityService.GLOBAL_ACTION_DPAD_DOWN
                : AccessibilityService.GLOBAL_ACTION_DPAD_UP;
        for (int i = 0; i < Math.abs(deltaRows); i++) {
            service.performGlobalAction(navAction);
            SystemClock.sleep(110);
        }
        SystemClock.sleep(200);
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER);
        SystemClock.sleep(600);

        // Verify 8-row 動画再生速度 submenu (retry if mid-fade animation)
        ScreenAnalyzer.SidebarState subSt = waitForSidebarState(false, true, 2);
        if (subSt == null) {
            Log.e(TAG, "YT changeSpeed ABORT: submenu screenshot failed");
            return;
        }
        Log.i(TAG, "YT submenu: " + subSt.summary);

        if (!subSt.isSpeedSubmenu || subSt.focusedRow < 0) {
            Log.e(TAG, "YT changeSpeed ABORT: expected 動画再生速度 submenu, got: " + subSt.summary);
            safeCloseFromVerifiedSidebar(subSt.open);
            return;
        }

        int curIdx = subSt.focusedRow - subSt.firstRowIndex;
        int targetIdx;
        if (relative) {
            targetIdx = Math.max(0, Math.min(SPEEDS.length - 1, curIdx + deltaSteps));
        } else {
            targetIdx = nearestSpeedIndex(targetSpeed);
        }
        int move = targetIdx - curIdx;
        Log.i(TAG, "YT speed submenu: curIdx=" + curIdx + "(" + SPEEDS[curIdx] + "x) -> targetIdx=" + targetIdx + "(" + SPEEDS[targetIdx] + "x) move=" + move);

        if (move != 0) {
            int moveAction = move > 0
                    ? AccessibilityService.GLOBAL_ACTION_DPAD_DOWN
                    : AccessibilityService.GLOBAL_ACTION_DPAD_UP;
            for (int i = 0; i < Math.abs(move); i++) {
                service.performGlobalAction(moveAction);
                SystemClock.sleep(110);
            }
            SystemClock.sleep(180);
        }

        // Confirm selection
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER);
        cachedSpeedIdx = targetIdx;
        SystemClock.sleep(450);

        // Verify we returned to 設定, then close Settings + OSD with screenshot verification
        ScreenAnalyzer.SidebarState afterSt = waitForSidebarState(true, false, 1);
        if (afterSt != null) {
            Log.i(TAG, "YT after select: " + afterSt.summary);
            if (afterSt.open) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                SystemClock.sleep(500);
                Bitmap chk = takeScreenshotBlocking(3000);
                if (chk != null) {
                    ScreenAnalyzer.SidebarState c = ScreenAnalyzer.analyze(chk);
                    chk.recycle();
                    Log.i(TAG, "YT after BACK#1: " + c.summary);
                    if (c.open || c.osdBottomVisible) {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                        SystemClock.sleep(450);
                    }
                }
                Log.i(TAG, "YT changeSpeed DONE -> " + SPEEDS[targetIdx] + "x");
                return;
            }
            if (afterSt.osdBottomVisible) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                Log.i(TAG, "YT changeSpeed DONE -> " + SPEEDS[targetIdx] + "x (BACK x 1)");
                return;
            }
        }
        Log.i(TAG, "YT changeSpeed DONE -> " + SPEEDS[targetIdx] + "x (already closed)");
    }

    /**
     * Takes a screenshot and retries if YouTube TV Cobalt is mid-fade animation
     * (e.g., focused card luma still ramping from ~154 to 241, or pBg settling to 15).
     */
    private ScreenAnalyzer.SidebarState waitForSidebarState(boolean wantSettings, boolean wantSpeed, int maxRetries) {
        ScreenAnalyzer.SidebarState last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            Bitmap bmp = takeScreenshotBlocking(3000);
            if (bmp == null) return last;
            ScreenAnalyzer.SidebarState st = ScreenAnalyzer.analyze(bmp);
            bmp.recycle();
            last = st;
            boolean ok = wantSettings
                    ? (st.isSettingsMenu && st.focusedRow >= 0 && st.panelBgLuma < 20f)
                    : (wantSpeed ? (st.isSpeedSubmenu && st.focusedRow >= 0 && st.panelBgLuma < 20f) : st.open);
            if (ok) return st;
            if (attempt < maxRetries) {
                Log.i(TAG, "YT mid-transition screenshot retry " + (attempt + 1) + ": " + st.summary);
                SystemClock.sleep(350);
            }
        }
        return last;
    }

    private void safeCloseFromVerifiedSidebar(boolean sidebarStillOpen) {
        if (!sidebarStillOpen) {
            return;
        }
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        SystemClock.sleep(300);
        Bitmap chk = takeScreenshotBlocking(2500);
        if (chk != null) {
            ScreenAnalyzer.SidebarState s = ScreenAnalyzer.analyze(chk);
            chk.recycle();
            if (s.open) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                SystemClock.sleep(250);
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            } else if (s.osdBottomVisible) {
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            }
        }
    }

    public Bitmap takeScreenshotBlocking(long timeoutMs) {
        return takeScreenshotBlocking(timeoutMs, true);
    }

    private Bitmap takeScreenshotBlocking(long timeoutMs, boolean allowRetry) {
        long now = SystemClock.uptimeMillis();
        long wait = MIN_SCREENSHOT_INTERVAL_MS - (now - lastScreenshotMs);
        if (wait > 0) {
            SystemClock.sleep(wait);
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Bitmap> out = new AtomicReference<>(null);
        AtomicInteger errCode = new AtomicInteger(0);

        service.takeScreenshot(Display.DEFAULT_DISPLAY, screenshotCallbackExecutor,
                new AccessibilityService.TakeScreenshotCallback() {
                    @Override
                    public void onSuccess(AccessibilityService.ScreenshotResult result) {
                        lastScreenshotMs = SystemClock.uptimeMillis();
                        HardwareBuffer hb = null;
                        Bitmap hw = null;
                        try {
                            hb = result.getHardwareBuffer();
                            ColorSpace cs = result.getColorSpace();
                            hw = Bitmap.wrapHardwareBuffer(hb, cs);
                            if (hw != null) {
                                Bitmap copy = hw.copy(Bitmap.Config.ARGB_8888, false);
                                out.set(copy);
                            }
                        } catch (Throwable t) {
                            Log.e(TAG, "takeScreenshot convert failed: " + t.getMessage(), t);
                        } finally {
                            if (hw != null) hw.recycle();
                            if (hb != null) hb.close();
                            latch.countDown();
                        }
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        errCode.set(errorCode);
                        lastScreenshotMs = SystemClock.uptimeMillis();
                        latch.countDown();
                    }
                });

        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.e(TAG, "takeScreenshot timed out after " + timeoutMs + "ms");
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }

        Bitmap bmp = out.get();
        if (bmp == null) {
            int ec = errCode.get();
            Log.w(TAG, "takeScreenshot failed errorCode=" + ec);
            if (allowRetry && ec == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                SystemClock.sleep(600);
                return takeScreenshotBlocking(timeoutMs, false);
            }
        }
        return bmp;
    }

    private static int nearestSpeedIndex(float s) {
        int best = 3; // 1.0x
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
}
