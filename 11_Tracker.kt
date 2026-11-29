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

/**
 * Снимает цвета пикселей каждой клетки: 12x12 точек внутри клетки (без краёв, где рисуются наши рамки)
 * и ещё 8 точек у края клетки, по ним определяется цвет фона.
 */
object Sampler {
    const val N = 12
    private val RING_X = floatArrayOf(0.12f, 0.5f, 0.88f, 0.12f, 0.88f, 0.12f, 0.5f, 0.88f)
    private val RING_Y = floatArrayOf(0.12f, 0.12f, 0.12f, 0.5f, 0.5f, 0.88f, 0.88f, 0.88f)

    fun sample(bmp: Bitmap, r: BoardRect): Array<IntArray> {
        val cell = r.size / 8f
        val maxX = bmp.width - 1
        val maxY = bmp.height - 1
        val out = Array(64) { IntArray(N * N + 8) }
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
                for (k in 0 until 8) {
                    val px = (x0 + cell * RING_X[k]).toInt().coerceIn(0, maxX)
                    val py = (y0 + cell * RING_Y[k]).toInt().coerceIn(0, maxY)
                    arr[N * N + k] = bmp.getPixel(px, py)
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

    /** Средняя разница цвета между двумя снимками одной клетки. */
    fun cellDiff(a: IntArray, b: IntArray): Float {
        var s = 0L
        for (k in a.indices) s += colorDiff(a[k], b[k])
        return s / (a.size * 3f)
    }
}

/**
 * Распознавание фигур по форме. Клетка превращается в вектор из 144 значений:
 * тёмное по сравнению с фоном клетки = -1, светлое = 0.5, остальное 0. Метки хода, точки и подсветка
 * меняют только фон или дают мелкие пятна, поэтому на распознавание почти не влияют.
 */
object Recog {
    const val INNER = Sampler.N * Sampler.N

    // индекс шаблона -> код фигуры: P N B R Q K p n b r q k
    private val CODES = intArrayOf(1, 2, 3, 4, 5, 6, -1, -2, -3, -4, -5, -6)

    // Шаблоны по умолчанию (стандартные фигуры chess.com). В других играх шаблоны учатся на начальной позиции.
    private val DEFAULT_RAW = arrayOf(
        "kkkkkaakkkkkkkkkappfkkkkkkkkappakkkkkkkkamfakkkkkkkappppakkkkkkappppakkkkkkappppakkkkkkkappakkkkkkappppppakkkkmppppppfkkkappppppppakkappppppppak",
        "kkkaaakkkkkkkkaaappaakkkkapppppppakkkaapppppppakkpppppapppakapppppappppapppppaappppaappaakappppppaakkappppppaakkapppppppkkkkppppppppkkkapppppppp",
        "kkkkkaakkkkkkkkkkaakkkkkkkkffppafkkkkkfmpmppmfkkkkapfaampakkkkappmpppakkkkkappppakkkkkkkaffakkkkkkkamffmakkkkkkamppmakkkkkkkfifkkkkkmmfapaapaimm",
        "kaaakaakaaakkapaaifaapakkammmmmmmmakkkappppppakkkkkammmmakkkkkkappppakkkkkkappppakkkkkkappppakkkkkkaaaaaakkkkkammmmmmakkkfppppppppkkaaaaaaaaaaaa",
        "kkpakaakakkkakakkkkkkakaakkakkkkakkaakkakaakakkaakkpkaakpkkaaakpakaapkaaapkpappapkpakaaakppkaaakkakaaaaaakakkkppkaakppkkkkappppppakkkaaappppaaak",
        "pppppaappppppppppppppppppppppaappppppaakappkkaapppppappapppkpppppaappppppppppkppppppappppppppppapaaapppkaaappkpppkkpppppppkppppppkpppaakppppkakp",
        "kkkkkaakkkkkkkkkaaabkkkkkkkkaaaakkkkkkkkaaaakkkkkkkaaaaaakkkkkkaaaaaakkkkkkaaaaaakkkkkkkaaaakkkkkkaaaaaaaakkkkaaaaaaaakkkaaaaaaaaaakkaaaaaaaaaak",
        "kkaaaakkkkkkkkaaaapaakkkkaafaaaamakkkapaaaaaamakkaaaaapaamakaaaaaapaaapaaaaaaaaaaamapaaaakaaaaamapakkaaaaaapaakkaaaaaaapkkkkaaaaaaapkkkaaaaaaaap",
        "kkkkkaakkkkkkkkkkaakkkkkkkkaaaaaakkkkkaaaaaaaakkkkaaappaaakkkkaaaaaaaakkkkkaaaaaakkkkkkkpkkpkkkkkkkaaaaaakkkkkkaaaaaakkkkkkkakakkkkkaaaaaaaaaaaa",
        "kaaakaakaaakkaaaaaaaaaakkaaaaaaaaaakkkaaaaaaaakkkkkaaaaaakkkkkkaaaaaakkkkkkaaaaaakkkkkkaaaaaakkkkkkappppakkkkkaffffffakkkfaaaaaaaakkaappppppppaa",
        "kkaakaakaakkakakkkkkkakaakkakakkakkaakkakaakakkaakkakaakakkaaakaaaaaakaaaakaaaaaakaakaaaaaaaaaakkakppppppkakkkaakppkaakkkkaaaaaaaakkkapkaaaakpak",
        "pppppaappppppppppppppppppppppaappppppaakappkkaapkkapappapakkpaaapaapaaappaaaakpaaaapapaaappaaapapappkaakppappkaappppaappppaaaaaaaapppapkaaaappap"
    )

    fun defaultTemplates(): Array<FloatArray> {
        return Array(12) { i ->
            val s = DEFAULT_RAW[i]
            FloatArray(INNER) { k -> (s[k] - 'a' - 10) / 10f }
        }
    }

    private fun lum(p: Int): Int {
        return (((p shr 16) and 255) * 30 + ((p shr 8) and 255) * 59 + (p and 255) * 11) / 100
    }

    fun vector(a: IntArray): FloatArray {
        val ring = IntArray(8) { lum(a[INNER + it]) }
        ring.sort()
        val bg = (ring[3] + ring[4]) / 2
        val v = FloatArray(INNER)
        for (k in 0 until INNER) {
            val d = lum(a[k]) - bg
            v[k] = if (d < -40) -1f else if (d > 40) 0.5f else 0f
        }
        return v
    }

    fun filled(v: FloatArray): Int {
        var n = 0
        for (x in v) if (x != 0f) n++
        return n
    }

    private fun indexOfCode(code: Int): Int = if (code > 0) code - 1 else 5 - code

    /** Код фигуры в клетке (1..6 белые, -1..-6 чёрные) или 0, если клетка пустая. */
    fun classify(v: FloatArray, t: Array<FloatArray>): Int = classifyWithDist(v, t, null)

    /** То же, но ещё кладёт в dist[0] расстояние до найденного шаблона (чем меньше, тем увереннее). */
    fun classifyWithDist(v: FloatArray, t: Array<FloatArray>, dist: FloatArray?): Int {
        var neg = 0
        var sq = 0f
        for (x in v) {
            if (x < 0f) neg++
            sq += x * x
        }
        if (neg < 4) return 0
        var bestIdx = -1
        var bestD = sq / INNER
        for (i in 0 until 12) {
            var s = 0f
            val ti = t[i]
            for (k in 0 until INNER) {
                val d = v[k] - ti[k]
                s += d * d
            }
            val d = s / INNER
            if (d < bestD) {
                bestD = d
                bestIdx = i
            }
        }
        if (bestIdx < 0) return 0
        if (dist != null) dist[0] = bestD
        return CODES[bestIdx]
    }

    /** Учит шаблоны по начальной позиции на экране. */
    fun learn(vecs: Array<FloatArray>, whiteBottom: Boolean): Array<FloatArray> {
        val sum = Array(12) { FloatArray(INNER) }
        val cnt = IntArray(12)
        val start = Position.start()
        for (cell in 0 until 64) {
            val code = start.b[Geo.squareOfCell(cell, whiteBottom)]
            if (code == 0) continue
            val idx = indexOfCode(code)
            for (k in 0 until INNER) sum[idx][k] += vecs[cell][k]
            cnt[idx]++
        }
        return Array(12) { i -> FloatArray(INNER) { k -> sum[i][k] / cnt[i] } }
    }

    /** Собирает позицию из распознанных фигур. null, если на доске что-то неправдоподобное. */
    fun positionFromObs(obs: IntArray, side: Int): Position? {
        var wk = 0
        var bk = 0
        var wp = 0
        var bp = 0
        var wn = 0
        var bn = 0
        for (sq in 0 until 64) {
            val c = obs[sq]
            val rank = sq shr 3
            if (c == 6) wk++
            if (c == -6) bk++
            if (c == 1) {
                wp++
                if (rank == 0 || rank == 7) return null
            }
            if (c == -1) {
                bp++
                if (rank == 0 || rank == 7) return null
            }
            if (c > 0) wn++
            if (c < 0) bn++
        }
        if (wk != 1 || bk != 1 || wp > 8 || bp > 8 || wn > 16 || bn > 16) return null
        val p = Position()
        System.arraycopy(obs, 0, p.b, 0, 64)
        p.side = side
        var c = 0
        if (p.b[4] == 6 && p.b[7] == 4) c = c or 1
        if (p.b[4] == 6 && p.b[0] == 4) c = c or 2
        if (p.b[60] == -6 && p.b[63] == -4) c = c or 4
        if (p.b[60] == -6 && p.b[56] == -4) c = c or 8
        p.castle = c
        if (Chess.inCheck(p, -side)) {
            // тот, кто не ходит, не может стоять под шахом: значит очередь другой стороны
            p.side = -side
            if (Chess.inCheck(p, side)) return null
        }
        return p
    }
}

enum class TrackResult { WAIT, IDLE, CALIB_OK, CALIB_MID, CALIB_BAD, MOVE, RESYNC, UNCLEAR }

/**
 * Следит за партией. Каждую клетку распознаёт по форме и сравнивает с позицией, которую мы ожидаем.
 * Если на доске сделан один или два хода, находит их. Если сбились, читает позицию заново прямо с экрана.
 * Вызывается только из потока сканирования.
 */
class BoardTracker {

    var pos: Position = Position.start()

    @Volatile
    var whiteBottom = false

    @Volatile
    var userColor = -1   // 1 = я белыми, -1 = я чёрными

    @Volatile
    var moveId = 0

    private val library = ArrayList<Array<FloatArray>>()
    private var templates: Array<FloatArray> = Recog.defaultTemplates()

    /** Вызывается, когда выучены новые шаблоны фигур (чтобы приложение их сохранило). */
    var onLearned: (() -> Unit)? = null

    init {
        library.add(templates)
    }

    /** Все известные наборы фигур одним текстом (для сохранения). */
    fun exportLibrary(): String {
        val sb = StringBuilder()
        for (set in library) {
            for (t in set) {
                for (x in t) {
                    sb.append('a' + (Math.round(x * 10f) + 10).coerceIn(0, 20))
                }
                sb.append('\n')
            }
        }
        return sb.toString()
    }

    fun importLibrary(text: String) {
        val lines = text.split('\n').filter { it.length == Recog.INNER }
        if (lines.size < 12) return
        val sets = ArrayList<Array<FloatArray>>()
        var i = 0
        while (i + 12 <= lines.size) {
            val base = i
            val set = Array(12) { j ->
                val s = lines[base + j]
                FloatArray(Recog.INNER) { k -> (s[k] - 'a' - 10) / 10f }
            }
            sets.add(set)
            i += 12
        }
        if (sets.isEmpty()) return
        library.clear()
        library.addAll(sets)
        templates = library[0]
    }

    private fun setDist(a: Array<FloatArray>, b: Array<FloatArray>): Float {
        var s = 0f
        for (i in 0 until 12) {
            for (k in 0 until Recog.INNER) {
                val d = a[i][k] - b[i][k]
                s += d * d
            }
        }
        return s / (12f * Recog.INNER)
    }

    private fun addSet(set: Array<FloatArray>) {
        for (i in library.indices) {
            if (setDist(set, library[i]) < 0.03f) {
                library[i] = set
                return
            }
        }
        library.add(set)
        if (library.size > 6) library.removeAt(0)
    }

    private var prev: Array<IntArray>? = null
    private var stable = 0
    private var calibrated = false
    private var badReported = false
    private var unclear = 0

    fun reset() {
        pos = Position.start()
        prev = null
        stable = 0
        calibrated = false
        badReported = false
        unclear = 0
        moveId++
    }

    fun onGeometryChange() {
        prev = null
        stable = 0
    }

    // ---------- чтение экрана ----------

    private fun observe(vecs: Array<FloatArray>): IntArray {
        val obs = IntArray(64)
        for (cell in 0 until 64) {
            obs[Geo.squareOfCell(cell, whiteBottom)] = Recog.classify(vecs[cell], templates)
        }
        return obs
    }

    /** Похоже ли, что на экране начальная позиция (заняты ряды 1, 2, 7, 8, остальное пусто). */
    private fun looksLikeStart(vecs: Array<FloatArray>): Boolean {
        val occ = ArrayList<Int>()
        val emp = ArrayList<Int>()
        for (cell in 0 until 64) {
            val rank = Geo.squareOfCell(cell, whiteBottom) shr 3
            val n = Recog.filled(vecs[cell])
            if (rank <= 1 || rank >= 6) occ.add(n) else emp.add(n)
        }
        occ.sort()
        emp.sort()
        val lowOcc = occ[3]
        val highEmp = emp[emp.size - 4]
        return lowOcc >= 20 && lowOcc > 2 * highEmp + 4
    }

    private fun startFromScreen(vecs: Array<FloatArray>): TrackResult {
        val learned = Recog.learn(vecs, whiteBottom)
        addSet(learned)
        templates = learned
        pos = Position.start()
        calibrated = true
        unclear = 0
        moveId++
        onLearned?.invoke()
        return TrackResult.CALIB_OK
    }

    private fun calibrate(vecs: Array<FloatArray>): TrackResult {
        if (looksLikeStart(vecs)) return startFromScreen(vecs)
        // позиция посреди партии: пробуем все известные наборы фигур, берём тот, что подходит лучше всего
        var bestFit = Float.MAX_VALUE
        var bestSet: Array<FloatArray>? = null
        var bestPos: Position? = null
        val dist = FloatArray(1)
        for (set in library) {
            val obs = IntArray(64)
            var fitSum = 0f
            var cnt = 0
            for (cell in 0 until 64) {
                val code = Recog.classifyWithDist(vecs[cell], set, dist)
                obs[Geo.squareOfCell(cell, whiteBottom)] = code
                if (code != 0) {
                    fitSum += dist[0]
                    cnt++
                }
            }
            val p = Recog.positionFromObs(obs, userColor) ?: continue
            val fit = if (cnt > 0) fitSum / cnt else Float.MAX_VALUE
            if (fit < bestFit) {
                bestFit = fit
                bestSet = set
                bestPos = p
            }
        }
        val sel = bestSet
        val found = bestPos
        if (sel != null && found != null) {
            templates = sel
            pos = found
            calibrated = true
            unclear = 0
            moveId++
            return TrackResult.CALIB_MID
        }
        if (!badReported) {
            badReported = true
            return TrackResult.CALIB_BAD
        }
        return TrackResult.WAIT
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

        val vecs = Array(64) { Recog.vector(cur[it]) }
        if (!calibrated) return calibrate(vecs)

        val obs = observe(vecs)
        val m0 = mismatches(pos.b, obs)
        if (m0 <= 1) {
            unclear = 0
            return TrackResult.IDLE
        }

        // на экране снова начальная позиция: началась новая партия
        if (m0 >= 6 && looksLikeStart(vecs)) return startFromScreen(vecs)

        val next = infer(obs, m0)
        if (next != null) {
            pos = next
            unclear = 0
            moveId++
            return TrackResult.MOVE
        }

        unclear++
        if (unclear >= 4) {
            val re = Recog.positionFromObs(obs, guessSide(obs))
            if (re != null) {
                pos = re
                unclear = 0
                moveId++
                return TrackResult.RESYNC
            }
            if (unclear == 4) return TrackResult.UNCLEAR
        }
        return TrackResult.IDLE
    }

    // ---------- поиск хода ----------

    private fun mismatches(a: IntArray, b: IntArray): Int {
        var n = 0
        for (i in 0 until 64) if (a[i] != b[i]) n++
        return n
    }

    private fun skipPromo(m: Int): Boolean {
        val pr = (m shr 12) and 7
        return pr != 0 && pr != 5
    }

    private fun flipped(): Position {
        val f = pos.copy()
        f.side = -f.side
        f.ep = -1
        return f
    }

    /** Чей ход, судя по тому, чьи фигуры только что появились на новых местах. */
    private fun guessSide(obs: IntArray): Int {
        var white = 0
        var black = 0
        for (sq in 0 until 64) {
            if (obs[sq] != 0 && obs[sq] != pos.b[sq]) {
                if (obs[sq] > 0) white++ else black++
            }
        }
        if (white > black) return -1
        if (black > white) return 1
        return userColor
    }

    /**
     * Ищет один или два хода подряд, после которых позиция совпадает с увиденной (допускаем одну ошибку
     * распознавания). Пробует и ожидаемую очередь хода, и обратную, на случай если мы её неверно угадали.
     */
    private fun infer(obs: IntArray, m0: Int): Position? {
        val bases = arrayOf(pos, flipped())

        var best: Position? = null
        var bestM = 99
        var bestFlip = true
        for (fi in 0..1) {
            val base = bases[fi]
            for (m in Chess.legalMoves(base)) {
                if (skipPromo(m)) continue
                val p = base.copy()
                Chess.make(p, m)
                val mm = mismatches(p.b, obs)
                if (mm < bestM || (mm == bestM && fi == 0 && bestFlip)) {
                    best = p
                    bestM = mm
                    bestFlip = fi == 1
                }
            }
        }
        if (best != null && bestM <= 1 && m0 >= bestM + 2) return best

        best = null
        bestM = 99
        for (fi in 0..1) {
            val base = bases[fi]
            for (m1 in Chess.legalMoves(base)) {
                if (skipPromo(m1)) continue
                val p1 = base.copy()
                Chess.make(p1, m1)
                for (m2 in Chess.legalMoves(p1)) {
                    if (skipPromo(m2)) continue
                    val p2 = p1.copy()
                    Chess.make(p2, m2)
                    val mm = mismatches(p2.b, obs)
                    if (mm < bestM) {
                        best = p2
                        bestM = mm
                    }
                }
            }
        }
        if (best != null && bestM <= 1 && m0 >= bestM + 2) return best
        return null
    }
}
