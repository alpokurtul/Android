package com.example.adapaneli

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var grantButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button

    private val serviceIntent by lazy { Intent(this, IslandService::class.java) }

    private val pad get() = 24.dp()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
        }

        grantButton = Button(this).apply {
            text = getString(R.string.btn_grant)
            setOnClickListener { openOverlaySettings() }
        }

        startButton = Button(this).apply {
            text = getString(R.string.btn_start)
            setOnClickListener {
                startService(serviceIntent)
            }
        }

        stopButton = Button(this).apply {
            text = getString(R.string.btn_stop)
            setOnClickListener {
                stopService(serviceIntent)
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            setPadding(pad, pad, pad, pad)
        }

        root.addView(status, fullWidth())
        root.addView(grantButton, fullWidth(top = 24.dp()))
        root.addView(startButton, fullWidth(top = 12.dp()))
        root.addView(stopButton, fullWidth(top = 12.dp()))

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val granted = Settings.canDrawOverlays(this)
        status.text = getString(if (granted) R.string.status_granted else R.string.status_denied)
        grantButton.isEnabled = !granted
        startButton.isEnabled = granted
        stopButton.isEnabled = granted
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        )
    }

    private fun fullWidth(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = top }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
}
