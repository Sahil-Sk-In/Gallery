package org.fossify.gallery.activities

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.EditText
import android.widget.TextView
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.Target
import org.fossify.commons.dialogs.SaveAsDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.R
import org.fossify.gallery.databinding.ActivityEditBinding
import org.fossify.gallery.extensions.getCompressionFormatFromUri
import org.fossify.gallery.extensions.proposeNewFilePath
import org.fossify.gallery.extensions.fixDateTaken
import org.fossify.gallery.helpers.getPermissionToRequest
import org.fossify.gallery.extensions.readExif
import org.fossify.gallery.extensions.writeExif
import org.fossify.gallery.views.XiaomiCropCanvas
import org.fossify.gallery.views.XiaomiMarkupCanvas
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.roundToInt

class EditActivity : SimpleActivity() {

    private val binding by viewBinding(ActivityEditBinding::inflate)
    private var uri: Uri? = null
    private var originalUri: Uri? = null
    private var saveUri: Uri? = null
    private var oldExif: ExifInterface? = null
    private var loadedBitmap: Bitmap? = null

    private var isCropTab = true
    private var currentShapeIndex = 0
    private val shapeModes = listOf(
        Pair(XiaomiMarkupCanvas.Mode.SHAPE_ARROW, "Arrow"),
        Pair(XiaomiMarkupCanvas.Mode.SHAPE_RECT, "Rect"),
        Pair(XiaomiMarkupCanvas.Mode.SHAPE_CIRCLE, "Circle")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        setupEdgeToEdge(
            padTopSystem = listOf(binding.topBar),
            padBottomSystem = listOf(binding.bottomMainTabs)
        )

        handlePermission(getPermissionToRequest()) { granted ->
            if (!granted) {
                toast(org.fossify.commons.R.string.no_storage_permissions)
                finish()
                return@handlePermission
            }
            initEditor()
        }
    }

    private fun initEditor() {
        if (intent.data == null) {
            toast(R.string.invalid_image_path)
            finish()
            return
        }

        uri = intent.data!!
        originalUri = uri

        val extras = intent.extras
        if (extras?.containsKey(REAL_FILE_PATH) == true) {
            val realPath = extras.getString(REAL_FILE_PATH)
            if (realPath != null) {
                uri = when {
                    isPathOnOTG(realPath) -> uri
                    realPath.startsWith("file:/") -> realPath.toUri()
                    else -> Uri.fromFile(File(realPath))
                }
            }
        } else {
            getRealPathFromURI(uri!!)?.apply {
                uri = Uri.fromFile(File(this))
            }
        }

        saveUri = when {
            extras?.containsKey(MediaStore.EXTRA_OUTPUT) == true && extras.get(MediaStore.EXTRA_OUTPUT) is Uri ->
                extras.get(MediaStore.EXTRA_OUTPUT) as Uri
            else -> uri
        }

        try {
            oldExif = uri?.let { readExif(it) }
        } catch (ignored: Exception) {}

        loadBitmap()
        setupTopBar()
        setupBottomMainTabs()
        setupCropControls()
        setupMarkupControls()
    }

    private fun loadBitmap() {
        ensureBackgroundThread {
            try {
                val bmp = Glide.with(applicationContext)
                    .asBitmap()
                    .load(uri)
                    .submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
                    .get()

                loadedBitmap = bmp
                runOnUiThread {
                    binding.cropCanvas.baseBitmap = bmp
                    binding.markupCanvas.baseBitmap = bmp
                }
            } catch (e: Exception) {
                runOnUiThread {
                    showErrorToast(e)
                    finish()
                }
            }
        }
    }

    private fun setupTopBar() {
        binding.btnClose.setOnClickListener { finish() }

        updateUndoRedoState(canUndo = false, canRedo = false)

        binding.btnUndo.setOnClickListener {
            if (!isCropTab) {
                binding.markupCanvas.undo()
            } else {
                binding.cropCanvas.resetCrop()
                binding.cropRuler.resetAngle()
                binding.tvCropDegree.text = "0°"
            }
        }

        binding.btnRedo.setOnClickListener {
            if (!isCropTab) {
                binding.markupCanvas.redo()
            }
        }

        binding.markupCanvas.onHistoryChanged = { canUndo, canRedo ->
            updateUndoRedoState(canUndo, canRedo)
        }

        binding.btnSave.setOnClickListener {
            showSaveOptionsPanel()
        }
    }

    private fun updateUndoRedoState(canUndo: Boolean, canRedo: Boolean) {
        binding.btnUndo.alpha = if (canUndo) 1.0f else 0.35f
        binding.btnUndo.isEnabled = canUndo
        binding.btnRedo.alpha = if (canRedo) 1.0f else 0.35f
        binding.btnRedo.isEnabled = canRedo
    }

    private fun setupBottomMainTabs() {
        binding.tabCrop.setOnClickListener {
            if (!isCropTab) switchTab(cropSelected = true)
        }

        binding.tabMarkup.setOnClickListener {
            if (isCropTab) switchTab(cropSelected = false)
        }
    }

    private fun switchTab(cropSelected: Boolean) {
        isCropTab = cropSelected

        if (cropSelected) {
            // Highlight Crop tab
            binding.tabCrop.setBackgroundResource(R.drawable.miui_tab_selected_bg)
            binding.tabCrop.setTextColor(Color.BLACK)
            binding.tabMarkup.background = null
            binding.tabMarkup.setTextColor(Color.parseColor("#B0B0B8"))

            binding.cropControls.beVisible()
            binding.markupControls.beGone()

            binding.cropCanvas.beVisible()
            binding.markupCanvas.beGone()

            updateUndoRedoState(canUndo = true, canRedo = false)
        } else {
            // Synchronize cropped bitmap to markup canvas
            val currentCropped = binding.cropCanvas.getCroppedBitmap() ?: loadedBitmap
            if (currentCropped != null) {
                binding.markupCanvas.baseBitmap = currentCropped
            }

            // Highlight Markup tab
            binding.tabMarkup.setBackgroundResource(R.drawable.miui_tab_selected_bg)
            binding.tabMarkup.setTextColor(Color.BLACK)
            binding.tabCrop.background = null
            binding.tabCrop.setTextColor(Color.parseColor("#B0B0B8"))

            binding.markupControls.beVisible()
            binding.cropControls.beGone()

            binding.markupCanvas.beVisible()
            binding.cropCanvas.beGone()

            updateUndoRedoState(binding.markupCanvas.canUndo(), binding.markupCanvas.canRedo())
        }
    }

    private fun setupCropControls() {
        binding.btnCropMirror.setOnClickListener {
            binding.cropCanvas.flipHorizontal()
        }

        binding.btnCropAuto.setOnClickListener {
            binding.cropCanvas.resetCrop()
            binding.cropRuler.resetAngle()
            binding.tvCropDegree.text = "0°"
            toast("Auto adjusted")
        }

        binding.btnCropRotate90.setOnClickListener {
            binding.cropCanvas.rotate90()
        }

        binding.cropRuler.onAngleChanged = { angle ->
            binding.tvCropDegree.text = "${angle.roundToInt()}°"
            binding.cropCanvas.fineAngle = angle
        }

        // Aspect ratio card toggle
        binding.cardCropAspect.setOnClickListener {
            if (binding.aspectChipsScroll.isVisible()) {
                binding.aspectChipsScroll.beGone()
                setCardNormal(binding.cardCropAspect, binding.textCropAspect, binding.iconCropAspect)
            } else {
                binding.aspectChipsScroll.beVisible()
                setCardSelected(binding.cardCropAspect, binding.textCropAspect, binding.iconCropAspect)
            }
        }

        binding.cardCropRotate.setOnClickListener {
            setCardSelected(binding.cardCropRotate, binding.textCropRotate, binding.iconCropRotate)
            setCardNormal(binding.cardCropAspect, binding.textCropAspect, binding.iconCropAspect)
            binding.aspectChipsScroll.beGone()
        }

        binding.cardCropFlipH.setOnClickListener {
            binding.cropCanvas.flipHorizontal()
        }

        binding.cardCropFlipV.setOnClickListener {
            binding.cropCanvas.flipVertical()
        }

        // Aspect chips
        val chips = listOf(
            Triple(binding.chipFree, 0f, "Free"),
            Triple(binding.chip11, 1f, "1:1"),
            Triple(binding.chip169, 16f / 9f, "16:9"),
            Triple(binding.chip916, 9f / 16f, "9:16"),
            Triple(binding.chip43, 4f / 3f, "4:3"),
            Triple(binding.chip34, 3f / 4f, "3:4")
        )

        chips.forEach { (chip, ratio, _) ->
            chip.setOnClickListener {
                binding.cropCanvas.targetAspectRatio = ratio
                chips.forEach { (c, _, _) ->
                    if (c == chip) {
                        c.setBackgroundResource(R.drawable.miui_card_bg_selected)
                        c.setTextColor(Color.BLACK)
                    } else {
                        c.setBackgroundResource(R.drawable.miui_card_bg_normal)
                        c.setTextColor(Color.WHITE)
                    }
                }
            }
        }
    }

    private fun setupMarkupControls() {
        // Color palette
        val colors = listOf(
            Pair(binding.colorYellow, 0xFFFFCE16.toInt()),
            Pair(binding.colorWhite, 0xFFFFFFFF.toInt()),
            Pair(binding.colorRed, 0xFFFF4444.toInt()),
            Pair(binding.colorBlue, 0xFF33B5E5.toInt()),
            Pair(binding.colorGreen, 0xFF99CC00.toInt()),
            Pair(binding.colorBlack, 0xFF000000.toInt())
        )

        colors.forEach { (view, col) ->
            view.setOnClickListener {
                binding.markupCanvas.currentColor = col
                colors.forEach { (v, _) -> v.scaleX = if (v == view) 1.25f else 1.0f; v.scaleY = v.scaleX }
            }
        }
        binding.colorYellow.scaleX = 1.25f
        binding.colorYellow.scaleY = 1.25f

        // Markup mode cards
        val markupCards = listOf(
            binding.cardMarkupDoodle,
            binding.cardMarkupMosaic,
            binding.cardMarkupEraser,
            binding.cardMarkupShape,
            binding.cardMarkupText
        )

        fun selectMarkupCard(selectedView: android.view.View) {
            markupCards.forEach { card ->
                val isSel = (card == selectedView)
                card.setBackgroundResource(if (isSel) R.drawable.miui_card_bg_selected else R.drawable.miui_card_bg_normal)
                val tv = (card as? android.view.ViewGroup)?.getChildAt(1) as? TextView
                val iv = (card as? android.view.ViewGroup)?.getChildAt(0) as? android.widget.ImageView
                tv?.setTextColor(if (isSel) Color.BLACK else Color.WHITE)
                if (isSel) iv?.setColorFilter(Color.BLACK) else iv?.clearColorFilter()
            }
        }

        binding.cardMarkupDoodle.setOnClickListener {
            binding.markupCanvas.currentMode = XiaomiMarkupCanvas.Mode.DOODLE
            selectMarkupCard(it)
        }

        binding.cardMarkupMosaic.setOnClickListener {
            binding.markupCanvas.currentMode = XiaomiMarkupCanvas.Mode.MOSAIC
            selectMarkupCard(it)
        }

        binding.cardMarkupEraser.setOnClickListener {
            binding.markupCanvas.currentMode = XiaomiMarkupCanvas.Mode.ERASER
            selectMarkupCard(it)
        }

        binding.cardMarkupShape.setOnClickListener {
            val (mode, label) = shapeModes[currentShapeIndex]
            binding.markupCanvas.currentMode = mode
            binding.textMarkupShape.text = label
            currentShapeIndex = (currentShapeIndex + 1) % shapeModes.size
            selectMarkupCard(it)
        }

        binding.cardMarkupText.setOnClickListener {
            showTextInputDialog()
            selectMarkupCard(it)
        }
    }

    private fun showTextInputDialog() {
        val input = EditText(this).apply {
            hint = "Enter text"
            setText(binding.markupCanvas.currentText)
            setSelection(text.length)
        }

        AlertDialog.Builder(this)
            .setTitle("Add Text")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val txt = input.text.toString().trim()
                if (txt.isNotEmpty()) {
                    binding.markupCanvas.currentText = txt
                    binding.markupCanvas.currentMode = XiaomiMarkupCanvas.Mode.TEXT
                    toast("Tap anywhere on the photo to place text")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setCardSelected(card: android.view.View, text: TextView, icon: android.widget.ImageView) {
        card.setBackgroundResource(R.drawable.miui_card_bg_selected)
        text.setTextColor(Color.BLACK)
        icon.setColorFilter(Color.BLACK)
    }

    private fun setCardNormal(card: android.view.View, text: TextView, icon: android.widget.ImageView) {
        card.setBackgroundResource(R.drawable.miui_card_bg_normal)
        text.setTextColor(Color.WHITE)
        icon.clearColorFilter()
    }

    private fun showSaveOptionsPanel() {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_xiaomi_save_options, null)
        dialog.setContentView(view)

        dialog.window?.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)?.background = null

        view.findViewById<android.view.View>(R.id.option_overwrite).setOnClickListener {
            dialog.dismiss()
            saveImage(overwrite = true)
        }

        view.findViewById<android.view.View>(R.id.option_save_as_new).setOnClickListener {
            dialog.dismiss()
            saveImage(overwrite = false)
        }

        view.findViewById<android.view.View>(R.id.btn_cancel_save).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun resolveSaveAsPath(callback: (String) -> Unit) {
        val targetUri = saveUri ?: uri ?: return
        resolveUriScheme(
            uri = targetUri,
            onPath = { path ->
                SaveAsDialog(this, path, true, callback = callback)
            },
            onContentUri = { contentUri ->
                val (path, append) = proposeNewFilePath(contentUri)
                SaveAsDialog(this, path, append, callback = callback)
            }
        )
    }

    private fun saveImage(overwrite: Boolean) {
        toast(org.fossify.commons.R.string.saving)

        ensureBackgroundThread {
            try {
                // 1. Get cropped bitmap
                val cropped = binding.cropCanvas.getCroppedBitmap() ?: loadedBitmap ?: return@ensureBackgroundThread

                // 2. Apply markup layers if any
                val finalBitmap = binding.markupCanvas.applyMarkup(cropped)

                // 3. Save
                val targetUri = saveUri ?: uri ?: return@ensureBackgroundThread

                if (overwrite) {
                    resolveUriScheme(
                        uri = targetUri,
                        onPath = { path ->
                            ensureWritablePath(targetPath = path, confirmOverwrite = false) { safePath ->
                                saveBitmapToPath(finalBitmap, safePath)
                            }
                        },
                        onContentUri = { contentUri ->
                            saveBitmapToContentUri(finalBitmap, contentUri)
                        }
                    )
                } else {
                    runOnUiThread {
                        resolveSaveAsPath { safePath ->
                            saveBitmapToPath(finalBitmap, safePath)
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { showErrorToast(e) }
            }
        }
    }

    private fun saveBitmapToPath(bitmap: Bitmap, path: String) {
        try {
            ensureBackgroundThread {
                val file = File(path)
                val fileDirItem = FileDirItem(path, path.getFilenameFromPath())
                try {
                    val out = FileOutputStream(file)
                    saveBitmapToFile(file, bitmap, out)
                } catch (ignored: Exception) {
                    getFileOutputStream(fileDirItem, true) { outStream ->
                        if (outStream != null) {
                            saveBitmapToFile(file, bitmap, outStream)
                        } else {
                            toast(R.string.image_editing_failed)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }

    private fun saveBitmapToFile(file: File, bitmap: Bitmap, out: OutputStream) {
        out.use {
            bitmap.compress(file.absolutePath.getCompressionFormat(), 95, out)
        }

        try {
            writeExif(oldExif, file.toUri())
        } catch (ignored: Exception) {}

        runOnUiThread {
            setResult(RESULT_OK, intent)
            scanFinalPath(file.absolutePath)
        }
    }

    private fun saveBitmapToContentUri(bitmap: Bitmap, contentUri: Uri) {
        ensureBackgroundThread {
            var out: OutputStream? = null
            try {
                out = contentResolver.openOutputStream(contentUri, "wt")
                    ?: contentResolver.openOutputStream(contentUri)
                if (out == null) {
                    val (path, append) = proposeNewFilePath(contentUri)
                    runOnUiThread {
                        SaveAsDialog(this, path, append) { safePath ->
                            saveBitmapToPath(bitmap, safePath)
                        }
                    }
                    return@ensureBackgroundThread
                }

                bitmap.compress(getCompressionFormatFromUri(contentUri), 95, out)
                out.flush()

                try {
                    writeExif(oldExif, contentUri)
                } catch (ignored: Exception) {}

                runOnUiThread {
                    setResult(RESULT_OK, intent)
                    toast(org.fossify.commons.R.string.file_saved)
                    finish()
                }
            } catch (e: Exception) {
                showErrorToast(e)
            } finally {
                try { out?.close() } catch (ignored: Exception) {}
            }
        }
    }

    private fun scanFinalPath(path: String) {
        val paths = arrayListOf(path)
        rescanPaths(paths) {
            try {
                fixDateTaken(paths, false)
            } catch (ignored: Exception) {}
            setResult(RESULT_OK, intent)
            toast(org.fossify.commons.R.string.file_saved)
            finish()
        }
    }
}
