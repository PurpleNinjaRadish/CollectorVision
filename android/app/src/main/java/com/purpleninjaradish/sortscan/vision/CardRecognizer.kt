package com.purpleninjaradish.sortscan.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

class Detection(
    val cornersPx: FloatArray,
    val sharpness: Float,
) {
    val cardPresent: Boolean get() = sharpness >= MIN_SHARPNESS

    companion object {
        const val MIN_SHARPNESS = 0.02f
    }
}

/** Runs CollectorVision's Cornelius corner detector and Milo embedder on the phone, fully offline. */
class CardRecognizer(context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val detector: OrtSession
    private val embedder: OrtSession

    init {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        }
        detector = environment.createSession(readAsset(context, "cornelius.onnx"), options)
        embedder = environment.createSession(readAsset(context, "milo.onnx"), options)
    }

    fun detect(pixels: IntArray, width: Int, height: Int): Detection {
        val size = ImageMath.DETECTOR_SIZE
        val input = ImageMath.resizeToTensor(pixels, width, height, size)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
            detector.run(mapOf("image" to tensor)).use { result ->
                val cornersBuffer = (result.get(0) as OnnxTensor).floatBuffer
                val corners = FloatArray(8) { cornersBuffer.get(it) }
                val sharpness = (result.get(2) as OnnxTensor).floatBuffer.get(0)
                return Detection(ImageMath.orderCorners(corners, width, height), sharpness)
            }
        }
    }

    fun crop(pixels: IntArray, width: Int, height: Int, detection: Detection): IntArray =
        ImageMath.warp(pixels, width, height, detection.cornersPx, ImageMath.CROP_SIZE)

    fun embed(crop: IntArray, rotate180: Boolean): FloatArray {
        val size = ImageMath.CROP_SIZE
        val input = ImageMath.cropToTensor(crop, size, rotate180)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
            embedder.run(mapOf("image" to tensor)).use { result ->
                val buffer = (result.get(0) as OnnxTensor).floatBuffer
                val embedding = FloatArray(buffer.remaining()) { buffer.get(it) }
                return ImageMath.l2Normalise(embedding)
            }
        }
    }

    override fun close() {
        detector.close()
        embedder.close()
    }

    private fun readAsset(context: Context, name: String): ByteArray =
        context.assets.open(name).use { it.readBytes() }
}
