package com.example.extractor

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.BaseAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.extractor.engine.ArchiveProbe
import java.io.File

/**
 * 内置路径浏览：不经过系统文件管理器（SAF）。
 *
 * 存在的理由：安卓 11 起，系统「选择文件夹」不允许选 Download 根目录与存储根目录，
 * 部分定制的文件管理器里点击文件夹也不会进入，用户根本选不到自己的压缩包。
 * 这里用「所有文件访问」权限直接列目录，能选到任意层级，也支持选单个压缩包。
 *
 * 只读遍历，不修改、不移动任何用户文件；选中结果以绝对路径回传。
 */
class PathPickerActivity : AppCompatActivity() {

    private lateinit var tvPath: TextView
    private lateinit var tvHint: TextView
    private lateinit var btnPick: Button
    private lateinit var list: ListView

    private var mode = "dir"                     // dir = 选文件夹，file = 选单个压缩包
    private var cur: File = Environment.getExternalStorageDirectory()
    private var selected: File? = null

    /** 列表项：目录可进入，文件不可进入 */
    private data class Item(val file: File, val isDir: Boolean, val label: String)

    private var items: List<Item> = emptyList()
    private lateinit var adapter: BaseAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra("mode") ?: "dir"

        val rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnUp = Button(this).apply {
            text = getString(R.string.picker_up)
            setOnClickListener { goUp() }
        }
        val btnRoot = Button(this).apply {
            text = getString(R.string.picker_root)
            setOnClickListener { open(Environment.getExternalStorageDirectory()) }
        }
        titleRow.addView(btnUp, LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT))
        titleRow.addView(btnRoot, LinearLayout.LayoutParams(dp(94), ViewGroup.LayoutParams.WRAP_CONTENT))
        rootView.addView(titleRow)

        tvPath = TextView(this).apply {
            textSize = 12.5f
            setPadding(0, dp(8), 0, dp(6))
            setTextIsSelectable(true)
        }
        rootView.addView(tvPath)

        tvHint = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF7A7A7A.toInt())
            setPadding(0, 0, 0, dp(6))
        }
        rootView.addView(tvHint)

        list = ListView(this)
        rootView.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        btnPick = Button(this).apply {
            text = if (mode == "dir") getString(R.string.picker_pick_dir) else getString(R.string.picker_pick_file)
            setOnClickListener { confirm() }
        }
        rootView.addView(btnPick)

        adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val tv = (convertView as? TextView) ?: TextView(this@PathPickerActivity).apply {
                    textSize = 15f
                    setPadding(dp(10), dp(12), dp(10), dp(12))
                }
                tv.text = items[position].label
                return tv
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val it = items[position]
            if (it.isDir) open(it.file) else select(it.file)
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val it = items[position]
            if (it.isDir) { select(it.file); true } else false
        }

        setContentView(rootView)
        open(Environment.getExternalStorageDirectory())
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun hasAllFiles(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** 列目录：文件夹在前，压缩包在后，其余文件按扩展名过滤 */
    private fun open(dir: File) {
        cur = dir
        selected = null
        tvPath.text = dir.absolutePath
        if (!hasAllFiles()) {
            tvHint.text = getString(R.string.picker_no_perm)
            tvHint.visibility = View.VISIBLE
            tvHint.setOnClickListener {
                val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:$packageName"))
                try { startActivity(i) } catch (e: Exception) {
                    try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {}
                }
            }
        } else {
            tvHint.visibility = View.GONE
            tvHint.setOnClickListener(null)
        }

        val dirs = mutableListOf<Item>()
        val archives = mutableListOf<Item>()
        val others = mutableListOf<Item>()
        val kids = try { cur.listFiles() } catch (e: Exception) { null } ?: emptyArray()
        for (f in kids) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) {
                dirs.add(Item(f, true, "📁  ${f.name}"))
            } else {
                val fmt = try { ArchiveProbe.headerOf(f) } catch (e: Exception) { null }
                if (fmt != null) {
                    archives.add(Item(f, false, "📦  ${f.name}    （$fmt）"))
                } else if (mode == "file") {
                    others.add(Item(f, false, "·  ${f.name}"))
                }
            }
        }
        fun byName(a: Item, b: Item) = a.file.name.compareTo(b.file.name, ignoreCase = true)
        dirs.sortWith(Comparator { a, b -> byName(a, b) })
        archives.sortWith(Comparator { a, b -> byName(a, b) })
        others.sortWith(Comparator { a, b -> byName(a, b) })
        items = dirs + archives + others
        adapter.notifyDataSetChanged()
        list.setSelection(0)

        if (items.isEmpty()) {
            tvHint.visibility = View.VISIBLE
            tvHint.text = getString(R.string.picker_empty)
        }
        btnPick.isEnabled = mode == "dir" || selected != null
    }

    private fun goUp() {
        val p = cur.parentFile
        if (p != null && p.canRead()) open(p) else open(Environment.getExternalStorageDirectory())
    }

    private fun select(f: File) {
        selected = f
        val fmt = try { ArchiveProbe.headerOf(f) } catch (e: Exception) { null }
        tvHint.visibility = View.VISIBLE
        tvHint.text = if (fmt != null)
            getString(R.string.picker_selected_archive, f.name, fmt)
        else
            getString(R.string.picker_selected_other, f.name)
        btnPick.isEnabled = true
    }

    private fun confirm() {
        val target = if (mode == "dir") cur else selected
        if (target == null) {
            Toast.makeText(this, getString(R.string.picker_need_pick), Toast.LENGTH_SHORT).show()
            return
        }
        setResult(RESULT_OK, Intent().putExtra("path", target.absolutePath))
        finish()
    }
}
