package com.chessoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        const val REQ_OVERLAY = 1
        const val REQ_CAPTURE = 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }

        val d = resources.displayMetrics.density
        val pad = (24 * d).toInt()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setPadding(pad, pad, pad, pad)
        root.setBackgroundColor(Color.parseColor("#121212"))

        val title = TextView(this)
        title.text = "Шахматный помощник"
        title.textSize = 26f
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER

        val info = TextView(this)
        info.text = "1. Нажми «Запустить»\n" +
            "2. Разреши показ поверх других окон\n" +
            "3. В окне записи экрана выбери «Весь экран»\n" +
            "4. Открой шахматную игру. Позицию можно читать и посреди партии. Если фигуры в игре другого вида, один раз начни новую партию, и приложение их запомнит\n" +
            "5. На плавающей панели выбери свой цвет (Я: белые / чёрные)\n" +
            "6. Когда твой ход, на доске подсветятся две клетки: жёлтая откуда, красная куда\n" +
            "7. Кнопка ⚙ на панели открывает настройки: скорость расчёта, три лучших хода, сила игры, вибрация, ручной выбор области доски (▢ Область)"
        info.textSize = 16f
        info.setTextColor(Color.parseColor("#CCCCCC"))
        info.setPadding(0, pad, 0, pad)

        val start = Button(this)
        start.text = "Запустить помощника"
        start.setOnClickListener { begin() }

        val stop = Button(this)
        stop.text = "Остановить"
        stop.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
        }

        val wrap = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        root.addView(title, wrap)
        root.addView(info, wrap)
        root.addView(start, wrap)
        root.addView(stop, wrap)
        setContentView(root)
    }

    private fun begin() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Включи «Поверх других окон» для приложения", Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY)
        } else {
            requestCapture()
        }
    }

    private fun requestCapture() {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OVERLAY -> {
                if (Settings.canDrawOverlays(this)) {
                    requestCapture()
                } else {
                    Toast.makeText(this, "Без этого разрешения окно не покажется", Toast.LENGTH_LONG).show()
                }
            }
            REQ_CAPTURE -> {
                if (resultCode == RESULT_OK && data != null) {
                    val i = Intent(this, OverlayService::class.java)
                    i.putExtra("code", resultCode)
                    i.putExtra("data", data)
                    startForegroundService(i)
                    moveTaskToBack(true)
                } else {
                    Toast.makeText(this, "Запись экрана не разрешена", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
