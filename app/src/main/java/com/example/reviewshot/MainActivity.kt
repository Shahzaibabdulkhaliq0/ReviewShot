package com.example.reviewshot

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tvStatus: TextView

    // Har 1 second status text refresh karta hai
    private val refresher = object : Runnable {
        override fun run() {
            val serviceText = if (ReviewService.instance == null) "Service: OFF (Accessibility Settings mein ON karo)" else "Service: ON"
            tvStatus.text = serviceText + "\n\n" + Shared.status
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Notification (tune) ki permission
        requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        val etCategory = findViewById<EditText>(R.id.etCategory)
        val etApp = findViewById<EditText>(R.id.etApp)
        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnSimple = findViewById<Button>(R.id.btnSimple)
        val btnStop = findViewById<Button>(R.id.btnStop)
        val btnSettings = findViewById<Button>(R.id.btnSettings)
        tvStatus = findViewById(R.id.tvStatus)

        btnSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnStop.setOnClickListener {
            Shared.stopRequested = true
            Toast.makeText(this, "Stop request bhej di", Toast.LENGTH_SHORT).show()
        }

        btnStart.setOnClickListener {
            val category = etCategory.text.toString().trim()
            val appName = etApp.text.toString().trim()
            val service = ReviewService.instance

            if (category.isEmpty() || appName.isEmpty()) {
                Toast.makeText(this, "Category aur App name dono likho", Toast.LENGTH_LONG).show()
            } else if (service == null) {
                Toast.makeText(this, "Pehle Accessibility service ON karo", Toast.LENGTH_LONG).show()
            } else if (Shared.running) {
                Toast.makeText(this, "Pehle se chal raha hai", Toast.LENGTH_LONG).show()
            } else {
                service.startJob(category, appName)
                Toast.makeText(this, "10 sec mein Play Store ka reviews page kholo", Toast.LENGTH_LONG).show()
            }
        }

        btnSimple.setOnClickListener {
            val category = etCategory.text.toString().trim()
            val appName = etApp.text.toString().trim()
            val service = ReviewService.instance

            if (category.isEmpty() || appName.isEmpty()) {
                Toast.makeText(this, "Category aur App name dono likho", Toast.LENGTH_LONG).show()
            } else if (service == null) {
                Toast.makeText(this, "Pehle Accessibility service ON karo", Toast.LENGTH_LONG).show()
            } else if (Shared.running) {
                Toast.makeText(this, "Pehle se chal raha hai", Toast.LENGTH_LONG).show()
            } else {
                service.startSimpleJob(category, appName)
                Toast.makeText(this, "10 sec mein reviews page (star filter laga kar) kholo", Toast.LENGTH_LONG).show()
            }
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
}
