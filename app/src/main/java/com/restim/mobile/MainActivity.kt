package com.restim.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.restim.mobile.ble.BleDeviceEntry
import com.restim.mobile.ble.BleFocStimLink
import com.restim.mobile.engine.ConnectionMode
import com.restim.mobile.engine.DeviceConfig
import com.restim.mobile.engine.DeviceMode
import com.restim.mobile.engine.EngineListener
import com.restim.mobile.engine.EngineState
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.engine.UiSnapshot
import com.restim.mobile.sensor.PressureSource
import com.restim.mobile.ui.ABPanelBuilder
import com.restim.mobile.ui.CustomFourPhasePatternEditor
import com.restim.mobile.ui.DeviceStatsPanel
import com.restim.mobile.ui.EditNumberRow
import com.restim.mobile.ui.FourPhaseView
import com.restim.mobile.ui.Palette
import com.restim.mobile.ui.Panel
import com.restim.mobile.ui.PulsePanelBuilder
import com.restim.mobile.ui.RandomPatternSelector
import com.restim.mobile.ui.SliderRow
import com.restim.mobile.ui.ThreePhaseView
import com.restim.mobile.ui.VolumeBarView
import com.restim.mobile.ui.buildConnectionPanel
import com.restim.mobile.ui.buildDetailsPanel
import com.restim.mobile.ui.buildFourPhaseCalibrationPanel
import com.restim.mobile.ui.buildFunscriptPanel
import com.restim.mobile.ui.buildSensorsPanel
import com.restim.mobile.ui.buildThreePhaseCalibrationPanel
import com.restim.mobile.ui.buildVolumePanel
import com.restim.mobile.ui.dpPx
import com.restim.mobile.ui.horizontalLayout
import com.restim.mobile.ui.makeCard
import com.restim.mobile.ui.roundedBg
import com.restim.mobile.ui.textView
import com.restim.mobile.ui.verticalLayout
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var engine: RestimEngine

    private lateinit var statusText: TextView
    private lateinit var startButton: Button
    private lateinit var batteryChip: TextView
    private lateinit var volumeChip: TextView
    private lateinit var threeView: ThreePhaseView
    private lateinit var fourView: FourPhaseView
    private lateinit var patternSpinner: Spinner
    private lateinit var customPatternRow: LinearLayout
    private lateinit var velocityRow: SliderRow
    private lateinit var volumeBar: VolumeBarView
    private lateinit var volumeRow: SliderRow
    private lateinit var statsPanel: DeviceStatsPanel
    private lateinit var tabBar: LinearLayout
    private lateinit var tabPanelContainer: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var liveContainer: LinearLayout
    private lateinit var scrollView: ScrollView

    private var panels: MutableList<Panel?> = mutableListOf()
    private var panelTitles: List<Int> = emptyList()
    private var panelBuilders: List<() -> Panel> = emptyList()
    private var selectedTab = 0
    private var builtMode: DeviceMode? = null
    private var pulsePanelBuilder: PulsePanelBuilder? = null
    private var lastSnapshot: UiSnapshot? = null
    private var currentState: EngineState = EngineState.IDLE
    private var lastStartButtonRunning: Boolean? = null
    private var lastStatusText: String? = null
    private var lastBatteryChipText: String? = null
    private var lastVolumeChipText: String? = null
    private var suppressPatternCallback = false
    private var lastSnapshotPatternIndex = -1
    private var pendingBleAction: (() -> Unit)? = null
    private var pendingBleDenied: (() -> Unit)? = null
    private var pendingWifiAction: (() -> Unit)? = null
    private var pendingWifiDenied: (() -> Unit)? = null
    private var pendingFunscriptConvertMode: Int = 0
    private var pendingFunscriptConvertProbability: Double = 0.1

    override fun attachBaseContext(newBase: Context) {
        val lang = newBase.getSharedPreferences(RestimEngine.PREFS_NAME, Context.MODE_PRIVATE)
            .getString("language", "zh") ?: "zh"
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = (application as RestimApplication).engine
        window.decorView.setBackgroundColor(Palette.BG)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        engine.addListener(engineListener)
        engine.requestSnapshotNow()
        // 若上次选择了灵猫压力源，回到前台时确保 BLE 已启动（必要时申请权限）
        if (engine.pressureSource == PressureSource.CIVET) {
            selectPressureSource(PressureSource.CIVET)
        }
    }

    override fun onPause() {
        engine.saveSoon()
        engine.removeListener(engineListener)
        super.onPause()
    }

    private val engineListener = object : EngineListener {
        override fun onSnapshot(snapshot: UiSnapshot) {
            render(snapshot)
        }

        override fun onConfigChanged() {
            rebuildPanels()
            rebuildPatternSpinner()
            updateVisualMode()
            engine.selectPattern(0)
        }
    }

    // ---------------- 界面搭建 ----------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }

        // 标题栏
        val titleBar = horizontalLayout().apply {
            setPadding(dpPx(10f), dpPx(6f), dpPx(8f), dpPx(2f))
        }
        titleBar.addView(
            textView("Restim", 19f, true, Palette.PRIMARY),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        val langButton = Button(this).apply {
            text = getString(R.string.lang_switch)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            minWidth = dpPx(48f)
            minimumWidth = dpPx(48f)
            setPadding(dpPx(6f), 0, dpPx(6f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dpPx(36f)
            )
            setOnClickListener { toggleLanguage() }
        }
        val settingsButton = Button(this).apply {
            text = getString(R.string.settings)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            isAllCaps = false
            setPadding(dpPx(8f), 0, dpPx(8f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dpPx(36f)
            ).apply { setMargins(dpPx(4f), 0, 0, 0) }
            setOnClickListener {
                if (currentState != EngineState.IDLE) engine.stop()
                openConfigDialog()
            }
        }
        titleBar.addView(langButton)
        titleBar.addView(settingsButton)
        root.addView(titleBar)

        // 开始/停止 + 状态
        val actionBar = horizontalLayout().apply {
            setPadding(dpPx(10f), dpPx(2f), dpPx(10f), dpPx(4f))
        }
        startButton = Button(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isAllCaps = false
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(dpPx(112f), dpPx(44f))
            setOnClickListener { onStartStopClicked() }
        }
        actionBar.addView(startButton)
        statusText = textView("", 13f, false, Palette.TEXT_DIM).apply {
            setPadding(dpPx(10f), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        actionBar.addView(statusText)
        root.addView(actionBar)

        // 电量 / 设备音量状态条
        val chipBar = horizontalLayout().apply {
            setPadding(dpPx(10f), 0, dpPx(10f), dpPx(2f))
        }
        batteryChip = makeChip()
        volumeChip = makeChip()
        chipBar.addView(batteryChip)
        chipBar.addView(volumeChip, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dpPx(6f), 0, 0, 0) })
        root.addView(chipBar)

        // 标签栏固定在顶部，便于滚动后仍能快速切换
        val tabScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dpPx(8f), dpPx(4f), dpPx(8f), dpPx(2f)) }
        }
        tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabScroll.addView(tabBar)
        root.addView(tabScroll)

        // 滚动内容
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        content = verticalLayout().apply {
            setPadding(0, dpPx(2f), 0, dpPx(12f))
        }
        scrollView.addView(content)
        root.addView(scrollView)

        // 实时控制区（相位图/图案/音量/设备统计），在“传感器设置”“详情”等独立标签页中隐藏
        liveContainer = verticalLayout()

        // 相位图卡片
        val visualCard = makeCard(null).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val screenWidth = resources.displayMetrics.widthPixels
        val visualSize = minOf(screenWidth - dpPx(48f), dpPx(270f)).coerceAtLeast(dpPx(180f))
        val visualHolder = FrameLayout(this)
        visualHolder.layoutParams = LinearLayout.LayoutParams(visualSize, visualSize)
        threeView = ThreePhaseView(this).apply {
            labelA = getString(R.string.phase_label_a)
            labelLeft = getString(R.string.phase_label_left)
            labelRight = getString(R.string.phase_label_right)
            layoutParams = FrameLayout.LayoutParams(visualSize, visualSize)
            onTouchPhase = { a, b, pressed -> engine.touchThree(a, b, pressed) }
        }
        fourView = FourPhaseView(this).apply {
            layoutParams = FrameLayout.LayoutParams(visualSize, visualSize)
            onTouchAll = { a, b, c, d -> engine.touchFourAll(a, b, c, d) }
            onTouchElectrode = { idx, v, press -> engine.touchFourElectrode(idx, v, press) }
            updateData(doubleArrayOf(1.0, 1.0, 1.0, 1.0))
        }
        visualHolder.addView(threeView)
        visualHolder.addView(fourView)
        visualCard.addView(visualHolder)
        liveContainer.addView(visualCard)

        // 图案 + 速度
        val patternCard = makeCard(null)
        val patternRow = horizontalLayout()
        patternRow.addView(
            textView(getString(R.string.pattern_generator), 13f),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        patternSpinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dpPx(42f), 1f)
            setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (!suppressPatternCallback) engine.selectPattern(position)
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            })
        }
        patternRow.addView(patternSpinner)
        patternCard.addView(patternRow)

        // 四相自定义图案队列入口（仅四相模式显示）
        customPatternRow = horizontalLayout().apply {
            setPadding(0, dpPx(4f), 0, 0)
        }
        val customPatternButton = Button(this).apply {
            text = getString(R.string.custom_pattern_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpPx(40f)
            )
            setOnClickListener {
                CustomFourPhasePatternEditor.show(this@MainActivity, engine) {
                    rebuildPatternSpinner()
                }
            }
        }
        customPatternRow.addView(customPatternButton)
        patternCard.addView(customPatternRow)

        // 播放类型 / 播放时间
        fun patternRadio(textRes: Int): RadioButton = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(textRes)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Palette.TEXT)
        }
        val rbPlayFixed = patternRadio(R.string.pattern_play_mode_fixed)
        val rbPlayLoop = patternRadio(R.string.pattern_play_mode_loop)
        val rbPlayRandom = patternRadio(R.string.pattern_play_mode_random)
        val playModeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbPlayFixed)
            addView(rbPlayLoop)
            addView(rbPlayRandom)
        }
        when (engine.patternPlayMode) {
            1 -> rbPlayLoop.isChecked = true
            2 -> rbPlayRandom.isChecked = true
            else -> rbPlayFixed.isChecked = true
        }
        val playModeRow = horizontalLayout()
        playModeRow.addView(
            textView(getString(R.string.pattern_play_mode), 13f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        playModeRow.addView(playModeGroup)
        patternCard.addView(playModeRow)

        // 随机模式：选择参与随机的图案
        val randomSelectionRow = horizontalLayout().apply {
            setPadding(0, dpPx(4f), 0, 0)
        }
        val randomSelectionButton = Button(this).apply {
            text = getString(R.string.random_patterns_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpPx(40f)
            )
            setOnClickListener {
                RandomPatternSelector.show(this@MainActivity, engine)
            }
        }
        randomSelectionRow.addView(randomSelectionButton)
        patternCard.addView(randomSelectionRow)

        val durationSection = verticalLayout()
        val rbDurFixed = patternRadio(R.string.pattern_duration_type_fixed)
        val rbDurRandom = patternRadio(R.string.pattern_duration_type_random)
        val durationTypeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbDurFixed)
            addView(rbDurRandom)
        }
        if (engine.patternDurationType == 1) rbDurRandom.isChecked = true else rbDurFixed.isChecked = true
        val durationTypeRow = horizontalLayout()
        durationTypeRow.addView(
            textView(getString(R.string.pattern_duration_type), 13f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        durationTypeRow.addView(durationTypeGroup)
        durationSection.addView(durationTypeRow)

        val fixedDurationRow = EditNumberRow(
            this, getString(R.string.pattern_duration_fixed), engine.patternDurationFixed, "s", 0
        ) { v -> engine.setPatternDurationFixed(v) }
        val minDurationRow = EditNumberRow(
            this, getString(R.string.pattern_duration_min), engine.patternDurationMin, "s", 0
        ) { v -> engine.setPatternDurationMin(v) }
        val maxDurationRow = EditNumberRow(
            this, getString(R.string.pattern_duration_max), engine.patternDurationMax, "s", 0
        ) { v -> engine.setPatternDurationMax(v) }
        durationSection.addView(fixedDurationRow)
        durationSection.addView(minDurationRow)
        durationSection.addView(maxDurationRow)
        patternCard.addView(durationSection)

        fun updatePlaybackVisibility() {
            val mode = when (playModeGroup.checkedRadioButtonId) {
                rbPlayLoop.id -> 1
                rbPlayRandom.id -> 2
                else -> 0
            }
            durationSection.visibility = if (mode == 0) View.GONE else View.VISIBLE
            randomSelectionRow.visibility = if (mode == 2) View.VISIBLE else View.GONE
            val randomDuration = durationTypeGroup.checkedRadioButtonId == rbDurRandom.id
            fixedDurationRow.visibility = if (randomDuration) View.GONE else View.VISIBLE
            minDurationRow.visibility = if (randomDuration) View.VISIBLE else View.GONE
            maxDurationRow.visibility = if (randomDuration) View.VISIBLE else View.GONE
        }
        playModeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                rbPlayLoop.id -> 1
                rbPlayRandom.id -> 2
                else -> 0
            }
            engine.setPatternPlayMode(mode)
            updatePlaybackVisibility()
        }
        durationTypeGroup.setOnCheckedChangeListener { _, checkedId ->
            engine.setPatternDurationType(if (checkedId == rbDurRandom.id) 1 else 0)
            updatePlaybackVisibility()
        }
        updatePlaybackVisibility()

        velocityRow = SliderRow(
            this, getString(R.string.velocity), 0.0, 99.9, 0.1, 1, "",
            engine.velocity,
            onChange = { v -> engine.setVelocity(v) },
        )
        patternCard.addView(velocityRow)
        liveContainer.addView(patternCard)

        // 主音量（仅在实时控制区显示，不在独立标签页中）
        volumeBar = VolumeBarView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dpPx(38f)
            )
            onMasterChanged = { v -> engine.update { engine.volume.setMasterVolumePercent(v) } }
        }
        liveContainer.addView(volumeBar)

        volumeRow = SliderRow(
            this, getString(R.string.volume_percent), 0.0, 100.0, 0.1, 2, " %",
            engine.volume.masterVolumePercent,
            onChange = { v -> engine.update { engine.volume.setMasterVolumePercent(v) } },
        )

        // 设备统计
        statsPanel = DeviceStatsPanel(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dpPx(8f), dpPx(4f), dpPx(8f), dpPx(4f)) }
        }
        liveContainer.addView(statsPanel)
        content.addView(liveContainer)

        // 当前标签页内容
        tabPanelContainer = verticalLayout()
        content.addView(tabPanelContainer)

        setContentView(root)

        rebuildPanels()
        rebuildPatternSpinner()
        updateVisualMode()
        renderInitial()
    }

    private fun makeChip(): TextView {
        return textView("", 12f, false, Palette.TEXT).apply {
            setPadding(dpPx(8f), dpPx(3f), dpPx(8f), dpPx(3f))
            background = roundedBg(0xFFE3E7EB.toInt(), 5f)
        }
    }

    private fun renderInitial() {
        val snap = lastSnapshot
        if (snap == null) {
            currentState = EngineState.IDLE
            startButton.text = getString(R.string.start)
            startButton.backgroundTintList = ColorStateList.valueOf(Palette.GREEN)
            startButton.setTextColor(0xFFFFFFFF.toInt())
            statusText.text = getString(R.string.status_idle)
            batteryChip.text = getString(R.string.battery_none)
            volumeChip.text = getString(R.string.device_volume_none)
        }
    }

    // ---------------- 标签页与模式 ----------------

    /**
     * 只注册标签标题和延迟构建器，首次进入某个标签页时才真正构建其界面，
     * 避免启动时在主线程一次性创建全部面板（尤其是传感器页的折线图等）。
     */
    private fun rebuildPanels() {
        val mode = engine.config.mode
        builtMode = mode
        val ctx = this
        val builders = ArrayList<Pair<Int, () -> Panel>>()
        val buildPulse: () -> Panel = {
            val builder = PulsePanelBuilder(ctx, engine)
            pulsePanelBuilder = builder
            builder.panel
        }
        val buildVolume: () -> Panel = {
            buildVolumePanel(ctx, engine) { enabled -> pulsePanelBuilder?.setBurstGapEnabled(enabled) }
        }
        val buildSensors: () -> Panel = {
            buildSensorsPanel(ctx, engine) { source -> selectPressureSource(source) }
        }
        val buildConnection: () -> Panel = {
            buildConnectionPanel(
                ctx, engine, ::onBleScanClicked, { engine.stopBleScan() }, ::onBleDeviceSelected, ::onWifiScanClicked,
                { action -> runWithWifiScanPermission(action) },
            )
        }
        val buildFunscript: () -> Panel = {
            buildFunscriptPanel(
                ctx, engine, ::launchFunscriptFilePicker, ::launchFunscriptConvertTree, ::launchFunscriptSaveTree
            )
        }
        when (mode) {
            DeviceMode.THREE_PHASE -> {
                builders.add(R.string.tab_calib_3 to { buildThreePhaseCalibrationPanel(ctx, engine) })
                builders.add(R.string.tab_pulse to buildPulse)
                builders.add(R.string.tab_volume to buildVolume)
                builders.add(R.string.tab_sensors to buildSensors)
                builders.add(R.string.tab_funscript to buildFunscript)
                builders.add(R.string.tab_details to { buildDetailsPanel(ctx, engine) })
                builders.add(R.string.tab_connection to buildConnection)
            }
            DeviceMode.FOUR_PHASE -> {
                builders.add(R.string.tab_calib_4 to { buildFourPhaseCalibrationPanel(ctx, engine) })
                builders.add(R.string.tab_pulse to buildPulse)
                builders.add(R.string.tab_volume to buildVolume)
                builders.add(R.string.tab_sensors to buildSensors)
                builders.add(R.string.tab_funscript to buildFunscript)
                builders.add(R.string.tab_details to { buildDetailsPanel(ctx, engine) })
                builders.add(R.string.tab_connection to buildConnection)
            }
            DeviceMode.AB_TEST -> {
                builders.add(R.string.tab_calib_3 to { buildThreePhaseCalibrationPanel(ctx, engine) })
                builders.add(R.string.tab_ab to { ABPanelBuilder(ctx, engine).panel })
                builders.add(R.string.tab_volume to buildVolume)
                builders.add(R.string.tab_sensors to buildSensors)
                builders.add(R.string.tab_funscript to buildFunscript)
                builders.add(R.string.tab_connection to buildConnection)
            }
        }
        pulsePanelBuilder = null
        panelTitles = builders.map { it.first }
        panelBuilders = builders.map { it.second }
        panels = MutableList(builders.size) { null }

        tabBar.removeAllViews()
        tabPanelContainer.removeAllViews()
        selectedTab = 0
        for ((index, titleRes) in panelTitles.withIndex()) {
            val tab = textView(getString(titleRes), 14f, false, Palette.TEXT_DIM).apply {
                setPadding(dpPx(10f), dpPx(6f), dpPx(10f), dpPx(6f))
                setOnClickListener { selectTab(index) }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, dpPx(4f), 0) }
            }
            tabBar.addView(tab)
        }
        ensurePanelBuilt(selectedTab)
        applyTabVisibility()
    }

    /** 首次切换到某标签页时才创建对应面板界面。 */
    private fun ensurePanelBuilt(index: Int) {
        if (index !in panelBuilders.indices) return
        if (panels[index] != null) return
        val panel = panelBuilders[index]()
        panels[index] = panel
        tabPanelContainer.addView(panel.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        panel.view.visibility = if (index == selectedTab) View.VISIBLE else View.GONE
    }

    private fun selectTab(index: Int) {
        if (index !in panelTitles.indices) return
        selectedTab = index
        ensurePanelBuilt(index)
        applyTabVisibility()
        scrollView.scrollTo(0, 0)
    }

    /** 切换标签页内容；独立标签页（传感器设置、详情）隐藏实时控制区，只显示自身内容。 */
    private fun applyTabVisibility() {
        val standalone = panels.getOrNull(selectedTab)?.standalone == true
        liveContainer.visibility = if (standalone) View.GONE else View.VISIBLE
        for (i in panels.indices) {
            panels[i]?.view?.visibility = if (i == selectedTab) View.VISIBLE else View.GONE
        }
        updateTabStyle()
    }

    private fun updateTabStyle() {
        for (i in 0 until tabBar.childCount) {
            val tab = tabBar.getChildAt(i) as? TextView ?: continue
            val selected = i == selectedTab
            tab.setTextColor(if (selected) 0xFFFFFFFF.toInt() else Palette.TEXT_DIM)
            tab.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            tab.background = if (selected) roundedBg(Palette.PRIMARY, 16f) else null
        }
    }

    private fun rebuildPatternSpinner() {
        val mode = engine.config.mode
        val names: List<String> = if (mode == DeviceMode.FOUR_PHASE) {
            engine.motion4.patterns.map { it.name }
        } else {
            engine.motion3.patterns.map { it.name }
        }
        val currentIndex = if (mode == DeviceMode.FOUR_PHASE) {
            engine.motion4.patternIndex
        } else {
            engine.motion3.patternIndex
        }
        suppressPatternCallback = true
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        patternSpinner.adapter = adapter
        patternSpinner.setSelection(currentIndex.coerceIn(0, (names.size - 1).coerceAtLeast(0)))
        lastSnapshotPatternIndex = -1
        suppressPatternCallback = false
    }

    private fun updateVisualMode() {
        val four = engine.config.mode == DeviceMode.FOUR_PHASE
        threeView.visibility = if (four) View.GONE else View.VISIBLE
        fourView.visibility = if (four) View.VISIBLE else View.GONE
        customPatternRow.visibility = if (four) View.VISIBLE else View.GONE
    }

    // ---------------- 快照渲染 ----------------

    private fun render(snapshot: UiSnapshot) {
        lastSnapshot = snapshot
        currentState = snapshot.state

        if (snapshot.mode != builtMode) {
            rebuildPanels()
            rebuildPatternSpinner()
            updateVisualMode()
        }

        // 图案自动切换时同步下拉框显示
        if (snapshot.patternIndex != lastSnapshotPatternIndex &&
            snapshot.patternIndex in 0 until patternSpinner.count
        ) {
            lastSnapshotPatternIndex = snapshot.patternIndex
            suppressPatternCallback = true
            patternSpinner.setSelection(snapshot.patternIndex)
            suppressPatternCallback = false
        }

        // 状态文字
        val status = when (snapshot.state) {
            EngineState.IDLE -> {
                val err = snapshot.errorDetail
                when {
                    !err.isNullOrEmpty() -> getString(R.string.status_error_fmt, err)
                    snapshot.connectionMode == ConnectionMode.BLE &&
                        snapshot.bleState == BleFocStimLink.STATE_CONNECTED ->
                        getString(R.string.status_ble_idle)
                    else -> getString(R.string.status_idle)
                }
            }
            EngineState.CONNECTING -> getString(R.string.status_connecting)
            EngineState.STARTING -> getString(R.string.status_starting)
            EngineState.RUNNING -> getString(R.string.status_running)
        }
        // 只在内容变化时更新文本/按钮，避免每秒 30 次无意义的布局与重绘
        if (status != lastStatusText) {
            lastStatusText = status
            statusText.text = status
            if (snapshot.state == EngineState.IDLE && !snapshot.errorDetail.isNullOrEmpty()) {
                Log.e("MainActivity", "status error: ${snapshot.errorDetail}")
            }
        }

        // 开始/停止按钮
        val running = snapshot.state != EngineState.IDLE
        if (running != lastStartButtonRunning) {
            lastStartButtonRunning = running
            startButton.text = getString(if (running) R.string.stop else R.string.start)
            startButton.backgroundTintList = ColorStateList.valueOf(if (running) Palette.RED else Palette.GREEN)
            startButton.setTextColor(0xFFFFFFFF.toInt())
        }

        // 电量/音量
        val batteryText = snapshot.batteryPercent?.let { getString(R.string.battery_fmt, it) }
            ?: getString(R.string.battery_none)
        if (batteryText != lastBatteryChipText) {
            lastBatteryChipText = batteryText
            batteryChip.text = batteryText
        }
        val volumeChipText = snapshot.deviceVolumePercent?.let { getString(R.string.device_volume_fmt, it) }
            ?: getString(R.string.device_volume_none)
        if (volumeChipText != lastVolumeChipText) {
            lastVolumeChipText = volumeChipText
            volumeChip.text = volumeChipText
        }

        // 实时控制区只在可见时更新（独立标签页下隐藏）
        if (liveContainer.visibility == View.VISIBLE) {
            // 相位图 / 四相图
            if (snapshot.mode == DeviceMode.FOUR_PHASE) {
                fourView.updateData(snapshot.intensities)
            } else {
                threeView.updateData(snapshot.displayAlpha, snapshot.displayBeta, snapshot.displayPath, snapshot.transform)
            }

            // 音量控件
            volumeBar.updateData(snapshot.effectiveVolumePercent, snapshot.masterVolumePercent)
            volumeRow.setValueExternal(snapshot.masterVolumePercent)

            // 设备统计
            statsPanel.update(snapshot)
        }

        // 只更新当前可见的标签页面板
        for (panel in panels) {
            if (panel != null && panel.view.visibility == View.VISIBLE) {
                panel.onSnapshot?.invoke(snapshot)
            }
        }
    }

    // ---------------- 操作回调 ----------------

    private fun onStartStopClicked() {
        if (currentState == EngineState.IDLE) {
            if (engine.connectionMode == ConnectionMode.BLE) {
                if (engine.bleDeviceAddress.isNullOrEmpty()) {
                    Toast.makeText(this, R.string.ble_no_device, Toast.LENGTH_SHORT).show()
                } else {
                    runWithBlePermission({ engine.start() })
                }
            } else {
                if (engine.ip.trim().isEmpty()) {
                    Toast.makeText(this, R.string.ip_empty, Toast.LENGTH_SHORT).show()
                    openConfigDialog()
                } else {
                    engine.start()
                }
            }
        } else {
            engine.stop()
        }
    }

    private fun toggleLanguage() {
        val prefs = getSharedPreferences(RestimEngine.PREFS_NAME, MODE_PRIVATE)
        val current = prefs.getString("language", "zh") ?: "zh"
        val next = if (current == "zh") "en" else "zh"
        prefs.edit().putString("language", next).apply()
        engine.saveSoon()
        recreate()
    }

    // ---------------- 压力源与蓝牙权限 ----------------

    private fun requiredBlePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasBlePermissions(): Boolean =
        requiredBlePermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** 在具备蓝牙权限时执行 action，否则弹出权限申请。 */
    private fun runWithBlePermission(onGranted: () -> Unit, onDenied: (() -> Unit)? = null) {
        if (hasBlePermissions()) {
            onGranted()
            return
        }
        pendingBleAction = onGranted
        pendingBleDenied = onDenied
        requestPermissions(requiredBlePermissions(), REQUEST_BLE_PERMISSIONS)
    }

    private fun selectPressureSource(source: Int) {
        if (source == PressureSource.CIVET) {
            runWithBlePermission(
                onGranted = { engine.setPressureSource(PressureSource.CIVET) },
                onDenied = {
                    if (engine.pressureSource == PressureSource.CIVET) {
                        engine.setPressureSource(PressureSource.DEVICE)
                    }
                },
            )
        } else {
            engine.setPressureSource(source)
        }
    }

    private fun onBleScanClicked() {
        runWithBlePermission({ engine.startBleScan() })
    }

    /** WiFi 扫描/读取当前 WiFi 在 Android 13+ 还需要“附近的 Wi-Fi 设备”权限。 */
    private fun requiredWifiScanPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.NEARBY_WIFI_DEVICES,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasWifiScanPermission(): Boolean =
        requiredWifiScanPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun runWithWifiScanPermission(onGranted: () -> Unit, onDenied: (() -> Unit)? = null) {
        if (hasWifiScanPermission()) {
            onGranted()
            return
        }
        pendingWifiAction = onGranted
        pendingWifiDenied = onDenied
        requestPermissions(requiredWifiScanPermissions(), REQUEST_WIFI_PERMISSIONS)
    }

    private fun onWifiScanClicked() {
        runWithWifiScanPermission({ engine.startWifiScan() })
    }

    private fun onBleDeviceSelected(entry: BleDeviceEntry) {
        runWithBlePermission({ engine.connectBle(entry.address, entry.name) })
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        when (requestCode) {
            REQUEST_BLE_PERMISSIONS -> {
                val action = pendingBleAction
                val denied = pendingBleDenied
                pendingBleAction = null
                pendingBleDenied = null
                if (granted) {
                    action?.invoke()
                } else {
                    Toast.makeText(this, R.string.ble_permission_denied, Toast.LENGTH_SHORT).show()
                    denied?.invoke()
                }
            }
            REQUEST_WIFI_PERMISSIONS -> {
                val action = pendingWifiAction
                val denied = pendingWifiDenied
                pendingWifiAction = null
                pendingWifiDenied = null
                if (granted) {
                    action?.invoke()
                } else {
                    Toast.makeText(this, R.string.wifi_permission_denied, Toast.LENGTH_SHORT).show()
                    denied?.invoke()
                }
            }
            else -> return
        }
    }

    // ---------------- Funscript 文件选择与转换 ----------------

    private fun launchFunscriptFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_FUNSCRIPT_FILES)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.funscript_picker_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchFunscriptConvertTree(mode: Int, probabilityPercent: Double) {
        pendingFunscriptConvertMode = mode
        pendingFunscriptConvertProbability = (probabilityPercent / 100.0).coerceIn(0.0, 1.0)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            startActivityForResult(intent, REQUEST_FUNSCRIPT_CONVERT_TREE)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.funscript_picker_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchFunscriptSaveTree() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            startActivityForResult(intent, REQUEST_FUNSCRIPT_SAVE_TREE)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.funscript_picker_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQUEST_FUNSCRIPT_FILES -> {
                val uris = ArrayList<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i)?.uri?.let { uris.add(it) }
                    }
                } else {
                    data.data?.let { uris.add(it) }
                }
                if (uris.isNotEmpty()) engine.loadFunscripts(uris)
            }
            REQUEST_FUNSCRIPT_CONVERT_TREE -> {
                val treeUri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                }
                engine.convertFunscripts(
                    pendingFunscriptConvertMode,
                    pendingFunscriptConvertProbability,
                    treeUri,
                )
            }
            REQUEST_FUNSCRIPT_SAVE_TREE -> {
                val treeUri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                } catch (_: Exception) {
                }
                engine.saveLoadedFunscripts(treeUri)
            }
        }
    }

    private fun openConfigDialog() {
        val cfg = engine.config
        val scroll = ScrollView(this)
        val box = verticalLayout().apply {
            setPadding(dpPx(16f), dpPx(8f), dpPx(16f), dpPx(8f))
        }

        box.addView(textView(getString(R.string.ip_address), 13f, true).apply {
            setPadding(0, 0, 0, dpPx(2f))
        })
        val ipEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "192.168.1.100"
            setText(engine.ip)
        }
        box.addView(ipEdit)

        box.addView(textView(getString(R.string.device_type), 13f, true).apply {
            setPadding(0, dpPx(8f), 0, 0)
        })
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rbThree = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.mode_three_phase)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val rbFour = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.mode_four_phase)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        val rbAb = RadioButton(this).apply {
            id = View.generateViewId()
            text = getString(R.string.mode_ab_test)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        modeGroup.addView(rbThree)
        modeGroup.addView(rbFour)
        modeGroup.addView(rbAb)
        when (cfg.mode) {
            DeviceMode.THREE_PHASE -> rbThree.isChecked = true
            DeviceMode.FOUR_PHASE -> rbFour.isChecked = true
            DeviceMode.AB_TEST -> rbAb.isChecked = true
        }
        box.addView(modeGroup)

        fun formatNum(v: Double): String {
            return if (kotlin.math.abs(v - kotlin.math.round(v)) < 1e-6) {
                String.format(Locale.US, "%.0f", v)
            } else {
                String.format(Locale.US, "%.2f", v)
            }
        }

        fun addNumberField(labelRes: Int, hintRes: Int, initial: Double): EditText {
            box.addView(textView(getString(labelRes), 13f, true).apply {
                setPadding(0, dpPx(8f), 0, 0)
            })
            val edit = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                hint = getString(hintRes)
                setText(formatNum(initial))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            box.addView(edit)
            return edit
        }

        val minEdit = addNumberField(R.string.safety_min_freq, R.string.hint_min_freq, cfg.minFrequency)
        val maxEdit = addNumberField(R.string.safety_max_freq, R.string.hint_max_freq, cfg.maxFrequency)
        val ampEdit = addNumberField(
            R.string.waveform_amplitude_ma, R.string.hint_amplitude, cfg.waveformAmplitudeAmps * 1000.0
        )
        scroll.addView(box)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.device_config)
            .setView(scroll)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val ip = ipEdit.text.toString().trim()
                if (engine.connectionMode == ConnectionMode.WIFI && ip.isEmpty()) {
                    Toast.makeText(this, R.string.invalid_ip, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val minF = minEdit.text.toString().trim().toDoubleOrNull()
                val maxF = maxEdit.text.toString().trim().toDoubleOrNull()
                if (minF == null || maxF == null || minF < 1.0 || maxF > 2000.0 || minF >= maxF) {
                    Toast.makeText(this, R.string.invalid_freq, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val ampMa = ampEdit.text.toString().trim().toDoubleOrNull()
                if (ampMa == null || ampMa < 10.0 || ampMa > 200.0) {
                    Toast.makeText(this, R.string.invalid_amplitude, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val mode = when (modeGroup.checkedRadioButtonId) {
                    rbFour.id -> DeviceMode.FOUR_PHASE
                    rbAb.id -> DeviceMode.AB_TEST
                    else -> DeviceMode.THREE_PHASE
                }
                engine.applyConfig(DeviceConfig(mode, minF, maxF, ampMa * 0.001), ip)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    companion object {
        private const val REQUEST_BLE_PERMISSIONS = 1001
        private const val REQUEST_WIFI_PERMISSIONS = 1002
        private const val REQUEST_FUNSCRIPT_FILES = 1003
        private const val REQUEST_FUNSCRIPT_CONVERT_TREE = 1004
        private const val REQUEST_FUNSCRIPT_SAVE_TREE = 1005
    }
}
