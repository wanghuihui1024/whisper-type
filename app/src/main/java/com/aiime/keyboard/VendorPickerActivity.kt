package com.aiime.keyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.data.VendorGroup
import com.aiime.keyboard.databinding.ActivityVendorPickerBinding
import com.aiime.keyboard.ui.WebLink

/**
 * 服务商目录：把内置支持的所有大模型列出来，点一个就去填 Key。
 *
 * 分组只按「网络可达性」走（默认 / 国内 / 海外 / 聚合 / 自定义），
 * 免费与否做成标签 + 筛选器 —— 同一家往往既有免费档也有付费档，
 * 按免费/付费分组会让同一家出现两次，也会误导用户以为「这家永远免费」。
 *
 * 两种模式：
 * - 默认：目录页，点击已配置的服务商直接进编辑页，未配置的进新建页
 * - [EXTRA_SELECT]：作为 ProviderEditActivity 的选择器，选中后回传类型
 */
class VendorPickerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SELECT = "select_mode"
        const val EXTRA_CURRENT = "current_type"
        const val EXTRA_TYPE = "vendor_type"
    }

    private enum class Filter(val labelRes: Int) {
        ALL(R.string.vendor_filter_all),
        FREE(R.string.vendor_filter_free),
        GLOBAL(R.string.vendor_filter_global)
    }

    private lateinit var binding: ActivityVendorPickerBinding
    private var selectMode = false
    private var currentType: String? = null
    private var filter = Filter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVendorPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        selectMode = intent.getBooleanExtra(EXTRA_SELECT, false)
        currentType = intent.getStringExtra(EXTRA_CURRENT)

        binding.btnBack.setOnClickListener { finish() }
        binding.tvTitle.setText(if (selectMode) R.string.vendor_select_title else R.string.vendor_title)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!selectMode) render()
    }

    private fun render() {
        renderFilters()

        val container = binding.vendorList
        container.removeAllViews()

        var shown = 0
        ProviderType.grouped().forEach { (group, types) ->
            val visible = types.filter { matches(it) }.sortedByDescending { it.free }
            if (visible.isEmpty()) return@forEach
            container.addView(groupHeader(group))
            visible.forEach {
                container.addView(vendorCard(it))
                shown++
            }
        }

        if (shown == 0) {
            container.addView(TextView(this).apply {
                text = "这个筛选下没有可选的服务商，换个条件看看"
                textSize = 12f
                setTextColor(color(R.color.muted))
                setPadding(dp(2), dp(16), dp(2), dp(8))
            })
        }

        if (filter != Filter.GLOBAL) {
            container.addView(TextView(this).apply {
                text = getString(R.string.vendor_free_note)
                textSize = 11f
                setTextColor(color(R.color.muted))
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(dp(2), dp(18), dp(2), dp(4))
            })
        }

        container.addView(TextView(this).apply {
            text = getString(R.string.vendor_site_note)
            textSize = 11f
            setTextColor(color(R.color.muted))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(2), dp(14), dp(2), dp(4))
        })
    }

    private fun matches(type: ProviderType): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.FREE -> type.free
        Filter.GLOBAL -> type.group == VendorGroup.GLOBAL
    }

    private fun renderFilters() {
        val bar = binding.filterBar
        bar.removeAllViews()
        Filter.entries.forEachIndexed { index, item ->
            val active = item == filter
            bar.addView(TextView(this).apply {
                text = getString(item.labelRes)
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(color(if (active) R.color.accent else R.color.on_surface))
                setBackgroundResource(if (active) R.drawable.bg_pill_accent else R.drawable.bg_pill_soft)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = if (index == Filter.entries.lastIndex) 0 else dp(8) }
                isClickable = true
                setOnClickListener {
                    if (filter == item) return@setOnClickListener
                    filter = item
                    render()
                }
            })
        }
    }

    private fun groupHeader(group: VendorGroup): View = TextView(this).apply {
        text = group.label
        textSize = 11f
        letterSpacing = 0.08f
        setTextColor(color(R.color.muted))
        setPadding(dp(2), dp(16), dp(2), dp(8))
    }

    private fun vendorCard(type: ProviderType): View {
        val existing = if (type == ProviderType.CUSTOM) null else Prefs.providerOfType(type)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_click)
            setPadding(dp(15), dp(13), dp(15), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(9) }
            isClickable = true
            setOnClickListener { onVendorClick(type, existing?.id) }
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = type.label
            textSize = 15f
            setTextColor(color(R.color.on_surface))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        if (type.group == VendorGroup.BUILTIN) titleRow.addView(tag(getString(R.string.builtin_tag), R.color.accent))
        titleRow.addView(
            tag(
                getString(if (type.free) R.string.vendor_free else R.string.vendor_paid),
                if (type.free) R.color.success else R.color.muted
            )
        )
        titleRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        val right = when {
            selectMode && type.name == currentType -> "当前"
            !selectMode && existing != null -> getString(R.string.vendor_added)
            else -> "›"
        }
        titleRow.addView(TextView(this).apply {
            text = right
            textSize = 11f
            setTextColor(color(if (right == "当前") R.color.success else R.color.accent))
        })
        card.addView(titleRow)

        card.addView(TextView(this).apply {
            text = type.hint
            textSize = 11.5f
            setTextColor(color(R.color.muted))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        })

        if (type.price.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = type.price
                textSize = 10.5f
                setTextColor(color(R.color.accent))
                setPadding(0, dp(6), 0, 0)
            })
        }

        // 卡片本身是「选中 / 去填 Key」，这条链接单独吃掉点击，去浏览器开官网
        if (type.site.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = getString(R.string.vendor_open_site, type.siteHost)
                textSize = 10.5f
                setTextColor(color(R.color.accent))
                setPadding(0, dp(7), 0, 0)
                isClickable = true
                setOnClickListener { WebLink.open(this@VendorPickerActivity, type.site) }
            })
        }
        return card
    }

    private fun tag(text: String, colorRes: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 9.5f
        setTextColor(color(colorRes))
        setBackgroundResource(R.drawable.bg_tag)
        setPadding(dp(6), dp(2), dp(6), dp(2))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
    }

    private fun onVendorClick(type: ProviderType, existingId: String?) {
        if (selectMode) {
            setResult(
                Activity.RESULT_OK,
                Intent().putExtra(EXTRA_TYPE, type.name)
            )
            finish()
            return
        }
        val intent = Intent(this, ProviderEditActivity::class.java)
        if (existingId != null) {
            intent.putExtra(ProviderEditActivity.EXTRA_ID, existingId)
        } else {
            intent.putExtra(ProviderEditActivity.EXTRA_TYPE, type.name)
        }
        startActivity(intent)
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
