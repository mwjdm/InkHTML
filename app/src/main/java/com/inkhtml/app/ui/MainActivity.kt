package com.inkhtml.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.inkhtml.app.InkHtmlApplication
import com.inkhtml.app.R
import com.inkhtml.app.databinding.ActivityMainBinding
import com.inkhtml.app.model.DocumentItem
import com.inkhtml.app.model.DocumentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: DocumentAdapter

    private val app by lazy { application as InkHtmlApplication }
    private var allDocuments: List<DocumentItem> = emptyList()
    private var pendingJsonDoc: DocumentItem? = null
    private var sortMode: SortMode = SortMode.RECENT

    private enum class SortMode(val label: String) {
        RECENT("最近编辑"),
        TITLE("按标题"),
        STROKES("按笔迹数")
    }

    private val pickHtmlFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.libraryRepository.importLocalHtmlFile(uri) }
            }
            result.onSuccess { doc ->
                refreshList()
                openReader(doc.id)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val pickFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        Toast.makeText(this, "正在导入网页文件夹…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { app.libraryRepository.importLocalHtmlFolder(treeUri) }
            }
            result.onSuccess { doc ->
                refreshList()
                openReader(doc.id)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val json = app.libraryRepository.exportFullBackupJson()
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入文件")
                }
            }
            res.onSuccess {
                Toast.makeText(this@MainActivity, "全库备份导出成功", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "备份失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val restoreBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val json = contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: error("无法读取备份文件")
                    app.libraryRepository.restoreFullBackupJson(json)
                }
            }
            res.onSuccess { count ->
                refreshList()
                Toast.makeText(this@MainActivity, "已恢复 $count 份文档笔记", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "恢复失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val exportSingleJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val doc = pendingJsonDoc ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val note = app.noteRepository.loadOrCreate(doc.id, doc.title)
                    val json = app.noteRepository.exportToJson(note)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入文件")
                }
            }
            res.onSuccess {
                Toast.makeText(this@MainActivity, "笔迹 JSON 已导出", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, "导出失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        setupRecyclerView()
        setupHeaderActions()
        setupFilters()
        refreshList()
    }

    private fun applySystemBarInsets() {
        WindowCompat.getInsetsController(window, binding.root).isAppearanceLightStatusBars = true
        val headerLeft = binding.headerContainer.paddingLeft
        val headerTop = binding.headerContainer.paddingTop
        val headerRight = binding.headerContainer.paddingRight
        val headerBottom = binding.headerContainer.paddingBottom
        val quickLeft = binding.quickActionsContainer.paddingLeft
        val quickTop = binding.quickActionsContainer.paddingTop
        val quickRight = binding.quickActionsContainer.paddingRight
        val quickBottom = binding.quickActionsContainer.paddingBottom
        val filterLeft = binding.filterBar.paddingLeft
        val filterTop = binding.filterBar.paddingTop
        val filterRight = binding.filterBar.paddingRight
        val filterBottom = binding.filterBar.paddingBottom
        val rvLeft = binding.rvDocuments.paddingLeft
        val rvTop = binding.rvDocuments.paddingTop
        val rvRight = binding.rvDocuments.paddingRight
        val rvBottom = binding.rvDocuments.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            binding.headerContainer.setPadding(
                headerLeft + sys.left,
                headerTop + sys.top,
                headerRight + sys.right,
                headerBottom
            )
            binding.quickActionsContainer.setPadding(
                quickLeft + sys.left,
                quickTop,
                quickRight + sys.right,
                quickBottom
            )
            binding.filterBar.setPadding(
                filterLeft + sys.left,
                filterTop,
                filterRight + sys.right,
                filterBottom
            )
            binding.rvDocuments.setPadding(
                rvLeft + sys.left,
                rvTop,
                rvRight + sys.right,
                rvBottom + sys.bottom
            )
            insets
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (binding.rvDocuments.layoutManager as? GridLayoutManager)?.spanCount = computeGridSpanCount()
    }

    private fun computeGridSpanCount(): Int {
        val widthDp = resources.configuration.screenWidthDp
        return when {
            widthDp >= 1000 -> 4
            widthDp >= 680 -> 3
            else -> 2
        }
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun setupRecyclerView() {
        val spanCount = computeGridSpanCount()

        adapter = DocumentAdapter(
            thumbLookup = { docId -> app.libraryRepository.getThumbnailFile(docId) },
            onOpen = { openReader(it.id) },
            onToggleFavorite = { item ->
                app.libraryRepository.toggleFavorite(item.id)
                refreshList()
            },
            onRename = { item -> showRenameDialog(item) },
            onExportJson = { item ->
                pendingJsonDoc = item
                exportSingleJsonLauncher.launch("${item.title}_notes.json")
            },
            onDelete = { item -> showDeleteConfirmDialog(item) }
        )

        binding.rvDocuments.layoutManager = GridLayoutManager(this, spanCount)
        binding.rvDocuments.adapter = adapter
    }

    private fun setupHeaderActions() {
        binding.btnImportHtml.setOnClickListener {
            pickHtmlFileLauncher.launch(arrayOf("text/html", "application/xhtml+xml", "*/*"))
        }

        binding.btnImportFolder.setOnClickListener {
            pickFolderLauncher.launch(null)
        }

        binding.btnOpenUrl.setOnClickListener {
            showOpenUrlDialog()
        }

        binding.btnBackupMenu.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add(0, 1, 0, "导出全库备份 (.json)")
            popup.menu.add(0, 2, 1, "从备份文件恢复")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> exportBackupLauncher.launch("MoYe_backup.json")
                    2 -> restoreBackupLauncher.launch(arrayOf("application/json", "*/*"))
                }
                true
            }
            popup.show()
        }

        binding.btnSortOrder.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add(0, 1, 0, SortMode.RECENT.label)
            popup.menu.add(0, 2, 1, SortMode.TITLE.label)
            popup.menu.add(0, 3, 2, SortMode.STROKES.label)
            popup.setOnMenuItemClickListener { menuItem ->
                sortMode = when (menuItem.itemId) {
                    2 -> SortMode.TITLE
                    3 -> SortMode.STROKES
                    else -> SortMode.RECENT
                }
                binding.tvSortLabel.text = sortMode.label
                applyFilters()
                true
            }
            popup.show()
        }

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.setText("")
        }

        binding.btnGlobalSettings.setOnClickListener {
            Dialogs.showStylusSettingsDialog(
                context = this,
                current = app.preferencesStore.getStylusConfig(),
                stylusButtonHandler = null
            ) { updated ->
                app.preferencesStore.saveStylusConfig(updated)
                Toast.makeText(this, "设置已保存", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupFilters() {
        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, _ ->
            applyFilters()
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.btnClearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun refreshList() {
        allDocuments = app.libraryRepository.loadDocuments()
        applyFilters()
    }

    private fun applyFilters() {
        val query = binding.etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val checkedId = binding.chipGroupFilter.checkedChipId

        val filtered = allDocuments.filter { doc ->
            val matchesFilter = when (checkedId) {
                R.id.chipLocalHtml -> doc.type == DocumentType.LOCAL_FILE || doc.type == DocumentType.SAMPLE
                R.id.chipFolder -> doc.type == DocumentType.LOCAL_FOLDER
                R.id.chipWeb -> doc.type == DocumentType.WEB_URL
                R.id.chipFavorite -> doc.favorite
                else -> true
            }
            val matchesQuery = query.isEmpty() ||
                doc.title.lowercase().contains(query) ||
                doc.sourceUriOrUrl.lowercase().contains(query)
            matchesFilter && matchesQuery
        }

        val sorted = when (sortMode) {
            SortMode.RECENT -> filtered.sortedByDescending { it.updatedAt }
            SortMode.TITLE -> filtered.sortedBy { it.title.lowercase() }
            SortMode.STROKES -> filtered.sortedByDescending { it.strokeCount }
        }

        adapter.submitList(sorted)
        binding.tvDocCount.text = "共 ${sorted.size} 份"
        binding.emptyStateContainer.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openReader(docId: String) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_DOC_ID, docId)
        }
        startActivity(intent)
    }

    private fun showOpenUrlDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com 或本地局域网地址"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("打开在线网页并手写批注")
            .setView(input)
            .setPositiveButton("打开") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val doc = app.libraryRepository.createOrOpenWebUrl(raw)
                    refreshList()
                    openReader(doc.id)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRenameDialog(item: DocumentItem) {
        val input = EditText(this).apply {
            setText(item.title)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("重命名文档")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                app.libraryRepository.renameDocument(item.id, input.text.toString())
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDeleteConfirmDialog(item: DocumentItem) {
        AlertDialog.Builder(this)
            .setTitle("删除确认")
            .setMessage("确定要删除「${item.title}」以及它的所有手写笔记吗？此操作不可撤销。")
            .setPositiveButton("删除") { _, _ ->
                app.libraryRepository.deleteDocument(item.id)
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
