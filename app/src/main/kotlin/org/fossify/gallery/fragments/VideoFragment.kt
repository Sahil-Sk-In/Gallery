@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package org.fossify.gallery.fragments

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Point
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.util.DisplayMetrics
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.core.view.updateLayoutParams
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.bumptech.glide.Glide
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.fadeIn
import org.fossify.commons.extensions.fadeOut
import org.fossify.commons.extensions.getDuration
import org.fossify.commons.extensions.getFormattedDuration
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getVideoResolution
import org.fossify.commons.extensions.isGone
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.onGlobalLayout
import org.fossify.commons.extensions.setDrawablesRelativeWithIntrinsicBounds
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateTextColors
import org.fossify.commons.helpers.DEFAULT_ANIMATION_DURATION
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.BaseViewerActivity
import org.fossify.gallery.activities.VideoActivity
import org.fossify.gallery.databinding.PagerVideoItemBinding
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.getActionBarHeight
import org.fossify.gallery.extensions.getBottomActionsHeight
import org.fossify.gallery.extensions.getFormattedDuration
import org.fossify.gallery.extensions.getFriendlyMessage
import org.fossify.gallery.extensions.launchGesturePlayer
import org.fossify.gallery.extensions.parseFileChannel
import org.fossify.gallery.extensions.shareMediumPath
import org.fossify.gallery.helpers.Config
import org.fossify.gallery.helpers.EXOPLAYER_MAX_BUFFER_MS
import org.fossify.gallery.helpers.EXOPLAYER_MIN_BUFFER_MS
import org.fossify.gallery.helpers.FAST_FORWARD_VIDEO_MS
import org.fossify.gallery.helpers.MEDIUM
import org.fossify.gallery.helpers.SHOULD_INIT_FRAGMENT
import org.fossify.gallery.interfaces.PlaybackSpeedListener
import org.fossify.gallery.models.Medium
import org.fossify.gallery.views.MediaSideScroll
import java.io.File
import java.io.FileInputStream
import java.text.DecimalFormat
import kotlin.math.abs

class VideoFragment : ViewPagerFragment(), TextureView.SurfaceTextureListener,
    SeekBar.OnSeekBarChangeListener, PlaybackSpeedListener {
    companion object {
        private const val PROGRESS = "progress"
        private const val UPDATE_INTERVAL_MS = 250L
        private const val TOUCH_HOLD_DURATION_MS = 500L
        private const val TOUCH_HOLD_SPEED_MULTIPLIER = 2.0f
        private const val TOUCH_SLOP_DIVIDER = 3
    }

    private var mIsFullscreen = false
    private var mWasFragmentInit = false
    private var mIsPanorama = false
    private var mIsFragmentVisible = false
    private var mIsDragged = false
    private var mWasVideoStarted = false
    private var mWasPlayerInited = false
    private var mWasLastPositionRestored = false
    private var mPlayOnPrepared = false
    private var mIsPlayerPrepared = false
    private var mCurrTime = 0L
    private var mDuration = 0L
    private var mPositionWhenInit = 0L
    private var mPositionAtPause = 0L
    var mIsPlaying = false

    private var mExoPlayer: ExoPlayer? = null
    private var mVideoSize = Point(1, 1)
    private var mTimerHandler = Handler()

    private var mStoredShowExtendedDetails = false
    private var mStoredHideExtendedDetails = false
    private var mStoredBottomActions = true
    private var mStoredExtendedDetails = 0
    private var mStoredRememberLastVideoPosition = false
    private var mOriginalPlaybackSpeed = 1f
    private var mIsLongPressActive = false
    private var mIsControlsLocked = false
    private var mHasAudio = true

    private val mTouchHoldRunnable = Runnable {
        mView.parent.requestDisallowInterceptTouchEvent(true)
        // This code runs after the delay, only if the user is still holding down.
        mIsLongPressActive = true
        mOriginalPlaybackSpeed = mExoPlayer?.playbackParameters?.speed ?: mConfig.playbackSpeed
        mView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        updatePlaybackSpeed(TOUCH_HOLD_SPEED_MULTIPLIER)

        mPlaybackSpeedPill.fadeIn()
    }

    private lateinit var mTimeHolder: View
    private lateinit var mBrightnessSideScroll: MediaSideScroll
    private lateinit var mVolumeSideScroll: MediaSideScroll
    private lateinit var binding: PagerVideoItemBinding
    private lateinit var mView: View
    private lateinit var mMedium: Medium
    private lateinit var mConfig: Config
    private lateinit var mTextureView: TextureView
    private lateinit var mCurrTimeView: TextView
    private lateinit var mPlayPauseButton: ImageView
    private lateinit var mSeekBar: SeekBar
    private lateinit var mPlaybackSpeedPill: TextView
    private var mTouchSlop = 0
    private var mInitialX = 0f
    private var mInitialY = 0f

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val context = requireContext()
        val activity = requireActivity()
        val arguments = requireArguments()

        mMedium = arguments.getSerializable(MEDIUM) as Medium
        mConfig = context.config
        mTouchSlop = (ViewConfiguration.get(context).scaledTouchSlop) / TOUCH_SLOP_DIVIDER
        binding = PagerVideoItemBinding.inflate(inflater, container, false).apply {
            panoramaOutline.setOnClickListener { openPanorama() }
            bottomVideoTimeHolder.videoCurrTime.setOnClickListener { skip(false) }
            bottomVideoTimeHolder.videoDuration.setOnClickListener { skip(true) }
            videoHolder.setOnClickListener { toggleFullscreen() }
            videoPreview.setOnClickListener { toggleFullscreen() }
            bottomVideoTimeHolder.videoPlaybackSpeed.setOnClickListener { showPlaybackSpeedPicker() }
            bottomVideoTimeHolder.videoToggleMute.setOnClickListener {
                mConfig.muteVideos = !mConfig.muteVideos
                updatePlayerMuteState(showToast = true)
            }

            videoSurfaceFrame.controller.settings.swallowDoubleTaps = true

            videoPlayOutline.setOnClickListener {
                togglePlayPause()
            }

            mPlayPauseButton = bottomVideoTimeHolder.videoTogglePlayPause
            mPlayPauseButton.setImageResource(org.fossify.commons.R.drawable.ic_play_outline_vector)
        binding.videoCenterPlayPause.setImageResource(org.fossify.commons.R.drawable.ic_play_outline_vector)
            mPlayPauseButton.beVisible()
            mPlayPauseButton.setOnClickListener {
                togglePlayPause()
            }

            bottomVideoTimeHolder.videoPrevFile.setOnClickListener { listener?.goToPrevItem() }
            bottomVideoTimeHolder.videoNextFile.setOnClickListener { listener?.goToNextItem() }
            videoCenterPrev.setOnClickListener { listener?.goToPrevItem() }
            videoCenterPlayPause.setOnClickListener { togglePlayPause() }
            videoCenterNext.setOnClickListener { listener?.goToNextItem() }
            bottomVideoTimeHolder.videoRewind.setOnClickListener { skip(false) }
            bottomVideoTimeHolder.videoForward.setOnClickListener { skip(true) }

            videoBack.setOnClickListener {
                activity.onBackPressedDispatcher.onBackPressed()
            }
            videoMoreOptions.setOnClickListener {
                showVideoMoreOptionsSheet()
            }
            videoSkipBackward.setOnClickListener { skip(false) }
            videoSkipForward.setOnClickListener { skip(true) }
            bottomVideoTimeHolder.videoLockToggle.setOnClickListener {
                lockControls()
            }
            videoUnlockOverlay.setOnClickListener {
                unlockControls()
            }

            bottomVideoTimeHolder.videoFullscreenToggle.setOnClickListener {
                toggleFullscreenOrientation()
            }
            bottomVideoTimeHolder.videoFullscreenToggle.beVisible()

            mSeekBar = bottomVideoTimeHolder.videoSeekbar
            val redTint = ColorStateList.valueOf(Color.parseColor("#E53935"))
            mSeekBar.progressTintList = redTint
            mSeekBar.thumbTintList = redTint
            mSeekBar.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
            mPlaybackSpeedPill = playbackSpeedPill
            mSeekBar.setOnSeekBarChangeListener(this@VideoFragment)
            // adding an empty click listener just to avoid ripple animation at toggling fullscreen
            mSeekBar.setOnClickListener { }

            mTimeHolder = bottomVideoTimeHolder.videoTimeHolder
            mCurrTimeView = bottomVideoTimeHolder.videoCurrTime
            mBrightnessSideScroll = videoBrightnessController
            mVolumeSideScroll = videoVolumeController
            mBrightnessSideScroll.onVerticalScroll = {
                mTimerHandler.removeCallbacks(mTouchHoldRunnable)
            }
            mVolumeSideScroll.onVerticalScroll = {
                mTimerHandler.removeCallbacks(mTouchHoldRunnable)
            }
            mTextureView = videoSurface
            mTextureView.surfaceTextureListener = this@VideoFragment

            val gestureDetector =
                GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        if (!mConfig.allowInstantChange) {
                            toggleFullscreen()
                            return true
                        }

                        val viewWidth = root.width
                        val instantWidth = viewWidth / 7
                        val clickedX = e.rawX
                        when {
                            clickedX <= instantWidth -> listener?.goToPrevItem()
                            clickedX >= viewWidth - instantWidth -> listener?.goToNextItem()
                            else -> toggleFullscreen()
                        }
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        handleDoubleTap(e.rawX)
                        return true
                    }
                })

            videoPreview.setOnTouchListener { view, event ->
                handleEvent(event)
                false
            }

            videoSurfaceFrame.setOnTouchListener { view, event ->
                if (videoSurfaceFrame.controller.state.zoom == 1f) {
                    handleEvent(event)
                }
                handleTouchHoldEvent(event)
                if (mIsLongPressActive) {
                    return@setOnTouchListener true
                }

                gestureDetector.onTouchEvent(event)
                false
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.videoHolder) { _, insets ->
            val system = insets.getInsetsIgnoringVisibility(Type.systemBars())

            val pillTopMargin = system.top + resources.getActionBarHeight(context) +
                resources.getDimension(org.fossify.commons.R.dimen.normal_margin).toInt()
            (mPlaybackSpeedPill.layoutParams as? RelativeLayout.LayoutParams)?.apply {
                setMargins(
                    0, pillTopMargin, 0, 0
                )
            }

            val topPad = system.top + (8 * resources.displayMetrics.density).toInt()
            val sidePad = (8 * resources.displayMetrics.density).toInt()
            binding.videoTopOverlay.setPadding(
                system.left + sidePad,
                topPad,
                system.right + sidePad,
                (16 * resources.displayMetrics.density).toInt()
            )

            binding.bottomActionsDummy.updateLayoutParams<ViewGroup.LayoutParams> {
                height = system.bottom
            }
            (binding.videoUnlockOverlay.layoutParams as? RelativeLayout.LayoutParams)?.apply {
                val baseMargin = (20 * resources.displayMetrics.density).toInt()
                setMargins(baseMargin, baseMargin, baseMargin + system.right, baseMargin + system.bottom)
            }
            insets
        }

        mView = binding.root
        updateVideoActionButtonsVisibility()
        updateOrientationLayout(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)

        if (!arguments.getBoolean(SHOULD_INIT_FRAGMENT, true)) {
            return mView
        }

        storeStateVariables()
        Glide.with(context).load(mMedium.path).into(binding.videoPreview)

        // setMenuVisibility is not called at VideoActivity (third party intent)
        if (!mIsFragmentVisible && activity is VideoActivity) {
            mIsFragmentVisible = true
        }

        mIsFullscreen = listener?.isFullScreen() == true
        initTimeHolder()
        // checkIfPanorama() TODO: Implement panorama using a FOSS library

        ensureBackgroundThread {
            activity.getVideoResolution(mMedium.path)?.apply {
                mVideoSize.x = x
                mVideoSize.y = y
            }
        }

        if (mIsPanorama) {
            binding.apply {
                panoramaOutline.beVisible()
                videoPlayOutline.beGone()
                mVolumeSideScroll.beGone()
                mBrightnessSideScroll.beGone()
                Glide.with(context).load(mMedium.path).into(videoPreview)
            }
        }

        if (!mIsPanorama) {
            if (savedInstanceState != null) {
                mCurrTime = savedInstanceState.getLong(PROGRESS, 0L)
            }

            mWasFragmentInit = true
            setVideoSize()

            binding.apply {
                mBrightnessSideScroll.initialize(
                    activity,
                    slideInfo,
                    true,
                    container,
                    singleTap = { x, y ->
                        if (mConfig.allowInstantChange) {
                            listener?.goToPrevItem()
                        } else {
                            toggleFullscreen()
                        }
                    },
                    doubleTap = { x, y ->
                        doSkip(false)
                    })
                mVolumeSideScroll.initialize(
                    activity,
                    slideInfo,
                    false,
                    container,
                    singleTap = { x, y ->
                        if (mConfig.allowInstantChange) {
                            listener?.goToNextItem()
                        } else {
                            toggleFullscreen()
                        }
                    },
                    doubleTap = { x, y ->
                        doSkip(true)
                    })

            }
        }

        setupVideoDuration()
        if (mStoredRememberLastVideoPosition) {
            restoreLastVideoSavedPosition()
        }

        return mView
    }

    override fun onResume() {
        super.onResume()
        mConfig =
            requireContext().config      // make sure we get a new config, in case the user changed something in the app settings
        requireActivity().updateTextColors(binding.videoHolder)
        val allowVideoGestures = mConfig.allowVideoGestures
        mTextureView.beGoneIf(mIsPanorama)
        binding.videoSurfaceFrame.beGoneIf(mTextureView.isGone())

        mVolumeSideScroll.beVisibleIf(allowVideoGestures && !mIsPanorama && !mIsControlsLocked)
        mBrightnessSideScroll.beVisibleIf(allowVideoGestures && !mIsPanorama && !mIsControlsLocked)

        checkExtendedDetails()
        initTimeHolder()
        updateVideoActionButtonsVisibility()
        updateOrientationLayout(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        storeStateVariables()
    }

    override fun onPause() {
        super.onPause()
        storeStateVariables()
        pauseVideo()
        if (mStoredRememberLastVideoPosition && mIsFragmentVisible && mWasVideoStarted) {
            saveVideoProgress()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activity?.isChangingConfigurations == false) {
            cleanup()
        }
    }

    override fun setMenuVisibility(menuVisible: Boolean) {
        super.setMenuVisibility(menuVisible)
        if (mIsFragmentVisible && !menuVisible) {
            pauseVideo()
        }

        mIsFragmentVisible = menuVisible
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setVideoSize()
        updateOrientationLayout(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
        binding.videoSurfaceFrame.onGlobalLayout {
            binding.videoSurfaceFrame.controller.resetState()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(PROGRESS, mCurrTime)
    }

    private fun storeStateVariables() {
        mConfig.apply {
            mStoredShowExtendedDetails = showExtendedDetails
            mStoredHideExtendedDetails = hideExtendedDetails
            mStoredExtendedDetails = extendedDetails
            mStoredBottomActions = bottomActions
            mStoredRememberLastVideoPosition = rememberLastVideoPosition
        }
    }

    private fun saveVideoProgress() {
        if (!videoEnded()) {
            if (mExoPlayer != null) {
                mConfig.saveLastVideoPosition(
                    mMedium.path,
                    mExoPlayer!!.currentPosition.toInt() / 1000
                )
            } else {
                mConfig.saveLastVideoPosition(mMedium.path, mPositionAtPause.toInt() / 1000)
            }
        }
    }

    private fun restoreLastVideoSavedPosition() {
        val seconds = mConfig.getLastVideoPosition(mMedium.path)
        if (seconds > 0) {
            mPositionAtPause = seconds * 1000L
            setPosition(seconds * 1000L)
        }
    }

    private fun setupTimeHolder() {
        mSeekBar.max = mDuration.toInt()
        binding.bottomVideoTimeHolder.videoDuration.text = mDuration.getFormattedDuration()
        setupTimer()
    }

    private fun setupTimer() {
        activity?.runOnUiThread(object : Runnable {
            override fun run() {
                if (mExoPlayer != null && !mIsDragged && mIsPlaying) {
                    mCurrTime = mExoPlayer!!.currentPosition
                    mSeekBar.progress = mCurrTime.toInt()
                    mCurrTimeView.text = mCurrTime.getFormattedDuration()
                }

                mTimerHandler.postDelayed(this, UPDATE_INTERVAL_MS)
            }
        })
    }

    private fun initExoPlayer() {
        val shouldSkipInit = activity == null || mIsPanorama || mExoPlayer != null
        if (shouldSkipInit) return

        val isContentUri = mMedium.path.startsWith("content://")
        val uri = if (isContentUri) Uri.parse(mMedium.path) else Uri.fromFile(File(mMedium.path))
        val dataSpec = DataSpec(uri)
        val fileDataSource = if (isContentUri) {
            ContentDataSource(requireContext())
        } else {
            FileDataSource()
        }

        try {
            fileDataSource.open(dataSpec)
        } catch (e: Exception) {
            fileDataSource.close()
            activity?.showErrorToast(e)
            return
        }

        val factory = DataSource.Factory { fileDataSource }
        val mediaSource: MediaSource = ProgressiveMediaSource.Factory(factory)
            .createMediaSource(MediaItem.fromUri(fileDataSource.uri!!))

        fileDataSource.close()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                EXOPLAYER_MIN_BUFFER_MS,
                EXOPLAYER_MAX_BUFFER_MS,
                EXOPLAYER_MIN_BUFFER_MS,
                EXOPLAYER_MIN_BUFFER_MS
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        mExoPlayer = ExoPlayer.Builder(requireContext())
            .setMediaSourceFactory(DefaultMediaSourceFactory(requireContext()))
            .setSeekParameters(SeekParameters.EXACT)
            .setLoadControl(loadControl)
            .build()
            .apply {
                if (mConfig.loopVideos && listener?.isSlideShowActive() == false) {
                    repeatMode = Player.REPEAT_MODE_ONE
                }
                setPlaybackSpeed(mConfig.playbackSpeed)
                setMediaSource(mediaSource)
                setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(), false
                )
                prepare()

                if (mTextureView.surfaceTexture != null) {
                    setVideoSurface(Surface(mTextureView.surfaceTexture))
                }

                initListeners()
            }

        updatePlayerMuteState()
    }

    private fun ExoPlayer.initListeners() {
        addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                @Player.DiscontinuityReason reason: Int,
            ) {
                // Reset progress views when video loops.
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    mSeekBar.progress = 0
                    mCurrTimeView.text = 0.getFormattedDuration()
                }
            }

            override fun onPlaybackStateChanged(@Player.State playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> videoPrepared()
                    Player.STATE_ENDED -> videoCompleted()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                mVideoSize.x = videoSize.width
                mVideoSize.y = (videoSize.height / videoSize.pixelWidthHeightRatio).toInt()
                setVideoSize()
                // Do not force landscape here. The pager must stay usable in both orientations
                // and forcing it disrupts swiping between photos and videos.
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                binding.errorMessageHolder.errorMessage.apply {
                    if (error != null) {
                        binding.videoPreview.beGone()
                        binding.videoPlayOutline.beGone()
                        text = error.getFriendlyMessage(context)
                        setTextColor(if (context.config.blackBackground) Color.WHITE else context.getProperTextColor())
                        fadeIn()
                    } else {
                        beGone()
                        binding.videoPlayOutline.beVisible()
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                super.onTracksChanged(tracks)
                mHasAudio = tracks.containsType(C.TRACK_TYPE_AUDIO)
                updatePlayerMuteState()
            }
        })
    }

    private fun toggleFullscreen() {
        if (mIsControlsLocked) {
            if (binding.videoUnlockOverlay.isVisible()) {
                binding.videoUnlockOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
            } else {
                binding.videoUnlockOverlay.fadeIn(DEFAULT_ANIMATION_DURATION)
            }
            return
        }
        listener?.fragmentClicked()
    }

    private fun handleDoubleTap(x: Float) {
        if (mIsControlsLocked) return
        val viewWidth = mView.width
        val instantWidth = viewWidth / 7
        when {
            x <= instantWidth -> doSkip(false)
            x >= viewWidth - instantWidth -> doSkip(true)
            else -> togglePlayPause()
        }
    }

    private fun checkExtendedDetails() {
        if (mConfig.showExtendedDetails) {
            binding.videoDetails.apply {
                text = getMediumExtendedDetails(mMedium)
                beVisibleIf(text.isNotEmpty())
                alpha = if (!mConfig.hideExtendedDetails || !mIsFullscreen) 1f else 0f
                (activity as? BaseViewerActivity)?.applyProperHorizontalInsets(this)
            }
        } else {
            binding.videoDetails.beGone()
        }
    }

    private fun initTimeHolder() {
        val hideChrome = mIsFullscreen || mIsControlsLocked
        mTimeHolder.beGoneIf(hideChrome)
        mTimeHolder.alpha = if (hideChrome) 0f else 1f
        binding.videoBottomGradient.beGoneIf(hideChrome)
        binding.videoBottomGradient.alpha = if (hideChrome) 0f else 1f
        binding.videoTopOverlay.beGoneIf(hideChrome)
        binding.videoTopOverlay.alpha = if (hideChrome) 0f else 1f
        updateSkipButtonsVisibility()
        (activity as? BaseViewerActivity)?.applyProperHorizontalInsets(mTimeHolder)
    }

    private fun checkIfPanorama() {
        try {
            val fis = FileInputStream(File(mMedium.path))
            fis.use {
                requireContext().parseFileChannel(mMedium.path, it.channel, 0, 0, 0) {
                    mIsPanorama = true
                }
            }
        } catch (ignored: Exception) {
        } catch (ignored: OutOfMemoryError) {
        }
    }

    private fun openPanorama() {
        TODO("Panorama is not yet implemented.")
    }

    override fun fullscreenToggled(isFullscreen: Boolean) {
        mIsFullscreen = isFullscreen
        if (!this::binding.isInitialized || mIsControlsLocked) {
            return
        }

        mSeekBar.setOnSeekBarChangeListener(if (mIsFullscreen) null else this)
        arrayOf(
            binding.bottomVideoTimeHolder.videoCurrTime,
            binding.bottomVideoTimeHolder.videoDuration,
            binding.bottomVideoTimeHolder.videoPrevFile,
            binding.bottomVideoTimeHolder.videoTogglePlayPause,
            binding.bottomVideoTimeHolder.videoNextFile,
            binding.bottomVideoTimeHolder.videoLockToggle,
            binding.bottomVideoTimeHolder.videoFullscreenToggle,
            binding.videoBack,
            binding.videoMoreOptions,
            binding.videoSkipBackward,
            binding.videoSkipForward
        ).forEach {
            it.isClickable = !mIsFullscreen
        }

        if (isFullscreen) {
            mTimeHolder.fadeOut(DEFAULT_ANIMATION_DURATION)
            binding.videoBottomGradient.fadeOut(DEFAULT_ANIMATION_DURATION)
            binding.videoTopOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
            binding.videoSkipOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
            binding.videoCenterControls.fadeOut(DEFAULT_ANIMATION_DURATION)
            binding.bottomActionsDummy.fadeOut(DEFAULT_ANIMATION_DURATION)
        } else {
            binding.bottomActionsDummy.beVisible()
            mTimeHolder.fadeIn(DEFAULT_ANIMATION_DURATION)
            binding.videoBottomGradient.fadeIn(DEFAULT_ANIMATION_DURATION)
            binding.videoTopOverlay.fadeIn(DEFAULT_ANIMATION_DURATION)
            updateOrientationLayout(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        }

        binding.videoDetails.apply {
            if (mStoredShowExtendedDetails && isVisible() && context != null && resources != null) {
                if (mStoredHideExtendedDetails) {
                    animate().alpha(if (isFullscreen) 0f else 1f).start()
                }
            }
        }
    }

    private fun showPlaybackSpeedPicker() {
        val fragment = PlaybackSpeedFragment()
        childFragmentManager.beginTransaction().add(fragment, fragment::class.java.simpleName)
            .commit()
        fragment.setListener(this)
    }

    override fun updatePlaybackSpeed(speed: Float) {
        val isSlow = speed < 1f
        if (isSlow != binding.bottomVideoTimeHolder.videoPlaybackSpeed.tag as? Boolean) {
            binding.bottomVideoTimeHolder.videoPlaybackSpeed.tag = isSlow

            val drawableId =
                if (isSlow) R.drawable.ic_playback_speed_slow_vector else R.drawable.ic_playback_speed_vector
            context?.let {
                binding.bottomVideoTimeHolder.videoPlaybackSpeed
                    .setDrawablesRelativeWithIntrinsicBounds(
                        AppCompatResources.getDrawable(it, drawableId)
                    )
            }
        }

        @SuppressLint("SetTextI18n")
        binding.bottomVideoTimeHolder.videoPlaybackSpeed.text =
            "${DecimalFormat("#.##").format(speed)}x"
        mExoPlayer?.setPlaybackSpeed(speed)
    }

    private fun updateVideoActionButtonsVisibility() {
        binding.bottomVideoTimeHolder.videoDelete.beGone()
        binding.bottomVideoTimeHolder.videoTrim.beGone()
        binding.bottomVideoTimeHolder.videoPrevFile.beVisibleIf(listener != null)
        binding.bottomVideoTimeHolder.videoNextFile.beVisibleIf(listener != null)
    }

    private fun updateOrientationLayout(isLandscape: Boolean) {
        updateFullscreenToggleIcon(isLandscape)
        val showChrome = !mIsPanorama && !mIsFullscreen && !mIsControlsLocked
        val showSkip = mConfig.showVideoSkipButtons && showChrome

        if (isLandscape) {
            binding.videoCenterControls.beGone()
            binding.videoSkipOverlay.beVisibleIf(showSkip)
            binding.videoSkipOverlay.alpha = if (showSkip) 1f else 0f

            binding.bottomVideoTimeHolder.videoRewind.beGone()
            binding.bottomVideoTimeHolder.videoForward.beGone()
            binding.bottomVideoTimeHolder.videoTogglePlayPause.beVisible()
            binding.bottomVideoTimeHolder.videoPrevFile.beVisibleIf(listener != null)
            binding.bottomVideoTimeHolder.videoNextFile.beVisibleIf(listener != null)
        } else {
            binding.videoSkipOverlay.beGone()
            binding.videoPlayOutline.beGone()
            binding.videoCenterControls.beVisibleIf(showChrome)
            binding.videoCenterControls.alpha = if (showChrome) 1f else 0f

            binding.bottomVideoTimeHolder.videoPrevFile.beGone()
            binding.bottomVideoTimeHolder.videoTogglePlayPause.beGone()
            binding.bottomVideoTimeHolder.videoNextFile.beGone()
            binding.bottomVideoTimeHolder.videoRewind.beVisibleIf(showSkip)
            binding.bottomVideoTimeHolder.videoForward.beVisibleIf(showSkip)
        }
    }

    private fun updateSkipButtonsVisibility() {
        updateOrientationLayout(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun lockControls() {
        mIsControlsLocked = true
        mVolumeSideScroll.beGone()
        mBrightnessSideScroll.beGone()
        mTimeHolder.fadeOut(DEFAULT_ANIMATION_DURATION)
        binding.videoBottomGradient.fadeOut(DEFAULT_ANIMATION_DURATION)
        binding.videoTopOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
        binding.videoSkipOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
        binding.videoCenterControls.fadeOut(DEFAULT_ANIMATION_DURATION)
        binding.videoUnlockOverlay.fadeIn(DEFAULT_ANIMATION_DURATION)
    }

    private fun unlockControls() {
        mIsControlsLocked = false
        binding.videoUnlockOverlay.fadeOut(DEFAULT_ANIMATION_DURATION)
        val allowVideoGestures = mConfig.allowVideoGestures
        mVolumeSideScroll.beVisibleIf(allowVideoGestures && !mIsPanorama)
        mBrightnessSideScroll.beVisibleIf(allowVideoGestures && !mIsPanorama)
        if (!mIsFullscreen) {
            mTimeHolder.fadeIn(DEFAULT_ANIMATION_DURATION)
            binding.videoBottomGradient.fadeIn(DEFAULT_ANIMATION_DURATION)
            binding.videoTopOverlay.fadeIn(DEFAULT_ANIMATION_DURATION)
            updateOrientationLayout(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        }
    }

    private fun showVideoMoreOptionsSheet() {
        val ctx = context ?: return
        val sheetView = layoutInflater.inflate(R.layout.dialog_video_more_options, null)
        val popup = PopupWindow(
            sheetView,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = 16f
        }

        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val fullscreenRow = sheetView.findViewById<View>(R.id.menu_video_fullscreen)
        val fullscreenIcon = sheetView.findViewById<ImageView>(R.id.menu_video_fullscreen_icon)
        val fullscreenLabel = sheetView.findViewById<TextView>(R.id.menu_video_fullscreen_label)
        fullscreenIcon.setImageResource(if (isLandscape) R.drawable.ic_minimize_vector else R.drawable.ic_maximize_vector)
        fullscreenLabel.setText(if (isLandscape) R.string.exit_fullscreen else R.string.fullscreen)
        fullscreenRow.setOnClickListener {
            popup.dismiss()
            toggleFullscreenOrientation()
        }

        val skipRow = sheetView.findViewById<View>(R.id.menu_video_skip_toggle)
        val skipLabel = sheetView.findViewById<TextView>(R.id.menu_video_skip_toggle_label)
        skipLabel.setText(if (mConfig.showVideoSkipButtons) R.string.hide_skip_buttons else R.string.show_skip_buttons)
        skipRow.setOnClickListener {
            mConfig.showVideoSkipButtons = !mConfig.showVideoSkipButtons
            updateSkipButtonsVisibility()
            popup.dismiss()
        }

        val speedRow = sheetView.findViewById<View>(R.id.menu_video_speed)
        val speedValue = sheetView.findViewById<TextView>(R.id.menu_video_speed_value)
        speedValue.text = "Speed ${DecimalFormat("#.##").format(mConfig.playbackSpeed)}x"
        speedRow.setOnClickListener {
            popup.dismiss()
            showPlaybackSpeedPicker()
        }

        val muteRow = sheetView.findViewById<View>(R.id.menu_video_mute)
        val muteIcon = sheetView.findViewById<ImageView>(R.id.menu_video_mute_icon)
        val muteLabel = sheetView.findViewById<TextView>(R.id.menu_video_mute_label)
        muteIcon.setImageResource(if (mConfig.muteVideos) R.drawable.ic_vector_speaker_off else R.drawable.ic_vector_speaker_on)
        muteLabel.setText(if (mConfig.muteVideos) R.string.unmute_video else R.string.mute_video)
        muteRow.setOnClickListener {
            mConfig.muteVideos = !mConfig.muteVideos
            updatePlayerMuteState(showToast = true)
            popup.dismiss()
        }

        val supportsActions = listener?.supportsVideoActions() == true
        val trimRow = sheetView.findViewById<View>(R.id.menu_video_trim)
        trimRow.beVisibleIf(supportsActions)
        trimRow.setOnClickListener {
            popup.dismiss()
            pauseVideo()
            listener?.trimCurrentVideo(mMedium.path)
        }

        val shareRow = sheetView.findViewById<View>(R.id.menu_video_share)
        shareRow.setOnClickListener {
            popup.dismiss()
            activity?.shareMediumPath(mMedium.path)
        }

        val deleteRow = sheetView.findViewById<View>(R.id.menu_video_delete)
        deleteRow.beVisibleIf(supportsActions)
        deleteRow.setOnClickListener {
            popup.dismiss()
            pauseVideo()
            listener?.deleteCurrentMedium()
        }

        val offsetY = (6 * resources.displayMetrics.density).toInt()
        popup.showAsDropDown(binding.videoMoreOptions, 0, offsetY, Gravity.END)
    }

    private fun toggleFullscreenOrientation() {
        val act = activity ?: return
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        act.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        updateFullscreenToggleIcon(!isLandscape)
    }

    private fun updateFullscreenToggleIcon(isLandscape: Boolean) {
        binding.bottomVideoTimeHolder.videoFullscreenToggle.setImageResource(
            if (isLandscape) R.drawable.ic_minimize_vector else R.drawable.ic_maximize_vector
        )
    }

    private fun skip(forward: Boolean) {
        if (mIsPanorama) {
            return
        } else if (mExoPlayer == null) {
            // Prepare the player but stay paused. Skipping must never start playback.
            val basePosition = if (mCurrTime > 0L) mCurrTime else mPositionAtPause
            val rawTarget = if (forward) {
                basePosition + FAST_FORWARD_VIDEO_MS
            } else {
                basePosition - FAST_FORWARD_VIDEO_MS
            }
            val target = if (mDuration > 0L) {
                rawTarget.coerceIn(0L, mDuration)
            } else {
                rawTarget.coerceAtLeast(0L)
            }
            mPositionWhenInit = target
            mPositionAtPause = target
            mCurrTime = target
            mSeekBar.progress = target.toInt()
            mCurrTimeView.text = target.getFormattedDuration()
            initExoPlayer()
            return
        }

        mPositionAtPause = 0L
        doSkip(forward)
    }

    private fun doSkip(forward: Boolean) {
        if (mExoPlayer == null) {
            return
        }

        val playerDuration = mExoPlayer!!.duration
        val duration = if (playerDuration != C.TIME_UNSET && playerDuration > 0L) {
            playerDuration
        } else {
            mDuration.coerceAtLeast(0L)
        }
        val curr = mExoPlayer!!.currentPosition
        val rawPosition = if (forward) curr + FAST_FORWARD_VIDEO_MS else curr - FAST_FORWARD_VIDEO_MS
        val newPosition = if (duration > 0L) {
            rawPosition.coerceIn(0L, duration)
        } else {
            rawPosition.coerceAtLeast(0L)
        }
        mCurrTime = newPosition
        setPosition(newPosition)
    }

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        if (!fromUser) {
            return
        }

        val newPosition = progress.toLong()
        mCurrTime = newPosition
        mCurrTimeView.text = newPosition.getFormattedDuration()
        if (!mIsPlaying) {
            mPositionAtPause = newPosition
        }
        if (mExoPlayer != null && !mWasPlayerInited) {
            mPositionWhenInit = newPosition
        }
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) {
        mIsDragged = true
    }

    override fun onStopTrackingTouch(seekBar: SeekBar) {
        mIsDragged = false
        if (mIsPanorama) {
            openPanorama()
            return
        }

        val newPosition = seekBar.progress.toLong()
        mCurrTime = newPosition
        if (mExoPlayer != null) {
            setPosition(newPosition)
        } else {
            mPositionAtPause = newPosition
            mCurrTimeView.text = newPosition.getFormattedDuration()
        }
    }

    private fun togglePlayPause() {
        if (activity == null || !isAdded) {
            return
        }

        if (mIsPlaying) {
            pauseVideo()
        } else {
            playVideo()
        }
    }

    private fun updatePlayerMuteState(showToast: Boolean = false) {
        val isMuted = mConfig.muteVideos
        if (mHasAudio) {
            if (isMuted) mExoPlayer?.mute() else mExoPlayer?.unmute()
        } else if (showToast && mWasVideoStarted) {
            activity?.toast(R.string.video_no_sound)
        }

        val drawableId = when {
            !mHasAudio -> R.drawable.ic_vector_no_sound
            isMuted -> R.drawable.ic_vector_speaker_off
            else -> R.drawable.ic_vector_speaker_on
        }

        binding.bottomVideoTimeHolder.videoToggleMute.setImageResource(drawableId)
    }

    fun playVideo() {
        if (mExoPlayer == null) {
            // The user explicitly requested playback. Prepare the player and start it once ready.
            mPlayOnPrepared = true
            binding.videoPreview.beGone()
            binding.videoPlayOutline.beGone()
            mPlayPauseButton.setImageResource(org.fossify.commons.R.drawable.ic_pause_outline_vector)
            binding.videoCenterPlayPause.setImageResource(org.fossify.commons.R.drawable.ic_pause_outline_vector)
            initExoPlayer()
            return
        }

        if (binding.videoPreview.isVisible()) {
            binding.videoPreview.beGone()
            initExoPlayer()
        }

        val wasEnded = videoEnded()
        if (wasEnded) {
            setPosition(0)
        }

        if (mStoredRememberLastVideoPosition && !mWasLastPositionRestored) {
            mWasLastPositionRestored = true
            restoreLastVideoSavedPosition()
        }

        if (!wasEnded || !mConfig.loopVideos) {
            mPlayPauseButton.setImageResource(org.fossify.commons.R.drawable.ic_pause_outline_vector)
            binding.videoCenterPlayPause.setImageResource(org.fossify.commons.R.drawable.ic_pause_outline_vector)
        }

        if (!mWasVideoStarted) {
            binding.videoPlayOutline.beGone()
        }

        mWasVideoStarted = true
        if (mIsPlayerPrepared) {
            mIsPlaying = true
        }
        mExoPlayer?.playWhenReady = true
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun pauseVideo() {
        if (mExoPlayer == null) {
            return
        }

        mIsPlaying = false
        if (!videoEnded()) {
            mExoPlayer?.playWhenReady = false
        }

        mPlayPauseButton.setImageResource(org.fossify.commons.R.drawable.ic_play_outline_vector)
        binding.videoCenterPlayPause.setImageResource(org.fossify.commons.R.drawable.ic_play_outline_vector)
        activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mPositionAtPause = mExoPlayer?.currentPosition ?: 0L
    }

    private fun videoEnded(): Boolean {
        val currentPos = mExoPlayer?.currentPosition ?: 0
        val duration = mExoPlayer?.duration ?: 0
        return currentPos != 0L && currentPos >= duration
    }

    private fun setPosition(milliseconds: Long) {
        mExoPlayer?.seekTo(milliseconds)
        mSeekBar.progress = milliseconds.toInt()
        mCurrTimeView.text = milliseconds.getFormattedDuration()

        if (!mIsPlaying) {
            mPositionAtPause = milliseconds
        }
    }

    private fun setupVideoDuration() {
        ensureBackgroundThread {
            mDuration = context?.getDuration(mMedium.path)?.times(1000L)?.coerceAtLeast(0L) ?: 0L

            activity?.runOnUiThread {
                setupTimeHolder()
                if (mExoPlayer == null && !mWasVideoStarted && mCurrTime == 0L && mPositionAtPause == 0L) {
                    setPosition(0)
                }
            }
        }
    }

    private fun videoPrepared() {
        if (mDuration == 0L) {
            mDuration = mExoPlayer!!.duration
            setupTimeHolder()
            setPosition(mCurrTime)
        }

        if (mPositionWhenInit != 0L && !mWasPlayerInited) {
            setPosition(mPositionWhenInit)
            mPositionWhenInit = 0
        }

        mIsPlayerPrepared = true
        if (mPlayOnPrepared && !mIsPlaying) {
            if (mPositionAtPause != 0L) {
                mExoPlayer?.seekTo(mPositionAtPause)
                mPositionAtPause = 0L
            }
            updatePlaybackSpeed(mConfig.playbackSpeed)
            playVideo()
        }
        mWasPlayerInited = true
        mPlayOnPrepared = false
    }

    private fun videoCompleted() {
        if (!isAdded || mExoPlayer == null) {
            return
        }

        mCurrTime = mExoPlayer!!.duration
        if (listener?.videoEnded() == false && mConfig.loopVideos) {
            playVideo()
        } else {
            mSeekBar.progress = mSeekBar.max
            mCurrTimeView.text = mDuration.getFormattedDuration()
            pauseVideo()
        }
    }

    private fun cleanup() {
        pauseVideo()
        releaseExoPlayer()

        if (mWasFragmentInit) {
            mCurrTimeView.text = 0.getFormattedDuration()
            mSeekBar.progress = 0
            mTimerHandler.removeCallbacksAndMessages(null)
        }
    }

    private fun releaseExoPlayer() {
        mIsPlayerPrepared = false
        mExoPlayer?.apply {
            stop()
            release()
        }
        mExoPlayer = null
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture) = false

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        mExoPlayer?.setVideoSurface(Surface(mTextureView.surfaceTexture))
    }

    private fun setVideoSize() {
        if (activity == null || mVideoSize.x <= 0 || mVideoSize.y <= 0) return

        val videoProportion = mVideoSize.x.toFloat() / mVideoSize.y.toFloat()
        val display = requireActivity().windowManager.defaultDisplay
        val screenWidth: Int
        val screenHeight: Int

        val realMetrics = DisplayMetrics()
        display.getRealMetrics(realMetrics)
        screenWidth = realMetrics.widthPixels
        screenHeight = realMetrics.heightPixels

        val screenProportion = screenWidth.toFloat() / screenHeight.toFloat()

        mTextureView.layoutParams.apply {
            if (videoProportion > screenProportion) {
                width = screenWidth
                height = (screenWidth.toFloat() / videoProportion).toInt()
            } else {
                width = (videoProportion * screenHeight.toFloat()).toInt()
                height = screenHeight
            }
            mTextureView.layoutParams = this
        }
    }

    private fun handleTouchHoldEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (mIsPlaying && event.pointerCount == 1) {
                    mInitialX = event.x
                    mInitialY = event.y
                    mTimerHandler.postDelayed(mTouchHoldRunnable, TOUCH_HOLD_DURATION_MS)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val deltaX = abs(event.x - mInitialX)
                val deltaY = abs(event.y - mInitialY)
                if (!mIsLongPressActive && (deltaX > mTouchSlop || deltaY > mTouchSlop)) {
                    mTimerHandler.removeCallbacks(mTouchHoldRunnable)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!mIsLongPressActive) {
                    mTimerHandler.removeCallbacks(mTouchHoldRunnable)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mTimerHandler.removeCallbacks(mTouchHoldRunnable)
                stopHoldSpeedMultiplierGesture()
            }
        }
    }

    private fun stopHoldSpeedMultiplierGesture() {
        if (mIsLongPressActive) {
            updatePlaybackSpeed(mOriginalPlaybackSpeed)
            mIsLongPressActive = false
            mPlaybackSpeedPill.fadeOut()
        }
    }
}
