package com.chessoverlay

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Квадрат доски в пикселях экрана. */
data class BoardRect(val x: Int, val y: Int, val size: Int)

/**
 * Ищет на скриншоте квадрат 8x8 с шахматным чередованием светлых и тёмных клеток.
 * Работает по уменьшенной копии кадра и интегральному изображению, поэтому быстро.
 */
object BoardDetector {

    private const val WORK_WIDTH = 360
    private const val MIN_SCORE = 8f

    private class Integral(val w: Int, val data: LongArray) {
        // сумма яркости в прямоугольнике [x0,x1) x [y0,y1)
        fun sum(x0: Int, y0: Int, x1: Int, y1: Int): Long {
            val s = w + 1
            return data[y1 * s + x1] - data[y0 * s + x1] - data[y1 * s + x0] + data[y0 * s + x0]
        }
    }

    fun detect(src: Bitmap): BoardRect? {
        val w = WORK_WIDTH
        val h = max(1, (src.height.toLong() * w / src.width).toInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== src) small.recycle()

        val data = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            for (x in 0 until w) {
                val p = px[y * w + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                rowSum += (r * 30 + g * 59 + b * 11) / 100
                data[(y + 1) * (w + 1) + (x + 1)] = data[y * (w + 1) + (x + 1)] + rowSum
            }
        }
        val ig = Integral(w, data)
        val buf = FloatArray(64)

        val maxS = minOf(w, h)
        val minS = (maxS * 0.35f).toInt()

        var best = -1f
        var bx = 0
        var by = 0
        var bs = 0

        // грубый поиск
        var s = minS
        while (s <= maxS) {
            var y = 0
            while (y + s <= h) {
                var x = 0
                while (x + s <= w) {
                    val sc = score(ig, buf, x, y, s)
                    if (sc > best) {
                        best = sc; bx = x; by = y; bs = s
                    }
                    x += 3
                }
                y += 3
            }
            s += 6
        }
        if (bs == 0) return null

        // точная подгонка вокруг лучшего места
        val cx = bx
        val cy = by
        val cs = bs
        for (ds in -6..6) {
            val s2 = cs + ds
            if (s2 < 40 || s2 > maxS) continue
            for (dy in -4..4) {
                val y2 = cy + dy
                if (y2 < 0 || y2 + s2 > h) continue
                for (dx in -4..4) {
                    val x2 = cx + dx
                    if (x2 < 0 || x2 + s2 > w) continue
                    val sc = score(ig, buf, x2, y2, s2)
                    if (sc > best) {
                        best = sc; bx = x2; by = y2; bs = s2
                    }
                }
            }
        }

        if (best < MIN_SCORE) return null

        val k = src.width.toFloat() / w
        return BoardRect(
            (bx * k).roundToInt(),
            (by * k).roundToInt(),
            (bs * k).roundToInt()
        )
    }

    /**
     * Насколько квадрат (x,y,size) похож на шахматную доску:
     * разница яркости светлых и тёмных клеток, умноженная на долю клеток,
     * которые ведут себя «как надо».
     */
    private fun score(ig: Integral, buf: FloatArray, x: Int, y: Int, size: Int): Float {
        var total = 0f
        for (j in 0 until 8) {
            val y0 = y + j * size / 8
            val y1 = y + (j + 1) * size / 8
            for (i in 0 until 8) {
                val x0 = x + i * size / 8
                val x1 = x + (i + 1) * size / 8
                val area = (x1 - x0) * (y1 - y0)
                if (area <= 0) return 0f
                val m = ig.sum(x0, y0, x1, y1).toFloat() / area
                buf[j * 8 + i] = m
                total += m
            }
        }
        val mid = total / 64f

        var even = 0f
        var odd = 0f
        for (j in 0 until 8) {
            for (i in 0 until 8) {
                if ((i + j) % 2 == 0) even += buf[j * 8 + i] else odd += buf[j * 8 + i]
            }
        }
        val diff = (even - odd) / 32f
        val evenIsLight = diff >= 0f

        var agree = 0
        for (j in 0 until 8) {
            for (i in 0 until 8) {
                val shouldBeLight = ((i + j) % 2 == 0) == evenIsLight
                val isLight = buf[j * 8 + i] > mid
                if (shouldBeLight == isLight) agree++
            }
        }
        val a = agree / 64f
        return abs(diff) * a * a * a
    }
}
