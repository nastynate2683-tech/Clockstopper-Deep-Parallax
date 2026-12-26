package com.clockstopper.deepparallax

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.os.SystemClock
import android.util.Log
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.exp

class ParallaxWallpaperService : WallpaperService() {
    companion object { private const val TAG = "ClockstopperWallpaper" }

    override fun onCreateEngine(): Engine {
        Log.i(TAG, "onCreateEngine")
        return ParallaxEngine()
    }

    inner class ParallaxEngine : Engine(), SensorEventListener {
        private val prefs by lazy { getSharedPreferences("parallax", Context.MODE_PRIVATE) }
        private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
        private val accelerometer by lazy { sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var visibleNow = false
        private var tiltX = 0f
        private var tiltY = 0f
        private var smoothX = 0f
        private var smoothY = 0f
        private var bitmap: Bitmap? = null
        private var depthBitmap: Bitmap? = null
        private var layerBackground: Bitmap? = null
        private var layerBitmaps: List<Bitmap> = emptyList()
        private var layerPaths: List<String> = emptyList()
        private var loadedLayerSignature: String? = null
        private var loadedUri: String? = null
        private var loadedDepthUri: String? = null
        private val meshColumns = 40
        private val meshRows = 60
        private val meshVertices = FloatArray((meshColumns + 1) * (meshRows + 1) * 2)
        private var depthOffsets = FloatArray((meshColumns + 1) * (meshRows + 1))
        private var lastSensorDrawMs = 0L
        private var lastSensorTimeMs = 0L

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            Log.i(TAG, "surface created")
            if (visibleNow) {
                loadImages()
                drawFrame()
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            Log.i(TAG, "visibility changed: $visible")
            visibleNow = visible
            if (visible) {
                if (prefs.getBoolean("motion_enabled", true)) accelerometer?.let {
                    sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
                }
                loadImages()
                drawFrame()
            } else sensorManager.unregisterListener(this)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            Log.i(TAG, "surface changed: " + width + "x" + height)
            if (visibleNow) {
                loadImages()
                drawFrame()
            }
        }

        private fun decode(uriText: String?): Bitmap? {
            if (uriText.isNullOrBlank()) return null
            return try {
                val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                when {
                    uriText.startsWith("/") -> BitmapFactory.decodeFile(uriText, options)
                    uriText.startsWith("file://") -> BitmapFactory.decodeFile(Uri.parse(uriText).path, options)
                    else -> contentResolver.openInputStream(Uri.parse(uriText))?.use { BitmapFactory.decodeStream(it, null, options) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Image decode failed (" + uriText.substringBefore(':') + ")", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Image decode ran out of memory", e)
                null
            }
        }

        private fun loadImages() {
            val imageUri = prefs.getString("image_path", null) ?: prefs.getString("image_uri", null)
            if (imageUri != loadedUri || bitmap == null || bitmap?.isRecycled == true) {
                bitmap?.recycle()
                bitmap = decode(imageUri)
                // Remember failed reads too; otherwise every animation frame retries a bad URI.
                loadedUri = imageUri
                Log.i(TAG, "source image load: " + if (bitmap == null) "FAILED" else "OK")
            }

            val depthPath = prefs.getString("depth_path", null)
            val depthUri = prefs.getString("depth_uri", null)
            val depthSource = depthPath ?: depthUri
            if (depthSource != loadedDepthUri) {
                depthBitmap?.recycle()
                // The wallpaper itself is not a depth map. Ignore identical URIs safely.
                depthBitmap = if (!depthSource.isNullOrBlank() && depthSource != imageUri) decode(depthSource) else null
                loadedDepthUri = depthSource
                cacheDepthOffsets(depthBitmap)
            }
            loadLayerImages()
        }

        private fun loadLayerImages() {
            val available = (prefs.getStringSet("layer_paths", emptySet()) ?: emptySet()).toSet()
            val savedOrder = prefs.getString("layer_order", "").orEmpty().split("|")
                .filter { it.isNotBlank() && available.contains(it) }
            val paths = savedOrder.distinct() + available.filterNot { savedOrder.contains(it) }.sorted()
            val backgroundPath = prefs.getString("layer_background_path", null)
            val signature = (listOf(backgroundPath ?: "") + paths).joinToString("|")
            if (signature == loadedLayerSignature) return
            layerBitmaps.forEach { if (!it.isRecycled) it.recycle() }
            layerBackground?.let { if (!it.isRecycled) it.recycle() }
            layerBitmaps = emptyList()
            layerBackground = null
            loadedLayerSignature = signature
            if (backgroundPath != null) layerBackground = decode(backgroundPath)
            val decodedLayers = paths.filter { java.io.File(it).exists() }.mapNotNull { path ->
                decode(path)?.let { path to it }
            }
            layerPaths = decodedLayers.map { it.first }
            layerBitmaps = decodedLayers.map { it.second }
            if (layerBackground == null || layerBitmaps.isEmpty()) {
                layerBitmaps.forEach { if (!it.isRecycled) it.recycle() }
                layerBitmaps = emptyList()
                layerPaths = emptyList()
                layerBackground?.let { if (!it.isRecycled) it.recycle() }
                layerBackground = null
            }
        }

        // Sample the depth map once when it changes. The render loop then only moves
        // cached vertices instead of doing thousands of Bitmap.getPixel calls per frame.
        private fun cacheDepthOffsets(depth: Bitmap?) {
            if (depth == null || depth.isRecycled) {
                depthOffsets.fill(0f)
                return
            }
            var index = 0
            for (row in 0..meshRows) {
                val sy = (row.toFloat() / meshRows * (depth.height - 1)).toInt().coerceIn(0, depth.height - 1)
                for (col in 0..meshColumns) {
                    val sx = (col.toFloat() / meshColumns * (depth.width - 1)).toInt().coerceIn(0, depth.width - 1)
                    var total = 0f
                    var samples = 0
                    for (oy in -1..1) for (ox in -1..1) {
                        val px = (sx + ox).coerceIn(0, depth.width - 1)
                        val py = (sy + oy).coerceIn(0, depth.height - 1)
                        val pixel = depth.getPixel(px, py)
                        total += (Color.red(pixel) * 0.299f + Color.green(pixel) * 0.587f + Color.blue(pixel) * 0.114f) / 255f
                        samples++
                    }
                    depthOffsets[index++] = ((total / samples) - 0.5f) * 2f
                }
            }
        }

        private fun buildDepthMesh(image: Bitmap, dst: RectF, dx: Float, dy: Float): FloatArray {
            var out = 0
            var index = 0
            val depthScale = 0.30f
            val motionX = dx / max(1f, dst.width()) * image.width * depthScale
            val motionY = dy / max(1f, dst.height()) * image.height * depthScale
            for (row in 0..meshRows) {
                val v = row.toFloat() / meshRows
                for (col in 0..meshColumns) {
                    val u = col.toFloat() / meshColumns
                    val offset = depthOffsets[index++]
                    // The 10% overscan keeps displaced outer vertices beyond the visible crop.
                    meshVertices[out++] = image.width * u + motionX * offset
                    meshVertices[out++] = image.height * v + motionY * offset
                }
            }
            return meshVertices
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (!visibleNow || !prefs.getBoolean("motion_enabled", true)) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastSensorDrawMs < 16L) return
            val dt = if (lastSensorTimeMs == 0L) 0.02f else ((now - lastSensorTimeMs) / 1000f).coerceIn(0.005f, 0.08f)
            lastSensorTimeMs = now
            lastSensorDrawMs = now
            val sensitivity = (prefs.getInt("sensitivity", 100) / 100f).coerceIn(0f, 1.5f)
            val speed = (prefs.getInt("motion_speed", 100) / 100f).coerceIn(0.2f, 2f)
            tiltX = ((event.values[0] / 9.8f) * sensitivity).coerceIn(-1f, 1f)
            tiltY = ((event.values[1] / 9.8f) * sensitivity).coerceIn(-1f, 1f)
            val tau = (0.12f / speed).coerceIn(0.035f, 0.35f)
            val blend = (1f - exp(-dt / tau)).coerceIn(0f, 1f)
            smoothX += (tiltX - smoothX) * blend
            smoothY += (tiltY - smoothY) * blend
            drawFrame()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        private fun drawPlain(canvas: Canvas, image: Bitmap, rect: RectF) {
            if (!image.isRecycled) canvas.drawBitmap(image, null, rect, paint)
        }

        private fun drawFrame() {
            if (!visibleNow) return
            val currentImageUri = prefs.getString("image_path", null) ?: prefs.getString("image_uri", null)
            val currentDepthPath = prefs.getString("depth_path", null)
            val currentDepthUri = prefs.getString("depth_uri", null)
            val currentDepthSource = currentDepthPath ?: currentDepthUri
            if (loadedUri != currentImageUri || loadedDepthUri != currentDepthSource) loadImages()
            loadLayerImages()

            var canvas: Canvas? = null
            try {
                canvas = surfaceHolder.lockCanvas()
                if (canvas == null) return
                val w = canvas.width.toFloat()
                val h = canvas.height.toFloat()
                canvas.drawColor(Color.rgb(8, 12, 24))
                val image = bitmap
                if (image == null || image.isRecycled) {
                    paint.color = Color.rgb(226, 48, 72)
                    paint.style = Paint.Style.FILL
                    paint.textSize = 42f
                    canvas.drawText("CLOCKSTOPPER", 32f, h * 0.48f, paint)
                    paint.color = Color.LTGRAY
                    paint.textSize = 22f
                    canvas.drawText("CHOOSE AN IMAGE TO BEGIN", 34f, h * 0.48f + 38f, paint)
                    return
                }

                // Reconstructed background is the base plate when transparent layers exist.
                val baseImage = layerBackground?.takeIf { layerBitmaps.isNotEmpty() } ?: image
                val baseScale = max(w / baseImage.width.toFloat(), h / baseImage.height.toFloat())
                val scale = baseScale * 1.16f
                val drawW = baseImage.width * scale
                val drawH = baseImage.height * scale
                val strength = if (prefs.getBoolean("motion_enabled", true)) prefs.getInt("strength", 55).coerceIn(0, 100) / 100f else 0f
                val range = min(w, h) * 0.03f * strength
                val dx = smoothX * range
                val dy = -smoothY * range
                val left = (w - drawW) / 2f
                val top = (h - drawH) / 2f
                val dst = RectF(left, top, left + drawW, top + drawH)
                val shifted = RectF(dst.left + dx, dst.top + dy, dst.right + dx, dst.bottom + dy)

                if (layerBackground != null && layerBitmaps.isNotEmpty()) {
                    val bgShift = 0.18f
                    drawPlain(canvas, layerBackground!!, RectF(
                        dst.left + dx * bgShift, dst.top + dy * bgShift,
                        dst.right + dx * bgShift, dst.bottom + dy * bgShift
                    ))
                    // Stored order is front-to-back; paint back-to-front so foreground
                    // objects naturally cover objects behind them.
                    for (index in layerBitmaps.indices.reversed()) {
                        val layer = layerBitmaps[index]
                        if (!layer.isRecycled) {
                            val path = layerPaths.getOrNull(index).orEmpty()
                            val individual = (prefs.getInt("layer_motion_${path.hashCode()}", 100) / 100f).coerceIn(0.25f, 2.2f)
                            val parallax = individual * (1.05f + index * 0.08f)
                            val layerDx = dx * parallax
                            val layerDy = dy * parallax
                            // A restrained perspective scale reinforces the sense that
                            // nearer layers occupy a slightly different camera plane.
                            val perspective = (1f + ((abs(layerDx) + abs(layerDy)) /
                                max(1f, min(w, h))) * 0.22f).coerceIn(1f, 1.02f)
                            val halfW = dst.width() * perspective * 0.5f
                            val halfH = dst.height() * perspective * 0.5f
                            val centerX = (dst.left + dst.right) * 0.5f + layerDx
                            val centerY = (dst.top + dst.bottom) * 0.5f + layerDy
                            drawPlain(canvas, layer, RectF(
                                centerX - halfW, centerY - halfH,
                                centerX + halfW, centerY + halfH
                            ))
                        }
                    }
                } else {
                val depth = depthBitmap
                if (depth != null && !depth.isRecycled && strength > 0f) {
                    // Draw the image exactly once through the depth mesh. Drawing a
                    // stationary/plain copy underneath creates doubled edges and makes
                    // painted depth regions look like they are stuck to the screen.
                    var meshDrawn = false
                    var savedCanvas = false
                    try {
                        val vertices = buildDepthMesh(image, shifted, dx, dy)
                        canvas.save()
                        savedCanvas = true
                        canvas.translate(shifted.left, shifted.top)
                        canvas.scale(scale, scale)
                        canvas.drawBitmapMesh(image, meshColumns, meshRows, vertices, 0, null, 0, paint)
                        canvas.restore()
                        savedCanvas = false
                        meshDrawn = true
                    } catch (_: Throwable) {
                        if (savedCanvas) canvas.restore()
                    }
                    if (!meshDrawn) drawPlain(canvas, image, shifted)
                } else {
                    drawPlain(canvas, image, shifted)
                }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "drawFrame failed", e)
                // If anything unexpected happens, make one final attempt to show the
                // normal wallpaper instead of leaving a black surface.
                try {
                    if (canvas != null) {
                        canvas.drawColor(Color.rgb(8, 12, 24))
                        bitmap?.let { if (!it.isRecycled) {
                            val drawW = canvas.width.toFloat()
                            val drawH = canvas.height.toFloat()
                            drawPlain(canvas, it, RectF(0f, 0f, drawW, drawH))
                        }}
                    }
                } catch (_: Throwable) { }
            } finally {
                if (canvas != null) {
                    try { surfaceHolder.unlockCanvasAndPost(canvas) } catch (_: Throwable) { }
                }
            }
        }

        override fun onDestroy() {
            Log.i(TAG, "engine destroyed")
            visibleNow = false
            sensorManager.unregisterListener(this)
            bitmap?.recycle()
            depthBitmap?.recycle()
            layerBitmaps.forEach { if (!it.isRecycled) it.recycle() }
            layerBackground?.recycle()
            bitmap = null
            depthBitmap = null
            layerBackground = null
            layerBitmaps = emptyList()
            layerPaths = emptyList()
            super.onDestroy()
        }
    }
}
