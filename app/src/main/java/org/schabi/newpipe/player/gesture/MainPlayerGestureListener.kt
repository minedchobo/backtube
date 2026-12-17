package org.schabi.newpipe.player.gesture

import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.widget.ProgressBar
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import kotlin.math.abs
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.ktx.AnimationType
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.helper.AudioReactor
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.ui.MainPlayerUi
import org.schabi.newpipe.util.ThemeHelper.getAndroidDimenPx

/**
 * GestureListener for the player
 *
 * While [BasePlayerGestureListener] contains the logic behind the single gestures
 * this class focuses on the visual aspect like hiding and showing the controls or changing
 * volume/brightness during scrolling for specific events.
 */
class MainPlayerGestureListener(
    private val playerUi: MainPlayerUi
) : BasePlayerGestureListener(playerUi), OnTouchListener {
    private var isMoving = false
    /** 귤튜브: 전체 화면에서 아래로 끌기 시작하면 (유튜브처럼) 놓을 때 전체 화면을 풂 — 밝기·음량은 위로 끌 때만 */
    private var exitDrag = false
    private var exitStartY = 0f
    /** 귤튜브: 꾹 누르는 동안 2배속 (손 떼면 원래 속도) */
    private var boostFrom = -1f
    /**
     * 귤튜브: 2배속 고정 — 꾹 누른 채 아래로 당기면 손을 떼도 2배속 그대로 (쇼츠와 같게).
     * 예전엔 아래로 당기면 영상이 작아지면서 2배속도 풀렸음. 풀기: '2x' 표시를 누르거나 다시 꾹.
     */
    private var boostLocked = false
    private var downRawY = 0f

    override fun onLongPress(e: MotionEvent) {
        if (boostLocked) {
            // 고정된 2배속에서 다시 꾹 → 풀기
            unlockBoost()
            binding.root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            return
        }
        if (isMoving || player.playQueue == null || playerUi.isSomePopupMenuVisible) return
        boostFrom = player.playbackSpeed
        player.setPlaybackSpeed(2f)
        // 누르고 있는 동안은 아래로 끌어도 영상이 작아지지 않게 (바깥 화면이 끌기를 가로채지 않음)
        binding.root.parent?.requestDisallowInterceptTouchEvent(true)
        binding.root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        showBoostPill()
    }

    private fun lockBoost() {
        boostLocked = true
        binding.root.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        pill?.text = "2x  ▶▶  고정됨 · 눌러서 풀기"
        android.widget.Toast.makeText(binding.root.context, "2배속으로 고정했어요", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun unlockBoost() {
        if (!boostLocked) return
        boostLocked = false
        // 그 사이 사용자가 속도를 직접 바꿨으면 그대로 둠
        if (boostFrom > 0f && player.playbackSpeed == 2f) player.setPlaybackSpeed(boostFrom)
        boostFrom = -1f
        hideBoostPill()
    }

    /** 영상 위쪽 가운데 작은 '2x ▶▶' 표시 (누르고 있는 동안만) */
    private var pill: android.widget.TextView? = null
    private fun showBoostPill() {
        val root = binding.root as? android.widget.RelativeLayout ?: return
        val c = root.context
        val d = c.resources.displayMetrics.density
        val t = pill ?: android.widget.TextView(c).apply {
            text = "2x  ▶▶"
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x99000000.toInt()); cornerRadius = 16 * d
            }
            setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
            elevation = 20 * d
        }.also { pill = it }
        t.text = "2x  ▶▶"
        t.setOnClickListener { unlockBoost() }
        if (t.parent == null) {
            root.addView(t, android.widget.RelativeLayout.LayoutParams(-2, -2).apply {
                addRule(android.widget.RelativeLayout.ALIGN_PARENT_TOP)
                addRule(android.widget.RelativeLayout.CENTER_HORIZONTAL)
                topMargin = (14 * d).toInt()
            })
        }
        t.animate().cancel(); t.alpha = 0f; t.animate().alpha(1f).setDuration(120).start()
    }

    private fun hideBoostPill() {
        val t = pill ?: return
        t.animate().cancel()
        t.animate().alpha(0f).setDuration(150).withEndAction { (t.parent as? android.view.ViewGroup)?.removeView(t) }.start()
    }

    private fun endBoost() {
        if (boostFrom <= 0f || boostLocked) return
        hideBoostPill()
        player.setPlaybackSpeed(boostFrom)
        boostFrom = -1f
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        super.onTouch(v, event)
        if (event.action == MotionEvent.ACTION_DOWN) downRawY = event.rawY
        if (event.action == MotionEvent.ACTION_MOVE && boostFrom > 0f && !boostLocked) {
            v.parent?.requestDisallowInterceptTouchEvent(true)
            binding.root.parent?.requestDisallowInterceptTouchEvent(true)
            if (event.rawY - downRawY > 56 * v.resources.displayMetrics.density) lockBoost()
        }
        if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) endBoost()
        if (event.action == MotionEvent.ACTION_UP && isMoving) {
            isMoving = false
            onScrollEnd(event)
        }
        if (event.action == MotionEvent.ACTION_CANCEL && exitDrag) {
            exitDrag = false
            isMoving = false
            binding.surfaceView.animate().translationY(0f).setDuration(180).start()
        }
        return when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                v.parent?.requestDisallowInterceptTouchEvent(playerUi.isFullscreen || (boostFrom > 0f && !boostLocked))
                true
            }

            MotionEvent.ACTION_UP -> {
                v.parent?.requestDisallowInterceptTouchEvent(false)
                false
            }

            else -> true
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (DEBUG) {
            Log.d(TAG, "onSingleTapConfirmed() called with: e = [$e]")
        }

        if (isDoubleTapping) {
            return true
        }
        super.onSingleTapConfirmed(e)

        if (player.currentState != Player.STATE_BLOCKED) {
            onSingleTap()
        }
        return true
    }

    private fun onScrollVolume(distanceY: Float) {
        val bar: ProgressBar = binding.volumeProgressBar
        val audioReactor: AudioReactor = player.audioReactor

        // If we just started sliding, change the progress bar to match the system volume
        if (!binding.volumeRelativeLayout.isVisible) {
            val volumePercent: Float = audioReactor.volume / audioReactor.maxVolume.toFloat()
            bar.progress = (volumePercent * bar.max).toInt()
        }

        // Update progress bar
        binding.volumeProgressBar.incrementProgressBy(distanceY.toInt())

        // Update volume
        val currentProgressPercent: Float = bar.progress / bar.max.toFloat()
        val currentVolume = (audioReactor.maxVolume * currentProgressPercent).toInt()
        audioReactor.volume = currentVolume
        if (DEBUG) {
            Log.d(TAG, "onScroll().volumeControl, currentVolume = $currentVolume")
        }

        // Update player center image
        binding.volumeImageView.setImageDrawable(
            AppCompatResources.getDrawable(
                player.context,
                when {
                    currentProgressPercent <= 0 -> R.drawable.ic_volume_off
                    currentProgressPercent < 0.25 -> R.drawable.ic_volume_mute
                    currentProgressPercent < 0.75 -> R.drawable.ic_volume_down
                    else -> R.drawable.ic_volume_up
                }
            )
        )

        // Make sure the correct layout is visible
        if (!binding.volumeRelativeLayout.isVisible) {
            binding.volumeRelativeLayout.animate(true, 200, AnimationType.SCALE_AND_ALPHA)
        }
        binding.brightnessRelativeLayout.isVisible = false
    }

    private fun onScrollBrightness(distanceY: Float) {
        val parent: AppCompatActivity = playerUi.parentActivity.orElse(null) ?: return
        val window = parent.window
        val layoutParams = window.attributes
        val bar: ProgressBar = binding.brightnessProgressBar

        // Update progress bar
        val oldBrightness = layoutParams.screenBrightness
        bar.progress = (bar.max * oldBrightness.coerceIn(0f, 1f)).toInt()
        bar.incrementProgressBy(distanceY.toInt())

        // Update brightness
        val currentProgressPercent = bar.progress.toFloat() / bar.max
        layoutParams.screenBrightness = currentProgressPercent
        window.attributes = layoutParams

        // Save current brightness level
        PlayerHelper.setScreenBrightness(parent, currentProgressPercent)
        if (DEBUG) {
            Log.d(
                TAG,
                "onScroll().brightnessControl, " +
                    "currentBrightness = " + currentProgressPercent
            )
        }

        // Update player center image
        binding.brightnessImageView.setImageDrawable(
            AppCompatResources.getDrawable(
                player.context,
                when {
                    currentProgressPercent < 0.25 -> R.drawable.ic_brightness_low
                    currentProgressPercent < 0.75 -> R.drawable.ic_brightness_medium
                    else -> R.drawable.ic_brightness_high
                }
            )
        )

        // Make sure the correct layout is visible
        if (!binding.brightnessRelativeLayout.isVisible) {
            binding.brightnessRelativeLayout.animate(true, 200, AnimationType.SCALE_AND_ALPHA)
        }
        binding.volumeRelativeLayout.isVisible = false
    }

    override fun onScrollEnd(event: MotionEvent) {
        super.onScrollEnd(event)
        if (exitDrag) {
            exitDrag = false
            val dy = event.rawY - exitStartY
            binding.surfaceView.animate().translationY(0f).setDuration(180).start()
            // 전체 화면 풀기 버튼과 똑같이 (가로로 보던 거면 세로로 돌아감)
            if (dy > binding.root.height * 0.12f && playerUi.isFullscreen) binding.screenRotationButton.performClick()
            return
        }
        if (binding.volumeRelativeLayout.isVisible) {
            binding.volumeRelativeLayout.animate(false, 200, AnimationType.SCALE_AND_ALPHA, 200)
        }
        if (binding.brightnessRelativeLayout.isVisible) {
            binding.brightnessRelativeLayout.animate(false, 200, AnimationType.SCALE_AND_ALPHA, 200)
        }
    }

    override fun onScroll(
        initialEvent: MotionEvent?,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        if (initialEvent == null || !playerUi.isFullscreen) {
            return false
        }

        // Calculate heights of status and navigation bars
        val statusBarHeight = getAndroidDimenPx(player.context, "status_bar_height")
        val navigationBarHeight = getAndroidDimenPx(player.context, "navigation_bar_height")

        // Do not handle this event if initially it started from status or navigation bars
        val isTouchingStatusBar = initialEvent.y < statusBarHeight
        val isTouchingNavigationBar = initialEvent.y > (binding.root.height - navigationBarHeight)
        if (isTouchingStatusBar || isTouchingNavigationBar) {
            return false
        }

        val insideThreshold = abs(movingEvent.y - initialEvent.y) <= MOVEMENT_THRESHOLD
        if (
            !isMoving && (insideThreshold || abs(distanceX) > abs(distanceY)) ||
            player.currentState == Player.STATE_COMPLETED
        ) {
            return false
        }

        if (!isMoving) {
            // 처음 움직인 쪽으로 정함: 아래 = 전체 화면 풀기, 위 = 밝기·음량
            exitDrag = movingEvent.y > initialEvent.y
            exitStartY = initialEvent.rawY
        }
        isMoving = true

        if (exitDrag) {
            // 영상이 손가락을 조금 따라 내려옴 (놓으면 제자리로, 충분히 끌었으면 전체 화면이 풀림)
            val dy = (movingEvent.rawY - exitStartY).coerceAtLeast(0f)
            binding.surfaceView.translationY = minOf(dy * 0.4f, binding.root.height * 0.15f)
            return true
        }

        // -- Brightness and Volume control --
        if (getDisplayHalfPortion(initialEvent) == DisplayPortion.RIGHT_HALF) {
            when (PlayerHelper.getActionForRightGestureSide(player.context)) {
                player.context.getString(R.string.volume_control_key) ->
                    onScrollVolume(distanceY)

                player.context.getString(R.string.brightness_control_key) ->
                    onScrollBrightness(distanceY)
            }
        } else {
            when (PlayerHelper.getActionForLeftGestureSide(player.context)) {
                player.context.getString(R.string.volume_control_key) ->
                    onScrollVolume(distanceY)

                player.context.getString(R.string.brightness_control_key) ->
                    onScrollBrightness(distanceY)
            }
        }

        return true
    }

    override fun getDisplayPortion(e: MotionEvent): DisplayPortion {
        return when {
            e.x < binding.root.width / 3.0 -> DisplayPortion.LEFT
            e.x > binding.root.width * 2.0 / 3.0 -> DisplayPortion.RIGHT
            else -> DisplayPortion.MIDDLE
        }
    }

    override fun getDisplayHalfPortion(e: MotionEvent): DisplayPortion {
        return when {
            e.x < binding.root.width / 2.0 -> DisplayPortion.LEFT_HALF
            else -> DisplayPortion.RIGHT_HALF
        }
    }

    companion object {
        private val TAG = MainPlayerGestureListener::class.java.simpleName
        private val DEBUG = MainActivity.DEBUG
        private const val MOVEMENT_THRESHOLD = 40
    }
}
