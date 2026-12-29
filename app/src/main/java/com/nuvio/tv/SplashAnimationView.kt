package com.nuvio.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred

private const val TAG = "SplashAnimation"

private const val VIDEO_ASPECT_RATIO = 16f / 9f

/** The lettering is complete here; the rest of the video holds still. */
private const val MOTION_END_MS = 2_050

/** Gives up on a video that never starts or stalls, so it cannot keep the app covered. */
private const val WATCHDOG_MS = 7_000L

private const val FADE_OUT_MS = 250L

/**
 * Plays the animated logo over the app when it opens. The window Android shows while the app starts
 * can only hold a still image, so it holds the video's first frame and this view continues from there.
 *
 * The app is built underneath once the logo stops moving (see [awaitMotionEnd]): composing it
 * earlier would keep the main thread busy and make the animation stutter.
 */
@SuppressLint("ViewConstructor")
internal class SplashAnimationView private constructor(
    context: Context
) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val firstFrame = ImageView(context).apply {
        setImageResource(R.drawable.splash_logo)
    }
    private val video = TextureView(context).apply {
        // See-through until the first frame arrives, so the still image behind it shows.
        isOpaque = false
        surfaceTextureListener = this@SplashAnimationView
    }
    private val motionEnd = CompletableDeferred<Unit>()
    private val watchdog = Runnable {
        Log.w(TAG, "Video did not finish in time")
        finishPlayback()
    }

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var started = false
    private var playbackFinished = false
    private var contentReady = false
    private var leaving = false

    init {
        setBackgroundResource(R.color.splash_background)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Nothing underneath should react to touches while it is covered. Focus belongs to the app.
        isClickable = true
        isFocusable = false
        addView(firstFrame)
        addView(video)
    }

    /**
     * Returns once the logo has stopped moving, or straight away if the video cannot play. It can
     * complete in the middle of a draw, so wait for it on a dispatcher that posts.
     */
    suspend fun awaitMotionEnd() = motionEnd.await()

    /** The app is on screen underneath: fade out as soon as the video is over. */
    fun onContentReady() {
        contentReady = true
        fadeOutIfDone()
    }

    /** Whether a remote key would act on something hidden behind the logo. Volume keys still work. */
    fun blocksKey(event: KeyEvent): Boolean = !leaving && when (event.keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE -> false
        else -> true
    }

    fun release() {
        removeCallbacks(watchdog)
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    private fun prepare() {
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        postDelayed(watchdog, WATCHDOG_MS)
        try {
            mediaPlayer.setOnPreparedListener {
                prepared = true
                startIfReady()
            }
            mediaPlayer.setOnCompletionListener { finishPlayback() }
            mediaPlayer.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Video failed: $what/$extra")
                finishPlayback()
                true
            }
            resources.openRawResourceFd(R.raw.splash_animation).use { file ->
                mediaPlayer.setDataSource(file.fileDescriptor, file.startOffset, file.length)
            }
            mediaPlayer.prepareAsync()
        } catch (error: Exception) {
            Log.w(TAG, "Video failed", error)
            finishPlayback()
        }
    }

    private fun startIfReady() {
        val mediaPlayer = player ?: return
        if (!prepared || started || playbackFinished || surface == null) return
        started = true
        mediaPlayer.start()
    }

    private fun finishPlayback() {
        if (playbackFinished) return
        playbackFinished = true
        removeCallbacks(watchdog)
        motionEnd.complete(Unit)
        fadeOutIfDone()
    }

    private fun fadeOutIfDone() {
        if (!playbackFinished || !contentReady || leaving) return
        leaving = true
        animate()
            .alpha(0f)
            .setDuration(FADE_OUT_MS)
            .withEndAction {
                release()
                val window = rootView
                (parent as? ViewGroup)?.removeView(this)
                // Android hands out the first focus when a window opens, which was before the app
                // was in it. Without one, the first press of the remote would only set the focus.
                if (window.findFocus() == null) window.requestFocus()
            }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val mediaPlayer = player ?: return
        val videoSurface = Surface(texture)
        surface = videoSurface
        mediaPlayer.setSurface(videoSurface)
        startIfReady()
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        val mediaPlayer = player ?: return
        if (!started || playbackFinished) return
        firstFrame.visibility = View.INVISIBLE
        if (mediaPlayer.currentPosition >= MOTION_END_MS) motionEnd.complete(Unit)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        release()
        finishPlayback()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val videoWidth = min(width.toFloat(), height * VIDEO_ASPECT_RATIO)
        val videoHeight = videoWidth / VIDEO_ASPECT_RATIO
        // splash_logo is the square in the middle of the video's first frame.
        measureExactly(firstFrame, videoHeight, videoHeight)
        measureExactly(video, videoWidth, videoHeight)
    }

    private fun measureExactly(view: View, width: Float, height: Float) {
        view.measure(
            MeasureSpec.makeMeasureSpec(width.roundToInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height.roundToInt(), MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val childLeft = (right - left - child.measuredWidth) / 2
            val childTop = (bottom - top - child.measuredHeight) / 2
            child.layout(
                childLeft,
                childTop,
                childLeft + child.measuredWidth,
                childTop + child.measuredHeight
            )
        }
    }

    companion object {
        /**
         * Covers [activity]'s window with the animation, or returns null when the user has turned
         * animations off, which leaves the still logo of the starting window.
         */
        fun show(activity: Activity): SplashAnimationView? {
            val animatorScale = Settings.Global.getFloat(
                activity.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            if (animatorScale == 0f) return null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Devices that do show the Android 12 splash screen: go straight to the video.
                activity.splashScreen.setOnExitAnimationListener { it.remove() }
            }
            val view = SplashAnimationView(activity)
            // On the decor view rather than the content view, which setContent replaces.
            (activity.window.decorView as ViewGroup).addView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            view.prepare()
            return view
        }
    }
}
