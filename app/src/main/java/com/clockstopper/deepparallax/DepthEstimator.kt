package com.clockstopper.deepparallax

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** One-photo monocular depth estimation. Inference runs locally; the photo is never uploaded. */
object DepthEstimator {
    private const val MODEL_URL = "https://huggingface.co/litert-community/MiDaS-small/resolve/main/midas_small_256_fp16.tflite?download=true"
    private const val MODEL_NAME = "midas_small_256_fp16.tflite"
    private const val INPUT_SIZE = 256
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun generate(context: Context, uri: Uri, callback: (Result<Bitmap>) -> Unit) {
        val app = context.applicationContext
        worker.execute {
            val result = runCatching { infer(app, uri) }
            main.post { callback(result) }
        }
    }

    private fun infer(context: Context, uri: Uri): Bitmap {
        val model = File(context.filesDir, MODEL_NAME)
        if (!model.exists() || model.length() < 10_000_000L) downloadModel(model)
        val original = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: error("The selected photo could not be decoded.")
        val factor = min(1f, 1400f / max(original.width, original.height))
        val width = max(1, (original.width * factor).toInt())
        val height = max(1, (original.height * factor).toInt())
        val working = if (original.width == width && original.height == height) original else Bitmap.createScaledBitmap(original, width, height, true)
        val inputBitmap = Bitmap.createScaledBitmap(working, INPUT_SIZE, INPUT_SIZE, true)
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        inputBitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val input = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for (pixel in pixels) {
            input.putFloat(((Color.red(pixel) / 255f) - mean[0]) / std[0])
            input.putFloat(((Color.green(pixel) / 255f) - mean[1]) / std[1])
            input.putFloat(((Color.blue(pixel) / 255f) - mean[2]) / std[2])
        }
        input.rewind()
        val output = Array(1) { Array(INPUT_SIZE) { FloatArray(INPUT_SIZE) } }
        var interpreter: Interpreter? = null
        var delegate: GpuDelegate? = null
        try {
            try {
                delegate = GpuDelegate()
                interpreter = Interpreter(model, Interpreter.Options().addDelegate(delegate).setNumThreads(2))
                validateModelTensors(interpreter)
                interpreter.run(input, output)
            } catch (gpuError: Throwable) {
                interpreter?.close()
                interpreter = null
                delegate?.close()
                delegate = null
                interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2).setUseXNNPACK(false))
                validateModelTensors(interpreter)
                interpreter.run(input, output)
            }
            val values = output[0]
            var low = Float.POSITIVE_INFINITY
            var high = Float.NEGATIVE_INFINITY
            for (row in values) for (v in row) {
                if (v < low) low = v
                if (v > high) high = v
            }
            val range = (high - low).coerceAtLeast(0.00001f)
            val depthPixels = IntArray(width * height)
            for (y in 0 until height) {
                val sy = (y.toFloat() / height * INPUT_SIZE).toInt().coerceIn(0, INPUT_SIZE - 1)
                for (x in 0 until width) {
                    val sx = (x.toFloat() / width * INPUT_SIZE).toInt().coerceIn(0, INPUT_SIZE - 1)
                    val gray = (((values[sy][sx] - low) / range) * 255f).toInt().coerceIn(0, 255)
                    depthPixels[y * width + x] = Color.rgb(gray, gray, gray)
                }
            }
            return Bitmap.createBitmap(depthPixels, width, height, Bitmap.Config.ARGB_8888)
        } finally {
            interpreter?.close()
            delegate?.close()
            if (inputBitmap !== working) inputBitmap.recycle()
            if (working !== original) working.recycle()
            original.recycle()
        }
    }

    private fun validateModelTensors(interpreter: Interpreter) {
        val inputShape = interpreter.getInputTensor(0).shape()
        val outputShape = interpreter.getOutputTensor(0).shape()
        require(inputShape.contentEquals(intArrayOf(1, INPUT_SIZE, INPUT_SIZE, 3))) {
            "Unexpected depth model input shape: ${inputShape.contentToString()}"
        }
        require(outputShape.contentEquals(intArrayOf(1, INPUT_SIZE, INPUT_SIZE))) {
            "Unexpected depth model output shape: ${outputShape.contentToString()}"
        }
    }

    private fun downloadModel(destination: File) {
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 60000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) error("Depth model download failed (${connection.responseCode}).")
            val temp = File(destination.parentFile, destination.name + ".part")
            connection.inputStream.use { input -> FileOutputStream(temp).use { output -> input.copyTo(output) } }
            if (temp.length() < 10_000_000L) {
                temp.delete()
                error("The downloaded depth model was incomplete.")
            }
            if (destination.exists()) destination.delete()
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }
        } finally {
            connection.disconnect()
        }
    }
}
