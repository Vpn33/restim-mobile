package com.restim.mobile.ui

import android.app.Activity
import android.app.AlertDialog
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.restim.mobile.R
import com.restim.mobile.engine.RestimEngine

/** 随机播放候选图案选择弹窗（三相/四相共用，按当前设备模式列出图案）。 */
object RandomPatternSelector {

    fun show(activity: Activity, engine: RestimEngine) {
        val ctx = activity
        val names = engine.currentRandomPatternNames()
        if (names.isEmpty()) {
            Toast.makeText(ctx, R.string.random_patterns_none, Toast.LENGTH_SHORT).show()
            return
        }

        val root = ScrollView(ctx)
        val box = ctx.verticalLayout().apply {
            setPadding(ctx.dpPx(16f), ctx.dpPx(8f), ctx.dpPx(16f), ctx.dpPx(8f))
        }
        root.addView(box)

        box.addView(ctx.textView(ctx.getString(R.string.random_patterns_hint), 12f, false, Palette.TEXT_DIM).apply {
            setPadding(0, 0, 0, ctx.dpPx(6f))
        })

        var suppress = false
        val checkBoxes = ArrayList<CheckBox>()
        for (name in names) {
            val cb = CheckBox(ctx).apply {
                text = name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Palette.TEXT)
                isChecked = engine.isRandomPatternEnabled(name)
                setOnCheckedChangeListener { _, checked ->
                    if (!suppress) engine.setRandomPatternEnabled(name, checked)
                }
            }
            checkBoxes.add(cb)
            box.addView(cb, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val buttonRow = ctx.horizontalLayout().apply {
            setPadding(0, ctx.dpPx(8f), 0, 0)
        }
        fun setAll(enabled: Boolean) {
            suppress = true
            for (cb in checkBoxes) cb.isChecked = enabled
            suppress = false
            engine.setRandomPatternsEnabled(names, enabled)
        }
        val selectAll = Button(ctx).apply {
            text = ctx.getString(R.string.random_patterns_select_all)
            isAllCaps = false
            setOnClickListener { setAll(true) }
        }
        val clearAll = Button(ctx).apply {
            text = ctx.getString(R.string.random_patterns_clear_all)
            isAllCaps = false
            setOnClickListener { setAll(false) }
        }
        buttonRow.addView(selectAll)
        buttonRow.addView(clearAll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) })
        box.addView(buttonRow)

        AlertDialog.Builder(ctx)
            .setTitle(R.string.random_patterns_title)
            .setView(root)
            .setNegativeButton(R.string.random_patterns_close, null)
            .show()
    }
}
