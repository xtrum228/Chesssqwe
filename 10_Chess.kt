package com.chessoverlay

import kotlin.math.abs

const val MATE = 100000

/** Позиция: b[sq], sq = rank*8 + file (a1 = 0, h1 = 7, a8 = 56). Белые > 0, чёрные < 0. 1=P 2=N 3=B 4=R 5=Q 6=K */
class Position {
    val b = IntArray(64)
    var side = 1          // 1 = ходят белые, -1 = чёрные
    var castle = 15       // 1=белые O-O, 2=белые O-O-O, 4=чёрные O-O, 8=чёрные O-O-O
    var ep = -1           // клетка, на которую можно взять на проходе

    fun copy(): Position {
        val p = Position()
        System.arraycopy(b, 0, p.b, 0, 64)
        p.side = side
        p.castle = castle
        p.ep = ep
        return p
    }

    companion object {
        fun start(): Position {
            val p = Position()
            val back = intArrayOf(4, 2, 3, 5, 6, 3, 2, 4)
            for (f in 0 until 8) {
                p.b[f] = back[f]
                p.b[8 + f] = 1
                p.b[48 + f] = -1
                p.b[56 + f] = -back[f]
            }
            return p
        }
    }
}

/** Ход = from | (to shl 6) | (promo shl 12). promo: 0 или 2..5 */
object Chess {
    private val KN_DF = intArrayOf(1, 2, 2, 1, -1, -2, -2, -1)
    private val KN_DR = intArrayOf(2, 1, -1, -2, -2, -1, 1, 2)
    private val K_DF = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
    private val K_DR = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
    private val B_DF = intArrayOf(1, 1, -1, -1)
    private val B_DR = intArrayOf(1, -1, 1, -1)
    private val R_DF = intArrayOf(1, -1, 0, 0)
    private val R_DR = intArrayOf(0, 0, 1, -1)

    fun move(from: Int, to: Int, promo: Int): Int = from or (to shl 6) or (promo shl 12)

    fun squareName(sq: Int): String {
        return ('a' + (sq and 7)).toString() + ((sq shr 3) + 1).toString()
    }

    fun attacked(b: IntArray, sq: Int, by: Int): Boolean {
        val f = sq and 7
        val r = sq shr 3
        val pr = r - by
        if (pr in 0..7) {
            if (f > 0 && b[pr * 8 + f - 1] == by) return true
            if (f < 7 && b[pr * 8 + f + 1] == by) return true
        }
        for (i in 0 until 8) {
            val ff = f + KN_DF[i]
            val rr = r + KN_DR[i]
            if (ff in 0..7 && rr in 0..7 && b[rr * 8 + ff] == by * 2) return true
        }
        for (i in 0 until 8) {
            val ff = f + K_DF[i]
            val rr = r + K_DR[i]
            if (ff in 0..7 && rr in 0..7 && b[rr * 8 + ff] == by * 6) return true
        }
        for (i in 0 until 4) {
            var ff = f + B_DF[i]
            var rr = r + B_DR[i]
            while (ff in 0..7 && rr in 0..7) {
                val v = b[rr * 8 + ff]
                if (v != 0) {
                    if (v == by * 3 || v == by * 5) return true
                    break
                }
                ff += B_DF[i]
                rr += B_DR[i]
            }
        }
        for (i in 0 until 4) {
            var ff = f + R_DF[i]
            var rr = r + R_DR[i]
            while (ff in 0..7 && rr in 0..7) {
                val v = b[rr * 8 + ff]
                if (v != 0) {
                    if (v == by * 4 || v == by * 5) return true
                    break
                }
                ff += R_DF[i]
                rr += R_DR[i]
            }
        }
        return false
    }

    private fun slide(
        b: IntArray, side: Int, sq: Int, dfs: IntArray, drs: IntArray,
        out: IntArray, nIn: Int, capturesOnly: Boolean
    ): Int {
        var n = nIn
        val f = sq and 7
        val r = sq shr 3
        for (i in dfs.indices) {
            var ff = f + dfs[i]
            var rr = r + drs[i]
            while (ff in 0..7 && rr in 0..7) {
                val to = rr * 8 + ff
                val v = b[to]
                if (v == 0) {
                    if (!capturesOnly) out[n++] = move(sq, to, 0)
                } else {
                    if (v * side < 0) out[n++] = move(sq, to, 0)
                    break
                }
                ff += dfs[i]
                rr += drs[i]
            }
        }
        return n
    }

    /** Псевдолегальные ходы. Возвращает их количество. */
    fun gen(pos: Position, out: IntArray, capturesOnly: Boolean): Int {
        val b = pos.b
        val side = pos.side
        var n = 0
        for (sq in 0 until 64) {
            val p = b[sq]
            if (p * side <= 0) continue
            val t = abs(p)
            val f = sq and 7
            val r = sq shr 3
            if (t == 1) {
                val nr = r + side
                val last = if (side == 1) 7 else 0
                val start = if (side == 1) 1 else 6
                val push = nr * 8 + f
                if (b[push] == 0) {
                    if (nr == last) {
                        out[n++] = move(sq, push, 5)
                        out[n++] = move(sq, push, 4)
                        out[n++] = move(sq, push, 3)
                        out[n++] = move(sq, push, 2)
                    } else if (!capturesOnly) {
                        out[n++] = move(sq, push, 0)
                        val push2 = (r + 2 * side) * 8 + f
                        if (r == start && b[push2] == 0) out[n++] = move(sq, push2, 0)
                    }
                }
                var df = -1
                while (df <= 1) {
                    val ff = f + df
                    if (ff in 0..7) {
                        val to = nr * 8 + ff
                        if (b[to] * side < 0 || to == pos.ep) {
                            if (nr == last) {
                                out[n++] = move(sq, to, 5)
                                out[n++] = move(sq, to, 4)
                                out[n++] = move(sq, to, 3)
                                out[n++] = move(sq, to, 2)
                            } else {
                                out[n++] = move(sq, to, 0)
                            }
                        }
                    }
                    df += 2
                }
            } else if (t == 2) {
                for (i in 0 until 8) {
                    val ff = f + KN_DF[i]
                    val rr = r + KN_DR[i]
                    if (ff in 0..7 && rr in 0..7) {
                        val to = rr * 8 + ff
                        if (b[to] * side <= 0) {
                            if (capturesOnly && b[to] == 0) continue
                            out[n++] = move(sq, to, 0)
                        }
                    }
                }
            } else if (t == 6) {
                for (i in 0 until 8) {
                    val ff = f + K_DF[i]
                    val rr = r + K_DR[i]
                    if (ff in 0..7 && rr in 0..7) {
                        val to = rr * 8 + ff
                        if (b[to] * side <= 0) {
                            if (capturesOnly && b[to] == 0) continue
                            out[n++] = move(sq, to, 0)
                        }
                    }
                }
            } else {
                if (t == 3 || t == 5) n = slide(b, side, sq, B_DF, B_DR, out, n, capturesOnly)
                if (t == 4 || t == 5) n = slide(b, side, sq, R_DF, R_DR, out, n, capturesOnly)
            }
        }
        if (!capturesOnly) {
            if (side == 1 && b[4] == 6) {
                if ((pos.castle and 1) != 0 && b[5] == 0 && b[6] == 0 && b[7] == 4 &&
                    !attacked(b, 4, -1) && !attacked(b, 5, -1) && !attacked(b, 6, -1)
                ) out[n++] = move(4, 6, 0)
                if ((pos.castle and 2) != 0 && b[3] == 0 && b[2] == 0 && b[1] == 0 && b[0] == 4 &&
                    !attacked(b, 4, -1) && !attacked(b, 3, -1) && !attacked(b, 2, -1)
                ) out[n++] = move(4, 2, 0)
            }
            if (side == -1 && b[60] == -6) {
                if ((pos.castle and 4) != 0 && b[61] == 0 && b[62] == 0 && b[63] == -4 &&
                    !attacked(b, 60, 1) && !attacked(b, 61, 1) && !attacked(b, 62, 1)
                ) out[n++] = move(60, 62, 0)
                if ((pos.castle and 8) != 0 && b[59] == 0 && b[58] == 0 && b[57] == 0 && b[56] == -4 &&
                    !attacked(b, 60, 1) && !attacked(b, 59, 1) && !attacked(b, 58, 1)
                ) out[n++] = move(60, 58, 0)
            }
        }
        return n
    }

    fun make(pos: Position, m: Int) {
        val fr = m and 63
        val to = (m shr 6) and 63
        val promo = (m shr 12) and 7
        val b = pos.b
        val p = b[fr]
        val side = pos.side
        val t = abs(p)
        val cap = b[to]
        val oldEp = pos.ep
        b[fr] = 0
        pos.ep = -1
        if (t == 1) {
            if (to == oldEp && cap == 0 && (fr and 7) != (to and 7)) {
                b[(fr shr 3) * 8 + (to and 7)] = 0
            }
            if (abs((to shr 3) - (fr shr 3)) == 2) pos.ep = (fr + to) shr 1
            b[to] = if (promo != 0) side * promo else p
        } else {
            b[to] = p
            if (t == 6 && abs((to and 7) - (fr and 7)) == 2) {
                val rf: Int
                val rt: Int
                if ((to and 7) == 6) {
                    rf = fr + 3
                    rt = fr + 1
                } else {
                    rf = fr - 4
                    rt = fr - 1
                }
                b[rt] = b[rf]
                b[rf] = 0
            }
        }
        var c = pos.castle
        if (t == 6) c = c and (if (side == 1) 3 else 12).inv()
        if (fr == 0 || to == 0) c = c and 2.inv()
        if (fr == 7 || to == 7) c = c and 1.inv()
        if (fr == 56 || to == 56) c = c and 8.inv()
        if (fr == 63 || to == 63) c = c and 4.inv()
        pos.castle = c
        pos.side = -side
    }

    fun kingSquare(b: IntArray, side: Int): Int {
        val k = side * 6
        for (i in 0 until 64) if (b[i] == k) return i
        return -1
    }

    fun inCheck(pos: Position, side: Int): Boolean {
        val ks = kingSquare(pos.b, side)
        return ks >= 0 && attacked(pos.b, ks, -side)
    }

    fun legalMoves(pos: Position): IntArray {
        val buf = IntArray(320)
        val n = gen(pos, buf, false)
        val res = IntArray(n)
        var k = 0
        for (i in 0 until n) {
            val c = pos.copy()
            make(c, buf[i])
            if (!inCheck(c, pos.side)) res[k++] = buf[i]
        }
        return res.copyOf(k)
    }
}

class SearchResult(val move: Int, val score: Int, val depth: Int, val source: String = "") {
    var alts: List<SearchResult> = emptyList()
}

/** Небольшой шахматный движок: перебор с альфа-бета отсечением, оценка по материалу и положению фигур. */
class Engine {

    @Volatile
    var cancelled = false

    private var stop = false
    private var nodes = 0L
    private var deadline = 0L
    private val bufs = Array(130) { IntArray(320) }
    private val scores = IntArray(320)

    private fun checkTime() {
        if (cancelled || System.nanoTime() > deadline) stop = true
    }

    private fun order(pos: Position, moves: IntArray, n: Int) {
        val b = pos.b
        for (i in 0 until n) {
            val m = moves[i]
            val fr = m and 63
            val to = (m shr 6) and 63
            var s = 0
            val cap = b[to]
            if (cap != 0) s += 10 * VAL[abs(cap)] - VAL[abs(b[fr])] + 10000
            val pr = (m shr 12) and 7
            if (pr != 0) s += VAL[pr] + 10000
            scores[i] = s
        }
        for (i in 1 until n) {
            val m = moves[i]
            val s = scores[i]
            var j = i - 1
            while (j >= 0 && scores[j] < s) {
                moves[j + 1] = moves[j]
                scores[j + 1] = scores[j]
                j--
            }
            moves[j + 1] = m
            scores[j + 1] = s
        }
    }

    private fun evaluate(pos: Position): Int {
        val b = pos.b
        var nonPawn = 0
        for (sq in 0 until 64) {
            val a = abs(b[sq])
            if (a in 2..5) nonPawn += VAL[a]
        }
        val endgame = nonPawn <= 2600
        var score = 0
        for (sq in 0 until 64) {
            val p = b[sq]
            if (p == 0) continue
            val t = abs(p)
            val f = sq and 7
            val r = sq shr 3
            val idx = if (p > 0) (7 - r) * 8 + f else r * 8 + f
            val tbl = when (t) {
                1 -> PAWN_T
                2 -> KNIGHT_T
                3 -> BISHOP_T
                4 -> ROOK_T
                5 -> QUEEN_T
                else -> if (endgame) KING_END_T else KING_MID_T
            }
            val v = VAL[t] + tbl[idx]
            score += if (p > 0) v else -v
        }
        return if (pos.side == 1) score else -score
    }

    private fun qsearch(pos: Position, alphaIn: Int, beta: Int, ply: Int): Int {
        nodes++
        if ((nodes and 2047L) == 0L) checkTime()
        if (stop) return 0
        if (ply >= 120) return evaluate(pos)
        var alpha = alphaIn
        val stand = evaluate(pos)
        if (stand >= beta) return stand
        if (stand > alpha) alpha = stand
        val moves = bufs[ply]
        val cnt = Chess.gen(pos, moves, true)
        order(pos, moves, cnt)
        for (i in 0 until cnt) {
            val c = pos.copy()
            Chess.make(c, moves[i])
            if (Chess.inCheck(c, pos.side)) continue
            val sc = -qsearch(c, -beta, -alpha, ply + 1)
            if (stop) return 0
            if (sc >= beta) return sc
            if (sc > alpha) alpha = sc
        }
        return alpha
    }

    private fun search(pos: Position, depthIn: Int, alphaIn: Int, beta: Int, ply: Int): Int {
        nodes++
        if ((nodes and 2047L) == 0L) checkTime()
        if (stop) return 0
        if (ply >= 120) return evaluate(pos)
        var depth = depthIn
        var alpha = alphaIn
        val chk = Chess.inCheck(pos, pos.side)
        if (chk && ply < 30) depth++
        if (depth <= 0) return qsearch(pos, alpha, beta, ply)
        val moves = bufs[ply]
        val cnt = Chess.gen(pos, moves, false)
        order(pos, moves, cnt)
        var best = -MATE - 1
        var legal = 0
        for (i in 0 until cnt) {
            val c = pos.copy()
            Chess.make(c, moves[i])
            if (Chess.inCheck(c, pos.side)) continue
            legal++
            val sc = -search(c, depth - 1, -beta, -alpha, ply + 1)
            if (stop) return 0
            if (sc > best) best = sc
            if (sc > alpha) alpha = sc
            if (alpha >= beta) break
        }
        if (legal == 0) return if (chk) -MATE + ply else 0
        return best
    }

    /** Лучший ход для стороны, которая ходит в позиции pos. null, если ходов нет (мат или пат). */
    fun bestMove(pos: Position, timeMs: Long, maxDepth: Int = 12): SearchResult? {
        stop = false
        nodes = 0L
        deadline = System.nanoTime() + timeMs * 1_000_000L
        val moves = Chess.legalMoves(pos)
        if (moves.isEmpty()) return null
        val cnt = moves.size
        order(pos, moves, cnt)
        var best = moves[0]
        var bestScore = 0
        var done = 0
        for (d in 1..maxDepth) {
            var alpha = -MATE - 1
            val beta = MATE + 1
            var curBest = -1
            var curScore = -MATE - 1
            for (i in 0 until cnt) {
                val m = moves[i]
                val c = pos.copy()
                Chess.make(c, m)
                val sc = -search(c, d - 1, -beta, -alpha, 1)
                if (stop) break
                if (sc > curScore) {
                    curScore = sc
                    curBest = m
                }
                if (sc > alpha) alpha = sc
            }
            if (stop || curBest == -1) break
            best = curBest
            bestScore = curScore
            done = d
            var idx = 0
            for (i in 0 until cnt) {
                if (moves[i] == best) {
                    idx = i
                    break
                }
            }
            for (i in idx downTo 1) moves[i] = moves[i - 1]
            moves[0] = best
            if (abs(bestScore) > MATE - 100) break
        }
        return SearchResult(best, bestScore, done)
    }

    companion object {
        private val VAL = intArrayOf(0, 100, 320, 330, 500, 900, 0)

        private val PAWN_T = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            50, 50, 50, 50, 50, 50, 50, 50,
            10, 10, 20, 30, 30, 20, 10, 10,
            5, 5, 10, 25, 25, 10, 5, 5,
            0, 0, 0, 20, 20, 0, 0, 0,
            5, -5, -10, 0, 0, -10, -5, 5,
            5, 10, 10, -20, -20, 10, 10, 5,
            0, 0, 0, 0, 0, 0, 0, 0
        )
        private val KNIGHT_T = intArrayOf(
            -50, -40, -30, -30, -30, -30, -40, -50,
            -40, -20, 0, 0, 0, 0, -20, -40,
            -30, 0, 10, 15, 15, 10, 0, -30,
            -30, 5, 15, 20, 20, 15, 5, -30,
            -30, 0, 15, 20, 20, 15, 0, -30,
            -30, 5, 10, 15, 15, 10, 5, -30,
            -40, -20, 0, 5, 5, 0, -20, -40,
            -50, -40, -30, -30, -30, -30, -40, -50
        )
        private val BISHOP_T = intArrayOf(
            -20, -10, -10, -10, -10, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 10, 10, 5, 0, -10,
            -10, 5, 5, 10, 10, 5, 5, -10,
            -10, 0, 10, 10, 10, 10, 0, -10,
            -10, 10, 10, 10, 10, 10, 10, -10,
            -10, 5, 0, 0, 0, 0, 5, -10,
            -20, -10, -10, -10, -10, -10, -10, -20
        )
        private val ROOK_T = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            5, 10, 10, 10, 10, 10, 10, 5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            0, 0, 0, 5, 5, 0, 0, 0
        )
        private val QUEEN_T = intArrayOf(
            -20, -10, -10, -5, -5, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 5, 5, 5, 0, -10,
            -5, 0, 5, 5, 5, 5, 0, -5,
            0, 0, 5, 5, 5, 5, 0, -5,
            -10, 5, 5, 5, 5, 5, 0, -10,
            -10, 0, 5, 0, 0, 0, 0, -10,
            -20, -10, -10, -5, -5, -10, -10, -20
        )
        private val KING_MID_T = intArrayOf(
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -20, -30, -30, -40, -40, -30, -30, -20,
            -10, -20, -20, -20, -20, -20, -20, -10,
            20, 20, 0, 0, 0, 0, 20, 20,
            20, 30, 10, 0, 0, 10, 30, 20
        )
        private val KING_END_T = intArrayOf(
            -50, -40, -30, -20, -20, -30, -40, -50,
            -30, -20, -10, 0, 0, -10, -20, -30,
            -30, -10, 20, 30, 30, 20, -10, -30,
            -30, -10, 30, 40, 40, 30, -10, -30,
            -30, -10, 30, 40, 40, 30, -10, -30,
            -30, -10, 20, 30, 30, 20, -10, -30,
            -30, -30, 0, 0, 0, 0, -30, -30,
            -50, -30, -30, -30, -30, -30, -30, -50
        )
    }
}
