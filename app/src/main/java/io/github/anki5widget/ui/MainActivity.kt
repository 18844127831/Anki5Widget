package io.github.anki5widget.ui

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.anki5widget.R
import io.github.anki5widget.anki.AnkiContract
import io.github.anki5widget.anki.AnkiRepository
import io.github.anki5widget.anki.AnkiResult
import io.github.anki5widget.audio.WordSpeaker
import io.github.anki5widget.data.AccentPreset
import io.github.anki5widget.data.DataSourceMode
import io.github.anki5widget.data.DeckInfo
import io.github.anki5widget.data.FontScalePreset
import io.github.anki5widget.data.LocalVocabDatabase
import io.github.anki5widget.data.WidgetPreferences
import io.github.anki5widget.data.WidgetSettings
import io.github.anki5widget.data.WidgetTheme
import io.github.anki5widget.databinding.ActivityMainBinding
import io.github.anki5widget.widget.Anki5WidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: WidgetPreferences
    private lateinit var repo: AnkiRepository
    private lateinit var localDb: LocalVocabDatabase
    private var currentSettings: WidgetSettings = WidgetSettings()

    private val requestAnkiPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            toast("已获得 AnkiDroid 访问授权")
            refreshAll(forceWidgetSync = true)
        } else {
            toast("未获得 AnkiDroid 授权，已保持使用内置 SM-2 记忆词库")
            currentSettings = currentSettings.copy(sourceMode = DataSourceMode.LOCAL_SM2)
            prefs.saveSettings(currentSettings)
            refreshAll(forceWidgetSync = true)
        }
    }

    private val openVocabFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = WidgetPreferences(this)
        repo = AnkiRepository(this)
        localDb = LocalVocabDatabase.getInstance(this)

        bindControls()
        attachTactileMotion()
        playEntranceAnimation()
    }

    private fun playEntranceAnimation() {
        val views = listOf(binding.headerBlock, binding.cardHero, binding.cardSource, binding.cardPrefs)
        val decel = DecelerateInterpolator(2.2f)
        views.forEachIndexed { idx, v ->
            v.alpha = 0f
            v.translationY = 38f
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(360L)
                .setStartDelay(idx * 65L)
                .setInterpolator(decel)
                .start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTactileMotion() {
        val buttons = listOf(
            binding.btnPinWidget,
            binding.btnSyncNow,
            binding.btnImportFile,
            binding.btnPasteBatch,
            binding.btnTestAudio,
            binding.btnExtraPracticeMain,
        )
        val springBack = OvershootInterpolator(1.6f)
        for (btn in buttons) {
            btn.setOnTouchListener { v, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(springBack).start()
                    }
                }
                false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll(forceWidgetSync = false)
    }

    private fun bindControls() {
        binding.btnPinWidget.setOnClickListener {
            val mgr = AppWidgetManager.getInstance(this)
            val provider = ComponentName(this, Anki5WidgetProvider::class.java)
            if (mgr.isRequestPinAppWidgetSupported) {
                mgr.requestPinAppWidget(provider, null, null)
            } else {
                toast("请双指捏合桌面 → 窗口小工具 → 添加「Anki5 每日5词」")
            }
        }

        binding.btnSyncNow.setOnClickListener {
            showVocabExplorerDialog()
        }

        binding.btnImportFile.setOnClickListener {
            openVocabFileLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }

        binding.btnPasteBatch.setOnClickListener {
            showPasteImportDialog()
        }

        binding.btnExtraPracticeMain.setOnClickListener {
            lifecycleScope.launch {
                val added = withContext(Dispatchers.IO) {
                    localDb.addExtraPracticeBatch(
                        prefs.todayKey(),
                        prefs.todayEpochDay(),
                        currentSettings.pageSize
                    )
                }
                if (added > 0) {
                    toast("已为您手动加练 $added 词")
                    refreshAll(forceWidgetSync = true)
                } else {
                    toast("当前词库已无更多未学词条，请先导入下一批词包")
                }
            }
        }

        binding.btnGrantAnki.setOnClickListener {
            if (!repo.isAnkiInstalled()) {
                toast("未安装 AnkiDroid")
                return@setOnClickListener
            }
            if (!repo.hasApiPermission()) {
                requestAnkiPermission.launch(AnkiContract.PERMISSION_READ_WRITE)
            } else {
                refreshAll(forceWidgetSync = true)
            }
        }

        binding.cgSourceMode.setOnCheckedStateChangeListener { _, checkedIds ->
            val mode = if (checkedIds.firstOrNull() == R.id.chip_mode_anki) {
                DataSourceMode.ANKIDROID
            } else {
                DataSourceMode.LOCAL_SM2
            }
            if (currentSettings.sourceMode != mode) {
                currentSettings = currentSettings.copy(sourceMode = mode)
                prefs.saveSettings(currentSettings)
                prefs.clearSession()
                if (mode == DataSourceMode.ANKIDROID && repo.isAnkiInstalled() && !repo.hasApiPermission()) {
                    requestAnkiPermission.launch(AnkiContract.PERMISSION_READ_WRITE)
                } else {
                    refreshAll(forceWidgetSync = true)
                }
            }
        }

        binding.sliderDailyLimit.addOnChangeListener { _, value, fromUser ->
            val v = value.toInt()
            binding.tvDailyLimitValue.text = "$v 词 / 天"
            if (fromUser) {
                currentSettings = currentSettings.copy(dailyLimit = v)
                prefs.saveSettings(currentSettings)
                refreshAll(forceWidgetSync = true)
            }
        }

        binding.cgPageSize.setOnCheckedStateChangeListener { _, checkedIds ->
            val size = when (checkedIds.firstOrNull()) {
                R.id.chip_size_3 -> 3
                R.id.chip_size_4 -> 4
                R.id.chip_size_6 -> 6
                R.id.chip_size_8 -> 8
                else -> 5
            }
            if (currentSettings.pageSize != size) {
                currentSettings = currentSettings.copy(pageSize = size)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }

        binding.swHideMeaning.setOnCheckedChangeListener { _, isChecked ->
            if (currentSettings.defaultHideMeaning != isChecked) {
                currentSettings = currentSettings.copy(defaultHideMeaning = isChecked)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }

        binding.swAutoSpeak.setOnCheckedChangeListener { _, isChecked ->
            if (currentSettings.autoSpeakOnReveal != isChecked) {
                currentSettings = currentSettings.copy(autoSpeakOnReveal = isChecked)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }

        binding.cgAccent.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = when (checkedIds.firstOrNull()) {
                R.id.chip_accent_uk -> AccentPreset.UK
                else -> AccentPreset.US
            }
            if (currentSettings.accent != selected) {
                currentSettings = currentSettings.copy(accent = selected)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }

        binding.btnTestAudio.setOnClickListener {
            WordSpeaker.speak(this, "pragmatic", currentSettings.accent)
            toast("正在试听 ${currentSettings.accent.label}：pragmatic")
        }

        binding.cgTheme.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = when (checkedIds.firstOrNull()) {
                R.id.chip_theme_frost -> WidgetTheme.DARK_FROST
                R.id.chip_theme_black -> WidgetTheme.PURE_BLACK
                R.id.chip_theme_light -> WidgetTheme.LIGHT
                else -> WidgetTheme.GLASS
            }
            if (currentSettings.theme != selected) {
                currentSettings = currentSettings.copy(theme = selected)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }

        binding.cgFont.setOnCheckedStateChangeListener { _, checkedIds ->
            val selected = when (checkedIds.firstOrNull()) {
                R.id.chip_font_compact -> FontScalePreset.COMPACT
                R.id.chip_font_large -> FontScalePreset.LARGE
                else -> FontScalePreset.STANDARD
            }
            if (currentSettings.fontScale != selected) {
                currentSettings = currentSettings.copy(fontScale = selected)
                prefs.saveSettings(currentSettings)
                Anki5WidgetProvider.triggerRefresh(this, forceFetch = false)
            }
        }
    }

    private fun refreshAll(forceWidgetSync: Boolean) {
        currentSettings = prefs.loadSettings()
        applySettingsToUi(currentSettings)

        lifecycleScope.launch {
            TransitionManager.beginDelayedTransition(
                binding.cardsColumn,
                AutoTransition().setDuration(220L)
            )
            if (currentSettings.sourceMode == DataSourceMode.LOCAL_SM2) {
                binding.rgDecks.visibility = View.GONE
                binding.btnGrantAnki.visibility = View.GONE
                binding.gridKpi.visibility = View.VISIBLE
                binding.tvStatsSummary.visibility = View.GONE

                val snap = withContext(Dispatchers.IO) {
                    localDb.loadOrCreateTodaySnapshot(
                        prefs.todayKey(),
                        prefs.todayEpochDay(),
                        currentSettings.dailyLimit
                    )
                }
                val st = snap.stats
                binding.tvVocabCapacity.text = "已学 ${st.learnedVocabCount} / ${st.totalVocabCount} 词"
                binding.tvKpiNew.text = st.newCompleted.toString()
                binding.tvKpiReview.text = st.reviewCompleted.toString()
                binding.tvKpiMastery.text = "${st.masteryRatePercent}%"
                binding.tvKpiTomorrow.text = st.tomorrowDueCount.toString()

                if (st.isDailyCompleted) {
                    binding.tvConnectionBadge.text = "✓ 当日任务已完成"
                    binding.tvConnectionBadge.setTextColor(Color.parseColor("#34D399"))
                    binding.tvTodayStats.text = "今日已完成：${st.completedCount} / ${st.totalPlanned}"
                    binding.btnExtraPracticeMain.visibility = View.VISIBLE
                } else {
                    binding.tvConnectionBadge.text = "● FSRS-5 记忆引擎运行中"
                    binding.tvConnectionBadge.setTextColor(Color.parseColor("#34D399"))
                    binding.tvTodayStats.text = "今日进度：${st.completedCount} / ${st.totalPlanned}"
                    binding.btnExtraPracticeMain.visibility = View.GONE
                }
                val targetMax = st.totalPlanned.coerceAtLeast(1)
                val targetProgress = st.completedCount.coerceAtMost(targetMax)
                binding.progressMain.max = targetMax
                ObjectAnimator.ofInt(binding.progressMain, "progress", binding.progressMain.progress, targetProgress).apply {
                    duration = 420L
                    interpolator = DecelerateInterpolator(2f)
                    start()
                }

                if (forceWidgetSync) {
                    Anki5WidgetProvider.triggerRefresh(this@MainActivity, forceFetch = true)
                }
            } else {
                // External AnkiDroid mode
                binding.btnExtraPracticeMain.visibility = View.GONE
                binding.gridKpi.visibility = View.GONE
                binding.tvStatsSummary.visibility = View.VISIBLE
                val totalLocal = withContext(Dispatchers.IO) { localDb.totalVocabCount() }
                binding.tvVocabCapacity.text = "本地库：$totalLocal 词"
                val deckResult = withContext(Dispatchers.IO) { repo.listDecks() }
                when (deckResult) {
                    is AnkiResult.Success -> {
                        binding.tvConnectionBadge.text = "● 已连接外部 AnkiDroid"
                        binding.tvConnectionBadge.setTextColor(Color.parseColor("#34D399"))
                        binding.btnGrantAnki.visibility = View.GONE
                        binding.rgDecks.visibility = View.VISIBLE
                        binding.tvStatsSummary.text = "当前牌组：${currentSettings.deckName}"
                        renderDeckRadioGroup(deckResult.data)
                        if (forceWidgetSync) {
                            Anki5WidgetProvider.triggerRefresh(this@MainActivity, forceFetch = true)
                        }
                    }

                    is AnkiResult.Error -> {
                        binding.tvConnectionBadge.text = "● 外部 AnkiDroid 未就绪"
                        binding.tvConnectionBadge.setTextColor(Color.parseColor("#FBBF24"))
                        binding.tvStatsSummary.text = deckResult.message
                        binding.btnGrantAnki.visibility = View.VISIBLE
                        binding.rgDecks.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun importFromUri(uri: Uri) {
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("无法读取文件内容")
                    localDb.importRawVocabulary(
                        rawContent = raw,
                        enforceBasicBlacklist = true,
                        dateKey = prefs.todayKey(),
                        todayEpochDay = prefs.todayEpochDay(),
                        dailyLimit = currentSettings.dailyLimit,
                    )
                }
            }
            result.onSuccess { sum ->
                toast("导入成功：新增 ${sum.addedCount} 词（去重 ${sum.skippedDuplicateCount}，过滤基础词 ${sum.skippedBasicCount}），当前共 ${sum.totalInDb} 词")
                refreshAll(forceWidgetSync = true)
            }.onFailure { e ->
                toast("导入失败：${e.message}")
            }
        }
    }

    private fun showPasteImportDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 28, 56, 12)
        }

        val tip = TextView(this).apply {
            text = "支持粘贴 JSON 数组、CSV 或竖线分隔格式：\n单词 | 音标 | 词性 | 释义 | 英文例句 | 例句译文"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
        }

        val etInput = EditText(this).apply {
            hint = "underscore | /ˌʌndəˈskɔː(r)/ | v. | 强调，凸显 | The report underscores the need for regular backups. | 这份报告凸显了定期备份的必要性。"
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
        }

        val cbFilter = CheckBox(this).apply {
            text = "自动过滤初中/高中/四级高频基础词"
            isChecked = true
            setTextColor(Color.parseColor("#E2E8F0"))
        }

        container.addView(tip)
        container.addView(etInput)
        container.addView(cbFilter)

        MaterialAlertDialogBuilder(this)
            .setTitle("批量追加词库（自动去重）")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("导入并保存") { _, _ ->
                val raw = etInput.text?.toString().orEmpty()
                val filterBasic = cbFilter.isChecked
                if (raw.isBlank()) {
                    toast("请先粘贴词条内容")
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val sum = withContext(Dispatchers.IO) {
                        localDb.importRawVocabulary(
                            rawContent = raw,
                            enforceBasicBlacklist = filterBasic,
                            dateKey = prefs.todayKey(),
                            todayEpochDay = prefs.todayEpochDay(),
                            dailyLimit = currentSettings.dailyLimit,
                        )
                    }
                    toast("已新增 ${sum.addedCount} 词（去重 ${sum.skippedDuplicateCount}，过滤基础词 ${sum.skippedBasicCount}），共 ${sum.totalInDb} 词")
                    refreshAll(forceWidgetSync = true)
                }
            }
            .show()
    }

    private fun applySettingsToUi(s: WidgetSettings) {
        val modeChip = if (s.sourceMode == DataSourceMode.ANKIDROID) R.id.chip_mode_anki else R.id.chip_mode_local
        if (binding.cgSourceMode.checkedChipId != modeChip) {
            binding.cgSourceMode.check(modeChip)
        }

        binding.sliderDailyLimit.value = s.dailyLimit.toFloat().coerceIn(5f, 200f)
        binding.tvDailyLimitValue.text = "${s.dailyLimit} 词 / 天"

        val pageSizeChipId = when (s.pageSize) {
            3 -> R.id.chip_size_3
            4 -> R.id.chip_size_4
            6 -> R.id.chip_size_6
            8 -> R.id.chip_size_8
            else -> R.id.chip_size_5
        }
        if (binding.cgPageSize.checkedChipId != pageSizeChipId) {
            binding.cgPageSize.check(pageSizeChipId)
        }

        binding.swHideMeaning.isChecked = s.defaultHideMeaning
        binding.swAutoSpeak.isChecked = s.autoSpeakOnReveal

        val accentChipId = if (s.accent == AccentPreset.UK) R.id.chip_accent_uk else R.id.chip_accent_us
        if (binding.cgAccent.checkedChipId != accentChipId) {
            binding.cgAccent.check(accentChipId)
        }

        val themeChipId = when (s.theme) {
            WidgetTheme.DARK_FROST -> R.id.chip_theme_frost
            WidgetTheme.PURE_BLACK -> R.id.chip_theme_black
            WidgetTheme.GLASS -> R.id.chip_theme_glass
            WidgetTheme.LIGHT -> R.id.chip_theme_light
        }
        if (binding.cgTheme.checkedChipId != themeChipId) {
            binding.cgTheme.check(themeChipId)
        }

        val fontChipId = when (s.fontScale) {
            FontScalePreset.COMPACT -> R.id.chip_font_compact
            FontScalePreset.STANDARD -> R.id.chip_font_standard
            FontScalePreset.LARGE -> R.id.chip_font_large
        }
        if (binding.cgFont.checkedChipId != fontChipId) {
            binding.cgFont.check(fontChipId)
        }
    }

    private fun renderDeckRadioGroup(decks: List<DeckInfo>) {
        binding.rgDecks.setOnCheckedChangeListener(null)
        binding.rgDecks.removeAllViews()
        if (decks.isEmpty()) return

        if (currentSettings.deckId <= 0L) {
            val pick = decks.firstOrNull { it.totalDue > 0 } ?: decks.first()
            currentSettings = currentSettings.copy(deckId = pick.id, deckName = pick.name)
            prefs.saveSettings(currentSettings)
        }

        decks.forEachIndexed { idx, deck ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                tag = deck
                text = "${deck.name}   (新 ${deck.newCount} · 学 ${deck.learnCount} · 复习 ${deck.reviewCount})"
                setTextColor(Color.parseColor("#E2E8F0"))
                buttonTintList = ColorStateList.valueOf(Color.parseColor("#3B82F6"))
                textSize = 14f
                setPadding(12, 14, 12, 14)
            }
            binding.rgDecks.addView(rb)
            if (deck.id == currentSettings.deckId || (currentSettings.deckId <= 0L && idx == 0)) {
                rb.isChecked = true
            }
        }

        binding.rgDecks.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId) ?: return@setOnCheckedChangeListener
            val deck = rb.tag as? DeckInfo ?: return@setOnCheckedChangeListener
            currentSettings = currentSettings.copy(deckId = deck.id, deckName = deck.name)
            prefs.saveSettings(currentSettings)
            prefs.clearSession()
            Anki5WidgetProvider.triggerRefresh(this, forceFetch = true)
            toast("已切换牌组：${deck.name}")
        }
    }

    private fun showVocabExplorerDialog() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }

        val btnStartPractice = MaterialButton(this).apply {
            text = "▶ 开始易错本专项闪卡复习（不占每日名额）"
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(Color.parseColor("#3B82F6"))
            cornerRadius = 32
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 16 }
        }

        val etSearch = EditText(this).apply {
            hint = "搜索 8,000 词（英文或中文）· 留空查看易错与已学词"
            setSingleLine(true)
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
        }

        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 12, 0, 12)
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                760
            )
            addView(listContainer)
        }

        fun loadItems(q: String) {
            lifecycleScope.launch {
                val items = withContext(Dispatchers.IO) { localDb.searchOrListDifficult(q, 35) }
                listContainer.removeAllViews()
                if (items.isEmpty()) {
                    listContainer.addView(
                        TextView(this@MainActivity).apply {
                            text = if (q.isBlank()) "还没有已学记录，先在桌面背几个词吧" else "未找到匹配「$q」的词条"
                            setTextColor(Color.parseColor("#94A3B8"))
                            setPadding(8, 24, 8, 24)
                        }
                    )
                    return@launch
                }
                for (rec in items) {
                    val row = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(18, 14, 18, 14)
                        setBackgroundResource(R.drawable.bg_stat_tile)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = 10 }
                        setOnClickListener {
                            WordSpeaker.speak(this@MainActivity, rec.word, currentSettings.accent, forceReplay = true)
                        }
                    }
                    val meta = if (rec.status.code != 0) {
                        val dStr = String.format(java.util.Locale.US, "%.1f", rec.difficulty)
                        " · 难度 $dStr · 间隔 ${rec.intervalDays}d" + if (rec.lapseCount > 0) " · 错 ${rec.lapseCount}次" else ""
                    } else {
                        " · 未学"
                    }
                    row.addView(
                        TextView(this@MainActivity).apply {
                            text = "${rec.word}  ${rec.phonetic}  🔊"
                            setTextColor(Color.parseColor("#F8FAFC"))
                            textSize = 15.5f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                        }
                    )
                    row.addView(
                        TextView(this@MainActivity).apply {
                            text = "${rec.pos} ${rec.meaning}$meta".trim()
                            setTextColor(Color.parseColor("#CBD5E1"))
                            textSize = 13f
                            setPadding(0, 4, 0, 0)
                        }
                    )
                    listContainer.addView(row)
                }
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                loadItems(s?.toString().orEmpty())
            }
        })

        root.addView(btnStartPractice)
        root.addView(etSearch)
        root.addView(scroll)
        loadItems("")

        val explorerDialog = MaterialAlertDialogBuilder(this)
            .setTitle("易错本 & 8,000 词速查（点词发音）")
            .setView(root)
            .setPositiveButton("关闭", null)
            .show()

        btnStartPractice.setOnClickListener {
            explorerDialog.dismiss()
            showMistakeFlashcardDialog()
        }
    }

    private fun showMistakeFlashcardDialog() {
        lifecycleScope.launch {
            val (cards, isGenuineMistakes) = withContext(Dispatchers.IO) {
                localDb.queryMistakeDeckForPractice(50)
            }
            if (cards.isEmpty()) {
                toast("还没有已学词条，先在桌面小组件背几个词再来专项巩固吧")
                return@launch
            }

            val queue = cards.toMutableList()
            val totalInitial = queue.size
            var clearedCount = 0
            var revealed = false

            val root = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 28, 48, 20)
            }

            val tvMeta = TextView(this@MainActivity).apply {
                textSize = 12.5f
                setTextColor(Color.parseColor("#93C5FD"))
                gravity = Gravity.CENTER_HORIZONTAL
            }

            val cardBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(36, 44, 36, 44)
                setBackgroundResource(R.drawable.widget_row_bg_expanded_dark)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 16; bottomMargin = 20 }
            }

            val topWordRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            val tvWord = TextView(this@MainActivity).apply {
                textSize = 28f
                setTextColor(Color.parseColor("#F8FAFC"))
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val btnSpeak = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_volume)
                setBackgroundResource(R.drawable.bg_btn_speak)
                setPadding(16, 16, 16, 16)
                layoutParams = LinearLayout.LayoutParams(96, 96).apply { marginStart = 20 }
            }
            topWordRow.addView(tvWord)
            topWordRow.addView(btnSpeak)

            val tvPhonetic = TextView(this@MainActivity).apply {
                textSize = 14f
                setTextColor(Color.parseColor("#7B8DA6"))
                setPadding(0, 6, 0, 0)
            }

            val divider = ImageView(this@MainActivity).apply {
                setBackgroundResource(R.drawable.bg_divider_fade)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    2
                ).apply { topMargin = 22; bottomMargin = 18 }
                visibility = View.GONE
            }

            val tvMeaning = TextView(this@MainActivity).apply {
                textSize = 17f
                setTextColor(Color.parseColor("#E0F2FE"))
                gravity = Gravity.CENTER_HORIZONTAL
                visibility = View.GONE
            }

            val tvExample = TextView(this@MainActivity).apply {
                textSize = 14f
                setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, 12, 0, 0)
                visibility = View.GONE
            }

            val tvHint = TextView(this@MainActivity).apply {
                text = "轻触卡片查看释义并听标准发音"
                textSize = 12.5f
                setTextColor(Color.parseColor("#64748B"))
                setPadding(0, 22, 0, 0)
            }

            cardBox.addView(topWordRow)
            cardBox.addView(tvPhonetic)
            cardBox.addView(divider)
            cardBox.addView(tvMeaning)
            cardBox.addView(tvExample)
            cardBox.addView(tvHint)

            val btnRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnAgain = MaterialButton(this@MainActivity).apply {
                text = "× 没记住（回炉）"
                setTextColor(Color.parseColor("#FDA4AF"))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#24F43F5E"))
                cornerRadius = 30
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 12
                }
            }
            val btnKnown = MaterialButton(this@MainActivity).apply {
                text = "✓ 已记住（巩固）"
                setTextColor(Color.parseColor("#34D399"))
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2410B981"))
                cornerRadius = 30
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            btnRow.addView(btnAgain)
            btnRow.addView(btnKnown)

            root.addView(tvMeta)
            root.addView(cardBox)
            root.addView(btnRow)

            val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(if (isGenuineMistakes) "易错本专项闪卡复习" else "已学词巩固闪卡")
                .setView(root)
                .setNegativeButton("退出复习") { _, _ -> refreshAll(forceWidgetSync = false) }
                .show()

            fun renderCurrent() {
                if (queue.isEmpty()) {
                    tvMeta.text = "本轮专项复习已完成"
                    tvWord.text = "✓ 全部巩固完毕"
                    tvWord.setTextColor(Color.parseColor("#34D399"))
                    btnSpeak.visibility = View.GONE
                    tvPhonetic.visibility = View.GONE
                    divider.visibility = View.GONE
                    tvMeaning.visibility = View.VISIBLE
                    tvMeaning.text = "本轮共攻克 $clearedCount 个难点词，FSRS 记忆曲线已同步更新"
                    tvExample.visibility = View.GONE
                    tvHint.visibility = View.GONE
                    btnRow.visibility = View.GONE
                    refreshAll(forceWidgetSync = false)
                    return
                }
                val cur = queue.first()
                revealed = false
                val dStr = String.format(java.util.Locale.US, "%.1f", cur.difficulty)
                val lapseTag = if (cur.lapseCount > 0) " · 曾错 ${cur.lapseCount} 次" else ""
                tvMeta.text = "已攻克 $clearedCount / $totalInitial  ·  FSRS 难度 $dStr$lapseTag  ·  不占每日名额"

                tvWord.text = cur.word
                tvWord.setTextColor(Color.parseColor("#F8FAFC"))
                btnSpeak.visibility = View.VISIBLE
                tvPhonetic.visibility = if (cur.phonetic.isNotBlank()) View.VISIBLE else View.GONE
                tvPhonetic.text = cur.phonetic
                divider.visibility = View.GONE
                tvMeaning.visibility = View.GONE
                tvExample.visibility = View.GONE
                tvHint.visibility = View.VISIBLE

                cardBox.alpha = 0f
                cardBox.translationX = 28f
                cardBox.animate().alpha(1f).translationX(0f).setDuration(200L).start()

                if (currentSettings.autoSpeakOnReveal) {
                    WordSpeaker.prefetch(this@MainActivity, queue.take(3).map { it.word }, currentSettings.accent)
                }
            }

            fun revealCurrent() {
                val cur = queue.firstOrNull() ?: return
                WordSpeaker.speak(this@MainActivity, cur.word, currentSettings.accent, forceReplay = true)
                if (revealed) return
                revealed = true
                tvHint.visibility = View.GONE
                divider.visibility = View.VISIBLE
                tvMeaning.text = "${cur.pos} ${cur.meaning}".trim()
                tvMeaning.visibility = View.VISIBLE
                tvMeaning.alpha = 0f
                tvMeaning.animate().alpha(1f).setDuration(180L).start()
                if (cur.exampleEn.isNotBlank()) {
                    tvExample.text = if (cur.exampleZh.isNotBlank()) "${cur.exampleEn}\n${cur.exampleZh}" else cur.exampleEn
                    tvExample.visibility = View.VISIBLE
                    tvExample.alpha = 0f
                    tvExample.animate().alpha(1f).setDuration(220L).start()
                } else {
                    tvExample.visibility = View.GONE
                }
            }

            cardBox.setOnClickListener { revealCurrent() }
            btnSpeak.setOnClickListener {
                queue.firstOrNull()?.let {
                    WordSpeaker.speak(this@MainActivity, it.word, currentSettings.accent, forceReplay = true)
                }
            }

            btnAgain.setOnClickListener {
                val cur = queue.removeFirstOrNull() ?: return@setOnClickListener
                lifecycleScope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        localDb.applyMistakePracticeRating(cur.id, remembered = false, todayEpochDay = prefs.todayEpochDay())
                    } ?: cur
                    queue.add(updated) // Move back to tail for reinforcement
                    renderCurrent()
                }
            }

            btnKnown.setOnClickListener {
                val cur = queue.removeFirstOrNull() ?: return@setOnClickListener
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        localDb.applyMistakePracticeRating(cur.id, remembered = true, todayEpochDay = prefs.todayEpochDay())
                    }
                    clearedCount++
                    renderCurrent()
                }
            }

            renderCurrent()
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
