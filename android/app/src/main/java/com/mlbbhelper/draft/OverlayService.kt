package com.mlbbhelper.draft

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Плавающая кнопка поверх игры.
 *  • короткое нажатие — панель: «📸 Драфт» (контрпики и совместимость) и «🛡 Предметы»;
 *  • калибровка — кнопкой «⚙ Слоты» в панели (поверх игры);
 *  • кнопку можно перетаскивать.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_RECOMPUTE = "recompute"
        const val ACTION_SHOW_ITEMS = "show_items"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 1
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var wm: WindowManager
    private var capturer: ScreenCapturer? = null
    private var matcher: HeroMatcher? = null
    private var bubble: TextView? = null
    private var panel: View? = null
    private var panelText: TextView? = null
    private var teachButton: Button? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RECOMPUTE -> {
                val profile = intent.getStringExtra("profile") ?: SlotLayout.DRAFT
                if (capturer == null) stopSelf() else recomputeFromLast(profile)
                return START_NOT_STICKY
            }
            ACTION_SHOW_ITEMS -> {
                if (capturer == null) stopSelf() else { mode = "items"; showItems() }
                return START_NOT_STICKY
            }
            ACTION_START -> start(intent)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        if (capturer != null) return
        // Сначала уведомление (обязательно до получения MediaProjection на Android 10+)
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return }

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mpm.getMediaProjection(code, data) ?: run { stopSelf(); return }
        capturer = ScreenCapturer(this, projection) { main.post { stopSelf() } }
        running = true

        worker.execute { matcher = HeroMatcher(this) }
        // Автообновление данных при каждом запуске
        worker.execute {
            val status = MetaRepository.update(this)
            main.post { Toast.makeText(this, status, Toast.LENGTH_SHORT).show() }
            // Официальные иконки героев — один раз (дальше только новые герои)
            MetaRepository.load(this)?.let { meta ->
                IconPack.download(this, meta)?.let { msg ->
                    matcher = HeroMatcher(this)
                    main.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                }
            }
        }
        showBubble()
    }

    // ---------- Плавающая кнопка ----------

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun overlayParams(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(52f)
        val v = TextView(this).apply {
            text = "🎯"
            textSize = 24f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(200, 20, 24, 40))
                setStroke(dp(2f), Color.argb(220, 255, 196, 0))
            }
        }
        val lp = overlayParams(size, size).apply { x = dp(8f); y = dp(80f) }

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false
        val longPress = Runnable { longFired = true; togglePanel() }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    moved = false; longFired = false
                    main.postDelayed(longPress, 700)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > dp(8f) || abs(dy) > dp(8f))) { moved = true; main.removeCallbacks(longPress) }
                    if (moved) { lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt(); wm.updateViewLayout(v, lp) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (!moved && !longFired && e.action == MotionEvent.ACTION_UP) togglePanel()
                }
            }
            true
        }
        wm.addView(v, lp)
        bubble = v
    }

    // ---------- Панель ----------

    private var chips: LinearLayout? = null
    private var mode = "draft"
    private var teachProfile = SlotLayout.DRAFT

    private fun togglePanel() {
        if (panel == null) createPanel()
        if (panel?.visibility == View.VISIBLE) { panel?.visibility = View.GONE; return }
        if (panelText?.text.isNullOrBlank()) {
            showText("📸 Драфт — снимок экрана выбора героев и контрпики.\n🛡 Предметы — что собрать против врагов.\n⚙ Слоты — один раз на экране драфта отметить, где портреты героев.", 0)
        }
        panel?.visibility = View.VISIBLE
    }

    private fun showText(text: String, unknown: Int) {
        if (panel == null) createPanel()
        panelText?.text = text
        teachButton?.visibility = if (mode == "draft" || unknown > 0) View.VISIBLE else View.GONE
        teachButton?.text = if (unknown > 0) "Обучить ($unknown)" else "Исправить"
        panel?.visibility = View.VISIBLE
    }

    private fun createPanel() {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(Color.argb(225, 14, 16, 28))
                setStroke(dp(1f), Color.argb(160, 255, 196, 0))
            }
        }
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT
        }
        val chipBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv); addView(chipBox)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        fun btn(t: String, onClick: () -> Unit) = smallButton(t, onClick)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        val teach = btn("Обучить") { openTeach() }
        row.addView(btn("📸 Драфт") { mode = "draft"; teachProfile = SlotLayout.DRAFT; analyzeDraft() })
        row.addView(btn("🛡 Предметы") { mode = "items"; showItems() })
        row.addView(teach)
        row.addView(btn("⚙ Слоты") { startCalibration() })
        row.addView(btn("✕") { panel?.visibility = View.GONE })
        root.addView(android.widget.HorizontalScrollView(this).apply { addView(row) })

        val w = (maxOf(screenW, screenH) * 0.44f).toInt()
        val h = (minOf(screenW, screenH) * 0.85f).toInt()
        val lp = overlayParams(w, h).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8f)
        }
        root.visibility = View.GONE
        wm.addView(root, lp)
        panel = root; panelText = tv; teachButton = teach; chips = chipBox
    }

    /** Ряд кнопок-«чипов» с подписью: выбор своего героя или опасного врага. */
    private fun chipRow(label: String, options: List<String>, selected: String?, meta: Meta, onPick: (String?) -> Unit) {
        val box = chips ?: return
        box.addView(TextView(this).apply {
            text = label; setTextColor(Color.rgb(255, 196, 0)); textSize = 12f; setPadding(0, dp(6f), 0, 0)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEach { slug ->
            row.addView(smallButton((if (slug == selected) "✓ " else "") + meta.name(slug)) {
                onPick(if (slug == selected) null else slug)
            })
        }
        box.addView(android.widget.HorizontalScrollView(this).apply { addView(row) })
    }

    /** Кнопки «откуда взять врагов»: снимок таблицы матча или ручной выбор. */
    private fun sourceRow() {
        val box = chips ?: return
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) }
        row.addView(smallButton("📷 Таблица") { scanScoreboard() })
        row.addView(smallButton("✍ Вручную") { openManualPick() })
        if (SlotLayout.load(this, SlotLayout.SCOREBOARD).isNotEmpty())
            row.addView(smallButton("⚙ Таблица") { calibrateScoreboard() })
        box.addView(android.widget.HorizontalScrollView(this).apply { addView(row) })
    }

    private fun showItems(note: String = "", unknown: Int = 0) {
        val meta = MetaRepository.load(this)
        chips?.removeAllViews()
        if (unknown == 0) teachProfile = SlotLayout.DRAFT
        if (meta == null) { showText("Нет данных. Укажите ссылку на meta.json в приложении и обновите данные.", 0); return }
        val st = DraftMemory.load(this)
        if (st.enemies.isEmpty()) {
            showText(note + "Пока не знаю врагов. Укажите их одним из способов:\n" +
                    "• «📸 Драфт» — на экране выбора героев (рейтинг);\n" +
                    "• «📷 Таблица» — в матче откройте таблицу матча (нажмите на счёт вверху экрана) и нажмите;\n" +
                    "• «✍ Вручную» — выбрать из списка (подходит для любого режима).", unknown)
            sourceRow()
            return
        }
        showText(note + ItemAdvisor.text(meta, st.me, st.enemies, st.threat), unknown)
        if (st.allies.isNotEmpty()) chipRow("Я играю за:", st.allies, st.me, meta) { DraftMemory.setMe(this, it); showItems() }
        chipRow("Кто опасен (по таблице матча)?", st.enemies, st.threat, meta) { DraftMemory.setThreat(this, it); showItems() }
        sourceRow()
    }

    private fun openManualPick(forDraft: Boolean = false) {
        val meta = MetaRepository.load(this) ?: return
        openScreen(ManualPickScreen(themed(), meta) { _ ->
            closeScreen()
            if (forDraft) showDraftFromMemory() else { mode = "items"; showItems() }
        }.view, focusable = true, full = false)
    }

    /** Советы драфта по сохранённым (в т. ч. исправленным вручную) героям. */
    private fun showDraftFromMemory() {
        mode = "draft"
        chips?.removeAllViews()
        val meta = MetaRepository.load(this) ?: return
        val st = DraftMemory.load(this)
        showText(DraftAdvisor.text(meta, st.allies, st.enemies, st.bans), 0)
        draftFixRow()
    }

    private fun draftFixRow() {
        val box = chips ?: return
        box.addView(android.widget.HorizontalScrollView(this).apply {
            addView(LinearLayout(this@OverlayService).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0)
                addView(smallButton("✍ Поправить вручную") { openManualPick(forDraft = true) })
            })
        })
    }

    private fun calibrateScoreboard() {
        openScreen(CalibrationScreen(themed(), SlotLayout.SCOREBOARD) { saved ->
            closeScreen()
            if (saved) scanScoreboard() // сразу распознаём открытую таблицу
        }.view, focusable = false, full = true)
    }

    /** Снимок таблицы матча: узнаём героев обеих команд и запоминаем их для советов по предметам. */
    private fun scanScoreboard() {
        val slots = SlotLayout.load(this, SlotLayout.SCOREBOARD)
        if (slots.isEmpty()) {
            Toast.makeText(this, "Первый раз: откройте таблицу матча и отметьте портреты героев", Toast.LENGTH_LONG).show()
            calibrateScoreboard()
            return
        }
        captureClean { bmp ->
            if (bmp == null) { showText("Не удалось снять экран. Перезапустите помощник.", 0); return@captureClean }
            worker.execute {
                Recognition.saveLast(this, bmp)
                val note = applyScoreboard(bmp, slots)
                main.post {
                    mode = "items"; showItems(note.first, note.second)
                    if (note.second > 0) openTeach() // сразу предлагаем указать нераспознанных
                }
            }
        }
    }

    /** Распознаёт таблицу, сохраняет команды. Возвращает пометку для панели и число нераспознанных. */
    private fun applyScoreboard(bmp: Bitmap, slots: List<Slot>): Pair<String, Int> {
        val m = matcher ?: HeroMatcher(this).also { matcher = it }
        val snap = Recognition.analyze(bmp, slots, m, board = true)
        if (snap.enemies.isNotEmpty()) DraftMemory.saveDraft(this, snap.allies, snap.enemies, emptyList())
        teachProfile = SlotLayout.SCOREBOARD
        val note = if (snap.unknown > 0)
            "❓ В таблице не распознано: ${snap.unknown} — нажмите «Обучить» (каждого героя один раз)\n\n" else ""
        return note to snap.unknown
    }

    // ---------- Действия ----------

    /** Прячем свои окна, ждём новый кадр без них, снимаем, возвращаем окна. */
    private fun captureClean(onShot: (Bitmap?) -> Unit) {
        val cap = capturer ?: return onShot(null)
        bubble?.visibility = View.INVISIBLE
        panel?.visibility = View.GONE
        main.postDelayed({
            worker.execute {
                val bmp = cap.capture()
                main.post { bubble?.visibility = View.VISIBLE; onShot(bmp) }
            }
        }, 300)
    }

    private fun analyzeDraft() {
        chips?.removeAllViews()
        val slots = SlotLayout.load(this)
        if (slots.isEmpty()) {
            showText("Сначала калибровка.\n\nНа экране драфта нажмите «⚙ Слоты» и отметьте, где находятся портреты героев.", 0)
            return
        }
        captureClean { bmp ->
            if (bmp == null) { showText("Не удалось снять экран. Перезапустите помощник.", 0); return@captureClean }
            worker.execute {
                Recognition.saveLast(this, bmp)
                val msg = buildAdvice(bmp, slots)
                main.post { chips?.removeAllViews(); showText(msg.first, msg.second); draftFixRow() }
            }
        }
    }

    private fun recomputeFromLast(profile: String) {
        worker.execute {
            matcher = HeroMatcher(this) // перечитать новые эталоны
            val bmp = Recognition.loadLast(this) ?: return@execute
            if (profile == SlotLayout.SCOREBOARD) {
                val note = applyScoreboard(bmp, SlotLayout.load(this, SlotLayout.SCOREBOARD))
                main.post { if (bubble != null) { mode = "items"; showItems(note.first, note.second) } }
            } else {
                val msg = buildAdvice(bmp, SlotLayout.load(this))
                main.post { if (bubble != null) { mode = "draft"; teachProfile = SlotLayout.DRAFT; chips?.removeAllViews(); showText(msg.first, msg.second); draftFixRow() } }
            }
        }
    }

    /** Возвращает текст панели и число нераспознанных слотов. Вызывать в фоновом потоке. */
    private fun buildAdvice(bmp: Bitmap, slots: List<Slot>): Pair<String, Int> {
        val m = matcher ?: HeroMatcher(this).also { matcher = it }
        val snap = Recognition.analyze(bmp, slots, m)
        if (snap.allies.isNotEmpty() || snap.enemies.isNotEmpty())
            DraftMemory.saveDraft(this, snap.allies, snap.enemies, snap.bans)
        val meta = MetaRepository.load(this)
            ?: return "Нет данных о контрпиках.\nУкажите ссылку на meta.json в приложении и нажмите «Обновить данные»." to snap.unknown
        val sb = StringBuilder()
        if (snap.unknown > 0) sb.append("❓ Не распознано слотов: ${snap.unknown} — нажмите «Обучить»\n\n")
        sb.append(DraftAdvisor.text(meta, snap.allies, snap.enemies, snap.bans))
        return sb.toString() to snap.unknown
    }

    private fun startCalibration() {
        openScreen(CalibrationScreen(themed(), SlotLayout.DRAFT) { closeScreen() }.view, focusable = false, full = true)
    }

    private fun openTeach() {
        val profile = teachProfile
        openScreen(TeachScreen(themed(), profile) { changed ->
            closeScreen()
            if (changed) recomputeFromLast(profile) else panel?.visibility = View.VISIBLE
        }.view, focusable = true, full = false)
    }

    // ---------- Окна поверх игры (калибровка, обучение, ручной выбор) ----------

    private var screen: View? = null

    private fun themed() = android.view.ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)

    private fun openScreen(v: View, focusable: Boolean, full: Boolean) {
        closeScreen()
        panel?.visibility = View.GONE
        bubble?.visibility = View.GONE
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (full) flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        else flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        val sw = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        val sh = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        val lp = WindowManager.LayoutParams(
            if (full) WindowManager.LayoutParams.MATCH_PARENT else (sw * 0.72f).toInt(),
            if (full) WindowManager.LayoutParams.MATCH_PARENT else (sh * 0.92f).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (full) Gravity.TOP or Gravity.START else Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(v, lp)
        screen = v
    }

    private fun closeScreen() {
        screen?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        screen = null
        bubble?.visibility = View.VISIBLE
    }

    // ---------- Служебное ----------

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Помощник драфта", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("MLBB Draft Helper работает")
            .setContentText("Нажмите 🎯: драфт, предметы, калибровка слотов.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Стоп", stop
            ).build())
            .build()
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        screen?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null; panel = null; screen = null
        capturer?.release(); capturer = null
        worker.shutdown()
        super.onDestroy()
    }
}
