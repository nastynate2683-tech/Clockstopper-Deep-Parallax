package com.clockstopper.deepparallax

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenterOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.Stroke
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Lets the user tap one or more points on an object, optionally mark background
 * points, and creates a transparent object layer plus a reconstructed background.
 * All inference runs on-device; the photo is never uploaded.
 */
class ObjectLayerActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("parallax", MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var positiveButton: Button
    private var source: Bitmap? = null
    private var positive = true
    private val positiveStrokes = mutableListOf<List<Pair<Float, Float>>>()
    private val negativeStrokes = mutableListOf<List<Pair<Float, Float>>>()
    private data class Mark(val positive: Boolean, val points: List<Pair<Float, Float>>)
    private val undoHistory = mutableListOf<Mark>()
    private val redoHistory = mutableListOf<Mark>()
    private var previewOverlay: Bitmap? = null
    private var activeStroke: MutableList<Pair<Float, Float>>? = null
    private var activePositive = true
    private val modelUrl = "https://storage.googleapis.com/mediapipe-models/interactive_segmenter_v2/magic_touch/int8/1/interactive_segmentation.task"
    private val modelSha256 = "38431bc66b883404e8397f74c3579404315b9b52b04a46c6346fe906a7309b03"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val imageUri = prefs.getString("image_uri", null)
        if (imageUri.isNullOrBlank()) { finish(); return }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(Color.rgb(8, 7, 11))
        }
        status = TextView(this).apply {
            text = "TAP THE OBJECT YOU WANT TO LIFT INTO 3D"
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        preview = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        try {
            contentResolver.openInputStream(Uri.parse(imageUri))?.use { stream ->
                val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                val decoded = BitmapFactory.decodeStream(stream, null, opts)
                source = decoded?.let { scaleForPhone(it, 1200) }
                if (source !== decoded) decoded?.recycle()
            }
        } catch (_: Exception) { source = null }
        if (source == null) {
            Toast.makeText(this, "Could not open the wallpaper photo.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        preview.setImageBitmap(source)
        preview.setOnTouchListener { _, event ->
            val point = toImagePoint(event.x, event.y)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    activePositive = positive
                    activeStroke = mutableListOf<Pair<Float, Float>>().also { if (point != null) it.add(point) }
                }
                MotionEvent.ACTION_MOVE -> {
                    val stroke = activeStroke
                    if (stroke != null && point != null) {
                        val last = stroke.lastOrNull()
                        if (last == null || kotlin.math.abs(last.first - point.first) + kotlin.math.abs(last.second - point.second) > 0.004f) stroke.add(point)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val stroke = activeStroke
                    if (stroke != null && point != null && (stroke.lastOrNull() != point)) stroke.add(point)
                    if (!stroke.isNullOrEmpty()) {
                        val mark = Mark(activePositive, stroke.toList())
                        if (activePositive) positiveStrokes.add(mark.points) else negativeStrokes.add(mark.points)
                        undoHistory.add(mark)
                        redoHistory.clear()
                    }
                    activeStroke = null
                    refreshMode()
                }
                MotionEvent.ACTION_CANCEL -> activeStroke = null
            }
            true
        }
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        positiveButton = Button(this).apply {
            text = "ADD OBJECT POINTS"; isAllCaps = false
            setOnClickListener { positive = true; refreshMode() }
        }
        val negativeButton = Button(this).apply {
            text = "MARK BACKGROUND"; isAllCaps = false
            setOnClickListener { positive = false; refreshMode() }
        }
        modes.addView(positiveButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        modes.addView(negativeButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(modes)
        val historyActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val undo = Button(this).apply {
            text = "UNDO"; isAllCaps = false
            setOnClickListener { undoMark() }
        }
        val redo = Button(this).apply {
            text = "REDO"; isAllCaps = false
            setOnClickListener { redoMark() }
        }
        historyActions.addView(undo, LinearLayout.LayoutParams(0, dp(44), 1f))
        historyActions.addView(redo, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(historyActions)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val reset = Button(this).apply {
            text = "RESET POINTS"; isAllCaps = false
            setOnClickListener {
                positiveStrokes.clear(); negativeStrokes.clear(); undoHistory.clear(); redoHistory.clear()
                activeStroke = null; preview.setImageBitmap(source); refreshMode()
            }
        }
        val build = Button(this).apply {
            text = "BUILD OBJECT LAYER"; isAllCaps = false
            setOnClickListener { buildLayer(this) }
        }
        actions.addView(reset, LinearLayout.LayoutParams(0, dp(52), 1f))
        actions.addView(build, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(actions)
        val note = TextView(this).apply {
            text = "Draw over the object to select it. Switch to MARK BACKGROUND and draw over mistakes, then build the layer. Repeat for other objects."
            setTextColor(Color.LTGRAY); textSize = 11f; gravity = Gravity.CENTER
        }
        root.addView(note, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun undoMark() {
        val mark = undoHistory.removeLastOrNull() ?: return
        if (mark.positive) positiveStrokes.removeAt(positiveStrokes.lastIndex)
        else negativeStrokes.removeAt(negativeStrokes.lastIndex)
        redoHistory.add(mark)
        refreshMode()
    }

    private fun redoMark() {
        val mark = redoHistory.removeLastOrNull() ?: return
        if (mark.positive) positiveStrokes.add(mark.points) else negativeStrokes.add(mark.points)
        undoHistory.add(mark)
        refreshMode()
    }

    private fun refreshMode() {
        positiveButton.text = if (positive) "✓ OBJECT POINTS" else "ADD OBJECT POINTS"
        status.text = "OBJECT STROKES: ${positiveStrokes.size}  •  EXCLUDE STROKES: ${negativeStrokes.size}"
    }

    private fun toImagePoint(x: Float, y: Float): Pair<Float, Float>? {
        val image = source ?: return null
        val vw = preview.width.toFloat(); val vh = preview.height.toFloat()
        val scale = min(vw / image.width, vh / image.height)
        if (scale <= 0f) return null
        val left = (vw - image.width * scale) / 2f
        val top = (vh - image.height * scale) / 2f
        val ix = (x - left) / (image.width * scale)
        val iy = (y - top) / (image.height * scale)
        if (ix !in 0f..1f || iy !in 0f..1f) return null
        return ix to iy
    }

    private fun buildLayer(button: Button) {
        val image = source ?: return
        if (positiveStrokes.isEmpty()) {
            Toast.makeText(this, "Tap at least one point inside the object first.", Toast.LENGTH_SHORT).show()
            return
        }
        button.isEnabled = false
        status.text = "PREPARING ON-DEVICE OBJECT SEGMENTER..."
        worker.execute {
            try {
                val model = ensureModel()
                val base = BaseOptions.builder().setModelAssetPath(model.absolutePath).build()
                val options = InteractiveSegmenterOptions.builder().setBaseOptions(base).build()
                val segmenter = InteractiveSegmenter.createFromOptions(this, options)
                val mpImage = BitmapImageBuilder(image).build()
                segmenter.setImage(mpImage)
                val strokes = mutableListOf<Stroke>()
                fun addStrokes(paths: List<List<Pair<Float, Float>>>, mode: Stroke.BrushMode) {
                    paths.forEach { path ->
                        val points = path.map { (x, y) -> NormalizedKeypoint.create(x, y) }
                        if (points.isNotEmpty()) strokes.add(
                            Stroke.builder().setBrushMode(mode).setPoints(points).setCompleted(true).build()
                        )
                    }
                }
                addStrokes(positiveStrokes, Stroke.BrushMode.POSITIVE)
                addStrokes(negativeStrokes, Stroke.BrushMode.NEGATIVE)
                val maskImage = segmenter.segment(strokes)
                mpImage.close()
                val floatBuffer = ByteBufferExtractor.extract(maskImage).asFloatBuffer()
                val maskWidth = maskImage.width
                val maskHeight = maskImage.height
                val confidence = FloatArray(maskWidth * maskHeight)
                floatBuffer.rewind()
                floatBuffer.get(confidence, 0, min(confidence.size, floatBuffer.remaining()))
                maskImage.close()
                segmenter.close()
                val mask = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                val pixels = IntArray(image.width * image.height)
                for (y in 0 until image.height) for (x in 0 until image.width) {
                    val mx = (x.toFloat() / image.width * maskWidth).toInt().coerceIn(0, maskWidth - 1)
                    val my = (y.toFloat() / image.height * maskHeight).toInt().coerceIn(0, maskHeight - 1)
                    val p = confidence[my * maskWidth + mx].coerceIn(0f, 1f)
                    // Smooth confidence cutoff keeps uncertain edge pixels translucent.
                    val t = ((p - 0.22f) / 0.58f).coerceIn(0f, 1f)
                    val alpha = (t * t * (3f - 2f * t) * 255f).toInt()
                    pixels[y * image.width + x] = Color.argb(alpha, 255, 255, 255)
                }
                // One small neighborhood pass feathers jagged mask edges.
                val softened = pixels.copyOf()
                for (y in 1 until image.height - 1) for (x in 1 until image.width - 1) {
                    val i = y * image.width + x
                    var total = 0
                    for (oy in -1..1) for (ox in -1..1) total += Color.alpha(pixels[(y + oy) * image.width + x + ox])
                    val a = (Color.alpha(pixels[i]) * 2 + total / 9) / 3
                    softened[i] = Color.argb(a, 255, 255, 255)
                }
                mask.setPixels(softened, 0, image.width, 0, 0, image.width, image.height)
                val layer = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                val srcPixels = IntArray(image.width * image.height)
                image.getPixels(srcPixels, 0, image.width, 0, 0, image.width, image.height)
                val reviewPixels = srcPixels.copyOf()
                for (i in reviewPixels.indices) {
                    val a = Color.alpha(softened[i])
                    if (a > 20) {
                        val blend = (a / 255f * 0.42f).coerceIn(0f, 0.42f)
                        val c = reviewPixels[i]
                        reviewPixels[i] = Color.rgb(
                            (Color.red(c) * (1f - blend) + 255f * blend).toInt(),
                            (Color.green(c) * (1f - blend) + 35f * blend).toInt(),
                            (Color.blue(c) * (1f - blend) + 75f * blend).toInt()
                        )
                    }
                }
                val review = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
                review.setPixels(reviewPixels, 0, image.width, 0, 0, image.width, image.height)
                for (i in srcPixels.indices) {
                    val a = Color.alpha(softened[i])
                    srcPixels[i] = (srcPixels[i] and 0x00ffffff) or (a shl 24)
                }
                layer.setPixels(srcPixels, 0, image.width, 0, 0, image.width, image.height)

                val layerDir = File(filesDir, "parallax_layers").apply { mkdirs() }
                val stamp = System.currentTimeMillis()
                val layerFile = File(layerDir, "object_$stamp.png")
                val maskFile = File(layerDir, "mask_$stamp.png")
                savePng(layer, layerFile); savePng(mask, maskFile)
                val existingLayers = prefs.getStringSet("layer_paths", emptySet())?.toMutableSet() ?: mutableSetOf()
                existingLayers.add(layerFile.absolutePath)
                val existingMasks = prefs.getStringSet("layer_mask_paths", emptySet())?.toMutableSet() ?: mutableSetOf()
                existingMasks.add(maskFile.absolutePath)
                val combined = combineMasks(image.width, image.height, existingMasks)
                val background = reconstructBackground(image, combined)
                val backgroundFile = File(layerDir, "background_$stamp.png")
                savePng(background, backgroundFile)
                prefs.edit().putStringSet("layer_paths", existingLayers)
                    .putStringSet("layer_mask_paths", existingMasks)
                    .putString("layer_background_path", backgroundFile.absolutePath)
                    .apply()
                runOnUiThread {
                    button.isEnabled = true
                    status.text = "LAYER CREATED • ${existingLayers.size} OBJECT(S) • BACKGROUND REBUILT"
                    previewOverlay?.recycle()
                    previewOverlay = review
                    preview.setImageBitmap(review)
                    // A completed cutout becomes its own layer. Clear its prompts so
                    // the next build can select a different object without duplicating this one.
                    positiveStrokes.clear()
                    negativeStrokes.clear()
                    undoHistory.clear()
                    redoHistory.clear()
                    activeStroke = null
                    Toast.makeText(this, "Object layer saved. Draw another object to add another layer, or return to preview.", Toast.LENGTH_LONG).show()
                }
                background.recycle(); combined.recycle(); mask.recycle(); layer.recycle()
            } catch (e: Exception) {
                runOnUiThread {
                    button.isEnabled = true
                    status.text = "LAYER FAILED: ${e.message ?: e.javaClass.simpleName}"
                    Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun ensureModel(): File {
        val file = File(filesDir, "interactive_segmentation.task")
        if (file.exists() && sha256(file) == modelSha256) return file
        file.delete()
        val connection = (URL(modelUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 90000; instanceFollowRedirects = true
        }
        try {
            connection.inputStream.use { input -> FileOutputStream(file).use { output -> input.copyTo(output) } }
        } finally { connection.disconnect() }
        if (sha256(file) != modelSha256) {
            file.delete()
            throw IllegalStateException("Model download verification failed. Try again on a stronger connection.")
        }
        return file
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) { val n = input.read(buffer); if (n <= 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun combineMasks(width: Int, height: Int, paths: Set<String>): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val combined = IntArray(width * height)
        paths.forEach { path ->
            val file = File(path)
            if (file.exists()) {
                val b = BitmapFactory.decodeFile(path)
                if (b != null) {
                    val scaled = if (b.width == width && b.height == height) b else Bitmap.createScaledBitmap(b, width, height, true)
                    val p = IntArray(width * height)
                    scaled.getPixels(p, 0, width, 0, 0, width, height)
                    for (i in combined.indices) if (Color.alpha(p[i]) > Color.alpha(combined[i])) combined[i] = p[i]
                    if (scaled !== b) scaled.recycle()
                    b.recycle()
                }
            }
        }
        out.setPixels(combined, 0, width, 0, 0, width, height)
        return out
    }

    // Diffusion-style hole filling: masked pixels are progressively filled from
    // neighboring known pixels. It is intentionally conservative and avoids
    // leaving a second copy of the lifted object in the background plate.
    private fun reconstructBackground(original: Bitmap, mask: Bitmap): Bitmap {
        val w = original.width; val h = original.height; val size = w * h
        val pixels = IntArray(size); original.getPixels(pixels, 0, w, 0, 0, w, h)
        val maskPixels = IntArray(size)
        mask.getPixels(maskPixels, 0, w, 0, 0, w, h)
        val alpha = IntArray(size) { Color.alpha(maskPixels[it]) }
        val known = BooleanArray(size)
        var current = pixels.copyOf()
        var minX = w; var minY = h; var maxX = 0; var maxY = 0
        for (i in 0 until size) if (alpha[i] >= 80) {
            val x = i % w; val y = i / w
            minX = min(minX, x); minY = min(minY, y)
            maxX = max(maxX, x); maxY = max(maxY, y)
        }
        // Multi-source flood fill: every unmasked pixel seeds the fill. Each masked
        // pixel is visited once, avoiding hundreds of full-image passes on phones.
        val queue = IntArray(size)
        var head = 0; var tail = 0
        for (i in 0 until size) if (alpha[i] < 80) {
            known[i] = true
            queue[tail++] = i
        }
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            if (x > 0 && !known[i - 1]) { current[i - 1] = current[i]; known[i - 1] = true; queue[tail++] = i - 1 }
            if (x < w - 1 && !known[i + 1]) { current[i + 1] = current[i]; known[i + 1] = true; queue[tail++] = i + 1 }
            if (i >= w && !known[i - w]) { current[i - w] = current[i]; known[i - w] = true; queue[tail++] = i - w }
            if (i < size - w && !known[i + w]) { current[i + w] = current[i]; known[i + w] = true; queue[tail++] = i + w }
        }
        // Relax colors inside the removed-object region so the initial nearest-edge
        // fill carries broad gradients inward instead of leaving flat color bands.
        if (tail > 0 && minX <= maxX && minY <= maxY) {
            var next = current.copyOf()
            repeat(12) {
                for (y in minY..maxY) for (x in minX..maxX) {
                    val i = y * w + x
                    if (alpha[i] < 80) continue
                    var aa = 0; var rr = 0; var gg = 0; var bb = 0; var weight = 0
                    for (oy in -1..1) for (ox in -1..1) {
                        if (ox == 0 && oy == 0) continue
                        val nx = (x + ox).coerceIn(0, w - 1)
                        val ny = (y + oy).coerceIn(0, h - 1)
                        val c = current[ny * w + nx]
                        val wt = if (ox == 0 || oy == 0) 2 else 1
                        aa += Color.alpha(c) * wt; rr += Color.red(c) * wt
                        gg += Color.green(c) * wt; bb += Color.blue(c) * wt; weight += wt
                    }
                    next[i] = Color.argb(aa / weight, rr / weight, gg / weight, bb / weight)
                }
                val swap = current
                current = next
                next = swap
            }
        }
        for (i in current.indices) if (alpha[i] in 1..180) {
            val blend = (alpha[i] / 255f).coerceIn(0f, 1f)
            current[i] = blendColor(pixels[i], current[i], blend)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            it.setPixels(current, 0, w, 0, 0, w, h)
        }
    }

    private fun blendColor(a: Int, b: Int, t: Float) = Color.argb(
        255,
        (Color.red(a) * (1f - t) + Color.red(b) * t).toInt(),
        (Color.green(a) * (1f - t) + Color.green(b) * t).toInt(),
        (Color.blue(a) * (1f - t) + Color.blue(b) * t).toInt()
    )

    private fun savePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IllegalStateException("PNG save failed") }
    }

    private fun scaleForPhone(bitmap: Bitmap, maxSide: Int): Bitmap {
        val largest = max(bitmap.width, bitmap.height)
        if (largest <= maxSide) return bitmap
        val scale = maxSide.toFloat() / largest
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        worker.shutdownNow()
        source?.recycle()
        previewOverlay?.recycle()
        super.onDestroy()
    }
}
