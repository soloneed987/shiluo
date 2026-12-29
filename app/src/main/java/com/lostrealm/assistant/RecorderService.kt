package com.lostrealm.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.*
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.hardware.display.DisplayManager
import android.os.*
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

class RecorderService : AccessibilityService() {
    companion object { var instance: RecorderService? = null; var nextName = "" }

    private val h = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private var panel: LinearLayout? = null
    private var layer: View? = null
    private lateinit var status: TextView
    private var dir: File? = null
    private var actions = JSONArray()
    private var run = 0          // 急停后旧回调全部作废
    private var lastShot = 0L
    private var lastEnd = 0L

    // 安卓 7~9：用录屏授权截图
    var projection: MediaProjection? = null
    private val capH = Handler(Looper.getMainLooper())   // 急停不清除它
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    private var frame: Image? = null

    private fun closeCapture() { frame?.close(); frame = null; vd?.release(); vd = null; reader?.close(); reader = null }

    private fun grab(id: Int, done: (Bitmap) -> Unit, tries: Int) {
        if (id != run) return
        val mp = projection ?: return fail("请先在助手里授权截图")
        val s = size()
        if (reader?.width != s.x || reader?.height != s.y) {
            closeCapture()
            val rd = ImageReader.newInstance(s.x, s.y, PixelFormat.RGBA_8888, 3)
            rd.setOnImageAvailableListener({ x -> x.acquireLatestImage()?.let { frame?.close(); frame = it } }, capH)
            reader = rd
            vd = mp.createVirtualDisplay("cap", s.x, s.y, resources.displayMetrics.densityDpi,
                android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rd.surface, null, null)
        }
        val img = frame
        if (img == null) {
            if (tries > 20) fail("截图超时，请重新授权") else h.postDelayed({ grab(id, done, tries + 1) }, 100)
            return
        }
        val p = img.planes[0]
        val full = Bitmap.createBitmap(p.rowStride / p.pixelStride, img.height, Bitmap.Config.ARGB_8888)
        p.buffer.rewind(); full.copyPixelsFromBuffer(p.buffer)
        done(Bitmap.createBitmap(full, 0, 0, img.width, img.height))
    }

    override fun onServiceConnected() { instance = this; installPresets(); showPanel() }

    /** 把内置流程复制到录制目录；时间设为 0，自己重录的同名流程优先 */
    private fun installPresets() {
        assets.list("tasks")?.forEach { name ->
            val d = File(getExternalFilesDir(null), "rec/${name}_0")
            d.mkdirs()
            assets.list("tasks/$name")?.forEach { f ->
                assets.open("tasks/$name/$f").use { i -> File(d, f).outputStream().use { i.copyTo(it) } }
            }
            d.setLastModified(0)
        }
    }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val pkg = e?.packageName?.toString() ?: return
        if (pkg == packageName || pkg == "com.android.systemui") return
        if (pkg == home) {
            if (layer != null) { removeLayer(); status.text = "已暂停" }
            panel?.visibility = View.GONE
        } else panel?.visibility = View.VISIBLE
    }
    override fun onInterrupt() {}
    override fun onDestroy() { stopAll(); closeCapture(); projection?.stop(); closePanel(); instance = null; super.onDestroy() }

    private fun size() = Point().also {
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it)
    }

    private fun params(w: Int, ht: Int) = WindowManager.LayoutParams(
        w, ht, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 30)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private var px = 0
    private var py = 40
    private var expanded = true
    private var menu: LinearLayout? = null
    private val home by lazy {
        val i = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
        packageManager.resolveActivity(i, 0)?.activityInfo?.packageName
    }

    fun showPanel() {
        closePanel()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val tasks = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val p = params(-2, -2).apply { x = px; y = py }
        status = TextView(this).apply { text = "助手"; setTextColor(Color.WHITE); setBackgroundColor(0xAA000000.toInt()); setPadding(20, 20, 20, 20) }
        var dx = 0f; var dy = 0f; var moved = false
        status.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX - px; dy = e.rawY - py; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val nx = (e.rawX - dx).toInt(); val ny = (e.rawY - dy).toInt()
                    if (moved || hypot((nx - px).toFloat(), (ny - py).toFloat()) > 20) {
                        moved = true; px = nx; py = ny; p.x = nx; p.y = ny; wm.updateViewLayout(box, p)
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) {
                    if (e.eventTime - e.downTime > 600) stopAll()   // 长按标签 = 急停
                    else { expanded = !expanded; menu?.visibility = if (expanded) View.VISIBLE else View.GONE }
                }
            }
            true
        }
        box.addView(status)
        val m = LinearLayout(this).apply { visibility = if (expanded) View.VISIBLE else View.GONE }
        fun btn(t: String, f: () -> Unit) { m.addView(Button(this).apply { text = t; setOnClickListener { f() } }) }
        btn("执行") { if (tasks.childCount > 0) tasks.removeAllViews() else listTasks(tasks) }
        btn("录制") { tasks.removeAllViews(); expanded = false; m.visibility = View.GONE; startRecord() }
        btn("暂停/继续") { togglePause() }
        btn("停止") { stopAll() }
        btn("关闭") { stopAll(); closePanel() }
        box.addView(m); box.addView(tasks); menu = m
        wm.addView(box, p); panel = box
    }

    /** 同名录制只显示最新一条；花钱或消耗物品的要点两次 */
    private fun listTasks(box: LinearLayout) {
        if (dir != null) { status.text = "请先停止录制"; return }
        File(getExternalFilesDir(null), "rec").listFiles()?.filter { File(it, "actions.json").exists() }
            ?.sortedByDescending { it.lastModified() }?.distinctBy { it.name.substringBeforeLast('_') }?.take(10)?.forEach { d ->
                val name = d.name.substringBeforeLast('_')
                var armed = !Regex("回收|买|卖|出售|使用|存|取").containsMatchIn(name)
                box.addView(Button(this).apply {
                    text = name
                    setOnClickListener {
                        if (!armed) { armed = true; text = "再点一次确认：$name" }
                        else { box.removeAllViews(); expanded = false; menu?.visibility = View.GONE; replay(d, 1000) }
                    }
                })
            }
    }

    private fun closePanel() { panel?.let { wm.removeView(it) }; panel = null }

    private fun startRecord() {
        if (dir != null) return
        val name = nextName.ifBlank { "录制" }.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        dir = File(getExternalFilesDir(null), "rec/${name}_${System.currentTimeMillis()}").apply { mkdirs() }
        actions = JSONArray(); lastEnd = SystemClock.uptimeMillis()
        addLayer(); status.text = "● 请操作"
    }


    private fun togglePause() {
        if (dir == null) return
        if (layer != null) { removeLayer(); status.text = "已暂停" }
        else { lastEnd = SystemClock.uptimeMillis(); addLayer(); status.text = "● 请操作" }
    }

    fun stopAll() {
        run++; h.removeCallbacksAndMessages(null); removeLayer(); dir = null
        if (panel != null) status.text = "已停止"
    }

    private fun removeLayer() { layer?.let { wm.removeView(it) }; layer = null }

    private fun touchable(on: Boolean) {
        val v = layer ?: return
        val p = v.layoutParams as WindowManager.LayoutParams
        val off = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        p.flags = if (on) p.flags and off.inv() else p.flags or off
        wm.updateViewLayout(v, p)
    }

    private fun addLayer() {
        var x0 = 0f; var y0 = 0f; var t0 = 0L
        val v = View(this)
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; t0 = e.eventTime }
                MotionEvent.ACTION_UP -> relay(x0, y0, e.rawX, e.rawY, (e.eventTime - t0).coerceIn(30, 59000), t0)
            }
            true
        }
        wm.addView(v, params(-1, -1)); layer = v
        val keep = status.text
        showPanel(); status.text = keep   // 标签保持在捕获层之上
    }

    private fun relay(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, down: Long) {
        val d = dir ?: return
        val s = size(); val id = run; val i = actions.length()
        touchable(false); status.text = "执行中…"
        val type = if (hypot(x1 - x0, y1 - y0) > 30) "滑动" else if (ms >= 500) "长按" else "点击"
        val a = JSONObject().put("time", System.currentTimeMillis()).put("type", type)
            .put("x0", (x0 / s.x).toDouble()).put("y0", (y0 / s.y).toDouble())
            .put("x1", (x1 / s.x).toDouble()).put("y1", (y1 / s.y).toDouble())
            .put("durationMs", ms).put("waitMs", (down - lastEnd).coerceAtLeast(0))
            .put("width", s.x).put("height", s.y)
        shot(id) { before ->
            save(before, File(d, "${i}_before.jpg"))
            gesture(x0, y0, x1, y1, ms) { ok ->
                if (id != run) return@gesture
                h.postDelayed({
                    shot(id) { after ->
                        save(after, File(d, "${i}_after.jpg"))
                        ocr(id, before) { lines ->
                            if (type != "滑动") lines.firstOrNull { it.boundingBox?.contains(x0.toInt(), y0.toInt()) == true }
                                ?.let { a.put("text", it.text.replace(" ", "")) }
                            actions.put(a.put("sent", ok))
                            File(d, "actions.json").writeText(actions.toString(2))
                            lastEnd = SystemClock.uptimeMillis()
                            touchable(true); status.text = if (layer == null) "已暂停" else "● 请操作 (${actions.length()})"
                        }
                    }
                }, 800)
            }
        }
    }

    private fun gesture(x0: Float, y0: Float, x1: Float, y1: Float, ms: Long, done: (Boolean) -> Unit) {
        val path = Path().apply { moveTo(x0.coerceAtLeast(0f), y0.coerceAtLeast(0f)); lineTo(x1.coerceAtLeast(0f), y1.coerceAtLeast(0f)) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        h.postDelayed({
            val accepted = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) = done(true)
                override fun onCancelled(d: GestureDescription?) = done(false)
            }, h)
            if (!accepted) done(false)
        }, 100)
    }

    private fun shot(id: Int, done: (Bitmap) -> Unit) {
        h.postDelayed({
            if (id != run) return@postDelayed
            lastShot = SystemClock.uptimeMillis()
            if (Build.VERSION.SDK_INT < 30) grab(id, done, 0)
            else takeScreenshot(Display.DEFAULT_DISPLAY, io, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val b = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    r.hardwareBuffer.close()
                    h.post { if (id == run) { if (b != null) done(b) else fail("截图为空") } }
                }
                override fun onFailure(code: Int) { h.post { if (id == run) fail("截图失败 $code") } }
            })
        }, (lastShot + 500 - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    private fun fail(msg: String) { stopAll(); status.text = msg; Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

    private fun save(b: Bitmap, f: File) { io.execute { f.outputStream().use { writeJpg(b, it) } } }

    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    private fun ocr(id: Int, b: Bitmap, done: (List<Text.Line>) -> Unit) {
        recognizer.process(InputImage.fromBitmap(b, 0))
            .addOnSuccessListener { t -> if (id == run) done(t.textBlocks.flatMap { it.lines }) }
            .addOnFailureListener { if (id == run) fail("文字识别失败") }
    }

    /** 完全相同的优先，其次取包含该字的最短一行 */
    private fun find(lines: List<Text.Line>, key: String, minX: Float): Rect? =
        lines.map { it.text.replace(" ", "") to it.boundingBox }
            .filter { (t, b) -> b != null && b.centerX() >= minX && t.contains(key) }
            .minByOrNull { it.first.length }?.second

    /** 没有文字的图标：按屏幕左 / 中 / 右对齐换算横坐标 */
    private fun mapX(a: JSONObject, key: String, s: Point): Float {
        val w = a.getDouble("width"); val x = a.getDouble(key) * w; val k = s.y / a.getDouble("height")
        return (if (x > w * 0.66) s.x - (w - x) * k else if (x < w * 0.33) x * k else s.x / 2 + (x - w / 2) * k).toFloat()
    }

    /** 延时后回放；每步核对点击处的画面，不匹配就停 */
    fun replay(d: File, delay: Long = 5000) {
        stopAll(); if (panel == null) showPanel()
        expanded = false; menu?.visibility = View.GONE   // 避免识别到自己的“关闭”按钮
        val f = File(d, "actions.json"); if (!f.exists()) return
        val list = JSONArray(f.readText()); val id = run
        fun step(i: Int, tries: Int = 0) {
            if (id != run) return
            if (i >= list.length()) { status.text = "回放完成"; return }
            val a = list.getJSONObject(i); status.text = "回放 ${i + 1}/${list.length()}"
            h.postDelayed({
                shot(id) { now ->
                    ocr(id, now) { lines ->
                        val sc = size(); val minX = (a.optDouble("minX", 0.0) * sc.x).toFloat()
                        val key = a.optString("text"); val skip = a.optString("skipIf")
                        val box = if (key.isEmpty()) null else find(lines, key, minX)
                        fun next(ok: Boolean) { if (!ok) fail("手势被取消") else h.postDelayed({ step(i + 1) }, 800) }
                        if (sc.x < sc.y) fail("请先进入横屏游戏界面")
                        else if (skip.isNotEmpty() && find(lines, skip, minX) != null) step(i + 1)
                        else if (key.isNotEmpty() && box == null) {
                            if (tries < 6) step(i, tries + 1) else fail("屏幕上没找到「$key」，已停止")
                        } else if (box != null) {
                            val x = box.exactCenterX(); val y = box.exactCenterY() + (a.optDouble("dy", 0.0) * sc.y).toFloat()
                            gesture(x, y, x, y, 120) { next(it) }
                        } else gesture(
                            mapX(a, "x0", sc), (a.getDouble("y0") * sc.y).toFloat(),
                            mapX(a, "x1", sc), (a.getDouble("y1") * sc.y).toFloat(), a.getLong("durationMs")
                        ) { next(it) }
                    }
                }
            }, if (tries > 0) 700L else a.getLong("waitMs").coerceIn(500, 15000))
        }
        status.text = "准备执行"
        h.postDelayed({ step(0) }, delay)
    }
}

/** 长边缩到 1280，JPG 质量 70 */
fun writeJpg(b: Bitmap, out: java.io.OutputStream) {
    val k = minOf(1f, 1280f / maxOf(b.width, b.height))
    val small = Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true)
    small.compress(Bitmap.CompressFormat.JPEG, 70, out)
}
