package com.restim.mobile.ui

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import com.restim.mobile.R
import com.restim.mobile.engine.RestimEngine
import com.restim.mobile.pattern.FourPhasePointCatalog

/** 四相自定义图案队列编辑弹窗：选择/新建队列、追加顶点、保存与删除。 */
object CustomFourPhasePatternEditor {

    fun show(activity: Activity, engine: RestimEngine, onPatternsChanged: () -> Unit) {
        val ctx = activity
        val customList = engine.customFourPhasePatterns.toMutableList()
        var editingName: String? = null
        var suppressSelector = false
        var deleteButton: Button? = null
        val points = ArrayList<String>()

        val root = ScrollView(ctx)
        val box = ctx.verticalLayout().apply {
            setPadding(ctx.dpPx(16f), ctx.dpPx(8f), ctx.dpPx(16f), ctx.dpPx(8f))
        }
        root.addView(box)

        // 已有自定义图案选择
        box.addView(ctx.textView(ctx.getString(R.string.custom_pattern_existing), 13f, true).apply {
            setPadding(0, 0, 0, ctx.dpPx(2f))
        })
        val selector = Spinner(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpPx(42f)
            )
        }
        val selectorAdapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, ArrayList<String>())
        selectorAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        selector.adapter = selectorAdapter
        box.addView(selector)

        // 图案名称
        box.addView(ctx.textView(ctx.getString(R.string.custom_pattern_name), 13f, true).apply {
            setPadding(0, ctx.dpPx(8f), 0, 0)
        })
        val nameInput = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = ctx.getString(R.string.custom_pattern_name_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        box.addView(nameInput)

        // 当前队列显示
        box.addView(ctx.textView(ctx.getString(R.string.custom_pattern_sequence), 13f, true).apply {
            setPadding(0, ctx.dpPx(8f), 0, 0)
        })
        val sequenceView = ctx.textView("", 14f, true, Palette.PRIMARY).apply {
            setPadding(ctx.dpPx(8f), ctx.dpPx(6f), ctx.dpPx(8f), ctx.dpPx(6f))
            background = ctx.roundedBg(0xFFF1F4F8.toInt(), 6f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, ctx.dpPx(4f), 0, 0) }
        }
        box.addView(sequenceView)

        fun refreshSequence() {
            if (points.isEmpty()) {
                sequenceView.text = ctx.getString(R.string.custom_pattern_empty_seq)
                sequenceView.setTextColor(Palette.TEXT_DIM)
            } else {
                sequenceView.text = points.joinToString(" → ")
                sequenceView.setTextColor(Palette.PRIMARY)
            }
        }
        refreshSequence()

        // 顶点按钮网格
        val grid = GridLayout(ctx).apply {
            columnCount = 4
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, ctx.dpPx(6f), 0, 0) }
        }
        for ((index, key) in FourPhasePointCatalog.names.withIndex()) {
            val button = Button(ctx).apply {
                text = key
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                minWidth = 0
                minimumWidth = 0
                setPadding(0, 0, 0, 0)
                setOnClickListener {
                    points.add(key)
                    refreshSequence()
                }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = 0
                height = ctx.dpPx(40f)
                columnSpec = GridLayout.spec(index % 4, 1f)
                rowSpec = GridLayout.spec(index / 4)
                setMargins(ctx.dpPx(2f), ctx.dpPx(2f), ctx.dpPx(2f), ctx.dpPx(2f))
            }
            grid.addView(button, lp)
        }
        box.addView(grid)

        // 撤销 / 清空
        val editRow = ctx.horizontalLayout().apply {
            setPadding(0, ctx.dpPx(6f), 0, 0)
        }
        val undoButton = Button(ctx).apply {
            text = ctx.getString(R.string.custom_pattern_undo)
            isAllCaps = false
            setOnClickListener {
                if (points.isNotEmpty()) {
                    points.removeAt(points.size - 1)
                    refreshSequence()
                }
            }
        }
        val clearButton = Button(ctx).apply {
            text = ctx.getString(R.string.custom_pattern_clear)
            isAllCaps = false
            setOnClickListener {
                points.clear()
                refreshSequence()
            }
        }
        editRow.addView(undoButton)
        editRow.addView(clearButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(ctx.dpPx(8f), 0, 0, 0) })
        box.addView(editRow)

        box.addView(ctx.textView(ctx.getString(R.string.custom_pattern_segment_hint), 12f, false, Palette.TEXT_DIM).apply {
            setPadding(0, ctx.dpPx(6f), 0, 0)
        })

        fun selectorLabels(): List<String> {
            val labels = ArrayList<String>()
            labels.add(ctx.getString(R.string.custom_pattern_new))
            for (item in customList) labels.add(item.name)
            return labels
        }

        fun refreshSelector(selectIndex: Int) {
            suppressSelector = true
            val labels = selectorLabels()
            selectorAdapter.clear()
            for (label in labels) selectorAdapter.add(label)
            selectorAdapter.notifyDataSetChanged()
            selector.setSelection(selectIndex.coerceIn(0, labels.size - 1))
            suppressSelector = false
        }

        var updateDeleteVisibility: () -> Unit = {}

        fun loadExisting(index: Int) {
            if (index <= 0) {
                editingName = null
                nameInput.setText("")
                points.clear()
            } else {
                val item = customList.getOrNull(index - 1)
                if (item == null) {
                    editingName = null
                    nameInput.setText("")
                    points.clear()
                } else {
                    editingName = item.name
                    nameInput.setText(item.name)
                    points.clear()
                    points.addAll(item.points)
                }
            }
            refreshSequence()
            updateDeleteVisibility()
        }

        selector.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSelector) return
                loadExisting(position)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        refreshSelector(0)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.custom_pattern_title)
            .setView(root)
            .setPositiveButton(R.string.custom_pattern_save, null)
            .setNegativeButton(R.string.custom_pattern_close, null)
            .setNeutralButton(R.string.custom_pattern_delete, null)
            .create()

        dialog.setOnShowListener {
            val deleteBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            deleteButton = deleteBtn
            updateDeleteVisibility = {
                deleteButton?.visibility = if (editingName != null) View.VISIBLE else View.GONE
            }
            updateDeleteVisibility()

            deleteBtn.setOnClickListener {
                val target = editingName ?: return@setOnClickListener
                deleteBtn.isEnabled = false
                engine.deleteCustomFourPhasePattern(target) { err ->
                    deleteBtn.isEnabled = true
                    if (err != null) {
                        Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                    } else {
                        customList.removeAll { it.name == target }
                        editingName = null
                        nameInput.setText("")
                        points.clear()
                        refreshSequence()
                        refreshSelector(0)
                        updateDeleteVisibility()
                        onPatternsChanged()
                        Toast.makeText(ctx, R.string.custom_pattern_deleted, Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            saveBtn.setOnClickListener {
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(ctx, R.string.custom_pattern_name_empty, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (points.isEmpty()) {
                    Toast.makeText(ctx, R.string.custom_pattern_seq_empty, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                saveBtn.isEnabled = false
                engine.saveCustomFourPhasePattern(editingName, name, points.toList()) { err ->
                    saveBtn.isEnabled = true
                    if (err != null) {
                        Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, R.string.custom_pattern_saved, Toast.LENGTH_SHORT).show()
                        onPatternsChanged()
                        dialog.dismiss()
                    }
                }
            }

            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.dismiss() }
        }
        dialog.show()
    }
}
