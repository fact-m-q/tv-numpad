package com.tvnumpad;

import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.util.Log;

import java.util.Collections;
import java.util.List;

public class MediaNotificationListener extends NotificationListenerService {
    private static final String TAG = "TvNumpad";

    public static ComponentName getComponentName(Context context) {
        return new ComponentName(context, MediaNotificationListener.class);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "MediaNotificationListener connected");
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        Log.i(TAG, "MediaNotificationListener disconnected");
    }

    public static List<MediaController> getActiveSessions(Context context) {
        try {
            MediaSessionManager mgr = (MediaSessionManager) context.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (mgr == null) {
                return Collections.emptyList();
            }
            return mgr.getActiveSessions(getComponentName(context));
        } catch (SecurityException e) {
            Log.e(TAG, "getActiveSessions SecurityException (is NotificationListener enabled?): " + e.getMessage());
            return Collections.emptyList();
        } catch (Exception e) {
            Log.e(TAG, "getActiveSessions failed: " + e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    public static MediaController getControllerForPackage(Context context, String targetPackage) {
        if (targetPackage == null || targetPackage.isEmpty()) {
            return null;
        }
        List<MediaController> controllers = getActiveSessions(context);
        MediaController fallback = null;
        for (MediaController mc : controllers) {
            if (!targetPackage.equals(mc.getPackageName())) {
                continue;
            }
            PlaybackState ps = mc.getPlaybackState();
            if (ps != null && isActivePlaybackState(ps.getState())) {
                return mc;
            }
            if (fallback == null) {
                fallback = mc;
            }
        }
        return fallback;
    }

    public static MediaController getBestController(Context context, String foregroundPackage) {
        MediaController fg = getControllerForPackage(context, foregroundPackage);
        if (fg != null) {
            return fg;
        }
        List<MediaController> controllers = getActiveSessions(context);
        MediaController paused = null;
        for (MediaController mc : controllers) {
            PlaybackState ps = mc.getPlaybackState();
            if (ps != null) {
                int s = ps.getState();
                if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                    return mc;
                }
                if (s == PlaybackState.STATE_PAUSED && paused == null) {
                    paused = mc;
                }
            }
        }
        if (paused != null) {
            return paused;
        }
        return controllers.isEmpty() ? null : controllers.get(0);
    }

    public static boolean isActivePlaybackState(int state) {
        return state == PlaybackState.STATE_PLAYING
                || state == PlaybackState.STATE_PAUSED
                || state == PlaybackState.STATE_BUFFERING
                || state == PlaybackState.STATE_FAST_FORWARDING
                || state == PlaybackState.STATE_REWINDING;
    }

    public static long estimatePositionMs(PlaybackState state) {
        if (state == null) {
            return -1L;
        }
        long pos = state.getPosition();
        if (pos < 0) {
            return -1L;
        }
        if (state.getState() == PlaybackState.STATE_PLAYING && state.getLastPositionUpdateTime() > 0) {
            long elapsed = SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime();
            float speed = state.getPlaybackSpeed();
            if (elapsed > 0 && speed > 0f) {
                pos += (long) (elapsed * speed);
            }
        }
        return pos;
    }

    public static long getDurationMs(MediaController mc) {
        if (mc == null) {
            return -1L;
        }
        MediaMetadata meta = mc.getMetadata();
        if (meta == null) {
            return -1L;
        }
        long dur = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
        return dur > 0 ? dur : -1L;
    }
}
