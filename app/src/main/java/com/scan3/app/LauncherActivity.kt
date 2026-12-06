package com.scan3.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class LauncherActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        col.addView(TextView(this).apply { text = "3scan"; textSize = 28f; setTextColor(Color.BLACK); gravity = Gravity.CENTER })
        col.addView(btn("اسکن با دوربین (نیازمند ARCore)") { startActivity(Intent(this, MainActivity::class.java)) })
        col.addView(btn("سونار-متر و تست سنسورها (همه‌ی گوشی‌ها)") { startActivity(Intent(this, SonarActivity::class.java)) })
        col.addView(btn("عمق هوشمند + اندازه‌گیری هندسی (بدون ARCore)") { startActivity(Intent(this, DepthActivity::class.java)) })
        col.addView(TextView(this).apply {
            text = "اسکن دوربین فقط روی گوشی‌هایی کار می‌کند که ARCore را پشتیبانی کنند. سونار-متر فقط به بلندگو و میکروفون نیاز دارد. «عمق هوشمند» با دوربین و شتاب‌سنج کار می‌کند و به ARCore و ژیروسکوپ نیاز ندارد (مناسب Galaxy A05s)."
            textSize = 13f; setTextColor(Color.DKGRAY); setPadding(0, dp(16), 0, 0)
        })
        setContentView(col)
    }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        setOnClickListener { onClick() }
    }
}
