package org.schabi.newpipe.player.event

import android.app.Service
import android.content.Context
import android.os.Handler
import android.util.Log
import android.view.*
import org.schabi.newpipe.ktx.AnimationType
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.player.PlayerService
import org.schabi.newpipe.player.Player
import org.schabi.newpipe.player.PlayerGestureController
import org.schabi.newpipe.player.PlayerPlaybackState
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.player.helper.PlayerHelper.MinimizeGestureMode
import org.schabi.newpipe.player.helper.PlayerHelper.savePopupPositionAndSizeToPrefs
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Base gesture handling for [Player]
 *
 * This class contains the logic for the player gestures like View preparations
 * and provides some abstract methods to make it easier separating the logic from the UI.
 */
abstract class BasePlayerGestureListener(
    @JvmField
    protected val player: Player,
    @JvmField
    protected val service: Service
) : GestureDetector.SimpleOnGestureListener(), View.OnTouchListener {

    /** Owns the gesture detector, the swipe overlays and the pinch-zoom state. */
    @JvmField
    protected val gestureController: PlayerGestureController = player.gestureController

    private val scaleGestureDetector = ScaleGestureDetector(
        service,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!gestureController.isPinchToZoomEnabled || player.popupPlayerSelected()) return false
                isPinchingInMain = true
                suppressMainGestureUntilUp = true
                gestureController.onPinchZoomStart(detector.focusX, detector.focusY)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                gestureController.onPinchZoom(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                gestureController.onPinchZoomEnd()
                isPinchingInMain = false
            }
        }
    )

    // ///////////////////////////////////////////////////////////////////
    // Abstract methods for VIDEO and POPUP
    // ///////////////////////////////////////////////////////////////////

    abstract fun onDoubleTap(event: MotionEvent, portion: DisplayPortion)

    abstract fun onSingleTap(playerType: PlayerService.PlayerType)

    abstract fun onScroll(
        playerType: PlayerService.PlayerType,
        portion: DisplayPortion,
        initialEvent: MotionEvent,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    )

    abstract fun onScrollEnd(playerType: PlayerService.PlayerType, event: MotionEvent)

    // ///////////////////////////////////////////////////////////////////
    // Abstract methods for POPUP (exclusive)
    // ///////////////////////////////////////////////////////////////////

    abstract fun onPopupResizingStart()

    abstract fun onPopupResizingEnd()

    private var initialPopupX: Int = -1
    private var initialPopupY: Int = -1

    private var isMovingInMain = false
    private var isPinchingInMain = false
    private var suppressMainGestureUntilUp = false
    private var isMovingInPopup = false
    private var isResizing = false

    private val tossFlingVelocity = PlayerHelper.getTossFlingVelocity()

    // [popup] initial coordinates and distance between fingers
    private var initPointerDistance = -1.0
    private var initFirstPointerX = -1f
    private var initFirstPointerY = -1f
    private var initSecPointerX = -1f
    private var initSecPointerY = -1f

    // ///////////////////////////////////////////////////////////////////
    // onTouch implementation
    // ///////////////////////////////////////////////////////////////////

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (player.isScreenLocked) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                player.showUnlockButtonTemporarily()
            }
            return true
        }
        return if (player.popupPlayerSelected()) {
            onTouchInPopup(v, event)
        } else {
            onTouchInMain(v, event)
        }
    }

    private var velocityTracker: VelocityTracker? = null

    /** True while the current main-player touch stream is claimed by the player itself. */
    private var mainStreamClaimed = false
    /** Whether the current gesture may be handed back to the sheet as the page-minimize drag. */
    private var mainStreamMinimizeAllowed = false
    /** Whether that down-drag minimizes while in fullscreen as well. */
    private var mainStreamMinimizeInFullscreen = false
    /** Where the ACTION_DOWN landed, used to hand the stream back to the bottom sheet. */
    private var mainStreamDownX = 0f
    private var mainStreamDownY = 0f
    private var mainStreamDownPortion = DisplayPortion.MIDDLE

    private fun onTouchInMain(v: View, event: MotionEvent): Boolean {
        if (gestureController.isPinchToZoomEnabled &&
            event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        ) {
            // GestureDetector does not receive multi-pointer events below, so explicitly cancel
            // its pending long-press callback before it can enable speed-up during a pinch.
            val cancelEvent = MotionEvent.obtain(event)
            cancelEvent.action = MotionEvent.ACTION_CANCEL
            gestureController.gestureDetector.onTouchEvent(cancelEvent)
            cancelEvent.recycle()
            if (gestureController.longPressSpeedingEnabled) {
                stopLongPressSpeeding()
            }
        }
        if (gestureController.isPinchToZoomEnabled) {
            scaleGestureDetector.onTouchEvent(event)
        }
        if (!isPinchingInMain && !suppressMainGestureUntilUp && event.pointerCount == 1) {
            gestureController.gestureDetector.onTouchEvent(event)
        }

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                velocityTracker?.clear()
                velocityTracker = velocityTracker ?: VelocityTracker.obtain()
                velocityTracker?.addMovement(event)

                // Claim the touch stream from the ancestors (the bottom sheet) immediately on
                // DOWN instead of frame-by-frame afterwards. Otherwise a fast swipe whose first
                // move already exceeds the sheet's touch slop is intercepted by the sheet before
                // we ever get a chance to disallow it - which made the swipe-up-fullscreen
                // gesture silently fail ("no reaction") or even turn into the minimize gesture.
                // Swipe-down-to-minimize fully disabled also needs the claim, otherwise the
                // sheet would keep collapsing the page on a down-drag over the player.
                val minimizeGestureMode = PlayerHelper.getMinimizeGestureMode(player.context)
                mainStreamMinimizeAllowed = minimizeGestureMode != MinimizeGestureMode.MINIMIZE_GESTURE_NONE
                mainStreamMinimizeInFullscreen =
                    minimizeGestureMode == MinimizeGestureMode.MINIMIZE_GESTURE_FULLSCREEN_AND_NON_FULLSCREEN
                mainStreamClaimed = player.isFullscreen
                    || gestureController.isFullscreenGestureEnabled
                    || minimizeGestureMode != MinimizeGestureMode.MINIMIZE_GESTURE_NON_FULLSCREEN
                mainStreamDownX = event.x
                mainStreamDownY = event.y
                mainStreamDownPortion = getDisplayPortion(event)
                v.parent.requestDisallowInterceptTouchEvent(mainStreamClaimed)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPinchingInMain) return true
                velocityTracker?.addMovement(event)

                // Hand the stream back to the bottom sheet as soon as the drag is decisively
                // downward: that is the page-minimize gesture, which the sheet is allowed to take
                // over. Handing it back is what keeps swipe-down-to-minimize working even though
                // we claimed the touch on DOWN. Everything else (upwards or short flicks) stays
                // with the player. In fullscreen, where the same finger could be driving volume,
                // brightness or seeking, only the middle third is offered to the sheet and only
                // when minimizing there is what the user asked for.
                if (mainStreamClaimed && mainStreamMinimizeAllowed) {
                    val travelDown = event.y - mainStreamDownY
                    val belongsToSheet = if (player.isFullscreen) {
                        !gestureController.isZoomed
                            && mainStreamMinimizeInFullscreen
                            && mainStreamDownPortion == DisplayPortion.MIDDLE
                            && travelDown >= RELINQUISH_DOWN_TRAVEL_PX
                            && travelDown > abs(event.x - mainStreamDownX)
                    } else {
                        event.pointerCount > 1 || travelDown >= RELINQUISH_DOWN_TRAVEL_PX
                    }
                    if (belongsToSheet) {
                        mainStreamClaimed = false
                        v.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.parent.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.recycle()
                velocityTracker = null
                mainStreamClaimed = false
                mainStreamMinimizeAllowed = false
                mainStreamMinimizeInFullscreen = false

                if (isPinchingInMain) {
                    gestureController.onPinchZoomEnd()
                    isPinchingInMain = false
                    suppressMainGestureUntilUp = false
                    return true
                }

                suppressMainGestureUntilUp = false

                if (isMovingInMain) {
                    isMovingInMain = false
                    onScrollEnd(PlayerService.PlayerType.VIDEO, event)
                } else if (gestureController.longPressSpeedingEnabled) {
                    stopLongPressSpeeding()
                }
            }
        }

        return true
    }

    private fun onTouchInPopup(v: View, event: MotionEvent): Boolean {
        gestureController.gestureDetector.onTouchEvent(event)
        if (event.pointerCount == 2 && !isMovingInPopup && !isResizing) {
            if (DEBUG) {
                Log.d(TAG, "onTouch() 2 finger pointer detected, enabling resizing.")
            }
            onPopupResizingStart()

            // record coordinates of fingers
            initFirstPointerX = event.getX(0)
            initFirstPointerY = event.getY(0)
            initSecPointerX = event.getX(1)
            initSecPointerY = event.getY(1)
            // record distance between fingers
            initPointerDistance = hypot(
                initFirstPointerX - initSecPointerX.toDouble(),
                initFirstPointerY - initSecPointerY.toDouble()
            )

            isResizing = true
        }
        if (event.action == MotionEvent.ACTION_MOVE && !isMovingInPopup && isResizing) {
            if (DEBUG) {
                Log.d(
                    TAG,
                    "onTouch() ACTION_MOVE > v = [$v], e1.getRaw =" +
                        "[${event.rawX}, ${event.rawY}]"
                )
            }
            return handleMultiDrag(event)
        }
        if (event.action == MotionEvent.ACTION_UP) {
            if (DEBUG) {
                Log.d(
                    TAG,
                    "onTouch() ACTION_UP > v = [$v], e1.getRaw =" +
                        " [${event.rawX}, ${event.rawY}]"
                )
            }
            if (isMovingInPopup) {
                isMovingInPopup = false
                onScrollEnd(PlayerService.PlayerType.POPUP, event)
            }
            if (isResizing) {
                isResizing = false

                initPointerDistance = (-1).toDouble()
                initFirstPointerX = (-1).toFloat()
                initFirstPointerY = (-1).toFloat()
                initSecPointerX = (-1).toFloat()
                initSecPointerY = (-1).toFloat()

                onPopupResizingEnd()
                player.changeState(player.currentState)
            }
            if (!player.isPopupClosing) {
                savePopupPositionAndSizeToPrefs(player)
            }
        }

        v.performClick()
        return true
    }

    private fun handleMultiDrag(event: MotionEvent): Boolean {
        if (initPointerDistance != -1.0 && event.pointerCount == 2) {
            // get the movements of the fingers
            val firstPointerMove = hypot(
                event.getX(0) - initFirstPointerX.toDouble(),
                event.getY(0) - initFirstPointerY.toDouble()
            )
            val secPointerMove = hypot(
                event.getX(1) - initSecPointerX.toDouble(),
                event.getY(1) - initSecPointerY.toDouble()
            )

            // minimum threshold beyond which pinch gesture will work
            val minimumMove = ViewConfiguration.get(service).scaledTouchSlop

            if (max(firstPointerMove, secPointerMove) > minimumMove) {
                // calculate current distance between the pointers
                val currentPointerDistance = hypot(
                    event.getX(0) - event.getX(1).toDouble(),
                    event.getY(0) - event.getY(1).toDouble()
                )

                val popupWidth = player.popupLayoutParams!!.width.toDouble()
                // change co-ordinates of popup so the center stays at the same position
                val newWidth = popupWidth * currentPointerDistance / initPointerDistance
                initPointerDistance = currentPointerDistance
                player.popupLayoutParams!!.x += ((popupWidth - newWidth) / 2.0).toInt()

                player.checkPopupPositionBounds()
                player.updateScreenSize()
                player.changePopupSize(min(player.screenWidth.toDouble(), newWidth).toInt())
                return true
            }
        }
        return false
    }

    // ///////////////////////////////////////////////////////////////////
    // Simple gestures
    // ///////////////////////////////////////////////////////////////////

    override fun onDown(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onDown called with e = [$e]")

        if (isDoubleTapping && isDoubleTapEnabled) {
            doubleTapControls?.onDoubleTapProgressDown(getDisplayPortion(e))
            return true
        }

        return if (player.popupPlayerSelected())
            onDownInPopup(e)
        else
            true
    }

    private fun onDownInPopup(e: MotionEvent): Boolean {
        // Fix popup position when the user touch it, it may have the wrong one
        // because the soft input is visible (the draggable area is currently resized).
        player.updateScreenSize()
        player.checkPopupPositionBounds()
        player.popupLayoutParams?.let {
            initialPopupX = it.x
            initialPopupY = it.y
        }
        return super.onDown(e)
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onDoubleTap called with e = [$e]")

        if (!player.popupPlayerSelected() && gestureController.isZoomed) {
            gestureController.animateResetZoom()
            return true
        }

        onDoubleTap(e, getDisplayPortion(e))
        return true
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (DEBUG)
            Log.d(TAG, "onSingleTapConfirmed() called with: e = [$e]")

        if (isDoubleTapping)
            return true

        if (player.popupPlayerSelected()) {
            if (player.exoPlayerIsNull())
                return false

            onSingleTap(PlayerService.PlayerType.POPUP)
            return true
        } else {
            super.onSingleTapConfirmed(e)
            if (player.currentState == PlayerPlaybackState.BLOCKED)
                return true

            onSingleTap(PlayerService.PlayerType.VIDEO)
        }
        return true
    }

    private var speedBeforeLongPress = 1f
    private var longPressSpeed = 1f

    override fun onLongPress(e: MotionEvent) {
        if (player.popupPlayerSelected()) {
            player.updateScreenSize()
            player.checkPopupPositionBounds()
            player.changePopupSize(player.screenWidth.toInt())
        } else {
            gestureController.longPressSpeedingEnabled = true
            speedBeforeLongPress = player.playbackSpeed
            player.playbackSpeed = speedBeforeLongPress * gestureController.longPressSpeedingFactor
            longPressSpeed = player.playbackSpeed
            val display = gestureController.swipeSpeedDisplay
            display.text = String.format(java.util.Locale.getDefault(), "%.1fx", longPressSpeed)
            display.animate(true, Player.DEFAULT_CONTROLS_DURATION.toLong(), AnimationType.SCALE_AND_ALPHA)
        }
    }

    private fun stopLongPressSpeeding() {
        // Reaching the live edge can reset playback to 1x during the gesture.
        if (player.playbackSpeed == longPressSpeed) {
            player.playbackSpeed = speedBeforeLongPress
        }
        gestureController.longPressSpeedingEnabled = false
        gestureController.swipeSpeedDisplay.animate(false, 200, AnimationType.SCALE_AND_ALPHA, 200)
    }

    override fun onScroll(
        initialEvent: MotionEvent?,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        return if (player.popupPlayerSelected()) {
            onScrollInPopup(initialEvent!!, movingEvent, distanceX, distanceY)
        } else {
            onScrollInMain(initialEvent!!, movingEvent, distanceX, distanceY)
        }
    }

    override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
    ): Boolean {
        return if (player.popupPlayerSelected()) {
            val absVelocityX = abs(velocityX)
            val absVelocityY = abs(velocityY)
            if (absVelocityX.coerceAtLeast(absVelocityY) > tossFlingVelocity) {
                if (absVelocityX > tossFlingVelocity) {
                    player.popupLayoutParams!!.x = velocityX.toInt()
                }
                if (absVelocityY > tossFlingVelocity) {
                    player.popupLayoutParams!!.y = velocityY.toInt()
                }
                player.checkPopupPositionBounds()
                player.windowManager!!.updateViewLayout(player.rootView, player.popupLayoutParams)
                return true
            }
            return false
        } else {
            true
        }
    }

    private fun onScrollInMain(
        initialEvent: MotionEvent,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {
        // While zoomed in, every single-finger drag pans the viewport instead of seeking or
        // changing volume/brightness/speed.
        if (gestureController.isZoomed) {
            gestureController.panZoomedVideo(-distanceX, -distanceY)
            return true
        }

        val isTouchingStatusBar: Boolean = initialEvent.y < getStatusBarHeight(service)
        val isTouchingNavigationBar: Boolean =
            initialEvent.y > (player.rootView.height - getNavigationBarHeight(service))
        if (isTouchingStatusBar || isTouchingNavigationBar) {
            return false
        }
        val insideThreshold = abs(movingEvent.y - initialEvent.y) <= MOVEMENT_THRESHOLD
        val isHorizontal = abs(distanceX) > abs(distanceY)
        // require a mostly vertical swipe so horizontal seeking is not hijacked
        if (!isMovingInMain && !isHorizontal && insideThreshold ||
            player.currentState == PlayerPlaybackState.COMPLETED
        ) {
            return false
        }

        isMovingInMain = true

        onScroll(
            PlayerService.PlayerType.VIDEO,
            getDisplayPortion(initialEvent),
            initialEvent,
            movingEvent,
            distanceX,
            distanceY
        )

        return true
    }

    private fun onScrollInPopup(
        initialEvent: MotionEvent,
        movingEvent: MotionEvent,
        distanceX: Float,
        distanceY: Float
    ): Boolean {

        if (isResizing) {
            return super.onScroll(initialEvent, movingEvent, distanceX, distanceY)
        }

        if (!isMovingInPopup) {
            player.closeOverlayButton.animate(true, 200)
        }

        isMovingInPopup = true

        val diffX: Float = (movingEvent.rawX - initialEvent.rawX)
        var posX: Float = (initialPopupX + diffX)
        val diffY: Float = (movingEvent.rawY - initialEvent.rawY)
        var posY: Float = (initialPopupY + diffY)

        if (posX > player.screenWidth - player.popupLayoutParams!!.width) {
            posX = (player.screenWidth - player.popupLayoutParams!!.width)
        } else if (posX < 0) {
            posX = 0f
        }

        if (posY > player.screenHeight - player.popupLayoutParams!!.height) {
            posY = (player.screenHeight - player.popupLayoutParams!!.height)
        } else if (posY < 0) {
            posY = 0f
        }

        player.popupLayoutParams!!.x = posX.toInt()
        player.popupLayoutParams!!.y = posY.toInt()

        onScroll(
            PlayerService.PlayerType.POPUP,
            getDisplayPortion(initialEvent),
            initialEvent,
            movingEvent,
            distanceX,
            distanceY
        )

        player.windowManager!!.updateViewLayout(player.rootView, player.popupLayoutParams)
        return true
    }

    // ///////////////////////////////////////////////////////////////////
    // Multi double tapping
    // ///////////////////////////////////////////////////////////////////

    var doubleTapControls: DoubleTapListener? = null
        private set

    private val isDoubleTapEnabled: Boolean
        get() = doubleTapDelay > 0

    var isDoubleTapping = false
        private set

    fun doubleTapControls(listener: DoubleTapListener) = apply {
        doubleTapControls = listener
    }

    private var doubleTapDelay = DOUBLE_TAP_DELAY
    private val doubleTapHandler: Handler = Handler()
    private val doubleTapRunnable = Runnable {
        if (DEBUG)
            Log.d(TAG, "doubleTapRunnable called")

        isDoubleTapping = false
        doubleTapControls?.onDoubleTapFinished()
    }

    fun startMultiDoubleTap(e: MotionEvent) {
        if (!isDoubleTapping) {
            if (DEBUG)
                Log.d(TAG, "startMultiDoubleTap called with e = [$e]")

            keepInDoubleTapMode()
            doubleTapControls?.onDoubleTapStarted(getDisplayPortion(e))
        }
    }

    fun keepInDoubleTapMode() {
        if (DEBUG)
            Log.d(TAG, "keepInDoubleTapMode called")

        isDoubleTapping = true
        doubleTapHandler.removeCallbacks(doubleTapRunnable)
        doubleTapHandler.postDelayed(doubleTapRunnable, doubleTapDelay)
    }

    fun endMultiDoubleTap() {
        if (DEBUG)
            Log.d(TAG, "endMultiDoubleTap called")

        isDoubleTapping = false
        doubleTapHandler.removeCallbacks(doubleTapRunnable)
        doubleTapControls?.onDoubleTapFinished()
    }

    // ///////////////////////////////////////////////////////////////////
    // Utils
    // ///////////////////////////////////////////////////////////////////

    private fun getDisplayPortion(e: MotionEvent): DisplayPortion {
        return if (player.playerType == PlayerService.PlayerType.POPUP && player.popupLayoutParams != null) {
            when {
                e.x < player.popupLayoutParams!!.width / 3.0 -> DisplayPortion.LEFT
                e.x > player.popupLayoutParams!!.width * 2.0 / 3.0 -> DisplayPortion.RIGHT
                else -> DisplayPortion.MIDDLE
            }
        } else /* MainPlayer.PlayerType.VIDEO */ {
            when {
                e.x < player.rootView.width / 3.0 -> DisplayPortion.LEFT
                e.x > player.rootView.width * 2.0 / 3.0 -> DisplayPortion.RIGHT
                else -> DisplayPortion.MIDDLE
            }
        }
    }

    // Currently needed for scrolling since there is no action more the middle portion
    private fun getDisplayHalfPortion(e: MotionEvent): DisplayPortion {
        return if (player.playerType == PlayerService.PlayerType.POPUP) {
            when {
                e.x < player.popupLayoutParams!!.width / 2.0 -> DisplayPortion.LEFT_HALF
                else -> DisplayPortion.RIGHT_HALF
            }
        } else /* MainPlayer.PlayerType.VIDEO */ {
            when {
                e.x < player.rootView.width / 2.0 -> DisplayPortion.LEFT_HALF
                else -> DisplayPortion.RIGHT_HALF
            }
        }
    }

    private fun getNavigationBarHeight(context: Context): Int {
        val resId = context.resources
            .getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) {
            context.resources.getDimensionPixelSize(resId)
        } else 0
    }

    private fun getStatusBarHeight(context: Context): Int {
        val resId = context.resources
            .getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) {
            context.resources.getDimensionPixelSize(resId)
        } else 0
    }

    companion object {
        private const val TAG = "BasePlayerGestListener"
        private val DEBUG = Player.DEBUG

        private const val DOUBLE_TAP_DELAY = 550L
        private const val MOVEMENT_THRESHOLD = 40

        /**
         * Downward travel (px) after which an in-page touch claimed on ACTION_DOWN is handed back
         * to the bottom sheet (i.e. the page-minimize gesture). Below this the player keeps the
         * stream, so an up-swipe that starts with a small downward dip still reaches fullscreen.
         */
        private const val RELINQUISH_DOWN_TRAVEL_PX = 40f
    }
}
