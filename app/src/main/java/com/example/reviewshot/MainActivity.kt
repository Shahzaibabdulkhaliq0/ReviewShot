package com.example.reviewshot

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tvStatus: TextView

    // Har 1 second status text refresh karta hai
    private val refresher = object : Runnable {
        override fun run() {
            val serviceText = if (ReviewService.instance == null) "Service: OFF (Accessibility Settings mein ON karo)" else "Service: ON"
            val tree = getSharedPreferences("rs", MODE_PRIVATE).getString("tree", null)
            val folderText = if (tree == null) "Folder: chuna nahi (default: Pictures/ReviewShot)" else "Folder: " + Uri.parse(tree).lastPathSegment
            tvStatus.text = serviceText + "\n" + folderText + "\n\n" + Shared.status
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Notification (tune) ki permission
        requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)

        val btnFolder = findViewById<Button>(R.id.btnFolder)
        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnStop = findViewById<Button>(R.id.btnStop)
        val btnSettings = findViewById<Button>(R.id.btnSettings)
        tvStatus = findViewById(R.id.tvStatus)

        btnFolder.setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 11)
        }

        btnSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnStop.setOnClickListener {
            ReviewService.instance?.stopNow()
            Toast.makeText(this, "Stop", Toast.LENGTH_SHORT).show()
        }

        btnStart.setOnClickListener {
            val service = ReviewService.instance
            if (service == null) {
                Toast.makeText(this, "Pehle Accessibility service ON karo", Toast.LENGTH_LONG).show()
            } else if (Shared.running) {
                Toast.makeText(this, "Pehle se chal raha hai", Toast.LENGTH_LONG).show()
            } else {
                service.startJob()
                Toast.makeText(this, "8 sec mein shuru. Ab woh screen kholo jo scroll karwani hai", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Folder chunne ke baad
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == 11 && resultCode == RESULT_OK && uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            getSharedPreferences("rs", MODE_PRIVATE).edit().putString("tree", uri.toString()).apply()
            Toast.makeText(this, "Folder set ho gaya", Toast.LENGTH_SHORT).show()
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
