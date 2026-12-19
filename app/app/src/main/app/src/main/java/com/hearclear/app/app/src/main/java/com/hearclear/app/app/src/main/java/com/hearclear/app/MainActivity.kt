package com.hearclear.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private var gain = 1.2f
    private var lowDb = -3f
    private var midDb = 6f
    private var highDb = 3f
    private lateinit var toggleBtn: Button
    private lateinit var statusText: TextView

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            startServiceNow()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        statusText = TextView(this).apply {
            text = if (AudioPassThroughService.isRunning) "Status: LIVE" else "Status: Idle"
            textSize = 20f
        }
        root.addView(statusText)

        toggleBtn = Button(this).apply {
            text = if (AudioPassThroughService.isRunning) "STOP" else "START"
            setOnClickListener {
                if (AudioPassThroughService.isRunning) stopServiceNow() else ensurePermissionsAndStart()
            }
        }
        root.addView(toggleBtn)

        root.addView(makeSlider("Gain (100% - 300%)", 120, 300) { v ->
            gain = v / 100f
            pushParams()
        })
        root.addView(makeSlider("Low EQ (-15 to +15 dB)", 12, 30) { v ->
            lowDb = (v - 15).toFloat()
            pushParams()
        })
        root.addView(makeSlider("Mid EQ (-15 to +15 dB)", 21, 30) { v ->
            midDb = (v - 15).toFloat()
            pushParams()
        })
        root.addView(makeSlider("High EQ (-15 to +15 dB)", 18, 30) { v ->
            highDb = (v - 15).toFloat()
            pushParams()
        })

        setContentView(root)
    }

    private fun makeSlider(label: String, initial: Int, max: Int, onChange: (Int) -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 28, 0, 0)
            addView(TextView(context).apply { text = label })
            addView(SeekBar(context).apply {
                this.max = max
                progress = initial
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) onChange(p)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
        }
    }

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startServiceNow() else permLauncher.launch(missing.toTypedArray())
    }

    private fun startServiceNow() {
        val intent = Intent(this, AudioPassThroughService::class.java).apply {
            action = AudioPassThroughService.ACTION_START
            putExtra(AudioPassThroughService.EXTRA_GAIN, gain)
            putExtra(AudioPassThroughService.EXTRA_LOW, lowDb)
            putExtra(AudioPassThroughService.EXTRA_MID, midDb)
            putExtra(AudioPassThroughService.EXTRA_HIGH, highDb)
        }
        ContextCompat.startForegroundService(this, intent)
        toggleBtn.text = "STOP"
        statusText.text = "Status: LIVE"
    }

    private fun stopServiceNow() {
        val intent = Intent(this, AudioPassThroughService::class.java).apply {
            action = AudioPassThroughService.ACTION_STOP
        }
        startService(intent)
        toggleBtn.text = "START"
        statusText.text = "Status: Idle"
    }

    private fun pushParams() {
        if (!AudioPassThroughService.isRunning) return
        val intent = Intent(this, AudioPassThroughService::class.java).apply {
            action = AudioPassThroughService.ACTION_SET_PARAMS
            putExtra(AudioPassThroughService.EXTRA_GAIN, gain)
            putExtra(AudioPassThroughService.EXTRA_LOW, lowDb)
            putExtra(AudioPassThroughService.EXTRA_MID, midDb)
            putExtra(AudioPassThroughService.EXTRA_HIGH, highDb)
        }
        startService(intent)
    }
}
