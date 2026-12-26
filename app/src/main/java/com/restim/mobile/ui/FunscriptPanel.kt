package com.restim.mobile.ui

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.restim.mobile.R
import com.restim.mobile.engine.EngineState
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.engine.UiSnapshot
import com.restim.mobile.funscript.FunscriptConvertMode
import com.restim.mobile.web.WebControlServer
import java.util.Locale
import kotlin.math.roundToInt

private fun formatFunscriptTime(seconds: Double): String {
    val s = if (seconds.isFinite() && seconds > 0.0) seconds else 0.0
    val tenths = (s * 10.0).roundToInt()
    val minutes = tenths / 600
    val rem = (tenths % 600) / 10.0
    return String.format(Locale.US, "%02d:%04.1f", minutes, rem)
}

/** Funscript 直接播放与转换面板。 */
fun buildFunscriptPanel(
    ctx: Context,
    engine: RestimEngine,
    onPickFiles: () -> Unit,
    onRequestConvert: (mode: Int, probabilityPercent: Double) -> Unit,
    onSaveLoaded: () -> Unit,
): Panel {
    val root = ctx.verticalLayout()

    // ---------------- 播放 ----------------
    val playCard = ctx.makeCard(ctx.getString(R.string.funscript_play_title))

    val webUrls = WebControlServer.localAddresses()
    val webInfo = if (webUrls.isEmpty()) {
        ctx.getString(R.string.funscript_web_api_unavailable)
    } else {
        ctx.getString(R.string.funscript_web_api_fmt, webUrls.joinToString("\n"))
    }
    playCard.addView(ctx.textView(webInfo, 12f, true, Palette.TEXT_DIM).apply {
        setPadding(0, 0, 0, ctx.dpPx(6f))
    })

    val fileButtons = ctx.horizontalLayout()
    fun smallButton(label: String, onClick: () -> Unit): Button = Button(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        isAllCaps = false
        setOnClickListener { onClick() }
    }
    val pickButton = smallButton(ctx.getString(R.string.funscript_select_files)) { onPickFiles() }
    val clearButton = smallButton(ctx.getString(R.string.funscript_clear_files)) { engine.clearFunscripts() }
    fileButtons.addView(pickButton)
    fileButtons.addView(clearButton, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) })
    playCard.addView(fileButtons)

    val filesView = ctx.textView("", 13f, false, Palette.TEXT).apply {
        setPadding(0, ctx.dpPx(6f), 0, 0)
    }
    playCard.addView(filesView)

    playCard.addView(ctx.textView(ctx.getString(R.string.funscript_files_hint), 12f, false, Palette.TEXT_DIM).apply {
        setPadding(0, ctx.dpPx(4f), 0, 0)
    })

    val timeView = ctx.textView("", 13f, true, Palette.PRIMARY).apply {
        setPadding(0, ctx.dpPx(8f), 0, 0)
    }
    playCard.addView(timeView)

    val seekBar = SeekBar(ctx).apply {
        max = 1000
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpPx(32f)
        )
    }
    playCard.addView(seekBar)

    var lastDuration = 0.0
    var lastPosition = 0.0
    var lastPlaying = false
    var lastPaused = false

    seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            if (lastDuration > 0.0) {
                engine.seekFunscript((seekBar?.progress ?: 0) / 1000.0 * lastDuration)
            }
        }
    })

    val controlRow = ctx.horizontalLayout().apply {
        setPadding(0, ctx.dpPx(4f), 0, 0)
    }
    val playPauseButton = smallButton(ctx.getString(R.string.funscript_play)) {
        if (lastPlaying) engine.pauseFunscript() else engine.playFunscript()
    }
    val stopButton = smallButton(ctx.getString(R.string.funscript_stop)) { engine.stopFunscript() }
    val saveAsButton = smallButton(ctx.getString(R.string.funscript_save_as)) { onSaveLoaded() }
    controlRow.addView(playPauseButton)
    controlRow.addView(stopButton, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) })
    controlRow.addView(saveAsButton, LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) })
    playCard.addView(controlRow)

    var suppressLoop = false
    val loopCheck = CheckBox(ctx).apply {
        text = ctx.getString(R.string.funscript_loop)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(Palette.TEXT)
        isChecked = engine.funscriptPlayback.loop
        setOnCheckedChangeListener { _, checked ->
            if (!suppressLoop) engine.setFunscriptLoop(checked)
        }
    }
    playCard.addView(loopCheck)

    val messageView = ctx.textView("", 12f, true, Palette.PRIMARY).apply {
        setPadding(0, ctx.dpPx(6f), 0, 0)
    }
    playCard.addView(messageView)
    root.addView(playCard)

    // ---------------- 转换 ----------------
    val convertCard = ctx.makeCard(ctx.getString(R.string.funscript_convert_title))
    convertCard.addView(ctx.textView(ctx.getString(R.string.funscript_convert_hint), 12f, false, Palette.TEXT_DIM).apply {
        setPadding(0, 0, 0, ctx.dpPx(4f))
    })

    val modeLabels = listOf(
        ctx.getString(R.string.funscript_convert_mode_radial),
        ctx.getString(R.string.funscript_convert_mode_random),
        ctx.getString(R.string.funscript_convert_mode_ab_to_e123),
        ctx.getString(R.string.funscript_convert_mode_e123_to_ab),
        ctx.getString(R.string.funscript_convert_mode_abc_to_e1234),
        ctx.getString(R.string.funscript_convert_mode_e1234_to_abc),
    )
    val modeSpinner = Spinner(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpPx(42f)
        )
        val adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, modeLabels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        this.adapter = adapter
    }
    convertCard.addView(modeSpinner)

    var selectedMode = FunscriptConvertMode.ONE_D_TO_2D_RADIAL
    var probabilityPercent = 10.0
    modeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
            selectedMode = position
        }
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
    }

    convertCard.addView(EditNumberRow(
        ctx, ctx.getString(R.string.funscript_convert_probability), 10.0, " %", 0
    ) { v -> probabilityPercent = v })

    val convertButton = smallButton(ctx.getString(R.string.funscript_convert_button)) {
        onRequestConvert(selectedMode, probabilityPercent)
    }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, ctx.dpPx(4f), 0, 0) }
    }
    convertCard.addView(convertButton)
    root.addView(convertCard)

    var lastFilesKey = ""
    return Panel(
        ctx.getString(R.string.tab_funscript),
        root,
        onSnapshot = { snap: UiSnapshot ->
            lastPlaying = snap.funscriptPlaying
            lastPaused = snap.funscriptPaused
            lastDuration = snap.funscriptDuration
            lastPosition = snap.funscriptPosition

            val filesKey = snap.funscriptFiles.joinToString("|") {
                "${it.name};${it.role};${it.pointCount};${it.duration}"
            }
            if (filesKey != lastFilesKey) {
                lastFilesKey = filesKey
                filesView.text = if (snap.funscriptFiles.isEmpty()) {
                    ctx.getString(R.string.funscript_no_files_loaded)
                } else {
                    snap.funscriptFiles.joinToString("\n") { f ->
                        val role = if (f.role.isEmpty()) ctx.getString(R.string.funscript_role_1d) else f.role
                        "${f.name}  [$role]  ${formatFunscriptTime(f.duration)}"
                    }
                }
            }
            val statusText = when {
                snap.funscriptPlaying -> ctx.getString(R.string.funscript_status_playing)
                snap.funscriptPaused -> ctx.getString(R.string.funscript_status_paused)
                snap.state == EngineState.IDLE && snap.funscriptFiles.isNotEmpty() ->
                    ctx.getString(R.string.funscript_status_idle)
                else -> ctx.getString(R.string.funscript_status_idle)
            }
            timeView.text = statusText + "  " +
                ctx.getString(
                    R.string.funscript_time_fmt,
                    formatFunscriptTime(snap.funscriptPosition),
                    formatFunscriptTime(snap.funscriptDuration),
                )
            if (!seekBar.isPressed) {
                val progress = if (snap.funscriptDuration > 0.0) {
                    (snap.funscriptPosition / snap.funscriptDuration * 1000.0).toInt().coerceIn(0, 1000)
                } else 0
                seekBar.progress = progress
            }
            playPauseButton.text = when {
                snap.funscriptPlaying -> ctx.getString(R.string.funscript_pause)
                snap.funscriptPaused -> ctx.getString(R.string.funscript_resume)
                else -> ctx.getString(R.string.funscript_play)
            }
            val hasFiles = snap.funscriptFiles.isNotEmpty()
            playPauseButton.isEnabled = hasFiles
            clearButton.isEnabled = hasFiles
            convertButton.isEnabled = hasFiles
            saveAsButton.isEnabled = hasFiles
            stopButton.isEnabled = snap.funscriptPlaying || snap.funscriptPaused
            if (loopCheck.isChecked != snap.funscriptLoop) {
                suppressLoop = true
                loopCheck.isChecked = snap.funscriptLoop
                suppressLoop = false
            }
            messageView.text = snap.funscriptMessage
            messageView.visibility = if (snap.funscriptMessage.isEmpty()) View.GONE else View.VISIBLE
        },
        standalone = true,
    )
}
