@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package org.fossify.gallery.activities

import android.content.Intent
import android.graphics.Point
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.android.material.slider.RangeSlider
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.gallery.R
import org.fossify.gallery.databinding.ActivityVideoTrimBinding
import org.fossify.gallery.extensions.getFormattedDuration
import org.fossify.gallery.extensions.rescanFolderMedia
import org.fossify.gallery.helpers.PATH
import java.io.File

class VideoTrimActivity : SimpleActivity(), TextureView.SurfaceTextureListener {

    companion object {
        private const val MIN_TRIM_DURATION_MS = 1000L
        private const val PROGRESS_UPDATE_INTERVAL_MS = 100L
        private const val DISABLED_ALPHA = 0.4f
        private const val ENABLED_ALPHA = 1f
        private const val OUTPUT_EXTENSION = "mp4"
    }

    private val binding by viewBinding(ActivityVideoTrimBinding::inflate)
    private val progressHandler = Handler(Looper.getMainLooper())

    private var sourceFile: File? = null
    private var exoPlayer: ExoPlayer? = null
    private var activeTransformer: Transformer? = null
    private var activeOutputFile: File? = null

    private var videoSize = Point(0, 0)
    private var durationMs = 0L
    private var startMs = 0L
    private var endMs = 0L
    private var isDurationInitialized = false
    private var isPlaying = false
    private var isSaving = false

    private val progressRunnable = object : Runnable {
        override fun run() {
            val player = exoPlayer
            if (player != null && isPlaying) {
                val curr = player.currentPosition
                if (curr >= endMs) {
                    pausePreview()
                    seekPreview(startMs)
                } else {
                    binding.trimCurrTime.text = curr.getFormattedDuration()
                    progressHandler.postDelayed(this, PROGRESS_UPDATE_INTERVAL_MS)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        setupEdgeToEdge(
            padTopSystem = listOf(binding.trimTopBar),
            padBottomSystem = listOf(binding.trimControlsHolder)
        )

        val resolvedFile = resolveSourceFile(intent.getStringExtra(PATH))
        if (resolvedFile == null) {
            toast(R.string.trim_video_failed)
            finish()
            return
        }
        sourceFile = resolvedFile

        setupUi()
        initExoPlayer(resolvedFile)
    }

    override fun onPause() {
        super.onPause()
        pausePreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        progressHandler.removeCallbacksAndMessages(null)
        releaseExoPlayer()
        activeTransformer?.cancel()
        activeTransformer = null
        if (isSaving && isFinishing) {
            deletePartialOutput()
        }
    }

    private fun resolveSourceFile(rawPath: String?): File? {
        if (rawPath.isNullOrBlank()) {
            return null
        }

        val resolvedPath = if (rawPath.startsWith("content://")) {
            getRealPathFromURI(rawPath.toUri())
        } else {
            rawPath
        }

        if (resolvedPath.isNullOrBlank()) {
            return null
        }

        val file = File(resolvedPath)
        return file.takeIf { it.exists() && it.isFile }
    }

    private fun setupUi() {
        binding.trimSave.setTextColor(getProperPrimaryColor())
        binding.trimBack.setOnClickListener {
            if (!isSaving) {
                finish()
            }
        }
        binding.trimSave.setOnClickListener {
            if (!isSaving) {
                startTrimExport()
            }
        }

        binding.trimPlayPause.setOnClickListener { togglePlayPause() }
        binding.trimPlayOverlay.setOnClickListener { togglePlayPause() }
        binding.trimTextureView.setOnClickListener { togglePlayPause() }
        binding.trimTextureView.surfaceTextureListener = this

        binding.trimPreviewHolder.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTextureViewSize()
        }

        binding.trimCurrTime.text = 0L.getFormattedDuration()
        binding.trimStartTime.text = 0L.getFormattedDuration()
        binding.trimEndTime.text = 0L.getFormattedDuration()

        binding.trimRangeSlider.isEnabled = false
        binding.trimRangeSlider.addOnChangeListener(RangeSlider.OnChangeListener { slider, _, fromUser ->
            val values = slider.values
            if (values.size < 2) {
                return@OnChangeListener
            }

            val newStart = values[0].toLong().coerceIn(0L, durationMs)
            val newEnd = values[1].toLong().coerceIn(0L, durationMs)
            val startChanged = newStart != startMs
            startMs = newStart
            endMs = newEnd
            updateRangeTimeLabels()

            if (fromUser) {
                val targetPos = if (startChanged) startMs else endMs
                if (isPlaying && (targetPos < startMs || targetPos >= endMs)) {
                    pausePreview()
                }
                seekPreview(targetPos)
            }
        })
    }

    private fun initExoPlayer(file: File) {
        val player = ExoPlayer.Builder(this)
            .setSeekParameters(SeekParameters.EXACT)
            .build()

        exoPlayer = player
        player.playWhenReady = false
        player.setMediaItem(MediaItem.fromUri(file.toUri()))
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(@Player.State playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> onPlayerReady(player)
                    Player.STATE_ENDED -> {
                        pausePreview()
                        seekPreview(startMs)
                    }
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    videoSize.x = size.width
                    videoSize.y = (size.height / size.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                    updateTextureViewSize()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                toast(R.string.trim_video_failed)
                finish()
            }
        })

        if (binding.trimTextureView.isAvailable) {
            player.setVideoSurface(Surface(binding.trimTextureView.surfaceTexture))
        }
        player.prepare()
    }

    private fun onPlayerReady(player: ExoPlayer) {
        if (isDurationInitialized) {
            return
        }

        val totalDuration = player.duration
        if (totalDuration <= 0L) {
            toast(R.string.trim_video_failed)
            finish()
            return
        }

        isDurationInitialized = true
        durationMs = totalDuration
        startMs = 0L
        endMs = totalDuration

        binding.trimRangeSlider.apply {
            valueFrom = 0f
            valueTo = totalDuration.toFloat()
            values = listOf(0f, totalDuration.toFloat())
            isEnabled = !isSaving
        }
        updateRangeTimeLabels()
        seekPreview(0L)
    }

    private fun togglePlayPause() {
        if (isSaving || !isDurationInitialized) {
            return
        }

        if (isPlaying) {
            pausePreview()
        } else {
            startPreview()
        }
    }

    private fun startPreview() {
        val player = exoPlayer ?: return
        val current = player.currentPosition
        if (current < startMs || current >= endMs) {
            seekPreview(startMs)
        }

        isPlaying = true
        player.playWhenReady = true
        updatePlayPauseIcons(playing = true)
        progressHandler.removeCallbacks(progressRunnable)
        progressHandler.post(progressRunnable)
    }

    private fun pausePreview() {
        isPlaying = false
        exoPlayer?.playWhenReady = false
        progressHandler.removeCallbacks(progressRunnable)
        updatePlayPauseIcons(playing = false)
    }

    private fun seekPreview(positionMs: Long) {
        val clamped = positionMs.coerceIn(0L, durationMs)
        exoPlayer?.seekTo(clamped)
        binding.trimCurrTime.text = clamped.getFormattedDuration()
    }

    private fun updatePlayPauseIcons(playing: Boolean) {
        val iconRes = if (playing) {
            org.fossify.commons.R.drawable.ic_pause_outline_vector
        } else {
            org.fossify.commons.R.drawable.ic_play_outline_vector
        }
        binding.trimPlayPause.setImageResource(iconRes)
        binding.trimPlayOverlay.beVisibleIf(!playing)
    }

    private fun updateRangeTimeLabels() {
        binding.trimStartTime.text = startMs.getFormattedDuration()
        binding.trimEndTime.text = endMs.getFormattedDuration()
    }

    private fun isTrimRangeValid(): Boolean {
        if (durationMs <= 0L || endMs <= startMs) {
            return false
        }
        val minRequired = if (durationMs >= MIN_TRIM_DURATION_MS) MIN_TRIM_DURATION_MS else 1L
        return (endMs - startMs) >= minRequired
    }

    private fun startTrimExport() {
        val inputFile = sourceFile ?: return
        if (!isDurationInitialized || !isTrimRangeValid()) {
            toast(R.string.trim_video_invalid_range)
            return
        }

        pausePreview()
        val outputFile = createCollisionSafeOutputFile(inputFile)
        if (outputFile == null) {
            toast(R.string.trim_video_failed)
            return
        }

        activeOutputFile = outputFile
        setSavingState(true)

        val mediaItem = MediaItem.Builder()
            .setUri(inputFile.toUri())
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
            .build()

        val transformer = Transformer.Builder(this)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    activeTransformer = null
                    handleExportSuccess(outputFile)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    activeTransformer = null
                    handleExportFailure()
                }
            })
            .build()

        activeTransformer = transformer
        try {
            transformer.start(mediaItem, outputFile.absolutePath)
        } catch (ignored: Exception) {
            activeTransformer = null
            handleExportFailure()
        }
    }

    private fun createCollisionSafeOutputFile(inputFile: File): File? {
        val parentDir = inputFile.parentFile ?: return null
        val baseName = inputFile.nameWithoutExtension
        var candidate = File(parentDir, "${baseName}_trimmed.$OUTPUT_EXTENSION")
        var suffix = 1
        while (candidate.exists() || candidate.absolutePath == inputFile.absolutePath) {
            candidate = File(parentDir, "${baseName}_trimmed_$suffix.$OUTPUT_EXTENSION")
            suffix++
        }
        return candidate
    }

    private fun handleExportSuccess(outputFile: File) {
        if (isDestroyed || isFinishing) {
            return
        }

        val outputPath = outputFile.absolutePath
        val parentPath = outputFile.parentFile?.absolutePath
        rescanPaths(arrayListOf(outputPath)) {
            if (!parentPath.isNullOrEmpty()) {
                applicationContext.rescanFolderMedia(parentPath)
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) {
                    isSaving = false
                    toast(R.string.trim_video_saved)
                    setResult(RESULT_OK, Intent().putExtra(PATH, outputPath))
                    finish()
                }
            }
        }
    }

    private fun handleExportFailure() {
        deletePartialOutput()
        if (isDestroyed || isFinishing) {
            return
        }

        setSavingState(false)
        toast(R.string.trim_video_failed)
    }

    private fun deletePartialOutput() {
        val out = activeOutputFile
        activeOutputFile = null
        if (out != null && out.exists() && out.absolutePath != sourceFile?.absolutePath) {
            out.delete()
        }
    }

    private fun setSavingState(saving: Boolean) {
        isSaving = saving
        val enabled = !saving
        val controlAlpha = if (saving) DISABLED_ALPHA else ENABLED_ALPHA
        binding.trimBack.isEnabled = enabled
        binding.trimSave.isEnabled = enabled
        binding.trimPlayPause.isEnabled = enabled
        binding.trimPlayOverlay.isEnabled = enabled
        binding.trimTextureView.isEnabled = enabled
        binding.trimRangeSlider.isEnabled = enabled && isDurationInitialized
        binding.trimSave.alpha = controlAlpha
        binding.trimBack.alpha = controlAlpha
        if (saving) {
            binding.trimLoadingOverlay.beVisible()
        } else {
            binding.trimLoadingOverlay.beGone()
        }
    }

    private fun updateTextureViewSize() {
        val containerWidth = binding.trimPreviewHolder.width
        val containerHeight = binding.trimPreviewHolder.height
        if (containerWidth <= 0 || containerHeight <= 0 || videoSize.x <= 0 || videoSize.y <= 0) {
            return
        }

        val videoRatio = videoSize.x.toFloat() / videoSize.y.toFloat()
        val containerRatio = containerWidth.toFloat() / containerHeight.toFloat()
        val layoutParams = binding.trimTextureView.layoutParams
        if (videoRatio > containerRatio) {
            layoutParams.width = containerWidth
            layoutParams.height = (containerWidth / videoRatio).toInt().coerceAtLeast(1)
        } else {
            layoutParams.width = (containerHeight * videoRatio).toInt().coerceAtLeast(1)
            layoutParams.height = containerHeight
        }
        binding.trimTextureView.layoutParams = layoutParams
    }

    private fun releaseExoPlayer() {
        exoPlayer?.apply {
            stop()
            release()
        }
        exoPlayer = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        exoPlayer?.setVideoSurface(Surface(surface))
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        exoPlayer?.setVideoSurface(null)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
}
