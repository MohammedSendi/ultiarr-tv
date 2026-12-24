package org.jellyfin.androidtv.ui.playback

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.jellyfin.androidtv.preference.UserSettingPreferences
import org.koin.java.KoinJavaComponent
import kotlin.math.abs

// Added by the ultiarr fork: while a video plays with the controls hidden, left and right skip at once and a small
// note says how far. Presses made in quick succession add up, the same way the player itself adds them up.

private const val NOTE_TAG = "ultiarr-seek-note"
private const val NOTE_MS = 1100L

private val handler = Handler(Looper.getMainLooper())
private var total = 0L
private var startedAt = 0L
private var reset: Runnable? = null

/** Returns false when the video cannot be skipped through right now, so the caller keeps its usual behaviour. */
fun CustomPlaybackOverlayFragment.quickSeek(forward: Boolean): Boolean {
	val controller = KoinJavaComponent.get<PlaybackControllerContainer>(PlaybackControllerContainer::class.java).playbackController ?: return false
	if (!controller.canSeek() || controller.isLiveTv) return false
	val root = binding?.root as? ViewGroup ?: return false

	val prefs = KoinJavaComponent.get<UserSettingPreferences>(UserSettingPreferences::class.java)
	val step = if (forward) prefs[UserSettingPreferences.skipForwardLength] else -prefs[UserSettingPreferences.skipBackLength]

	if (total == 0L) startedAt = controller.currentPosition
	total += step
	if (forward) controller.fastForward() else controller.rewind()
	// The key handler asked for the controls before it got here; the skip should not bring them up.
	leanbackOverlayFragment.setShouldShowOverlay(false)

	val duration = controller.duration
	val target = (startedAt + total).coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
	val seconds = abs(total) / 1000
	val amount = if (seconds >= 60) "${seconds / 60}m ${seconds % 60}s".removeSuffix(" 0s") else "${seconds}s"
	showNote(root, "${if (total >= 0) "+" else "−"}$amount   ${clock(target)}", total >= 0)

	reset?.let(handler::removeCallbacks)
	reset = Runnable {
		total = 0
		root.findViewWithTag<View>(NOTE_TAG)?.let(root::removeView)
	}.also { handler.postDelayed(it, NOTE_MS) }
	return true
}

private fun clock(ms: Long): String {
	val s = ms / 1000
	return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private fun showNote(root: ViewGroup, text: String, right: Boolean) {
	val density = root.resources.displayMetrics.density
	fun dp(value: Int) = (value * density).toInt()

	val note = root.findViewWithTag<TextView>(NOTE_TAG) ?: TextView(root.context).apply {
		tag = NOTE_TAG
		setTextColor(Color.WHITE)
		setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
		setPadding(dp(20), dp(12), dp(20), dp(12))
		background = GradientDrawable().apply {
			cornerRadius = dp(28).toFloat()
			setColor(Color.argb(190, 16, 16, 20))
		}
		isFocusable = false
		root.addView(this)
	}
	note.text = text
	note.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
		gravity = Gravity.CENTER_VERTICAL or (if (right) Gravity.END else Gravity.START)
		marginStart = dp(64)
		marginEnd = dp(64)
	}
}
