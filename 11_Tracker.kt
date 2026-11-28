package com.chessoverlay

import android.graphics.Bitmap
import kotlin.math.abs

/** Перевод между клетками на экране (row*8+col, сверху-слева) и клетками доски (rank*8+file). */
object Geo {
    fun cellOfSquare(sq: Int, whiteBottom: Boolean): Int {
        val file = sq and 7
        val rank = sq shr 3
        val col = if (whiteBottom) file else 7 - file
        val row = if (whiteBottom) 7 - rank else rank
        return row * 8 + col
    }

    fun squareOfCell(cell: Int, whiteBottom: Boolean): Int {
        val col = cell and 7
        val row = cell shr 3
        val file = if (whiteBottom) col else 7 - col
        val rank = if (whiteBottom) 7 - row else row
        return rank * 8 + file
    }
}

/** Снимает цвета пикселей внутри каждой клетки (без краёв, где рисуются рамки). */
object Sampler {
    const val N = 12

    fun sample(bmp: Bitmap, r: BoardRect): Array<IntArray> {
        val cell = r.size / 8f
        val maxX = bmp.width - 1
        val maxY = bmp.height - 1
        val out = Array(64) { IntArray(N * N) }
        for (row in 0 until 8) {
            for (col in 0 until 8) {
                val arr = out[row * 8 + col]
                val x0 = r.x + col * cell
                val y0 = r.y + row * cell
                for (j in 0 until N) {
                    val py = (y0 + cell * (0.15f + 0.70f * (j + 0.5f) / N)).toInt().coerceIn(0, maxY)
                    for (i in 0 until N) {
                        val px = (x0 + cell * (0.15f + 0.70f * (i + 0.5f) / N)).toInt().coerceIn(0, maxX)
                        arr[j * N + i] = bmp.getPixel(px, py)
                    }
                }
            }
        }
        return out
    }

    fun colorDiff(p: Int, q: Int): Int {
        return abs(((p shr 16) and 255) - ((q shr 16) and 255)) +
            abs(((p shr 8) and 255) - ((q shr 8) and 255)) +
            abs((p and 255) - (q and 255))
    }

    /** Доля соседних точек с резким перепадом цвета: у клетки с фигурой она заметно выше, чем у пустой. */
    fun texture(a: IntArray): Float {
        var cnt = 0
        for (j in 0 until N) {
            for (i in 0 until N) {
                val p = a[j * N + i]
                if (i + 1 < N && colorDiff(p, a[j * N + i + 1]) > 45) cnt++
                if (j + 1 < N && colorDiff(p, a[(j + 1) * N + i]) > 45) cnt++
            }
        }
        return cnt / (2f * N * (N - 1))
    }

    /** Средняя разница цвета между двумя снимками одной клетки. */
    fun cellDiff(a: IntArray, b: IntArray): Float {
        var s = 0L
        for (k in a.indices) s += colorDiff(a[k], b[k])
        return s / (a.size * 3f)
    }
}

enum class TrackResult { WAIT, IDLE, CALIB_OK, CALIB_BAD, MOVE, UNCLEAR }

/**
 * Следит за партией: знает начальную позицию, а ходы определяет по тому,
 * какие клетки освободились и какие заняты. Фигуры «в лицо» не распознаёт,
 * поэтому подходит для любой игры. Вызывается только из потока сканирования.
 */
class BoardTracker {

    var pos: Position = Position.start()

    @Volatile
    var whiteBottom = false

    @Volatile
    var moveId = 0

    private var prev: Array<IntArray>? = null
    private var stable = 0
    private var calibrated = false
    private var threshold = 0.08f
    private var baseOcc = 0L
    private var baseSamples: Array<IntArray>? = null
    private var unclear = 0

    fun reset() {
        pos = Position.start()
        prev = null
        stable = 0
        calibrated = false
        baseSamples = null
        unclear = 0
        moveId++
    }

    fun onGeometryChange() {
        prev = null
        stable = 0
    }

    private fun occOf(p: Position): Long {
        var o = 0L
        for (i in 0 until 64) if (p.b[i] != 0) o = o or (1L shl i)
        return o
    }

    private fun occupancy(cur: Array<IntArray>): Long {
        var o = 0L
        for (cell in 0 until 64) {
            if (Sampler.texture(cur[cell]) > threshold) {
                o = o or (1L shl Geo.squareOfCell(cell, whiteBottom))
            }
        }
        return o
    }

    private fun calibrate(cur: Array<IntArray>): TrackResult {
        val occ = ArrayList<Float>()
        val emp = ArrayList<Float>()
        for (cell in 0 until 64) {
            val sq = Geo.squareOfCell(cell, whiteBottom)
            val rank = sq shr 3
            val t = Sampler.texture(cur[cell])
            if (rank <= 1 || rank >= 6) occ.add(t) else emp.add(t)
        }
        occ.sort()
        emp.sort()
        val lowOcc = occ[3]
        val highEmp = emp[emp.size - 4]
        val ok = lowOcc > highEmp
        threshold = if (ok) maxOf(0.02f, (lowOcc + highEmp) / 2f) else 0.08f
        calibrated = true
        baseOcc = occupancy(cur)
        baseSamples = cur
        unclear = 0
        return if (ok) TrackResult.CALIB_OK else TrackResult.CALIB_BAD
    }

    fun update(cur: Array<IntArray>): TrackResult {
        val p = prev
        prev = cur
        if (p == null) {
            stable = 0
            return TrackResult.WAIT
        }
        var moving = false
        for (c in 0 until 64) {
            if (Sampler.cellDiff(cur[c], p[c]) > 10f) {
                moving = true
                break
            }
        }
        if (moving) {
            stable = 0
            return TrackResult.WAIT
        }
        stable++
        if (stable < 2) return TrackResult.WAIT

        if (!calibrated) return calibrate(cur)

        val occ = occupancy(cur)
        val delta = occ xor baseOcc
        if (delta == 0L) {
            baseSamples = cur
            unclear = 0
            return TrackResult.IDLE
        }

        val next = inferMove(delta, cur)
        if (next != null) {
            pos = next
            baseOcc = occ
            baseSamples = cur
            unclear = 0
            moveId++
            return TrackResult.MOVE
        }
        unclear++
        return if (unclear == 3) TrackResult.UNCLEAR else TrackResult.IDLE
    }

    private fun toDiff(cur: Array<IntArray>, m: Int): Float {
        val bs = baseSamples ?: return 0f
        val cell = Geo.cellOfSquare((m shr 6) and 63, whiteBottom)
        return Sampler.cellDiff(cur[cell], bs[cell])
    }

    private fun skipPromo(m: Int): Boolean {
        val pr = (m shr 12) and 7
        return pr != 0 && pr != 5
    }

    /** Ищет один или два хода подряд, после которых занятость клеток изменилась ровно так, как мы увидели. */
    private fun inferMove(delta: Long, cur: Array<IntArray>): Position? {
        val modelOcc = occOf(pos)
        val moves = Chess.legalMoves(pos)

        var bestPos: Position? = null
        var bestScore = -1f
        for (m in moves) {
            if (skipPromo(m)) continue
            val after = pos.copy()
            Chess.make(after, m)
            if ((occOf(after) xor modelOcc) != delta) continue
            val sc = toDiff(cur, m)
            if (sc > bestScore) {
                bestScore = sc
                bestPos = after
            }
        }
        if (bestPos != null) return bestPos

        for (m1 in moves) {
            if (skipPromo(m1)) continue
            val p1 = pos.copy()
            Chess.make(p1, m1)
            val moves2 = Chess.legalMoves(p1)
            for (m2 in moves2) {
                if (skipPromo(m2)) continue
                val p2 = p1.copy()
                Chess.make(p2, m2)
                if ((occOf(p2) xor modelOcc) != delta) continue
                val sc = toDiff(cur, m1) + toDiff(cur, m2)
                if (sc > bestScore) {
                    bestScore = sc
                    bestPos = p2
                }
            }
        }
        return bestPos
    }
}
