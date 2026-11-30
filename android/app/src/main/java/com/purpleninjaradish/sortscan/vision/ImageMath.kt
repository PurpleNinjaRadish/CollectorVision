package com.purpleninjaradish.sortscan.vision

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min

/**
 * Pixel math shared by detection and embedding. Mirrors CollectorVision's Python pipeline:
 * half-pixel bilinear resize (cv2.INTER_LINEAR), ImageNet normalisation, corner ordering with
 * the shortest edge on top, and a perspective warp to a 448x448 crop (cv2.warpPerspective).
 * Verified against the Python pipeline with a numpy mirror (cosine similarity 1.0000).
 */
object ImageMath {
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    const val DETECTOR_SIZE = 384
    const val CROP_SIZE = 448

    /** ARGB pixels -> CHW float tensor, bilinear-resized to size x size and ImageNet-normalised. */
    fun resizeToTensor(pixels: IntArray, width: Int, height: Int, size: Int): FloatArray {
        val plane = size * size
        val out = FloatArray(3 * plane)
        val scaleX = width.toFloat() / size
        val scaleY = height.toFloat() / size
        val x0s = IntArray(size)
        val x1s = IntArray(size)
        val wxs = FloatArray(size)
        for (ox in 0 until size) {
            val fx = ((ox + 0.5f) * scaleX - 0.5f).coerceIn(0f, (width - 1).toFloat())
            val x0 = fx.toInt()
            x0s[ox] = x0
            x1s[ox] = min(x0 + 1, width - 1)
            wxs[ox] = fx - x0
        }
        for (oy in 0 until size) {
            val fy = ((oy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, height - 1)
            val wy = fy - y0
            val row0 = y0 * width
            val row1 = y1 * width
            for (ox in 0 until size) {
                val wx = wxs[ox]
                val p00 = pixels[row0 + x0s[ox]]
                val p01 = pixels[row0 + x1s[ox]]
                val p10 = pixels[row1 + x0s[ox]]
                val p11 = pixels[row1 + x1s[ox]]
                val index = oy * size + ox
                for (c in 0 until 3) {
                    val shift = 16 - 8 * c
                    val top = ((p00 shr shift) and 0xFF) * (1 - wx) + ((p01 shr shift) and 0xFF) * wx
                    val bottom = ((p10 shr shift) and 0xFF) * (1 - wx) + ((p11 shr shift) and 0xFF) * wx
                    val value = top * (1 - wy) + bottom * wy
                    out[c * plane + index] = (value / 255f - MEAN[c]) / STD[c]
                }
            }
        }
        return out
    }

    /** Square ARGB crop -> CHW tensor without resizing. rotate180 flips the card upside down. */
    fun cropToTensor(crop: IntArray, size: Int, rotate180: Boolean): FloatArray {
        val plane = size * size
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = crop[if (rotate180) plane - 1 - i else i]
            for (c in 0 until 3) {
                val shift = 16 - 8 * c
                out[c * plane + i] = (((p shr shift) and 0xFF) / 255f - MEAN[c]) / STD[c]
            }
        }
        return out
    }

    /**
     * Normalised (x, y) corner pairs -> TL, TR, BR, BL order, then rotated so the shortest edge
     * (in pixel space) becomes the top edge. Returns pixel coordinates.
     */
    fun orderCorners(normalised: FloatArray, width: Int, height: Int): FloatArray {
        val xs = FloatArray(4) { normalised[it * 2].coerceIn(0f, 1f) }
        val ys = FloatArray(4) { normalised[it * 2 + 1].coerceIn(0f, 1f) }
        val sums = FloatArray(4) { xs[it] + ys[it] }
        val diffs = FloatArray(4) { ys[it] - xs[it] }
        val order = intArrayOf(
            argMin(sums),
            argMin(diffs),
            argMax(sums),
            argMax(diffs),
        )
        val px = FloatArray(4) { xs[order[it]] * width }
        val py = FloatArray(4) { ys[order[it]] * height }
        var shortest = 0
        var shortestLength = Float.MAX_VALUE
        for (i in 0 until 4) {
            val next = (i + 1) % 4
            val length = hypot(px[next] - px[i], py[next] - py[i])
            if (length < shortestLength) {
                shortestLength = length
                shortest = i
            }
        }
        val result = FloatArray(8)
        for (i in 0 until 4) {
            val source = (i + shortest) % 4
            result[i * 2] = px[source]
            result[i * 2 + 1] = py[source]
        }
        return result
    }

    /** Perspective-warp the quadrilateral (TL, TR, BR, BL pixel corners) to a size x size ARGB crop. */
    fun warp(pixels: IntArray, width: Int, height: Int, corners: FloatArray, size: Int): IntArray {
        val last = (size - 1).toDouble()
        val destination = doubleArrayOf(0.0, 0.0, last, 0.0, last, last, 0.0, last)
        val source = DoubleArray(8) { corners[it].toDouble() }
        val h = homography(destination, source)
        val out = IntArray(size * size)
        val maxX = (width - 1).toDouble()
        val maxY = (height - 1).toDouble()
        for (y in 0 until size) {
            for (x in 0 until size) {
                val denominator = h[6] * x + h[7] * y + h[8]
                val sx = (h[0] * x + h[1] * y + h[2]) / denominator
                val sy = (h[3] * x + h[4] * y + h[5]) / denominator
                if (sx < 0.0 || sy < 0.0 || sx > maxX || sy > maxY) {
                    out[y * size + x] = 0xFF000000.toInt()
                    continue
                }
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val x1 = min(x0 + 1, width - 1)
                val y1 = min(y0 + 1, height - 1)
                val wx = (sx - x0).toFloat()
                val wy = (sy - y0).toFloat()
                val p00 = pixels[y0 * width + x0]
                val p01 = pixels[y0 * width + x1]
                val p10 = pixels[y1 * width + x0]
                val p11 = pixels[y1 * width + x1]
                var argb = 0xFF000000.toInt()
                for (c in 0 until 3) {
                    val shift = 16 - 8 * c
                    val top = ((p00 shr shift) and 0xFF) * (1 - wx) + ((p01 shr shift) and 0xFF) * wx
                    val bottom = ((p10 shr shift) and 0xFF) * (1 - wx) + ((p11 shr shift) and 0xFF) * wx
                    val value = (top * (1 - wy) + bottom * wy + 0.5f).toInt().coerceIn(0, 255)
                    argb = argb or (value shl shift)
                }
                out[y * size + x] = argb
            }
        }
        return out
    }

    /** 3x3 homography (row-major, h[8] = 1) mapping from[i] -> to[i] for four point pairs. */
    private fun homography(from: DoubleArray, to: DoubleArray): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = from[i * 2]
            val y = from[i * 2 + 1]
            val u = to[i * 2]
            val v = to[i * 2 + 1]
            a[i * 2] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[i * 2 + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (column in 0 until 8) {
            var pivot = column
            for (row in column + 1 until 8) {
                if (abs(a[row][column]) > abs(a[pivot][column])) pivot = row
            }
            val swap = a[column]
            a[column] = a[pivot]
            a[pivot] = swap
            val divisor = a[column][column]
            if (abs(divisor) < 1e-12) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            for (k in column until 9) a[column][k] /= divisor
            for (row in 0 until 8) {
                if (row == column) continue
                val factor = a[row][column]
                if (factor == 0.0) continue
                for (k in column until 9) a[row][k] -= factor * a[column][k]
            }
        }
        return DoubleArray(9) { if (it == 8) 1.0 else a[it][8] }
    }

    fun l2Normalise(vector: FloatArray): FloatArray {
        var sum = 0.0
        for (v in vector) sum += v * v
        val norm = kotlin.math.sqrt(sum).toFloat()
        if (norm > 1e-8f) for (i in vector.indices) vector[i] /= norm
        return vector
    }

    private fun argMin(values: FloatArray): Int {
        var best = 0
        for (i in 1 until values.size) if (values[i] < values[best]) best = i
        return best
    }

    private fun argMax(values: FloatArray): Int {
        var best = 0
        for (i in 1 until values.size) if (values[i] > values[best]) best = i
        return best
    }
}
