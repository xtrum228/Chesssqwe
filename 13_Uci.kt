package com.chessoverlay

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Позиция в формате FEN для шахматного движка. */
object Fen {
    fun of(pos: Position): String {
        val sb = StringBuilder()
        for (rank in 7 downTo 0) {
            var empty = 0
            for (file in 0 until 8) {
                val p = pos.b[rank * 8 + file]
                if (p == 0) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    val ch = "pnbrqk"[Math.abs(p) - 1]
                    sb.append(if (p > 0) ch.uppercaseChar() else ch)
                }
            }
            if (empty > 0) sb.append(empty)
            if (rank > 0) sb.append('/')
        }
        sb.append(if (pos.side == 1) " w " else " b ")
        var c = ""
        if ((pos.castle and 1) != 0) c += "K"
        if ((pos.castle and 2) != 0) c += "Q"
        if ((pos.castle and 4) != 0) c += "k"
        if ((pos.castle and 8) != 0) c += "q"
        sb.append(if (c.isEmpty()) "-" else c)
        sb.append(' ')
        sb.append(if (pos.ep >= 0) Chess.squareName(pos.ep) else "-")
        sb.append(" 0 1")
        return sb.toString()
    }
}

/** Общается с внешним движком (Stockfish) по протоколу UCI через стандартный ввод и вывод. */
class UciEngine(private val path: String) {

    private var proc: Process? = null
    private var out: OutputStreamWriter? = null
    private val lines = LinkedBlockingQueue<String>()

    @Volatile
    private var dead = false

    @Volatile
    private var searching = false

    private val writeLock = Any()

    fun alive(): Boolean = !dead

    private fun send(s: String) {
        synchronized(writeLock) {
            val w = out ?: return
            w.write(s)
            w.write("\n")
            w.flush()
        }
    }

    private fun waitFor(prefix: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return false
            val l = lines.poll(left, TimeUnit.MILLISECONDS) ?: return false
            if (l.startsWith(prefix)) return true
        }
    }

    fun start(): Boolean {
        try {
            val p = ProcessBuilder(path).redirectErrorStream(true).start()
            proc = p
            out = OutputStreamWriter(p.outputStream)
            val t = Thread {
                try {
                    val br = BufferedReader(InputStreamReader(p.inputStream))
                    while (true) {
                        val l = br.readLine() ?: break
                        lines.put(l)
                    }
                } catch (e: Exception) {
                }
                dead = true
            }
            t.isDaemon = true
            t.start()
            send("uci")
            if (!waitFor("uciok", 8000)) {
                close()
                return false
            }
            send("setoption name Threads value 2")
            send("setoption name Hash value 32")
            send("isready")
            if (!waitFor("readyok", 8000)) {
                close()
                return false
            }
            return true
        } catch (e: Exception) {
            close()
            return false
        }
    }

    /** Прерывает текущий расчёт: движок сразу отдаст лучший найденный ход. */
    fun stopSearch() {
        if (searching && !dead) {
            try {
                send("stop")
            } catch (e: Exception) {
            }
        }
    }

    /** Лучший ход. null, если движок не ответил. Ход -1 значит, что ходов нет (мат или пат). */
    @Synchronized
    fun bestMove(fen: String, ms: Int): SearchResult? {
        if (dead) return null
        try {
            lines.clear()
            searching = true
            send("position fen $fen")
            send("go movetime $ms")
            val deadline = System.currentTimeMillis() + ms + 4000L
            var score = 0
            var depth = 0
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return null
                val l = lines.poll(left, TimeUnit.MILLISECONDS) ?: return null
                val tk = l.split(' ')
                if (tk.isNotEmpty() && tk[0] == "info") {
                    val di = tk.indexOf("depth")
                    if (di >= 0 && di + 1 < tk.size) depth = tk[di + 1].toIntOrNull() ?: depth
                    val si = tk.indexOf("score")
                    if (si >= 0 && si + 2 < tk.size) {
                        val v = tk[si + 2].toIntOrNull()
                        if (v != null) {
                            if (tk[si + 1] == "cp") {
                                score = v
                            } else if (tk[si + 1] == "mate") {
                                val m = MATE - 2 * Math.abs(v)
                                score = if (v > 0) m else -m
                            }
                        }
                    }
                } else if (tk.isNotEmpty() && tk[0] == "bestmove") {
                    if (tk.size < 2 || tk[1] == "(none)" || tk[1] == "0000") {
                        return SearchResult(-1, score, depth, "SF")
                    }
                    val s = tk[1]
                    if (s.length < 4) return null
                    val from = (s[0] - 'a') + (s[1] - '1') * 8
                    val to = (s[2] - 'a') + (s[3] - '1') * 8
                    var promo = 0
                    if (s.length > 4) {
                        promo = when (s[4]) {
                            'q' -> 5
                            'r' -> 4
                            'b' -> 3
                            'n' -> 2
                            else -> 0
                        }
                    }
                    return SearchResult(Chess.move(from, to, promo), score, depth, "SF")
                }
            }
        } catch (e: Exception) {
            return null
        } finally {
            searching = false
        }
    }

    fun close() {
        try {
            send("quit")
        } catch (e: Exception) {
        }
        try {
            proc?.destroy()
        } catch (e: Exception) {
        }
        dead = true
    }
}
