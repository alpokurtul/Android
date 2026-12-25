package com.example.adapaneli

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var overlayStatus: TextView
    private lateinit var grantButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var musicStatus: TextView
    private lateinit var gazeStatus: TextView
    private lateinit var gazeButton: Button

    private val serviceIntent by lazy { Intent(this, IslandService::class.java) }
    private val gazeIntent by lazy { Intent(this, GazeService::class.java) }

    private val pad get() = 24.dp()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        overlayStatus = label()
        grantButton = button(R.string.btn_grant) { openOverlaySettings() }
        startButton = button(R.string.btn_start) { startService(serviceIntent) }
        stopButton = button(R.string.btn_stop) { stopService(serviceIntent) }

        musicStatus = label()
        val musicButton = button(R.string.btn_notification_access) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        gazeStatus = label()
        gazeButton = button(R.string.btn_gaze_start) { toggleGaze() }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(pad, pad, pad, pad)

        root.addView(sectionTitle(R.string.section_overlay), fullWidth())
        root.addView(overlayStatus, fullWidth(top = 8.dp()))
        root.addView(grantButton, fullWidth(top = 12.dp()))
        root.addView(startButton, fullWidth(top = 8.dp()))
        root.addView(stopButton, fullWidth(top = 8.dp()))

        root.addView(sectionTitle(R.string.section_music), fullWidth(top = 32.dp()))
        root.addView(musicStatus, fullWidth(top = 8.dp()))
        root.addView(musicButton, fullWidth(top = 12.dp()))

        root.addView(sectionTitle(R.string.section_gaze), fullWidth(top = 32.dp()))
        root.addView(gazeStatus, fullWidth(top = 8.dp()))
        root.addView(gazeButton, fullWidth(top = 12.dp()))

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#0B0B0F"))
        scroll.addView(
            root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val overlay = Settings.canDrawOverlays(this)
        overlayStatus.text = getString(if (overlay) R.string.status_granted else R.string.status_denied)
        grantButton.isEnabled = !overlay
        startButton.isEnabled = overlay
        stopButton.isEnabled = overlay

        musicStatus.text = getString(
            if (musicAccessGranted()) R.string.music_status_ok else R.string.music_status_missing
        )

        val gaze = GazeService.running
        gazeStatus.text = getString(if (gaze) R.string.gaze_status_on else R.string.gaze_status_off)
        gazeButton.text = getString(if (gaze) R.string.btn_gaze_stop else R.string.btn_gaze_start)
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
        )
    }

    /** Bildirim erişimi, uygulamanın MusicListenerService bileşeni için açık mı? */
    private fun musicAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?: return false
        val me = ComponentName(this, MusicListenerService::class.java).flattenToString()
        return enabled.split(":").any { it == me }
    }

    private fun toggleGaze() {
        if (GazeService.running) {
            stopService(gazeIntent)
            gazeButton.postDelayed({ refresh() }, 400L)
            return
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startGaze()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    private fun startGaze() {
        startForegroundService(gazeIntent)
        gazeButton.postDelayed({ refresh() }, 400L)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startGaze()
        } else {
            refresh()
        }
    }

    private fun label(): TextView {
        val t = TextView(this)
        t.setTextColor(Color.WHITE)
        t.textSize = 15f
        return t
    }

    private fun sectionTitle(textRes: Int): TextView {
        val t = TextView(this)
        t.setTextColor(Color.WHITE)
        t.textSize = 18f
        t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
        t.text = getString(textRes)
        return t
    }

    private fun button(textRes: Int, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = getString(textRes)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun fullWidth(top: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = top }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_CAMERA = 7
    }
}
