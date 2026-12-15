package com.example.extractor

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.extractor.data.PasswordDatabase
import com.example.extractor.engine.CompressEngine
import com.example.extractor.service.ExtractService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

class MainActivity : AppCompatActivity() {

    private lateinit var tvPath: TextView
    private lateinit var tvProgress: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var svLog: ScrollView
    private lateinit var progressBar: ProgressBar
    private lateinit var cbDelSource: CheckBox
    private lateinit var prefs: android.content.SharedPreferences
    private var testDelOverride: Boolean? = null
    private val tierButtons = mutableMapOf<String, Button>()
    private var rootPath: String? = null
    /** 选中的 SAF URI：包检测 / 去密码走 SAF 流读写，不依赖“所有文件访问”权限 */
    private var rootUri: android.net.Uri? = null
    /** 内置浏览选中的真实路径：非空时直接按 File 读写，不再经过 SAF 复制与回写 */
    private var rootFile: java.io.File? = null
    private val logBuffer = mutableListOf<String>()
    private val maxLogLines = 500

    private val pickDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            rootPath = uriToPath(uri)
            rootUri = uri
            rootFile = rootPath?.let { java.io.File(it) }
            tvPath.text = rootPath ?: "⚠ 定位不到真实路径：请切到「文件」页，进入 Download 或具体文件夹后再选"
        }
    }

    /** 内置浏览回传的绝对路径：直接用 File 读写，不受系统文件管理器的目录限制 */
    private val pickPath = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            val p = res.data?.getStringExtra("path")
            if (!p.isNullOrEmpty()) {
                rootPath = p
                rootFile = java.io.File(p)
                rootUri = null
                tvPath.text = p
            }
        }
    }

    /** 选择单个压缩包文件（解压目标） */
    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            rootPath = uriToPathFile(uri)
            rootUri = uri
            rootFile = rootPath?.let { java.io.File(it) }
            tvPath.text = rootPath ?: "⚠ 定位不到真实路径：请切到「文件」页，进入 Download 或具体文件夹后再选"
        }
    }

    // ---- 压缩视图 ----
    private lateinit var extractPanel: android.widget.LinearLayout
    private lateinit var compressPanel: android.widget.LinearLayout
    private lateinit var btnToggle: Button
    private lateinit var cTvSource: TextView
    private lateinit var cEtLayers: android.widget.EditText
    private lateinit var cSpFormat: Spinner
    private lateinit var cTvPwdCount: TextView
    private lateinit var cEtPwd: android.widget.EditText
    private lateinit var cCbDeleteSrc: CheckBox
    private lateinit var cProgressBar: ProgressBar
    private lateinit var cTvCProgress: TextView
    private lateinit var cTvCLog: TextView
    private lateinit var cSvCLog: ScrollView
    private var cSourcePath: String? = null
    private var compressing = false
    private var showingCompress = false

    private val pickDirC = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            cSourcePath = uriToPath(uri)
            cTvSource.text = cSourcePath ?: "⚠ 定位不到真实路径：请切到「文件」页，进入 Download 或具体文件夹后再选"
        }
    }

    /** 选择单个文件（压缩源） */
    private val pickFileC = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            cSourcePath = uriToPathFile(uri)
            cTvSource.text = cSourcePath ?: "⚠ 定位不到真实路径：请切到「文件」页，进入 Download 或具体文件夹后再选"
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    // 定时轮询服务共享进度，展示总进度% + 当前 m/n + 包内%（500ms）
    private val progressTick = object : Runnable {
        override fun run() {
            val total = ExtractService.shareTotal
            val done = ExtractService.shareDone
            val inner = ExtractService.shareInner
            val ok = ExtractService.shareOk
            val fail = ExtractService.shareFail
            val cur = ExtractService.shareCur
            val finished = ExtractService.shareFinished
            if (total > 0) {
                val totalPct = (done * 100 / total).coerceIn(0, 100)
                progressBar.max = 100
                progressBar.progress = totalPct
                tvProgress.text = if (finished) {
                    "完成：成功 $ok / 失败 $fail（总进度 100%）"
                } else {
                    "总进度 $totalPct% · 第 ${done + 1}/$total 个 · 包内 $inner% · 成功 $ok · 失败 $fail · 正在: $cur"
                }
            } else {
                tvProgress.text = getString(R.string.tv_pending)
            }
            handler.postDelayed(this, 500)
        }
    }

    private val progressReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || intent.action != ExtractService.BROADCAST_PROGRESS) return
            val line = intent.getStringExtra(ExtractService.EXTRA_LOG_LINE) ?: ""
            val finished = intent.getBooleanExtra(ExtractService.EXTRA_FINISHED, false)
            val logPath = intent.getStringExtra(ExtractService.EXTRA_LOG_PATH) ?: ""
            if (line.isNotEmpty()) {
                logBuffer.add(line)
                while (logBuffer.size > maxLogLines) logBuffer.removeAt(0)
                tvLog.text = logBuffer.joinToString("\n")
                svLog.post { svLog.fullScroll(View.FOCUS_DOWN) }
            }
            if (finished && logPath.isNotEmpty()) {
                logBuffer.add("📄 日志已导出：$logPath")
                while (logBuffer.size > maxLogLines) logBuffer.removeAt(0)
                tvLog.text = logBuffer.joinToString("\n")
            }
        }
    }

    private var langAtCreate = "zh"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        langAtCreate = getSharedPreferences("settings", 0).getString("lang", "zh") ?: "zh"
        applyAppLocale(this)
        setContentView(R.layout.activity_main)
        // 应用用户选择的主题（背景/字体色）；作用于页面根，避免被根布局写死的白背景覆盖
        applyTheme(this, findViewById<View>(R.id.mainRoot))
        // 标题栏显示真实版本（读取包内 versionName）
        var vn = ""
        try { vn = packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) {}
        setTitle(getString(R.string.app_name) + " v$vn")

        tvPath = findViewById(R.id.tvPath)
        tvProgress = findViewById(R.id.tvProgress)
        tvLog = findViewById(R.id.tvLog)
        tvTitle = findViewById(R.id.tvTitle)
        tvStatus = findViewById(R.id.tvStatus)
        svLog = findViewById(R.id.svLog)
        progressBar = findViewById(R.id.progressBar)
        tvTitle.text = getString(R.string.app_name)

        // ---- 压缩视图控件绑定 + 主界面右上角切换 ----
        extractPanel = findViewById(R.id.extractPanel)
        compressPanel = findViewById(R.id.compressPanel)
        btnToggle = findViewById(R.id.btnToggle)
        btnToggle.setOnClickListener { togglePanel() }
        cTvSource = findViewById(R.id.c_tvSource)
        cEtLayers = findViewById(R.id.c_etLayers)
        cSpFormat = findViewById(R.id.c_spFormat)
        cTvPwdCount = findViewById(R.id.c_tvPwdCount)
        cEtPwd = findViewById(R.id.c_etPwd)
        cCbDeleteSrc = findViewById(R.id.c_cbDeleteSrc)
        cProgressBar = findViewById(R.id.c_progressBar)
        cTvCProgress = findViewById(R.id.c_tvCProgress)
        cTvCLog = findViewById(R.id.c_tvCLog)
        cSvCLog = findViewById(R.id.c_svCLog)
        cSpFormat.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_item,
            arrayOf("zip", "7z", "tar", "gz", "lz4", "bz2")
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        findViewById<Button>(R.id.c_btnPickSource).setOnClickListener { showPickSourceDialog() }
        findViewById<Button>(R.id.c_btnManagePwd).setOnClickListener {
            startActivity(Intent(this, PasswordActivity::class.java))
        }
        findViewById<Button>(R.id.c_btnCompress).setOnClickListener { startCompressC() }
        refreshPwdCountC()

        // 支持 intent extras 自动化测试（压缩）：--es croot <源> --ei layers N --ei encrypt 0/1/2 --ez random --es pwd --ez del
        val cRoot = intent.getStringExtra("croot")
        if (!cRoot.isNullOrEmpty()) {
            if (!showingCompress) togglePanel()
            cSourcePath = cRoot
            cTvSource.text = cRoot
            cEtLayers.setText(intent.getIntExtra("layers", 3).toString())
            when (intent.getIntExtra("encrypt", 1)) {
                0 -> findViewById<android.widget.RadioButton>(R.id.c_rbNoEnc).isChecked = true
                2 -> findViewById<android.widget.RadioButton>(R.id.c_rbAll).isChecked = true
                else -> findViewById<android.widget.RadioButton>(R.id.c_rbPartial).isChecked = true
            }
            val rnd = intent.getBooleanExtra("random", true)
            findViewById<android.widget.RadioButton>(if (rnd) R.id.c_rbRandom else R.id.c_rbManual).isChecked = true
            val tp = intent.getStringExtra("pwd")
            if (!tp.isNullOrBlank()) cEtPwd.setText(tp)
            cCbDeleteSrc.isChecked = intent.getBooleanExtra("del", false)
            startCompressC()
        }

        // 工作调度：档位 + 成功即删原包（持久化）
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        cbDelSource = findViewById(R.id.cbDelSource)
        cbDelSource.isChecked = prefs.getBoolean("del_source", false)
        cbDelSource.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("del_source", checked).apply()
            refreshStatus()
        }
        tierButtons["low"] = findViewById(R.id.btnTierLow)
        tierButtons["medium"] = findViewById(R.id.btnTierMed)
        tierButtons["high"] = findViewById(R.id.btnTierHigh)
        tierButtons["auto"] = findViewById(R.id.btnTierAuto)
        tierButtons.forEach { (k, v) ->
            v.setOnClickListener {
                prefs.edit().putString("tier", k).apply()
                highlightTier(k)
                refreshStatus()
            }
        }
        highlightTier(prefs.getString("tier", "auto") ?: "auto")
        refreshStatus()

        findViewById<Button>(R.id.btnPickDir).setOnClickListener { showPickTargetDialog() }
        findViewById<Button>(R.id.btnStart).setOnClickListener { startExtract() }
        findViewById<Button>(R.id.btnInspect).setOnClickListener { inspectTarget() }
        findViewById<Button>(R.id.btnUnlock).setOnClickListener { unlockTarget() }
        findViewById<Button>(R.id.btnPassword).setOnClickListener {
            startActivity(Intent(this, PasswordActivity::class.java))
        }
        findViewById<Button>(R.id.btnCompressGo).setOnClickListener {
            if (!showingCompress) togglePanel()
        }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // 日志手动导出 / 删除（4 个按钮）
        findViewById<Button>(R.id.btnExportDetail).setOnClickListener { exportLog("last_log_detail.txt", "解压日志_详细") }
        findViewById<Button>(R.id.btnExportSimple).setOnClickListener { exportLog("last_log_simple.txt", "解压日志_简略") }
        findViewById<Button>(R.id.btnDelDetail).setOnClickListener { deleteLogs("解压日志_详细") }
        findViewById<Button>(R.id.btnDelSimple).setOnClickListener { deleteLogs("解压日志_简略") }

        // 支持从 intent 携带 root/pwd 路径自动开始（测试/深链用；服务本身不导出，安全）
        // C4：只在"首次创建"时消费一次，并立刻清掉 extra —— 否则 Activity 重建/旋转/
        //      进程恢复会把同一批包再解一遍（uniqueDestDir 会分到 -1 目录，但仍是重复劳动）
        if (savedInstanceState == null) consumeDeepLink(intent)

        ensureNotificationPermission()
        if (Build.VERSION.SDK_INT >= 34) {
            registerReceiver(progressReceiver, IntentFilter(ExtractService.BROADCAST_PROGRESS), Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(progressReceiver, IntentFilter(ExtractService.BROADCAST_PROGRESS))
        }
        handler.postDelayed(progressTick, 500)
    }

    /**
     * 消费 root/pwd/del 深链参数：填充路径并启动一次解压，然后把 extra 清掉。
     * 清掉是关键 —— Activity 重建、进程恢复、再次 getIntent 都不会重复触发。
     */
    private fun consumeDeepLink(src: Intent?) {
        val testRoot = src?.getStringExtra("root")
        if (testRoot.isNullOrEmpty()) return
        val pwd = src.getStringExtra("pwd")
        testDelOverride = if (src.hasExtra("del")) src.getBooleanExtra("del", false) else null
        src.removeExtra("root")
        src.removeExtra("pwd")
        src.removeExtra("del")
        rootPath = testRoot
        tvPath.text = rootPath
        startExtract(pwd)
    }

    /** 已在前台时又收到深链（如 adb 再发一次）：同样消费一次，支持正常外部调用 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        // 语言在设置页切换后回到本页时若已变则重建，保证全局一致
        if ((getSharedPreferences("settings", 0).getString("lang", "zh") ?: "zh") != langAtCreate) recreate()
        // 每次回到主界面重刷主题（设置页切换主题后本页及时跟随），并刷新档位高亮
        applyTheme(this, findViewById<View>(R.id.mainRoot))
        highlightTier(prefs.getString("tier", "auto") ?: "auto")
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(progressTick)
        unregisterReceiver(progressReceiver)
    }

    private fun appendLog(msg: String) {
        logBuffer.add(msg)
        while (logBuffer.size > maxLogLines) logBuffer.removeAt(0)
        tvLog.text = logBuffer.joinToString("\n")
        svLog.post { svLog.fullScroll(View.FOCUS_DOWN) }
    }

    /**
     * 包检测 / 嵌套树（D1/D2）：
     * 选中的是文件 → 直接检测；是目录 → 先把目录扫一遍，列出"哪些是压缩包"，
     * 再逐个出详细报告。全过程只读，临时副本放 cacheDir，结束即清理。
     */
    private fun inspectTarget() {
        if (rootUri == null && rootFile == null) {
            appendLog("请先选择要检测的文件或文件夹（已为你打开选择框，选好后再点「包检测」）")
            showPickTargetDialog()
            return
        }
        val label = rootPath?.substringAfterLast('/') ?: "已选内容"
        val isDir = rootUri?.let { android.provider.DocumentsContract.isTreeUri(it) }
            ?: (rootFile?.isDirectory == true)
        appendLog(if (isDir) "🔍 正在扫描目录：$label …" else "🔍 正在检测：$label …")
        val stamp = System.currentTimeMillis()
        val stageDir = File(cacheDir, "probe_src_$stamp")
        val limit = if (isDir) 20 else 1
        Thread {
            val sb = StringBuilder()
            val staged = try {
                stageTarget(stageDir, true, limit)
            } catch (e: Exception) { emptyList<Staged>() }
            val scan = lastScan
            if (staged.isEmpty()) {
                stageDir.deleteRecursively()
                runOnUiThread {
                    appendLog(
                        if (isDir) "这个目录里没找到压缩包（已扫 ${scan.total} 个文件，按文件头和后缀都试过）"
                        else "这个文件不是压缩包，或者格式暂不支持"
                    )
                }
                return@Thread
            }
            // ① 先给清单：目录里哪些是压缩包
            if (isDir) {
                sb.appendLine("📂 $label")
                sb.appendLine("共扫描 ${scan.total} 个文件，其中 ${scan.archives} 个是压缩包" +
                    (if (scan.skipped > 0) "（只检测前 ${staged.size} 个，另有 ${scan.skipped} 个未处理）" else ""))
                staged.forEachIndexed { i, s ->
                    val line = try { com.example.extractor.engine.ArchiveProbe.oneLine(s.local) }
                               catch (e: Exception) { "读取失败：${e.message}" }
                    sb.appendLine("  ${i + 1}. ${s.name}  —  $line")
                }
                sb.appendLine()
                sb.appendLine("—— 以下逐个检测 ——")
                sb.appendLine()
            }
            // ② 再逐个出详细报告
            for ((i, s) in staged.withIndex()) {
                val temp = File(cacheDir, "probe_${stamp}_$i")
                try {
                    sb.append(com.example.extractor.engine.ArchiveProbe.report(s.local, temp))
                } catch (e: Exception) {
                    sb.appendLine("${s.name} 检测失败：${e.message}")
                }
                sb.appendLine()
                temp.deleteRecursively()
            }
            stageDir.deleteRecursively()
            runOnUiThread {
                logBuffer.clear()
                sb.lineSequence().filter { it.isNotBlank() }.forEach { logBuffer.add(it) }
                tvLog.text = logBuffer.joinToString("\n")
                svLog.post { svLog.fullScroll(View.FOCUS_DOWN) }
            }
        }.start()
    }

    /** 批量去密码入口：先问一次密码，再逐包逐层剥（逻辑与桌面端 unlock 一致） */
    private fun unlockTarget() {
        if (rootUri == null && rootFile == null) {
            appendLog("请先选择要去密码的压缩包或文件夹"); return
        }
        val input = EditText(this)
        input.hint = "输入密码（留空 = 只处理未加密/已知密码的包）"
        input.setSingleLine(true)
        // 密码框：password 类型可避免输入法自动首字母大写/联想，密码区分大小写时这点很关键
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD

        AlertDialog.Builder(this)
            .setTitle("🔓 批量去密码")
            .setMessage(
                "按【原格式 · 原层数 · 原文件名】逐层去掉密码，完成后覆盖原包。\n" +
                    "• 多层套娃会一层层剥开、再一层层套回去\n" +
                    "• 新包校验不过（打不开/少文件）会自动保留原包\n" +
                    "• 安卓端不能生成 rar，rar 包会原样保留"
            )
            .setView(input)
            .setPositiveButton("开始") { _, _ ->
                runUnlock(input.text.toString().trim())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ================= SAF 适配层 =================
    // 安卓 11+ 分区存储：没有“所有文件访问”权限时，SAF 给的 content:// 不能用 File 直接读。
    // 统一做法：先把选中的内容复制到 cache 作为工作副本，处理完再用输出流写回原 URI。

    private data class Staged(val name: String, val local: File, val uri: android.net.Uri?)
    /** 一次目录扫描的统计：总文件数 / 判定为压缩包的数 / 因上限被跳过的数 */
    private data class ScanStat(val total: Int = 0, val archives: Int = 0, val skipped: Int = 0)
    private var lastScan = ScanStat()
    private val archiveExts = listOf("zip", "7z", "tar", "gz", "tgz", "bz2", "tbz", "lz4", "rar", "xz")

    private fun isArchiveName(n: String): Boolean {
        val ln = n.lowercase()
        return archiveExts.any { ln.endsWith(".$it") }
    }

    /**
     * 只读前 300 字节嗅格式，用来抓"后缀不起眼、内容其实是压缩包"的文件。
     * 手机相册/QQ 接收目录里这种文件很常见（比如 xxx.jpg 其实是 zip）。
     */
    private fun sniffUrlish(uri: android.net.Uri): String? {
        return try {
            contentResolver.openInputStream(uri)?.use { ins ->
                val buf = ByteArray(300)
                var n = 0
                while (n < buf.size) {
                    val r = ins.read(buf, n, buf.size - n)
                    if (r <= 0) break
                    n += r
                }
                com.example.extractor.engine.ArchiveProbe.sniffHead(if (n == buf.size) buf else buf.copyOf(n))
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun queryDocName(uri: android.net.Uri): String? = try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (e: Exception) { null }

    /** 递归遍历 tree uri 下的所有文件文档 */
    private fun forEachDocInTree(dirUri: android.net.Uri, depth: Int, cb: (android.net.Uri, String) -> Unit) {
        if (depth > 6) return
        val proj = arrayOf(
            android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        contentResolver.query(dirUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val nm = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                    val sub = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, id)
                    forEachDocInTree(sub, depth + 1, cb)
                } else {
                    cb(android.provider.DocumentsContract.buildDocumentUriUsingTree(dirUri, id), nm)
                }
            }
        }
    }

    /**
     * 把选中内容复制到 dstDir。
     *
     * onlyArchives=true 时：
     *  - 后缀像压缩包的直接算候选；
     *  - 后缀不像的，读前 300 字节嗅一遍，命中也算候选（"jpg 其实是 zip"这类）；
     *  - 最多取 maxArchives 个，超出的只记数不复制，避免把整目录几十个 G 搬进 cache。
     */
    private fun stageTarget(dstDir: File, onlyArchives: Boolean, maxArchives: Int = Int.MAX_VALUE): List<Staged> {
        // ① 内置浏览模式：直接按 File 读原文件，不复制到 cache（省空间，GB 级包也能处理）
        val direct = rootFile
        if (rootUri == null && direct != null) {
            val out = mutableListOf<Staged>()
            var total = 0
            var archives = 0
            var skipped = 0
            val picked = mutableListOf<File>()
            fun scan(f: File, depth: Int) {
                if (depth > 6) return
                if (f.isDirectory) {
                    val kids = try { f.listFiles() } catch (e: Exception) { null } ?: return
                    for (k in kids) {
                        if (k.name.startsWith(".")) continue
                        scan(k, depth + 1)
                    }
                } else {
                    total++
                    if (onlyArchives) {
                        val fmt = try { com.example.extractor.engine.ArchiveProbe.headerOf(f) } catch (e: Exception) { null }
                        if (fmt == null) return
                        archives++
                        if (out.size >= maxArchives) { skipped++; return }
                    }
                    val used = out.map { it.name }.toMutableSet()
                    var safe = f.name
                    var k = 1
                    while (!used.add(safe)) { safe = "${k++}_${f.name}" }
                    out.add(Staged(safe, f, null))
                    picked.add(f)
                }
            }
            scan(direct, 0)
            lastScan = ScanStat(total, archives, skipped)
            return out
        }

        val uri = rootUri ?: return emptyList()
        dstDir.mkdirs()
        val out = mutableListOf<Staged>()
        val used = mutableSetOf<String>()
        var total = 0
        var archives = 0
        var skipped = 0
        fun copyOne(docUri: android.net.Uri, name: String) {
            total++
            if (onlyArchives) {
                val byName = isArchiveName(name)
                if (!byName && sniffUrlish(docUri) == null) return
                archives++
                if (out.size >= maxArchives) { skipped++; return }
            }
            var safe = name.replace('/', '_')
            var k = 1
            while (!used.add(safe)) { safe = "${k++}_$name" }
            val f = File(dstDir, safe)
            try {
                contentResolver.openInputStream(docUri)?.use { ins -> f.outputStream().use { ins.copyTo(it) } } ?: return
            } catch (e: Exception) {
                try { f.delete() } catch (_: Exception) {}
                return
            }
            if (f.length() > 0) out.add(Staged(safe, f, docUri))
        }
        try {
            if (android.provider.DocumentsContract.isTreeUri(uri)) {
                val tree = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                    uri, android.provider.DocumentsContract.getTreeDocumentId(uri)
                )
                forEachDocInTree(tree, 0) { docUri, name -> copyOne(docUri, name) }
            } else {
                copyOne(uri, queryDocName(uri) ?: "selected.bin")
            }
        } catch (e: Exception) { }
        lastScan = ScanStat(total, archives, skipped)
        return out
    }

    /** 用新文件覆盖原 URI（SAF 唯一的写法）；返回是否成功 */
    private fun writeBackUri(uri: android.net.Uri, src: File): Boolean = try {
        contentResolver.openOutputStream(uri, "wt")?.use { os ->
            src.inputStream().use { it.copyTo(os) }
            os.flush()
        } != null
    } catch (e: Exception) {
        // 少数 provider 不认 "wt"，退回 "w"
        try {
            contentResolver.openOutputStream(uri, "w")?.use { os ->
                src.inputStream().use { it.copyTo(os) }
                os.flush()
            } != null
        } catch (e2: Exception) { false }
    }

    private fun ui(block: () -> Unit) = runOnUiThread(block)

    private fun runUnlock(pwd: String) {
        val label = rootPath?.substringAfterLast('/') ?: "已选内容"
        ui { appendLog("🔓 开始去密码：$label") }
        thread {
            val stamp = System.currentTimeMillis()
            val work = File(cacheDir, "unlock_$stamp").apply { mkdirs() }
            val srcDir = File(work, "src").apply { mkdirs() }
            val bakDir = File(work, "bak").apply { mkdirs() }
            val staged = stageTarget(srcDir, true)
            if (staged.isEmpty()) {
                ui { appendLog("没读到可处理的压缩包（支持 zip / 7z / tar 等）") }
                work.deleteRecursively(); return@thread
            }
            val files = staged.filter {
                com.example.extractor.engine.UnlockEngine.isSupported(it.local)
            }.take(200)
            staged.filterNot { s -> files.any { it.local == s.local } }.forEach { s ->
                ui { appendLog("⏭ ${s.name}：安卓端不能按原格式重打包，已原样保留") }
            }
            if (files.isEmpty()) {
                ui { appendLog("没有可去密码的包（安卓端支持 zip / 7z / tar 重打包）") }
                work.deleteRecursively(); return@thread
            }
            var done = 0; var unknown = 0; var fail = 0; var skip = 0
            files.forEachIndexed { idx, s ->
                ui { appendLog("──────── [${idx + 1}/${files.size}] ${s.name}") }
                // 备份原件：写回失败时用它把原包恢复回去
                val bak = File(bakDir, "${idx}_${s.name}")
                try { s.local.copyTo(bak, true) } catch (_: Exception) {}
                val r = try {
                    com.example.extractor.engine.UnlockEngine.unlockOne(
                        s.local, pwd.ifBlank { null }, File(work, "w$idx")
                    ) { line -> ui { appendLog("   · $line") } }
                } catch (e: Exception) {
                    com.example.extractor.engine.UnlockEngine.UResult(
                        com.example.extractor.engine.UnlockEngine.Status.FAIL, "异常：${e.message}"
                    )
                }
                var msg = r.message
                if (r.status == com.example.extractor.engine.UnlockEngine.Status.DONE) {
                    // SAF 模式要把结果写回原 URI；内置浏览模式 s.local 就是原文件，引擎已原地替换
                    val wrote = if (s.uri == null) true else writeBackUri(s.uri, s.local)
                    if (wrote) {
                        done++
                        msg = if (s.uri == null) "$msg｜已原地写入" else "$msg｜已写回原文件"
                    } else {
                        if (bak.exists()) {
                            if (s.uri != null) writeBackUri(s.uri, bak)
                            else try { bak.copyTo(s.local, true) } catch (_: Exception) {}
                        }
                        fail++
                        msg = "$msg｜⚠ 写回原文件失败，已恢复原包"
                    }
                } else {
                    when (r.status) {
                        com.example.extractor.engine.UnlockEngine.Status.UNKNOWN -> unknown++
                        com.example.extractor.engine.UnlockEngine.Status.FAIL -> fail++
                        com.example.extractor.engine.UnlockEngine.Status.SKIP -> skip++
                        else -> {}
                    }
                }
                val icon = when {
                    r.status == com.example.extractor.engine.UnlockEngine.Status.DONE && msg.contains("已写回") -> "✅"
                    else -> when (r.status) {
                        com.example.extractor.engine.UnlockEngine.Status.DONE -> "✅"
                        com.example.extractor.engine.UnlockEngine.Status.UNKNOWN -> "📁"
                        com.example.extractor.engine.UnlockEngine.Status.FAIL -> "⚠"
                        com.example.extractor.engine.UnlockEngine.Status.SKIP -> "⏭"
                    }
                }
                ui { appendLog("  $icon $msg") }
                try { bak.delete() } catch (_: Exception) {}
            }
            try { work.deleteRecursively() } catch (_: Exception) {}
            ui {
                appendLog("====== 本批完成：✅ $done ｜ 📁 未知 $unknown ｜ ⚠ 失败 $fail ｜ ⏭ 跳过 $skip")
                appendLog("临时文件已清理：${!work.exists()}")
            }
        }
    }

    /** 从 App 私有目录导出日志 txt 到解压根目录 */
    private fun exportLog(privateName: String, prefix: String) {
        val root0 = rootPath
        if (root0.isNullOrEmpty()) { appendLog("请先选择解压目录再导出"); return }
        // 选中单个文件时，日志写到它所在目录，而不是把文件路径当目录用
        val root = if (File(root0).isFile) (File(root0).parent ?: root0) else root0
        val src = File(filesDir, privateName)
        if (!src.exists()) { appendLog("暂无已生成日志，请先解压一次"); return }
        try {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val out = File(root, "${prefix}_$ts.txt")
            out.writeText(src.readText(), Charsets.UTF_8)
            appendLog("✅ ${if (prefix.contains("详细")) "详细" else "简略"}日志已导出：$out")
        } catch (e: Exception) {
            appendLog("✘ 导出失败：${e.message}")
        }
    }

    /** 删除解压根目录下已导出的日志 txt */
    private fun deleteLogs(prefix: String) {
        val root0 = rootPath
        if (root0.isNullOrEmpty()) { appendLog("请先选择解压目录再删除"); return }
        val root = if (File(root0).isFile) (File(root0).parent ?: root0) else root0
        val removed = File(root).listFiles()?.filter { it.name.startsWith(prefix) && it.extension == "txt" }
            ?.onEach { it.delete() } ?: emptyList()
        appendLog(if (removed.isEmpty()) "目录下没有 ${prefix} 日志" else "已删除 ${removed.size} 个${if (prefix.contains("详细")) "详细" else "简略"}日志")
    }

    private fun ensureNotificationPermission() {
        // 安卓 13+ 通知权限（不强制，仅请求）
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    /** 检查并引导全盘访问权限；返回是否有权限 */
    private fun ensureStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            val target = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                .setData(Uri.parse("package:$packageName"))
            try {
                startActivity(target)
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            return false
        }
        return true
    }

    /** 高亮当前选中的档位按钮（随主题配色） */
    private fun highlightTier(tier: String) {
        val dark = (prefs.getString("theme", "purple") ?: "purple") == "night"
        val selected = android.graphics.Color.parseColor(if (dark) "#BB86FC" else "#FF6200EE")
        val normal = android.graphics.Color.parseColor(if (dark) "#2A2A2A" else "#F5F5F5")
        val normalText = if (dark) android.graphics.Color.parseColor("#DDDDDD") else android.graphics.Color.DKGRAY
        val selTint = android.content.res.ColorStateList.valueOf(selected)
        val norTint = android.content.res.ColorStateList.valueOf(normal)
        tierButtons.forEach { (k, v) ->
            v.backgroundTintList = if (k == tier) selTint else norTint
            v.setTextColor(if (k == tier) android.graphics.Color.WHITE else normalText)
        }
    }

    /** 更新调度状态摘要 */
    private fun refreshStatus() {
        val tierName = when (prefs.getString("tier", "auto")) {
            "low" -> getString(R.string.tier_low)
            "medium" -> getString(R.string.tier_mid)
            "high" -> getString(R.string.tier_high)
            "custom" -> getString(R.string.tier_custom) + "×" + prefs.getInt("tier_custom", 2)
            else -> getString(R.string.tier_auto)
        }
        tvStatus.text = String.format(
            getString(R.string.tier_summary),
            tierName,
            getString(if (cbDelSource.isChecked) R.string.status_on else R.string.status_off))
    }

    /**
     * 加密 ZIP 的密码询问。密码只在本次解压中通过既有 pwd 通道交给 Service，
     * 不写入解密本、不落盘、不打日志；校验不通过时保留弹窗重新输入。
     * notice 非空表示上一次尝试的结论（密码错误等），只换提示文案，界面结构不变。
     */
    private fun promptZipPassword(f: java.io.File, notice: String? = null) {
        val input = EditText(this)
        input.hint = "请输入解压密码"
        input.setSingleLine(true)
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        if (notice != null) {
            input.error = notice
            tvLog.text = notice
        }
        AlertDialog.Builder(this)
            .setTitle("🔒 此压缩包已加密")
            .setMessage(
                "「${f.name}」需要密码才能解压。\n" +
                    "• 密码只用于本次解压，不会保存到解密本\n" +
                    "• 取消则不解压，也不会留下任何文件"
            )
            .setView(input)
            .setPositiveButton("继续解压") { _, _ ->
                val p = input.text?.toString().orEmpty()
                if (p.isBlank()) {
                    tvLog.text = "未输入密码，已取消解压（未写入任何文件）"
                    return@setPositiveButton
                }
                tvLog.text = "正在校验密码…"
                Thread {
                    val r = com.example.extractor.engine.ArchiveProbe.verifyZipPassword(f, p)
                    runOnUiThread {
                        when (r) {
                            com.example.extractor.engine.ArchiveProbe.PwdCheck.VERIFIED ->
                                startExtract(p)
                            com.example.extractor.engine.ArchiveProbe.PwdCheck.WRONG ->
                                promptZipPassword(f, notice = "密码不正确")
                            com.example.extractor.engine.ArchiveProbe.PwdCheck.NOT_ENCRYPTED -> {
                                tvLog.text = "未发现加密条目，直接开始解压"
                                startExtract(p)
                            }
                            com.example.extractor.engine.ArchiveProbe.PwdCheck.INCOMPLETE ->
                                tvLog.text = "未能完整读取加密数据，无法确认密码是否正确。请检查压缩包是否完整后重试" +
                                    "（本次未开始解压，未写入任何文件）"
                            else ->
                                tvLog.text = "校验失败：压缩包结构异常或已损坏。请检查后重试" +
                                    "（本次未开始解压，未写入任何文件）"
                        }
                    }
                }.start()
            }
            .setNegativeButton("取消") { _, _ ->
                tvLog.text = "已取消解压（未创建任何文件）"
            }
            .show()
    }

    private fun startExtract(pwd: String? = null) {
        val path = rootPath
        if (path.isNullOrEmpty()) {
            tvLog.text = "请先选择解压目标（若从「最近」选的包定位不到路径，请切到「文件」页进入具体文件夹再选）"
            return
        }
        if (!ensureStoragePermission()) {
            tvLog.text = "需要先授权“所有文件访问权限”，授权后请重新点开始解压"
            return
        }
        // 加密 ZIP：启动前先问密码。只拦截单个 ZIP 文件；目录批量仍按原逻辑用解密本逐个尝试
        if (pwd.isNullOrBlank()) {
            val one = java.io.File(path)
            if (one.isFile && one.name.lowercase().endsWith(".zip")) {
                when (com.example.extractor.engine.ArchiveProbe.zipEncryption(one)) {
                    com.example.extractor.engine.ArchiveProbe.ZipEncryption.ENCRYPTED -> {
                        promptZipPassword(one)
                        return
                    }
                    com.example.extractor.engine.ArchiveProbe.ZipEncryption.UNKNOWN -> {
                        // 结构读不出来时不能默认“没加密”而直接走普通流程
                        tvLog.text = "无法读取该压缩包的结构，不能判断是否需要密码。请确认文件已完整下载或没有损坏" +
                            "（本次未开始解压，未写入任何文件）"
                        return
                    }
                    else -> { }
                }
            }
        }
        android.util.Log.d("XTR", "startExtract path=$path testDel=$testDelOverride")
        val intent = Intent(this, ExtractService::class.java).apply {
            action = ExtractService.ACTION_START
            putExtra(ExtractService.EXTRA_ROOT, path)
            if (!pwd.isNullOrBlank()) putExtra("pwd", pwd)
            if (testDelOverride != null) putExtra("del", testDelOverride!!)
            putExtra("scan_subdir", prefs.getBoolean("scan_subdir", false))
            putExtra("max_depth", prefs.getInt("max_depth", 10))
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    /** SAF 树 Uri 转真实路径（内部存储 + SD 卡卷都按卷名拼） */
    private fun uriToPath(uri: Uri): String? {
        return try {
            docIdToPath(DocumentsContract.getTreeDocumentId(uri))
        } catch (e: Exception) {
            null
        }
    }

    /** SAF 单文档 Uri 转真实路径；兼容「最近」页面的 MediaStore id（msf:12345）与 raw: 绝对路径 */
    private fun uriToPathFile(uri: Uri): String? {
        val docId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        // 形态 1：raw:/storage/emulated/0/Download/a.zip
        if (docId.startsWith("raw:")) return docId.removePrefix("raw:")
        // 形态 2：「最近」列表给的 msf:59105（MediaStore 的 file id），树上拼不出路径，只能反查 _data
        val msHit = listOf("msf:", "image:", "video:", "audio:", "document:")
            .firstOrNull { docId.startsWith(it) }
        if (msHit != null) return mediaStorePath(docId.removePrefix(msHit))
        // 形态 3：primary:Download/a.zip / 1201-3307:DCIM/b.zip
        return docIdToPath(docId)
    }

    /** documentId → 真实路径；按卷名映射（primary→内部存储，其它→/storage/<卷名>），不存在返回 null */
    private fun docIdToPath(docId: String): String? {
        val idx = docId.indexOf(':')
        val vol = if (idx > 0) docId.substring(0, idx) else "primary"
        val rel = if (idx > 0) docId.substring(idx + 1) else docId
        val root = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"
        val p = if (rel.isEmpty()) root else "$root/$rel"
        return if (java.io.File(p).exists()) p else null
    }

    /** MediaStore file id → 真实路径（_data）；查不到返回 null */
    private fun mediaStorePath(id: String): String? = try {
        contentResolver.query(
            android.provider.MediaStore.Files.getContentUri("external"),
            arrayOf(android.provider.MediaStore.MediaColumns.DATA),
            "_id=?", arrayOf(id), null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    /** 解压目标：系统选择器（文件 / 目录）＋ 内置浏览（压缩包 / 文件夹） */
    private fun showPickTargetDialog() {
        val items = arrayOf(
            getString(R.string.pick_target_file),
            getString(R.string.pick_target_dir),
            getString(R.string.pick_target_browse),
            getString(R.string.pick_target_browse_dir)
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.pick_target_title))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickFile.launch(arrayOf("*/*"))
                    1 -> pickDir.launch(null)
                    2 -> launchPathPicker("file")
                    else -> launchPathPicker("dir")
                }
            }
            .show()
    }

    /** 打开内置路径浏览；mode = "file" 选单个压缩包，"dir" 选整个文件夹 */
    private fun launchPathPicker(mode: String) {
        val i = Intent(this, PathPickerActivity::class.java).putExtra("mode", mode)
        pickPath.launch(i)
    }

    /** 压缩源：内置浏览回传路径（与解压侧共用同一个选择界面） */
    private val pickPathC = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) {
            val p = res.data?.getStringExtra("path")
            if (!p.isNullOrEmpty()) {
                cSourcePath = p
                cTvSource.text = p
            }
        }
    }

    /** 压缩源：系统选择器（文件 / 文件夹）＋ 内置浏览（文件 / 文件夹） */
    private fun showPickSourceDialog() {
        val items = arrayOf(
            getString(R.string.pick_target_file_c),
            getString(R.string.pick_target_dir_c),
            getString(R.string.pick_target_browse),
            getString(R.string.pick_target_browse_dir)
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.pick_target_title))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickFileC.launch(arrayOf("*/*"))
                    1 -> pickDirC.launch(null)
                    2 -> pickPathC.launch(Intent(this, PathPickerActivity::class.java).putExtra("mode", "file"))
                    else -> pickPathC.launch(Intent(this, PathPickerActivity::class.java).putExtra("mode", "dir"))
                }
            }
            .show()
    }

    // ---- 压缩视图（主界面右上角切换） ----
    private fun togglePanel() {
        showingCompress = !showingCompress
        extractPanel.visibility = if (showingCompress) View.GONE else View.VISIBLE
        compressPanel.visibility = if (showingCompress) View.VISIBLE else View.GONE
        btnToggle.text = if (showingCompress) "解压功能" else "压缩功能"
        btnToggle.backgroundTintList = android.content.res.ColorStateList.valueOf(
            android.graphics.Color.parseColor(if (showingCompress) "#FF6200EE" else "#FF00897B")
        )
        if (showingCompress) refreshPwdCountC()
    }

    private fun refreshPwdCountC() {
        val n = PasswordDatabase(this).all().size
        cTvPwdCount.text = getString(R.string.pwdbook_count, n)
    }

    private fun appendLogC(msg: String) {
        val cur = cTvCLog.text.toString()
        cTvCLog.text = if (cur.isEmpty()) msg else cur + "\n" + msg
        cSvCLog.post { cSvCLog.fullScroll(View.FOCUS_DOWN) }
    }

    private fun startCompressC() {
        if (compressing) return
        val path = cSourcePath ?: run { appendLogC("请先选择要压缩的文件或文件夹"); return }
        val src = File(path)
        android.util.Log.d("XTR", "startCompressC path=$path exists=${src.exists()} storagePerm=${Environment.isExternalStorageManager()}")
        if (!src.exists()) { appendLogC("源不存在：$path"); return }
        if (!ensureStoragePermission()) { appendLogC("需要先授权“所有文件访问权限”"); return }
        val n = cEtLayers.text.toString().toIntOrNull()?.coerceIn(1, 20)
            ?: run { appendLogC("层数请输入 1-20 之间的数字"); return }
        val layers = buildLayersC(n)
        if (layers.isEmpty()) { appendLogC("未生成压缩层配置"); return }

        val dbPwds = PasswordDatabase(this).all(PasswordDatabase.TYPE_ENCRYPT).map { it.text }
        val extraPwd = cEtPwd.text.toString().trim()
        val pwdList = if (extraPwd.isNotEmpty()) listOf(extraPwd) + dbPwds else dbPwds
        val destDir = src.parentFile ?: run { appendLogC("无法定位输出目录"); return }
        val del = cCbDeleteSrc.isChecked

        compressing = true
        findViewById<Button>(R.id.c_btnCompress).isEnabled = false
        cTvCLog.text = ""
        val desc = layers.joinToString(" → ") { (if (it.encrypted) "P" else "Q") + it.format.name.lowercase() }
        appendLogC("开始制作 ${n} 层堆叠包（内→外）：$desc")
        appendLogC("密码本 ${pwdList.size} 个密码可用")
        android.util.Log.d("XTR", "compress root=$path layers=$n enc=$desc pwdCount=${pwdList.size}")

        thread {
            val r = CompressEngine.createNested(src, destDir, layers, pwdList, del) { pct ->
                runOnUiThread { cProgressBar.progress = pct; cTvCProgress.text = "压缩总进度 $pct%" }
            }
            runOnUiThread {
                compressing = false
                findViewById<Button>(R.id.c_btnCompress).isEnabled = true
                if (r.ok) {
                    cProgressBar.progress = 100
                    cTvCProgress.text = "完成 100%"
                    appendLogC("✅ 压缩完成，最外层堆叠包：${r.outFile?.absolutePath}")
                    appendLogC("   包大小：${r.outFile?.length() ?: 0} 字节")
                    if (del) appendLogC("   已删除源：$path")
                    android.util.Log.d("XTR", "compress OK out=${r.outFile?.absolutePath}")
                } else {
                    appendLogC("✘ 压缩失败：${r.reason}")
                    android.util.Log.d("XTR", "compress FAIL: ${r.reason}")
                }
            }
        }
    }

    private fun buildLayersC(n: Int): List<CompressEngine.LayerSpec> {
        val encId = findViewById<android.widget.RadioGroup>(R.id.c_rgEncrypt).checkedRadioButtonId
        val fmtId = findViewById<android.widget.RadioGroup>(R.id.c_rgFormat).checkedRadioButtonId
        val manual = fmtId == R.id.c_rbManual
        val manualFmt = when (cSpFormat.selectedItemPosition) {
            0 -> CompressEngine.CFormat.ZIP
            1 -> CompressEngine.CFormat.SEVENZ
            2 -> CompressEngine.CFormat.TAR
            3 -> CompressEngine.CFormat.GZ
            4 -> CompressEngine.CFormat.LZ4
            else -> CompressEngine.CFormat.BZIP2
        }
        val allFormats = CompressEngine.CFormat.values().toList()
        val rnd = Random(System.nanoTime())
        return (1..n).map { _ ->
            val encrypted = when (encId) {
                R.id.c_rbAll -> true
                R.id.c_rbPartial -> rnd.nextBoolean()
                else -> false
            }
            val fmt = if (encrypted) CompressEngine.CFormat.ZIP
            else if (manual) manualFmt
            else allFormats[rnd.nextInt(allFormats.size)]
            CompressEngine.LayerSpec(fmt, encrypted)
        }
    }

    companion object {
        /** 应用界面语言：zh/en（读 settings/lang），供各 Activity 在 setContentView 前调用 */
        fun applyAppLocale(activity: Activity) {
            val prefs = activity.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val lang = prefs.getString("lang", "zh") ?: "zh"
            val locale = if (lang == "en") Locale("en") else Locale("zh")
            Locale.setDefault(locale)
            val config = Configuration(activity.resources.configuration)
            config.setLocale(locale)
            activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
        }

        /**
         * 应用用户主题（背景色/背景图/字体色/强调色），供 Main/Settings/Password 三页共用。
         * 主题：purple 默认紫、night 夜间黑、eye 护眼绿、kraft 牛皮纸、custom 自定义(背景图+字体色)。
         */
        fun applyTheme(activity: Activity, root: View) {
            val prefs = activity.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val themeKey = prefs.getString("theme", "purple") ?: "purple"
            val bgPath = prefs.getString("theme_bg", "") ?: ""
            val fontHex = prefs.getString("theme_font", "") ?: ""
            // 12 背景色主题 + custom：bg 背景 / fg 主文字 / sub 次要 / accent 强调(CheckBox/Radio/Switch tint) / toolbar 顶栏(同色系过渡) / card 卡片面板
            val themeMap = linkedMapOf<String, IntArray>(
                "purple" to intArrayOf(0xFFECE5F8.toInt(), 0xFF241B32.toInt(), 0xFF7A6AA0.toInt(), 0xFF7B1FA2.toInt(), 0xFFD9CBF0.toInt(), 0xFFFFFFFF.toInt()),
                "night" to intArrayOf(0xFF121212.toInt(), 0xFFCFCFCF.toInt(), 0xFF9E9E9E.toInt(), 0xFFBB86FC.toInt(), 0xFF3A3A3A.toInt(), 0xFF1E1E1E.toInt()),
                "eye" to intArrayOf(0xFFC6E9CC.toInt(), 0xFF17391C.toInt(), 0xFF3E6B3E.toInt(), 0xFF2E7D32.toInt(), 0xFFA7D8B2.toInt(), 0xFFE6F6EA.toInt()),
                "kraft" to intArrayOf(0xFFD9C8A9.toInt(), 0xFF3E2E14.toInt(), 0xFF7A6A45.toInt(), 0xFF8D6E63.toInt(), 0xFFC7B089.toInt(), 0xFFF1E6D2.toInt()),
                "blue" to intArrayOf(0xFFDCE8F9.toInt(), 0xFF12243F.toInt(), 0xFF3E6B9E.toInt(), 0xFF1565C0.toInt(), 0xFFB9D1EF.toInt(), 0xFFEAF3FC.toInt()),
                "teal" to intArrayOf(0xFFD6EFE8.toInt(), 0xFF12332B.toInt(), 0xFF3E7A6B.toInt(), 0xFF00796B.toInt(), 0xFFB2E0D3.toInt(), 0xFFE3F2EC.toInt()),
                "pink" to intArrayOf(0xFFFBE0EA.toInt(), 0xFF3A2030.toInt(), 0xFFA75A7A.toInt(), 0xFFC2185B.toInt(), 0xFFF2C2D6.toInt(), 0xFFFFF0F6.toInt()),
                "orange" to intArrayOf(0xFFFCEAD4.toInt(), 0xFF3A2A12.toInt(), 0xFFA47030.toInt(), 0xFFE65100.toInt(), 0xFFF2D6A8.toInt(), 0xFFFBEEDC.toInt()),
                "red" to intArrayOf(0xFFF7DAD8.toInt(), 0xFF381E1C.toInt(), 0xFFA0554F.toInt(), 0xFFC62828.toInt(), 0xFFECB4B0.toInt(), 0xFFFBEAE8.toInt()),
                "gray" to intArrayOf(0xFFE4E6EA.toInt(), 0xFF23272C.toInt(), 0xFF6A7280.toInt(), 0xFF455A64.toInt(), 0xFFC9CDD4.toInt(), 0xFFEDEFF2.toInt()),
                "mint" to intArrayOf(0xFFE0F3EC.toInt(), 0xFF143529.toInt(), 0xFF3E806A.toInt(), 0xFF00897B.toInt(), 0xFFB9E3D4.toInt(), 0xFFE6F5EF.toInt()),
                "cream" to intArrayOf(0xFFFBF3E0.toInt(), 0xFF3A301C.toInt(), 0xFF94876A.toInt(), 0xFFA1887F.toInt(), 0xFFF1E2BC.toInt(), 0xFFF6F0E0.toInt())
            )
            var bg = 0xFFFFFFFF.toInt()
            var fg = 0xFF1A1A1A.toInt()
            var sub = 0xFF888888.toInt()
            var accent = 0xFF6200EE.toInt()
            var toolbar = 0xFFD9CBF0.toInt()
            var card = 0xFFFFFFFF.toInt()
            if (themeKey == "custom") {
                if (fontHex.isNotEmpty()) {
                    try { fg = android.graphics.Color.parseColor(fontHex); sub = fg } catch (_: Exception) {}
                }
                toolbar = 0xFFECE5F8.toInt()
            } else {
                val t = themeMap[themeKey]
                if (t != null) { bg = t[0]; fg = t[1]; sub = t[2]; accent = t[3]; toolbar = t[4]; card = t[5] }
            }
            // 自定义背景图：用户图直接作背景，不叠加水印
            if (themeKey == "custom" && bgPath.isNotEmpty()) {
                val f = File(bgPath)
                if (f.exists()) {
                    val bmp = android.graphics.BitmapFactory.decodeFile(bgPath)
                    if (bmp != null) {
                        root.setBackground(android.graphics.drawable.BitmapDrawable(activity.resources, bmp))
                        recolorTheme(root, fg, sub, accent, card, themeKey == "night")
                        styleSystemBars(activity, toolbar, true)
                        styleToolbar(activity, toolbar, fg)
                        return
                    }
                }
            }
            // 背景 = 主题色 + 斜向浅灰"do压缩包"水印（LayerDrawable 叠加）
            val dark = themeKey == "night"
            val wmColor = if (dark) 0x33FFFFFF else 0x40A0A0A0
            val ld = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.ColorDrawable(bg),
                android.graphics.drawable.BitmapDrawable(activity.resources, makeWatermark(activity, wmColor))
            ))
            root.setBackground(ld)
            recolorTheme(root, fg, sub, accent, card, themeKey == "night")
            styleSystemBars(activity, toolbar, !dark)
            styleToolbar(activity, toolbar, fg)
        }

        /** 状态栏/导航栏跟随主题（同色系过渡） */
        private fun styleSystemBars(activity: Activity, color: Int, lightIcons: Boolean) {
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                activity.window.statusBarColor = color
                activity.window.navigationBarColor = color
            }
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                activity.window.decorView.systemUiVisibility = if (lightIcons)
                    android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
            }
        }

        /** 顶栏磨砂：同色系半透明过渡色 + 标题字跟随主题 */
        private fun styleToolbar(activity: Activity, toolbarColor: Int, fg: Int) {
            val tb = activity.findViewById<View>(R.id.toolbar) ?: return
            tb.setBackgroundColor((toolbarColor and 0x00FFFFFF) or (0xE6 shl 24))
            if (tb is android.view.ViewGroup) {
                for (i in 0 until tb.childCount) {
                    val c = tb.getChildAt(i)
                    if (c is TextView) c.setTextColor(fg)
                }
            }
        }

        /** 生成斜向水印位图：do压缩包 多个浅灰字样 */
        private fun makeWatermark(activity: Activity, color: Int): android.graphics.Bitmap {
            val metrics = activity.resources.displayMetrics
            val w = metrics.widthPixels; val h = metrics.heightPixels
            val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textSize = 26f * metrics.density
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            c.save(); c.rotate(-22f, w / 2f, h / 2f)
            val text = "do压缩包"
            for (row in 0 until 4) {
                for (col in 0 until 3) {
                    c.drawText(text, 90f + col * 380f * metrics.density, 220f + row * 500f * metrics.density, p)
                }
            }
            c.restore()
            return bmp
        }

        private val btnOriginalTint = HashMap<View, android.content.res.ColorStateList?>()
        private fun recolorTheme(v: View, fg: Int, sub: Int, accent: Int, card: Int, dark: Boolean) {
            when (v) {
                is android.widget.Button -> {
                    if (!btnOriginalTint.containsKey(v)) btnOriginalTint[v] = v.backgroundTintList
                    if (dark) {
                        v.setTextColor(0xFFCFCFCF.toInt())
                        v.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF2A2A2A.toInt())
                    } else {
                        val whiteIds = intArrayOf(R.id.btnStart, R.id.btnCompressGo, R.id.c_btnCompress, R.id.btnIconSave)
                        v.setTextColor(if (whiteIds.contains(v.id)) 0xFFFFFFFF.toInt() else fg)
                        v.backgroundTintList = btnOriginalTint[v]
                    }
                }
                is TextView -> v.setTextColor(fg)
                is android.widget.EditText -> { v.setTextColor(fg); v.setHintTextColor(sub) }
                is CheckBox -> { v.setTextColor(fg); v.buttonTintList = android.content.res.ColorStateList.valueOf(accent) }
                is android.widget.RadioButton -> { v.setTextColor(fg); v.buttonTintList = android.content.res.ColorStateList.valueOf(accent) }
                is android.widget.Switch -> { v.setTextColor(fg); v.thumbTintList = android.content.res.ColorStateList.valueOf(accent) }
                is ProgressBar -> v.progressTintList = android.content.res.ColorStateList.valueOf(accent)
                is android.view.ViewGroup -> {
                    val bg = v.background
                    when (bg) {
                        is android.graphics.drawable.ColorDrawable -> v.setBackgroundColor(card)
                        is android.graphics.drawable.GradientDrawable -> (bg as android.graphics.drawable.GradientDrawable).setColor(card)
                    }
                }
            }
            if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) recolorTheme(v.getChildAt(i), fg, sub, accent, card, dark)
            }
        }
    }
}


