package org.schabi.newpipe.util

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import org.schabi.newpipe.R
import kotlin.math.abs

object ThumbnailGestureHelper {

    private const val SWIPE_THRESHOLD = 80
    private const val SWIPE_VELOCITY_THRESHOLD = 80

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility")
    fun attach(
        thumbnailView: View,
        rootView: View,
        streamUrl: String?,
        uploaderUrl: String?,
        uploaderName: String?,
        serviceId: Int
    ) {
        val context = thumbnailView.context

        val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    ThumbnailActionHandler.executeAction(
                        context = context,
                        actionKeyResId = R.string.thumbnail_tap_action_key,
                        streamUrl = streamUrl,
                        uploaderUrl = uploaderUrl,
                        uploaderName = uploaderName,
                        serviceId = serviceId,
                        fallbackAction = Runnable { rootView.performClick() }
                    )
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    if (ThumbnailActionHandler.getConfiguredAction(
                            context,
                            R.string.thumbnail_long_press_action_key
                        ) != "default"
                    ) {
                        thumbnailView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                    ThumbnailActionHandler.executeAction(
                        context = context,
                        actionKeyResId = R.string.thumbnail_long_press_action_key,
                        streamUrl = streamUrl,
                        uploaderUrl = uploaderUrl,
                        uploaderName = uploaderName,
                        serviceId = serviceId,
                        fallbackAction = Runnable { rootView.performLongClick() }
                    )
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (e1 == null) return false
                    val diffX = e2.x - e1.x
                    val diffY = e2.y - e1.y
                    if (abs(diffX) > abs(diffY) &&
                        abs(diffX) > SWIPE_THRESHOLD &&
                        abs(velocityX) > SWIPE_VELOCITY_THRESHOLD
                    ) {
                        val actionKeyResId = if (diffX > 0) {
                            R.string.thumbnail_swipe_right_action_key
                        } else {
                            R.string.thumbnail_swipe_left_action_key
                        }
                        if (ThumbnailActionHandler.getConfiguredAction(context, actionKeyResId) != "default") {
                            thumbnailView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            ThumbnailActionHandler.executeAction(
                                context = context,
                                actionKeyResId = actionKeyResId,
                                streamUrl = streamUrl,
                                uploaderUrl = uploaderUrl,
                                uploaderName = uploaderName,
                                serviceId = serviceId,
                                fallbackAction = null
                            )
                            return true
                        }
                    }
                    return false
                }
            }
        )

        thumbnailView.setOnClickListener(null)
        thumbnailView.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0f
            private var startY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_DOWN) {
                    startX = event.x
                    startY = event.y
                } else if (event.action == MotionEvent.ACTION_MOVE) {
                    if (abs(event.x - startX) > abs(event.y - startY)) {
                        val hasSwipe =
                            ThumbnailActionHandler.getConfiguredAction(
                                context,
                                R.string.thumbnail_swipe_right_action_key
                            ) != "default" ||
                                ThumbnailActionHandler.getConfiguredAction(
                                    context,
                                    R.string.thumbnail_swipe_left_action_key
                                ) != "default"
                        if (hasSwipe) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                return gestureDetector.onTouchEvent(event)
            }
        })
    }
}
