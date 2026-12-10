package com.chessoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs

/** Рамка, сетка и подсветка лучшего хода поверх доски. Рисуется в координатах экрана. */
class BoardView(context: Context) : View(context) {

    var board: BoardRect? = null
    var hintFrom = -1   // клетка на экране (row*8+col) или -1
    var hintTo = -1
    var alts = IntArray(0)   // пары клеток запасных ходов: [откуда1, куда1, откуда2, куда2]

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val fromPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 193, 7)
        style = Paint.Style.STROKE
    }
    private val toPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 82, 82)
        style = Paint.Style.STROKE
    }
    private val alt1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(64, 196, 255)
        style = Paint.Style.STROKE
    }
    private val alt2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(186, 104, 200)
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        val b = board ?: return
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())

        val x = b.x.toFloat()
        val y = b.y.toFloat()
        val s = b.size.toFloat()
        canvas.drawRect(x, y, x + s, y + s, framePaint)
        for (i in 1..7) {
            val d = s * i / 8f
            canvas.drawLine(x + d, y, x + d, y + s, gridPaint)
            canvas.drawLine(x, y + d, x + s, y + d, gridPaint)
        }
        if (hintFrom >= 0) drawCellBorder(canvas, b, hintFrom, fromPaint)
        if (hintTo >= 0) drawCellBorder(canvas, b, hintTo, toPaint)
        var k = 0
        while (k + 1 < alts.size) {
            val p = if (k == 0) alt1Paint else alt2Paint
            drawCellBorder(canvas, b, alts[k], p, 0.045f)
            drawCellBorder(canvas, b, alts[k + 1], p, 0.045f)
            k += 2
        }
        canvas.restore()
    }

    // Рамка идёт по самому краю клетки, чтобы не попадать в область, которую мы анализируем.
    private fun drawCellBorder(c: Canvas, b: BoardRect, cell: Int, paint: Paint, k: Float = 0.08f) {
        val cs = b.size / 8f
        val sw = cs * k
        paint.strokeWidth = sw
        val left = b.x + (cell and 7) * cs
        val top = b.y + (cell shr 3) * cs
        val inset = cs * 0.01f + sw / 2f
        c.drawRect(left + inset, top + inset, left + cs - inset, top + cs - inset, paint)
    }
}

/** Окно выбора области: двигай квадрат по доске и тяни за угол, потом жми «Готово». */
class SelectView(
    context: Context,
    initial: BoardRect,
    private val onDone: (BoardRect) -> Unit,
    private val onCancel: () -> Unit
) : View(context) {

    private var bx = initial.x.toFloat()
    private var by = initial.y.toFloat()
    private var bs = initial.size.toFloat()

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 152, 0)
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 255, 152, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val fillPaint = Paint().apply { color = Color.argb(35, 255, 152, 0) }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 152, 0) }
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 40, 40, 40) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 42f
        textAlign = Paint.Align.CENTER
        setShadowLayer(6f, 0f, 0f, Color.BLACK)
    }

    private var mode = 0      // 1 = двигаем квадрат, 2 = тянем за угол
    private var pressed = 0   // 1 = «Готово», 2 = «Отмена»
    private var lastX = 0f
    private var lastY = 0f

    private fun origin(): IntArray {
        val l = IntArray(2)
        getLocationOnScreen(l)
        return l
    }

    private fun okRect(o: IntArray): RectF {
        val cx = o[0] + width / 2f
        val y = o[1] + height - 330f
        return RectF(cx - 330f, y, cx - 20f, y + 130f)
    }

    private fun cancelRect(o: IntArray): RectF {
        val cx = o[0] + width / 2f
        val y = o[1] + height - 330f
        return RectF(cx + 20f, y, cx + 330f, y + 130f)
    }

    override fun onDraw(canvas: Canvas) {
        val o = origin()
        canvas.save()
        canvas.translate(-o[0].toFloat(), -o[1].toFloat())
        canvas.drawRect(bx, by, bx + bs, by + bs, fillPaint)
        canvas.drawRect(bx, by, bx + bs, by + bs, framePaint)
        for (i in 1..7) {
            val d = bs * i / 8f
            canvas.drawLine(bx + d, by, bx + d, by + bs, gridPaint)
            canvas.drawLine(bx, by + d, bx + bs, by + d, gridPaint)
        }
        canvas.drawCircle(bx + bs, by + bs, 38f, handlePaint)

        val ok = okRect(o)
        val cn = cancelRect(o)
        canvas.drawRoundRect(ok, 30f, 30f, btnPaint)
        canvas.drawText("✓ Готово", ok.centerX(), ok.centerY() + 15f, textPaint)
        canvas.drawRoundRect(cn, 30f, 30f, btnPaint)
        canvas.drawText("✕ Отмена", cn.centerX(), cn.centerY() + 15f, textPaint)
        textPaint.textSize = 38f
        canvas.drawText("Сдвинь квадрат на доску, тяни за угол", o[0] + width / 2f, o[1] + 170f, textPaint)
        textPaint.textSize = 42f
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val o = origin()
        val x = e.rawX
        val y = e.rawY
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = x
                lastY = y
                pressed = 0
                mode = 0
                if (okRect(o).contains(x, y)) {
                    pressed = 1
                } else if (cancelRect(o).contains(x, y)) {
                    pressed = 2
                } else {
                    val dist = Math.hypot((x - (bx + bs)).toDouble(), (y - (by + bs)).toDouble())
                    if (dist < 110.0) {
                        mode = 2
                    } else if (x >= bx && x <= bx + bs && y >= by && y <= by + bs) {
                        mode = 1
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1) {
                    bx += x - lastX
                    by += y - lastY
                } else if (mode == 2) {
                    val d = ((x - bx) + (y - by)) / 2f
                    bs = Math.max(200f, d)
                }
                lastX = x
                lastY = y
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (pressed == 1 && okRect(o).contains(x, y)) {
                    onDone(BoardRect(bx.toInt(), by.toInt(), bs.toInt()))
                } else if (pressed == 2 && cancelRect(o).contains(x, y)) {
                    onCancel()
                }
                pressed = 0
                mode = 0
            }
        }
        return true
    }
}

class OverlayService : Service() {

    companion object {
        private const val CHANNEL = "chess_helper"
        private const val NOTIF_ID = 1
        private val THINK_MS = intArrayOf(300, 600, 1200, 2500)
        private val ELO_LEVELS = intArrayOf(0, 2200, 1800, 1500)   // 0 = без ограничения силы
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var scanThread: HandlerThread? = null
    private var scanHandler: Handler? = null
    private val engineExec: ExecutorService = Executors.newSingleThreadExecutor()
    private var engine: Engine? = null

    @Volatile
    private var uci: UciProc? = null

    @Volatile
    private var uciFailed = false

    private lateinit var prefs: SharedPreferences

    // настройки (сохраняются)
    @Volatile
    private var thinkIdx = 1

    @Volatile
    private var multi = 1

    @Volatile
    private var eloIdx = 0

    @Volatile
    private var vibrateOn = false

    private var projection: MediaProjection? = null
    private var projCallback: MediaProjection.Callback? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var capW = 0
    private var capH = 0

    private var boardView: BoardView? = null
    private var panel: LinearLayout? = null
    private var statusText: TextView? = null
    private var hintText: TextView? = null
    private var sideButton: TextView? = null

    // состояние сканирования (трогаем только из потока сканирования)
    private var locked: BoardRect? = null
    private var scanCount = 0
    private var detectMisses = 0
    private var everLocked = false

    @Volatile
    private var manualRect: BoardRect? = null

    @Volatile
    private var selecting = false
    private var selectView: SelectView? = null
    private var lastSamples: Array<IntArray>? = null
    private val tracker = BoardTracker()

    @Volatile
    private var userIsWhite = false

    @Volatile
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY

        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (code == 0 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        if (proj == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = proj
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { stopSelf() }
            }
        }
        projCallback = cb
        proj.registerCallback(cb, main)

        prefs = getSharedPreferences("chess", MODE_PRIVATE)
        userIsWhite = prefs.getBoolean("white", false)
        thinkIdx = prefs.getInt("think", 1).coerceIn(0, THINK_MS.size - 1)
        multi = if (prefs.getInt("multi", 1) >= 3) 3 else 1
        eloIdx = prefs.getInt("elo", 0).coerceIn(0, ELO_LEVELS.size - 1)
        vibrateOn = prefs.getBoolean("vib", false)
        tracker.whiteBottom = userIsWhite
        tracker.userColor = if (userIsWhite) 1 else -1
        val saved = prefs.getString("lib", null)
        if (saved != null) tracker.importLibrary(saved)
        tracker.onLearned = {
            prefs.edit().putString("lib", tracker.exportLibrary()).apply()
        }
        running = true
        val t = HandlerThread("board-scan")
        t.start()
        scanThread = t
        scanHandler = Handler(t.looper)

        addOverlays()
        setupCapture()
        val savedSize = prefs.getInt("ms", 0)
        if (savedSize > 0 && prefs.getInt("mw", 0) == capW && prefs.getInt("mh", 0) == capH) {
            manualRect = BoardRect(prefs.getInt("mx", 0), prefs.getInt("my", 0), savedSize)
        }
        engineExec.execute { ensureUci() }   // запускаем Stockfish заранее, чтобы первая подсказка не ждала
        scanHandler?.postDelayed(scanLoop, 700)
        return START_NOT_STICKY
    }

    // ---------- уведомление ----------

    private fun buildNotification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Помощник", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Шахматный помощник работает")
            .setContentText("Слежу за партией и считаю лучшие ходы")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
    }

    // ---------- окна поверх экрана ----------

    private fun smallButton(text: String, density: Float): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextColor(Color.WHITE)
        tv.textSize = 13f
        val bg = GradientDrawable()
        bg.setColor(Color.rgb(60, 60, 60))
        bg.cornerRadius = 12 * density
        tv.background = bg
        val p = (8 * density).toInt()
        tv.setPadding(p, p / 2, p, p / 2)
        return tv
    }

    private fun addOverlays() {
        val flagsFull = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val bv = BoardView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flagsFull,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(bv, lp)
        boardView = bv

        val density = resources.displayMetrics.density
        val pad = (10 * density).toInt()

        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.setColor(Color.argb(225, 25, 25, 25))
        bg.cornerRadius = 20 * density
        p.background = bg
        p.setPadding(pad, pad / 2, pad, pad / 2)

        val gap = (8 * density).toInt()

        fun gapParams(): LinearLayout.LayoutParams {
            val l = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            l.leftMargin = gap
            return l
        }

        // строка 1: статус, шестерёнка, крестик
        val row1 = LinearLayout(this)
        row1.orientation = LinearLayout.HORIZONTAL
        row1.gravity = Gravity.CENTER_VERTICAL
        val st = TextView(this)
        st.text = "Ищу доску…"
        st.setTextColor(Color.WHITE)
        st.textSize = 14f
        st.setPadding(pad / 2, pad / 2, pad, pad / 2)
        val gear = TextView(this)
        gear.text = "⚙"
        gear.setTextColor(Color.WHITE)
        gear.textSize = 20f
        gear.setPadding(pad, pad / 2, pad, pad / 2)
        val close = TextView(this)
        close.text = "✕"
        close.setTextColor(Color.rgb(255, 107, 107))
        close.textSize = 20f
        close.setPadding(pad, pad / 2, pad / 2, pad / 2)
        close.setOnClickListener { stopSelf() }
        row1.addView(st)
        row1.addView(gear)
        row1.addView(close)

        // строка 2: лучшие ходы
        val hint = TextView(this)
        hint.setTextColor(Color.rgb(255, 213, 79))
        hint.textSize = 16f
        hint.setPadding(pad / 2, 0, pad / 2, pad / 2)
        hint.visibility = View.GONE

        // строка 3: цвет и сброс
        val row3 = LinearLayout(this)
        row3.orientation = LinearLayout.HORIZONTAL
        row3.gravity = Gravity.CENTER_VERTICAL
        val side = smallButton(if (userIsWhite) "Я: белые ⚪" else "Я: чёрные ⚫", density)
        val reset = smallButton("⟲ заново", density)
        row3.addView(side)
        row3.addView(reset, gapParams())

        // строки настроек (открываются шестерёнкой)
        val setRow1 = LinearLayout(this)
        setRow1.orientation = LinearLayout.HORIZONTAL
        val timeBtn = smallButton(thinkLabel(), density)
        val topBtn = smallButton(topLabel(), density)
        setRow1.addView(timeBtn)
        setRow1.addView(topBtn, gapParams())
        val setRow2 = LinearLayout(this)
        setRow2.orientation = LinearLayout.HORIZONTAL
        val eloBtn = smallButton(eloLabel(), density)
        val vibBtn = smallButton(vibLabel(), density)
        setRow2.addView(eloBtn)
        setRow2.addView(vibBtn, gapParams())
        val setRow3 = LinearLayout(this)
        setRow3.orientation = LinearLayout.HORIZONTAL
        val areaBtn = smallButton("▢ Область", density)
        val autoBtn = smallButton("⟳ Авто", density)
        setRow3.addView(areaBtn)
        setRow3.addView(autoBtn, gapParams())
        setRow1.visibility = View.GONE
        setRow2.visibility = View.GONE
        setRow3.visibility = View.GONE

        gear.setOnClickListener {
            val show = setRow1.visibility != View.VISIBLE
            setRow1.visibility = if (show) View.VISIBLE else View.GONE
            setRow2.visibility = if (show) View.VISIBLE else View.GONE
            setRow3.visibility = if (show) View.VISIBLE else View.GONE
        }
        areaBtn.setOnClickListener { startSelect() }
        autoBtn.setOnClickListener { clearManual() }
        timeBtn.setOnClickListener {
            thinkIdx = (thinkIdx + 1) % THINK_MS.size
            prefs.edit().putInt("think", thinkIdx).apply()
            timeBtn.text = thinkLabel()
        }
        topBtn.setOnClickListener {
            multi = if (multi == 1) 3 else 1
            prefs.edit().putInt("multi", multi).apply()
            topBtn.text = topLabel()
            scanHandler?.post { requestHint() }
        }
        eloBtn.setOnClickListener {
            eloIdx = (eloIdx + 1) % ELO_LEVELS.size
            prefs.edit().putInt("elo", eloIdx).apply()
            eloBtn.text = eloLabel()
            scanHandler?.post { requestHint() }
        }
        vibBtn.setOnClickListener {
            vibrateOn = !vibrateOn
            prefs.edit().putBoolean("vib", vibrateOn).apply()
            vibBtn.text = vibLabel()
        }

        side.setOnClickListener {
            userIsWhite = !userIsWhite
            prefs.edit().putBoolean("white", userIsWhite).apply()
            side.text = if (userIsWhite) "Я: белые ⚪" else "Я: чёрные ⚫"
            clearHintUi()
            statusText?.text = "Жду начальную позицию…"
            val white = userIsWhite
            scanHandler?.post {
                tracker.whiteBottom = white
                tracker.userColor = if (white) 1 else -1
                tracker.reset()
            }
        }
        reset.setOnClickListener {
            clearHintUi()
            statusText?.text = "Жду начальную позицию…"
            scanHandler?.post { tracker.reset() }
        }

        p.addView(row1)
        p.addView(hint)
        p.addView(row3)
        p.addView(setRow1)
        p.addView(setRow2)
        p.addView(setRow3)

        val plp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        plp.gravity = Gravity.TOP or Gravity.START
        plp.x = (16 * density).toInt()
        plp.y = (90 * density).toInt()

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        st.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = plp.x
                    startY = plp.y
                    touchX = e.rawX
                    touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    plp.x = startX + (e.rawX - touchX).toInt()
                    plp.y = startY + (e.rawY - touchY).toInt()
                    wm.updateViewLayout(p, plp)
                }
            }
            true
        }

        wm.addView(p, plp)
        panel = p
        statusText = st
        hintText = hint
        sideButton = side
    }

    /** Открывает окно, где пользователь сам обводит доску. */
    private fun startSelect() {
        if (selectView != null) return
        val (sw, sh) = screenSize()
        val start = locked ?: manualRect ?: run {
            val side = (sw * 0.9f).toInt()
            BoardRect((sw - side) / 2, (sh - side) / 2, side)
        }
        val sv = SelectView(this, start, { r -> finishSelect(r) }, { finishSelect(null) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(sv, lp)
        selectView = sv
        selecting = true
        statusText?.text = "Выбери область доски"
    }

    private fun finishSelect(r: BoardRect?) {
        selectView?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
            }
        }
        selectView = null
        selecting = false
        if (r != null) {
            manualRect = r
            prefs.edit()
                .putInt("mx", r.x).putInt("my", r.y).putInt("ms", r.size)
                .putInt("mw", capW).putInt("mh", capH)
                .apply()
            statusText?.text = "Область задана ✓"
            scanHandler?.post { tracker.reset() }
        }
    }

    /** Возвращает автоматический поиск доски. */
    private fun clearManual() {
        manualRect = null
        prefs.edit().remove("mx").remove("my").remove("ms").remove("mw").remove("mh").apply()
        statusText?.text = "Ищу доску…"
        scanHandler?.post {
            setLocked(null)
            tracker.reset()
        }
    }

    private fun thinkLabel(): String {
        return "⏱ " + String.format(Locale.US, "%.1f", THINK_MS[thinkIdx] / 1000.0) + " с"
    }

    private fun topLabel(): String = "Ходы: " + multi

    private fun eloLabel(): String {
        return if (ELO_LEVELS[eloIdx] == 0) "Сила: макс" else "Сила: " + ELO_LEVELS[eloIdx]
    }

    private fun vibLabel(): String = if (vibrateOn) "📳 вкл" else "📳 выкл"

    private fun scoreText(score: Int): String {
        return if (abs(score) > MATE - 100) {
            if (score > 0) "мат врагу" else "мат нам"
        } else {
            String.format(Locale.US, "%+.1f", score / 100.0)
        }
    }

    private fun moveText(m: Int): String {
        return Chess.squareName(m and 63) + " → " + Chess.squareName((m shr 6) and 63)
    }

    private fun buzz() {
        try {
            val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
        }
    }

    private fun clearHintUi() {
        boardView?.hintFrom = -1
        boardView?.hintTo = -1
        boardView?.alts = IntArray(0)
        boardView?.invalidate()
        hintText?.visibility = View.GONE
    }

    private fun showHint(res: SearchResult, whiteBottom: Boolean) {
        val from = res.move and 63
        val to = (res.move shr 6) and 63
        val bv = boardView
        bv?.hintFrom = Geo.cellOfSquare(from, whiteBottom)
        bv?.hintTo = Geo.cellOfSquare(to, whiteBottom)
        val arr = IntArray(res.alts.size * 2)
        for (i in res.alts.indices) {
            val m = res.alts[i].move
            arr[2 * i] = Geo.cellOfSquare(m and 63, whiteBottom)
            arr[2 * i + 1] = Geo.cellOfSquare((m shr 6) and 63, whiteBottom)
        }
        bv?.alts = arr
        bv?.invalidate()

        val sb = StringBuilder()
        sb.append("Ход: ").append(moveText(res.move)).append("  (").append(scoreText(res.score)).append(")")
        if (res.source.isNotEmpty()) sb.append("  ").append(res.source)
        for (i in res.alts.indices) {
            val a = res.alts[i]
            sb.append('\n').append(i + 2).append(") ").append(moveText(a.move))
                .append("  (").append(scoreText(a.score)).append(")")
        }
        if (res.depth > 0) sb.append("\nглубина ").append(res.depth)
        hintText?.text = sb.toString()
        hintText?.visibility = View.VISIBLE
        statusText?.text = "Твой ход"
        if (vibrateOn) buzz()
    }

    // ---------- захват экрана ----------

    private fun screenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun setupCapture() {
        val (w, h) = screenSize()
        if (display != null && w == capW && h == capH) return
        capW = w
        capH = h
        val dpi = resources.displayMetrics.densityDpi

        val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val d = display
        if (d == null) {
            display = projection?.createVirtualDisplay(
                "chess-capture", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newReader.surface, null, null
            )
        } else {
            d.resize(w, h, dpi)
            d.surface = newReader.surface
        }
        reader?.close()
        reader = newReader
    }

    private fun grabBitmap(): Bitmap? {
        val r = reader ?: return null
        val img = r.acquireLatestImage() ?: return null
        try {
            val plane = img.planes[0]
            val padded = Bitmap.createBitmap(
                plane.rowStride / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(plane.buffer)
            if (padded.width == img.width) return padded
            val cropped = Bitmap.createBitmap(padded, 0, 0, img.width, img.height)
            padded.recycle()
            return cropped
        } finally {
            img.close()
        }
    }

    // ---------- цикл сканирования ----------

    private val scanLoop = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                step()
            } catch (e: Exception) {
                // пропускаем кадр
            }
            scanHandler?.postDelayed(this, 300)
        }
    }

    private fun setLocked(r: BoardRect?) {
        locked = r
        main.post {
            boardView?.board = r
            if (r == null) {
                hintText?.visibility = View.GONE
                boardView?.hintFrom = -1
                boardView?.hintTo = -1
                statusText?.text = "Ищу доску…"
            }
            boardView?.invalidate()
        }
    }

    private fun step() {
        if (selecting) return
        setupCapture()
        val bmp = grabBitmap()
        scanCount++
        try {
            val man = manualRect
            if (man != null) {
                val old0 = locked
                if (old0 == null || old0.x != man.x || old0.y != man.y || old0.size != man.size) {
                    setLocked(man)
                    tracker.onGeometryChange()
                    lastSamples = null
                    if (!everLocked) {
                        everLocked = true
                        tracker.whiteBottom = userIsWhite
                        tracker.userColor = if (userIsWhite) 1 else -1
                        tracker.reset()
                    }
                    main.post { statusText?.text = "Область задана ✓" }
                }
            } else if (bmp != null && (locked == null || scanCount % 10 == 0)) {
                val found = BoardDetector.detect(bmp)
                if (found == null) {
                    if (locked != null) {
                        detectMisses++
                        if (detectMisses >= 3) {
                            detectMisses = 0
                            setLocked(null)
                        }
                    }
                } else {
                    detectMisses = 0
                    val old = locked
                    if (old == null ||
                        abs(old.x - found.x) > 6 ||
                        abs(old.y - found.y) > 6 ||
                        abs(old.size - found.size) > 6
                    ) {
                        setLocked(found)
                        tracker.onGeometryChange()
                        lastSamples = null
                        if (!everLocked) {
                            everLocked = true
                            tracker.whiteBottom = userIsWhite
                            tracker.userColor = if (userIsWhite) 1 else -1
                            tracker.reset()
                        }
                        main.post { statusText?.text = "Доска найдена ✓" }
                    }
                }
            }

            val rect = locked ?: return
            val samples = if (bmp != null) Sampler.sample(bmp, rect) else lastSamples
            if (samples == null) return
            lastSamples = samples

            when (tracker.update(samples)) {
                TrackResult.CALIB_OK -> {
                    main.post { statusText?.text = "Начальная позиция ✓" }
                    requestHint()
                }
                TrackResult.CALIB_MID -> {
                    main.post { statusText?.text = "Позицию прочитал ✓" }
                    requestHint()
                }
                TrackResult.CALIB_BAD -> {
                    main.post { statusText?.text = "Не узнаю фигуры. Начни новую партию" }
                }
                TrackResult.MOVE -> {
                    main.post { clearHintUi() }
                    requestHint()
                }
                TrackResult.RESYNC -> {
                    main.post {
                        clearHintUi()
                        statusText?.text = "Позицию перечитал ✓"
                    }
                    requestHint()
                }
                TrackResult.UNCLEAR -> {
                    main.post { statusText?.text = "Не понял позицию…" }
                }
                else -> {
                }
            }
        } finally {
            bmp?.recycle()
        }
    }

    // ---------- подсказки ----------

    /** Вызывается из потока сканирования. Если сейчас наш ход, запускает расчёт лучшего хода. */
    private fun requestHint() {
        val myColor = if (userIsWhite) 1 else -1
        if (tracker.pos.side != myColor) {
            main.post {
                clearHintUi()
                statusText?.text = "Ход соперника…"
            }
            return
        }
        val snap = tracker.pos.copy()
        val id = tracker.moveId
        val wb = tracker.whiteBottom
        engine?.cancelled = true
        uci?.stopSearch()
        val e = Engine()
        engine = e
        main.post { statusText?.text = "Думаю…" }
        engineExec.execute {
            val res = think(snap, e)
            if (!e.cancelled) {
                main.post {
                    if (running && tracker.moveId == id) {
                        if (res != null && res.move >= 0) {
                            showHint(res, wb)
                        } else {
                            statusText?.text = "Ходов нет (мат или пат)"
                        }
                    }
                }
            }
        }
    }

    /** Запускает Stockfish, если он вошёл в сборку. Вызывается из потока расчёта. */
    private fun ensureUci(): UciProc? {
        if (uciFailed) return null
        var u = uci
        if (u == null) {
            val f = java.io.File(applicationInfo.nativeLibraryDir, "libstockfish.so")
            if (f.exists()) {
                val n = UciProc(f.absolutePath)
                if (n.start()) {
                    uci = n
                    u = n
                } else {
                    n.close()
                    uciFailed = true
                }
            } else {
                uciFailed = true
            }
        }
        return u
    }

    /** Считает ход: сначала Stockfish, иначе встроенный движок. */
    private fun think(snap: Position, e: Engine): SearchResult? {
        val ms = THINK_MS[thinkIdx]
        val u = ensureUci()
        if (u != null) {
            val r = u.bestMove(UciFen.of(snap), ms, multi, ELO_LEVELS[eloIdx])
            if (r != null) return r
            if (!u.alive()) {
                uciFailed = true
                uci = null
            }
        }
        return e.bestMove(snap, ms + 400L)
    }

    override fun onDestroy() {
        running = false
        engine?.cancelled = true
        uci?.stopSearch()
        engineExec.shutdownNow()
        uci?.close()
        scanHandler?.removeCallbacksAndMessages(null)
        scanThread?.quitSafely()
        try {
            scanThread?.join(700)
        } catch (e: Exception) {
        }
        try {
            selectView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        try {
            boardView?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        try {
            panel?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        projCallback?.let { projection?.unregisterCallback(it) }
        display?.release()
        reader?.close()
        projection?.stop()
        super.onDestroy()
    }
}

/** Позиция в формате FEN для шахматного движка. */
object UciFen {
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
class UciProc(private val path: String) {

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
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
            send("setoption name Threads value " + threads)
            send("setoption name Hash value 64")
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

    private var lastMulti = -1
    private var lastElo = -1

    private fun parseMove(s: String): Int {
        if (s.length < 4) return -1
        val from = (s[0] - 'a') + (s[1] - '1') * 8
        val to = (s[2] - 'a') + (s[3] - '1') * 8
        if (from < 0 || from > 63 || to < 0 || to > 63) return -1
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
        return Chess.move(from, to, promo)
    }

    /**
     * Лучший ход и запасные (если multiPv больше 1). elo больше 0 ограничивает силу игры.
     * null, если движок не ответил. Ход -1 значит, что ходов нет (мат или пат).
     */
    @Synchronized
    fun bestMove(fen: String, ms: Int, multiPv: Int, elo: Int): SearchResult? {
        if (dead) return null
        try {
            lines.clear()
            searching = true
            if (multiPv != lastMulti) {
                send("setoption name MultiPV value " + multiPv)
                lastMulti = multiPv
            }
            if (elo != lastElo) {
                if (elo > 0) {
                    send("setoption name UCI_LimitStrength value true")
                    send("setoption name UCI_Elo value " + elo)
                } else {
                    send("setoption name UCI_LimitStrength value false")
                }
                lastElo = elo
            }
            send("position fen " + fen)
            send("go movetime " + ms)
            val pvMove = IntArray(4) { -1 }
            val pvScore = IntArray(4)
            var depth = 0
            val deadline = System.currentTimeMillis() + ms + 4000L
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return null
                val l = lines.poll(left, TimeUnit.MILLISECONDS) ?: return null
                val tk = l.split(' ')
                if (tk.isEmpty()) continue
                if (tk[0] == "info") {
                    var mpv = 1
                    val mi = tk.indexOf("multipv")
                    if (mi >= 0 && mi + 1 < tk.size) mpv = tk[mi + 1].toIntOrNull() ?: 1
                    if (mpv < 1 || mpv > 4) continue
                    val di = tk.indexOf("depth")
                    if (di >= 0 && di + 1 < tk.size) depth = tk[di + 1].toIntOrNull() ?: depth
                    val si = tk.indexOf("score")
                    val pi = tk.indexOf("pv")
                    if (si >= 0 && si + 2 < tk.size && pi >= 0 && pi + 1 < tk.size) {
                        val v = tk[si + 2].toIntOrNull()
                        val mv = parseMove(tk[pi + 1])
                        if (v != null && mv >= 0) {
                            if (tk[si + 1] == "cp") {
                                pvScore[mpv - 1] = v
                                pvMove[mpv - 1] = mv
                            } else if (tk[si + 1] == "mate") {
                                val m = MATE - 2 * Math.abs(v)
                                pvScore[mpv - 1] = if (v > 0) m else -m
                                pvMove[mpv - 1] = mv
                            }
                        }
                    }
                } else if (tk[0] == "bestmove") {
                    if (tk.size < 2 || tk[1] == "(none)" || tk[1] == "0000") {
                        return SearchResult(-1, pvScore[0], depth, "SF")
                    }
                    val best = parseMove(tk[1])
                    if (best < 0) return null
                    val r = SearchResult(best, pvScore[0], depth, "SF")
                    val alts = ArrayList<SearchResult>()
                    for (k in 1 until minOf(multiPv, 4)) {
                        val m = pvMove[k]
                        if (m >= 0 && m != best) alts.add(SearchResult(m, pvScore[k], depth, "SF"))
                    }
                    r.alts = alts
                    return r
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
