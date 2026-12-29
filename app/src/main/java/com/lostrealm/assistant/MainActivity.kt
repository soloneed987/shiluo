package com.lostrealm.assistant

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {
    private lateinit var list: LinearLayout
    private var exporting: File? = null

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        exporting = s?.getString("exporting")?.let { File(it) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 80, 32, 32) }
        root.addView(TextView(this).apply { text = "v0.8 验证版。请勿录制登录、密码、验证码页面。" })
        root.addView(button("开启无障碍服务") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        if (android.os.Build.VERSION.SDK_INT < 30) root.addView(button("授权截图（安卓7~10）") {
            if (RecorderService.instance == null) toast("请先开启无障碍服务")
            else startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 2)
        })
        root.addView(button("显示悬浮窗") { RecorderService.instance?.showPanel() ?: toast("请先开启无障碍服务") })
        root.addView(button("关闭无障碍服务") { RecorderService.instance?.disableSelf() ?: toast("服务未开启") })
        root.addView(button("检测 Root") { checkRoot() })
        root.addView(EditText(this).apply {
            hint = "下一段录制的名称"
            setOnFocusChangeListener { _, _ -> RecorderService.nextName = text.toString() }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) { RecorderService.nextName = c.toString() }
                override fun afterTextChanged(e: android.text.Editable?) {}
            })
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("exporting", exporting?.path) }
    override fun onResume() { super.onResume(); refresh() }

    private fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun refresh() {
        list.removeAllViews()
        File(getExternalFilesDir(null), "rec").listFiles()?.sortedByDescending { it.lastModified() }?.forEach { d ->
            list.addView(button(d.name) {
                AlertDialog.Builder(this).setTitle(d.name)
                    .setItems(arrayOf("复制文字报告", "导出 ZIP", "回放", "删除")) { _, i ->
                        when (i) {
                            0 -> copy(d)
                            1 -> export(d)
                            2 -> RecorderService.instance?.replay(d) ?: toast("请先开启无障碍服务")
                            3 -> AlertDialog.Builder(this).setMessage("确认删除？")
                                .setPositiveButton("删除") { _, _ -> d.deleteRecursively(); refresh() }
                                .setNegativeButton("取消", null).show()
                        }
                    }.show()
            })
        }
    }

    private fun report(d: File): String {
        val f = File(d, "actions.json"); if (!f.exists()) return "${d.name}：没有动作"
        val a = JSONArray(f.readText())
        fun pct(v: Double) = String.format(Locale.US, "%.1f%%", v * 100)
        return "录制：${d.name}\n" + (0 until a.length()).joinToString("\n") { i ->
            val o = a.getJSONObject(i)
            val word = o.optString("text").let { if (it.isEmpty()) "" else "「$it」" }
            val end = if (o.getString("type") == "滑动") " → (${pct(o.getDouble("x1"))}, ${pct(o.getDouble("y1"))})" else ""
            "${i + 1}. 等待${o.getLong("waitMs")}ms，${o.getString("type")}$word (${pct(o.getDouble("x0"))}, ${pct(o.getDouble("y0"))})$end，" +
                "持续${o.getLong("durationMs")}ms，屏幕${o.getInt("width")}x${o.getInt("height")}，手势${if (o.getBoolean("sent")) "已发送" else "失败"}"
        }
    }

    private fun copy(d: File) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("report", report(d)))
        toast("已复制")
    }

    private fun export(d: File) {
        exporting = d
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "${d.name}.zip"), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 2) {
            if (res == RESULT_OK && data != null && android.os.Build.VERSION.SDK_INT == 29) {
                startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data))
            } else if (res == RESULT_OK && data != null) {
                RecorderService.instance?.projection =
                    getSystemService(MediaProjectionManager::class.java).getMediaProjection(res, data)
                toast("截图已授权")
            }
            return
        }
        val uri = data?.data ?: return
        val d = exporting ?: return
        if (req != 1 || res != RESULT_OK) return
        val out = contentResolver.openOutputStream(uri) ?: return
        toast("正在压缩导出，请稍等")
        Thread {
        ZipOutputStream(out).use { z ->
            d.listFiles()?.forEach { f ->
                val png = if (f.extension == "png") android.graphics.BitmapFactory.decodeFile(f.path) else null
                z.putNextEntry(ZipEntry(if (png != null) f.nameWithoutExtension + ".jpg" else f.name))
                if (png != null) writeJpg(png, z) else f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry("report.txt")); z.write(report(d).toByteArray()); z.closeEntry()
        }
        runOnUiThread { toast("导出完成") }
        }.start()
    }

    private fun checkRoot() {
        Thread {
            val r = try {
                val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
                if (p.inputStream.bufferedReader().readText().contains("uid=0")) "Root 可用" else "Root 未授权"
            } catch (e: Exception) { "未检测到 Root" }
            runOnUiThread { toast(r) }
        }.start()
    }
}
