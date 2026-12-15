package com.mlbbhelper.draft

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val REQ_CAPTURE = 1001
    private var askedNotifications = false
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var status: TextView
    private lateinit var urlField: EditText

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(24f), dp(20f), dp(24f))
        }
        fun text(t: String, size: Float = 15f) = TextView(this).apply {
            text = t; textSize = size; setPadding(0, dp(6f), 0, dp(6f))
        }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; setOnClickListener { onClick() } }

        col.addView(text("🎯 MLBB Draft Helper", 22f))
        status = text("")
        col.addView(status)

        col.addView(text("Ссылка на meta.json (raw-ссылка из вашего GitHub):"))
        urlField = EditText(this).apply {
            hint = "https://raw.githubusercontent.com/ВАШ_НИК/mlbb-meta/main/meta.json"
            setText(MetaRepository.url(this@MainActivity)); setSingleLine(true)
        }
        col.addView(urlField)
        col.addView(button("Сохранить ссылку и обновить данные") { updateMeta() })

        col.addView(button("▶ Запустить помощник") { startHelper() })
        col.addView(button("■ Остановить") {
            startService(Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
            refreshStatus()
        })
        col.addView(button("Сбросить калибровку драфта") {
            SlotLayout.save(this, emptyList()); refreshStatus()
        })
        col.addView(button("Сбросить калибровку таблицы матча") {
            SlotLayout.save(this, emptyList(), SlotLayout.SCOREBOARD); refreshStatus()
        })
        col.addView(button("Удалить все эталоны героев") {
            AlertDialog.Builder(this).setMessage("Удалить все выученные иконки? Их придётся указывать заново.")
                .setPositiveButton("Удалить") { _, _ -> HeroMatcher(this).clearAll(); refreshStatus() }
                .setNegativeButton("Отмена", null).show()
        })

        col.addView(text(
            "Как пользоваться:\n" +
            "1. Укажите ссылку на meta.json и обновите данные.\n" +
            "2. Нажмите «Запустить» и разрешите показ поверх окон и запись экрана (выберите «Весь экран»).\n" +
            "3. Зайдите в игру. На экране драфта нажмите 🎯 → «⚙ Слоты» и отметьте 5 своих слотов, 5 вражеских и баны. Это делается один раз.\n" +
            "4. На драфте: 🎯 → «📸 Драфт» — контрпики, затем совместимость с вашей командой и баны.\n" +
            "5. Если герой не распознан — «Обучить» и выберите его из списка. Каждого героя нужно указать один раз.\n" +
            "6. В матче: 🎯 → «🛡 Предметы». Отметьте, за кого играете, и кто из врагов опасен (по таблице матча) — советы подстроятся.\n" +
            "7. Обычный режим (без драфта): в матче откройте таблицу матча (нажмите на счёт вверху экрана), 🎯 → «🛡 Предметы» → «📷 Таблица». В первый раз отметьте портреты 5 своих и 5 вражеских героев. Или «✍ Вручную» — выбрать врагов из списка.\n\n" +
            "Данные: Rone Arena (arena.rone.dev), неофициальный проект сообщества на основе данных Moonton. " +
            "Это неофициальное приложение, не связанное с Moonton. Оно только смотрит на экран и ничего не меняет в игре.", 14f))

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        io.execute {
            val meta = MetaRepository.load(this)
            val templates = HeroMatcher(this)
            val slots = SlotLayout.load(this)
            val s = buildString {
                append(if (OverlayService.running) "Помощник: работает\n" else "Помощник: выключен\n")
                append(if (meta != null) "Данные: ${meta.heroes.size} героев, ${meta.generatedAt.take(10)}\n" else "Данные: не загружены\n")
                append("Калибровка драфта: ${if (slots.isEmpty()) "не сделана" else "${slots.size} слотов"}\n")
                val board = SlotLayout.load(this@MainActivity, SlotLayout.SCOREBOARD)
                append("Калибровка таблицы: ${if (board.isEmpty()) "не сделана" else "${board.size} слотов"}\n")
                append("Иконок героев: ${IconPack.count(this@MainActivity)}\n")
                append("Выучено героев: ${templates.knownHeroes().size} (эталонов ${templates.templateCount})")
            }
            runOnUiThread { status.text = s }
        }
    }

    private fun updateMeta() {
        MetaRepository.setUrl(this, urlField.text.toString())
        Toast.makeText(this, "Загружаю…", Toast.LENGTH_SHORT).show()
        io.execute {
            val r = MetaRepository.update(this)
            runOnUiThread { Toast.makeText(this, r, Toast.LENGTH_LONG).show(); refreshStatus() }
            MetaRepository.load(this)?.let { meta ->
                runOnUiThread { Toast.makeText(this, "Загружаю иконки героев…", Toast.LENGTH_SHORT).show() }
                val msg = IconPack.download(this, meta)
                runOnUiThread { if (msg != null) Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); refreshStatus() }
            }
        }
    }

    private fun startHelper() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разрешите «Поверх других приложений» и вернитесь", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
            return
        }
        if (OverlayService.running) {
            Toast.makeText(this, "Уже работает — откройте игру", Toast.LENGTH_SHORT).show(); return
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) startHelper() // уведомление необязательно — продолжаем в любом случае
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Без доступа к экрану помощник не сможет видеть драфт", Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, OverlayService::class.java)
            .setAction(OverlayService.ACTION_START)
            .putExtra(OverlayService.EXTRA_CODE, resultCode)
            .putExtra(OverlayService.EXTRA_DATA, data)
        startForegroundService(i)
        Toast.makeText(this, "Готово! Откройте Mobile Legends", Toast.LENGTH_LONG).show()
        moveTaskToBack(true)
    }
}
