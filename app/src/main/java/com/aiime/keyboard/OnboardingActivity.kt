package com.aiime.keyboard

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.databinding.ActivityOnboardingBinding
import com.aiime.keyboard.rime.RimeEngine

/**
 * 首次打开应用时的引导页：4 张图横向滑动，最后一张放「开始使用」。
 *
 * 只做展示，不做授权跳转——授权在首页和键盘里各有入口，
 * 引导页只管讲清楚「这输入法能干什么」「怎么开始打字」。
 */
class OnboardingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnboardingBinding
    private lateinit var pages: List<View>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 用户在看引导的时候顺手把词库部署掉，等真正打字就不用再等
        RimeEngine.prepareAsync(this) { ok -> Diag.d("onboarding rime prepare ok=$ok") }

        pages = listOf(binding.page1, binding.page2, binding.page3, binding.page4)
        buildDots()

        binding.btnSkip.setOnClickListener { finishOnboarding() }
        binding.btnStart.setOnClickListener { finishOnboarding() }

        binding.pager.onPageSelected = { index -> renderDots(index) }

        // 页宽 = 屏幕宽：横向容器里子页面拿不到宽度，只能自己量
        binding.pager.post {
            val width = binding.pager.width
            if (width <= 0) return@post
            pages.forEach { page ->
                page.layoutParams = LinearLayout.LayoutParams(
                    width,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            }
            binding.pagerTrack.requestLayout()
        }
    }

    private fun buildDots() {
        binding.dots.removeAllViews()
        pages.indices.forEach { i ->
            binding.dots.addView(View(this).apply {
                background = ContextCompat.getDrawable(
                    this@OnboardingActivity,
                    if (i == 0) R.drawable.bg_onboard_dot_on else R.drawable.bg_onboard_dot_off
                )
                layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                    marginStart = dp(3)
                    marginEnd = dp(3)
                }
            })
        }
    }

    private fun renderDots(selected: Int) {
        for (i in pages.indices) {
            val dot = binding.dots.getChildAt(i) ?: continue
            dot.background = ContextCompat.getDrawable(
                this,
                if (i == selected) R.drawable.bg_onboard_dot_on else R.drawable.bg_onboard_dot_off
            )
            dot.layoutParams = LinearLayout.LayoutParams(
                dp(if (i == selected) 18 else 6),
                dp(6)
            ).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        }
        binding.dots.requestLayout()
    }

    private fun finishOnboarding() {
        Prefs.onboardDone = true
        // 引导是任务里的第一页（首页启动后立刻让位），这里必须主动把首页拉起来
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
