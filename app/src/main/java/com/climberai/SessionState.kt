package com.climberai

import android.content.Context

object SessionState {
    private const val PREFS = "climber_session"
    const val AWAITING_TARGET = "awaiting_target"
    const val PENDING_PACKAGE = "pending_package"
    const val TARGET_PACKAGE = "target_package"
    const val LOCKED = "locked"
    const val LEARNING = "learning"
    const val START_PENDING = "start_pending"
    const val COUNTDOWN_DONE = "countdown_done"
    const val COUNTDOWN_REMAINING = "countdown_remaining"
    const val CAPTURE_ACTIVE = "capture_active"
    const val CONTROL_MODE = "control_mode"
    const val VIDEO_MODE = "video"
    const val VIDEO_PLAYBACK_READY = "video_playback_ready"
    const val VIDEO_PLAYBACK_PENDING = "video_playback_pending"
    const val VIDEO_PLAYBACK_ACTIVE = "video_playback_active"
    const val VIDEO_PLAYBACK_PROGRESS = "video_playback_progress"
    const val CAPTURE_SIZE = "capture_size"
    const val ACTIVE_WINDOW_PACKAGE = "active_window_package"
    const val LAST_FOREGROUND_APP = "last_foreground_app"
    const val LAST_ACCESSIBILITY_PACKAGE = "last_accessibility_package"
    const val ACCESSIBILITY_EVENT_COUNT = "accessibility_event_count"
    const val STATUS = "status"
    const val SCENE_STATUS = "scene_status"
    const val SCENE_PLAYER = "scene_player"
    const val SCENE_HAMMER = "scene_hammer"
    const val SCENE_SUPPORT = "scene_support"
    const val SCENE_ORIENTATION = "scene_orientation"
    const val SCENE_REWARD = "scene_reward"
    // GESTURE_COUNT counts gestures accepted by Android, not player movement.
    const val GESTURE_COUNT = "gesture_count"
    const val COMPLETED_GESTURES = "completed_gestures"
    const val CANCELLED_GESTURES = "cancelled_gestures"
    const val LAST_GESTURE_COORDS = "last_gesture_coords"
    const val LAST_GESTURE_RESULT = "last_gesture_result"
    const val LAST_GESTURE_AT = "last_gesture_at"
    const val FRAME_COUNT = "frame_count"

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isLocked(context: Context) = prefs(context).getBoolean(LOCKED, false)
    fun isLearning(context: Context) = prefs(context).getBoolean(LEARNING, false)
    fun isCaptureActive(context: Context) = prefs(context).getBoolean(CAPTURE_ACTIVE, false)
    fun target(context: Context) = prefs(context).getString(TARGET_PACKAGE, null)
}
