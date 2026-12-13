package com.example.reviewshot

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val labels = arrayOf("Slowest", "Slow", "Balanced", "Fast", "Max")

    private lateinit var imgAccess: ImageView
    private lateinit var tvAccessSub: TextView
    private lateinit var tvFolderSub: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnStart: TextView
    private lateinit var tvScrollLbl: TextView
    private lateinit var tvCaptureLbl: TextView

    private val refresher = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("rs", MODE_PRIVATE)

        imgAccess = findViewById(R.id.imgAccess)
        tvAccessSub = findViewById(R.id.tvAccessSub)
        tvFolderSub = findViewById(R.id.tvFolderSub)
        tvStatus = findViewById(R.id.tvStatus)
        btnStart = findViewById(R.id.btnStart)
        tvScrollLbl = findViewById(R.id.tvScrollLbl)
        tvCaptureLbl = findViewById(R.id.tvCaptureLbl)
        val sbScroll = findViewById<SeekBar>(R.id.sbScroll)
        val sbCapture = findViewById<SeekBar>(R.id.sbCapture)
        val swFloating = findViewById<Switch>(R.id.swFloating)

        findViewById<android.view.View>(R.id.rowAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<android.view.View>(R.id.rowFolder).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 11)
        }

        swFloating.isChecked = prefs.getBoolean("floating", true)
        swFloating.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("floating", checked).apply()
            ReviewService.instance?.applyFloating()
        }

        val scrollLevel = prefs.getInt("scroll", 3)
        val captureLevel = prefs.getInt("capture", 3)
        sbScroll.progress = scrollLevel - 1
        sbCapture.progress = captureLevel - 1
        tvScrollLbl.text = labels[scrollLevel - 1]
        tvCaptureLbl.text = labels[captureLevel - 1]

        sbScroll.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                tvScrollLbl.text = labels[p]
                prefs.edit().putInt("scroll", p + 1).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        sbCapture.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                tvCaptureLbl.text = labels[p]
                prefs.edit().putInt("capture", p + 1).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })

        btnStart.setOnClickListener {
            val service = ReviewService.instance
            if (service == null) {
                Toast.makeText(this, "Enable Accessibility first", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else if (Shared.running) {
                service.stopNow()
            } else {
                service.startJob(5000)
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 11 && resultCode == RESULT_OK && data?.data != null) {
            val uri: Uri = data.data!!
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
            getSharedPreferences("rs", MODE_PRIVATE).edit().putString("tree", uri.toString()).apply()
            refreshUi()
        }
    }

    private fun refreshUi() {
        val on = ReviewService.instance != null
        if (on) {
            imgAccess.setImageResource(R.drawable.ic_check)
            imgAccess.setColorFilter(Color.parseColor("#22C55E"))
            tvAccessSub.text = "On"
        } else {
            imgAccess.setImageResource(R.drawable.ic_warn)
            imgAccess.setColorFilter(Color.parseColor("#F59E0B"))
            tvAccessSub.text = "Tap to enable"
        }

        val tree = getSharedPreferences("rs", MODE_PRIVATE).getString("tree", null)
        if (tree == null) {
            tvFolderSub.text = "Tap to choose (default: Pictures/ReviewShot)"
        } else {
            val last = Uri.parse(tree).lastPathSegment ?: "Selected"
            tvFolderSub.text = last.substringAfter(':')
        }

        tvStatus.text = Shared.status

        if (Shared.running) {
            btnStart.text = "Stop"
            btnStart.setBackgroundResource(R.drawable.bg_button_stop)
            btnStart.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_stop, 0, 0, 0)
        } else {
            btnStart.text = "Start in 5s"
            btnStart.setBackgroundResource(R.drawable.bg_button)
            btnStart.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_play, 0, 0, 0)
        }
    }
}
