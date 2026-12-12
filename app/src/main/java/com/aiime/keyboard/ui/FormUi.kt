package com.aiime.keyboard.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.R
import com.google.android.material.materialswitch.MaterialSwitch

/** 轻量表单行，全部用代码搭，避免为每种组合写一份 XML。 */
object FormUi {

    fun switchRow(
        activity: AppCompatActivity,
        title: String,
        subtitle: String?,
        checked: Boolean,
        enabled: Boolean = true,
        onChange: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 14), dp(activity, 12))
            if (!enabled) alpha = 0.45f
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(label(activity, title, 14f, R.color.on_surface))
        subtitle?.let {
            column.addView(label(activity, it, 11f, R.color.muted).apply {
                setPadding(0, dp(activity, 3), dp(activity, 8), 0)
            })
        }
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val switch = MaterialSwitch(activity).apply {
            isChecked = checked
            isEnabled = enabled
        }
        // listener 挂到 switch 的 tag 上，之后才能「静默改勾选状态」再原样挂回去
        val listener = android.widget.CompoundButton.OnCheckedChangeListener { _, value -> onChange(value) }
        switch.setOnCheckedChangeListener(listener)
        switch.tag = listener
        row.addView(switch)
        return row
    }

    /**
     * 静默改开关的勾选状态，不触发 onChange。
     * 用于滑条把开关同步过来：onChange 里往往是整卡重绘，
     * 会把用户正拖着的滑条刷掉，一次拖动就断了。
     */
    fun setCheckedSilent(row: View, checked: Boolean) {
        val sw = switchIn(row) ?: return
        val listener = sw.tag as? android.widget.CompoundButton.OnCheckedChangeListener
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener(listener)
    }

    /** 从 switchRow 返回的行里就地取出那颗开关。 */
    fun switchIn(row: View): MaterialSwitch? =
        (row as? LinearLayout)?.let { l ->
            (1 until l.childCount).firstNotNullOfOrNull { l.getChildAt(it) as? MaterialSwitch }
        }

    fun optionRow(
        activity: AppCompatActivity,
        title: String,
        options: List<String>,
        selected: Int,
        onSelect: (Int) -> Unit
    ): View {
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 14))
        }
        column.addView(label(activity, title, 14f, R.color.on_surface))
        val chips = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(activity, 10), 0, 0)
        }
        options.forEachIndexed { index, text ->
            val active = index == selected
            val pill = TextView(activity).apply {
                this.text = text
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(color(activity, if (active) R.color.accent else R.color.on_surface))
                setBackgroundResource(if (active) R.drawable.bg_pill_accent else R.drawable.bg_pill_soft)
                layoutParams = LinearLayout.LayoutParams(0, dp(activity, 34), 1f).apply {
                    marginEnd = if (index == options.lastIndex) 0 else dp(activity, 8)
                }
                setOnClickListener { onSelect(index) }
            }
            chips.addView(pill)
        }
        column.addView(chips)
        return column
    }

    /**
     * 滑条行：标题 + 右侧当前值 + 下方刻度条。
     * 拖动过程实时回调（用于试听声音/震动），同一次拖动只保存一次。
     */
    fun sliderRow(
        activity: AppCompatActivity,
        title: String,
        value: Int,
        min: Int = 0,
        max: Int = 100,
        enabled: Boolean = true,
        format: (Int) -> String,
        onValue: (Int) -> Unit
    ): View {
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 6))
            if (!enabled) alpha = 0.45f
        }
        val head = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            label(activity, title, 14f, R.color.on_surface),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val shown = label(activity, format(value), 12.5f, R.color.accent)
        head.addView(shown)
        column.addView(head)

        val bar = android.widget.SeekBar(activity).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, this.max)
            isEnabled = enabled
            progressTintList = android.content.res.ColorStateList.valueOf(color(activity, R.color.accent))
            thumbTintList = android.content.res.ColorStateList.valueOf(color(activity, R.color.accent))
            setPadding(0, dp(activity, 6), 0, 0)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = (p + min).coerceIn(min, max)
                    shown.text = format(v)
                    onValue(v)
                }

                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) = Unit
            })
        }
        column.addView(bar)
        return column
    }

    /** 单选行：标题 + 说明 + 右侧勾选，用于输入方案这类互斥列表。 */
    fun choiceRow(
        activity: AppCompatActivity,
        title: String,
        subtitle: String?,
        selected: Boolean,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(label(activity, title, 14f, if (selected) R.color.accent else R.color.on_surface))
        subtitle?.let {
            column.addView(label(activity, it, 11f, R.color.muted).apply {
                setPadding(0, dp(activity, 3), 0, 0)
            })
        }
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label(activity, if (selected) "✓" else "", 15f, R.color.accent))
        return row
    }


    /** 点击弹输入框的文本行，用于填 Key 这类长字符串。 */
    fun textRow(
        activity: AppCompatActivity,
        title: String,
        value: String,
        onChange: (String) -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, 13), dp(activity, 16), dp(activity, 13))
            isClickable = true
        }
        row.addView(label(activity, title, 14f, R.color.on_surface),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val shown = if (value.isBlank()) "未填写" else "••••" + value.takeLast(4)
        row.addView(label(activity, shown, 12f, R.color.muted))
        row.setOnClickListener {
            val input = android.widget.EditText(activity).apply {
                setText(value)
                setSingleLine()
                setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
                hint = "粘贴后点确定"
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(input)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.dialog_ok) { _, _ ->
                    onChange(input.text.toString().trim())
                }
                .show()
        }
        return row
    }

    fun linkRow(
        activity: AppCompatActivity,
        title: String,
        subtitle: String?,
        arrow: String = "›",
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), dp(activity, 13), dp(activity, 14), dp(activity, 13))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        column.addView(label(activity, title, 14f, R.color.on_surface))
        subtitle?.let {
            column.addView(label(activity, it, 11f, R.color.muted).apply {
                setPadding(0, dp(activity, 3), 0, 0)
            })
        }
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label(activity, arrow, 20f, R.color.muted))
        return row
    }

    fun divider(activity: Context): View = View(activity).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1))
        setBackgroundColor(color(activity, R.color.stroke))
    }

    fun label(activity: Context, text: String, size: Float, colorRes: Int): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = size
            setTextColor(color(activity, colorRes))
        }

    fun color(context: Context, res: Int): Int = ContextCompat.getColor(context, res)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
