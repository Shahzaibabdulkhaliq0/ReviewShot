package com.example.reviewshot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Shared {
    @Volatile var status: String = "Ready"
    @Volatile var running: Boolean = false
    @Volatile var stopRequested: Boolean = false
    @Volatile var count: Int = 0
}

class ReviewService : AccessibilityService() {

    companion object {
        @Volatile var instance: ReviewService? = null

        // index 0..4 = Slowest .. Max
        val DRAG = longArrayOf(1000, 800, 600, 500, 400)
        val HOLD = longArrayOf(250, 200, 150, 150, 120)
        val SETTLE = longArrayOf(1500, 1000, 700, 500, 400)
        val GAP = longArrayOf(500, 450, 400, 380, 350)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val saveExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var saveFailed = false
    @Volatile private var worker: Thread? = null

    private var bubble: FrameLayout? = null
    private var bubbleIcon: ImageView? = null
    private var bubbleBadge: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            stopNow()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("done", "Done", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("progress", "Progress", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        applyFloating()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        stopNow()
        try { unregisterReceiver(screenOffReceiver) } catch (e: Exception) {}
        removeBubble()
        instance = null
        super.onDestroy()
    }

    // ---------------- job control ----------------

    fun stopNow() {
        if (Shared.running) {
            Shared.stopRequested = true
            worker?.interrupt()
        }
    }

    fun startJob(delayMs: Long) {
        if (Shared.running) return
        Shared.running = true
        Shared.stopRequested = false
        Shared.count = 0
        saveFailed = false
        refreshBubble()
        val t = Thread {
            try {
                runJob(delayMs)
            } catch (e: InterruptedException) {
                Shared.status = "Stopped · " + Shared.count + " shots"
                notifyUser(2, "done", Shared.status)
            } catch (e: Exception) {
                Shared.status = "Error"
                notifyUser(2, "done", "Error")
            } finally {
                Shared.running = false
                setBubbleAlpha(1f)
                refreshBubble()
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(1)
            }
        }
        worker = t
        t.start()
    }

    private fun failJob(msg: String) {
        Shared.status = msg
        notifyUser(2, "done", msg)
    }

    private fun runJob(delayMs: Long) {
        val sp = getSharedPreferences("rs", MODE_PRIVATE)
        val sl = (sp.getInt("scroll", 3) - 1).coerceIn(0, 4)
        val cl = (sp.getInt("capture", 3) - 1).coerceIn(0, 4)
        val dragMs = DRAG[sl]
        val holdMs = HOLD[sl]
        val settle = SETTLE[sl]
        val gap = GAP[cl]
        var extra = 0L
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        var left = (delayMs / 1000).toInt()
        while (left > 0) {
            Shared.status = "Starting in $left"
            notifyUser(1, "progress", Shared.status)
            Thread.sleep(1000)
            left--
        }

        val rootPkg = rootInActiveWindow?.packageName?.toString()
        if (rootPkg == packageName) {
            failJob("Open another screen first")
            return
        }

        var count = 0
        var same = 0
        var lastHash = 0L
        var iter = 0

        while (iter < 1000 && same < 3) {
            iter++
            if (Shared.stopRequested) throw InterruptedException()

            // hide bubble so it is not in the screenshot
            setBubbleAlpha(0f)
            Thread.sleep(110)

            var accepted: Bitmap? = null
            var acceptedHash = 0L
            var tries = 0
            while (accepted == null && tries < 4) {
                tries++
                val a = takeShot()
                Thread.sleep(gap)
                val b = takeShot()
                if (a == null || b == null) {
                    a?.recycle()
                    b?.recycle()
                    Thread.sleep(500)
                    continue
                }
                val ha = shotHash(a)
                val hb = shotHash(b)
                a.recycle()
                if (ha == hb || tries == 4) {
                    accepted = b
                    acceptedHash = hb
                    if (ha != hb) {
                        extra = minOf(extra + 250L, 1500L)
                    }
                } else {
                    b.recycle()
                    Thread.sleep(300)
                }
            }

            setBubbleAlpha(1f)

            val shot = accepted
            if (shot == null) {
                failJob("Capture failed")
                return
            }

            if (count == 0 || acceptedHash != lastHash) {
                count++
                same = 0
                lastHash = acceptedHash
                Shared.count = count
                val n = count
                saveExecutor.execute { saveShot(shot, stamp, n) }
                Shared.status = "Captured $count"
                notifyUser(1, "progress", Shared.status)
                refreshBubble()
            } else {
                same++
                shot.recycle()
            }

            if (same >= 3) break

            var ok = if (same == 2) scrollForwardAction() else preciseScroll(dragMs, holdMs)
            if (!ok) ok = simpleSwipe()

            Thread.sleep(settle + extra + 600L * same)
        }

        saveExecutor.submit(Runnable { }).get(30, TimeUnit.SECONDS)

        if (saveFailed) {
            failJob("Save failed · check folder")
        } else {
            Shared.status = "Done · $count shots"
            notifyUser(2, "done", Shared.status)
        }
    }

    // ---------------- screenshot ----------------

    private fun takeShot(): Bitmap? {
        var bmp = takeShotOnce()
        if (bmp == null) {
            Thread.sleep(450)
            bmp = takeShotOnce()
        }
        return bmp
    }

    private fun takeShotOnce(): Bitmap? {
        val latch = CountDownLatch(1)
        var out: Bitmap? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                try {
                    val hb = r.hardwareBuffer
                    val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)
                    out = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    hb.close()
                } catch (e: Exception) {
                }
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                latch.countDown()
            }
        })
        latch.await(3, TimeUnit.SECONDS)
        return out
    }

    private fun shotHash(b: Bitmap): Long {
        var h = 1125899906842597L
        var y = 120
        val endY = b.height - 40
        while (y < endY) {
            var x = 0
            while (x < b.width) {
                h = 31 * h + (b.getPixel(x, y) and 0x00F0F0F0)
                x += 24
            }
            y += 24
        }
        return h
    }

    private fun saveShot(b: Bitmap, stamp: String, n: Int) {
        try {
            val name = "shot_" + stamp + "_" + n.toString().padStart(4, '0') + ".jpg"
            val tree = getSharedPreferences("rs", MODE_PRIVATE).getString("tree", null)
            var out: OutputStream? = null
            if (tree != null) {
                val treeUri = Uri.parse(tree)
                val docId = DocumentsContract.getTreeDocumentId(treeUri)
                val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                val doc = DocumentsContract.createDocument(contentResolver, parent, "image/jpeg", name)
                if (doc != null) out = contentResolver.openOutputStream(doc)
            }
            if (out == null) {
                val v = ContentValues()
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name)
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ReviewShot")
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                if (uri != null) out = contentResolver.openOutputStream(uri)
            }
            if (out == null) {
                saveFailed = true
            } else {
                b.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.close()
            }
        } catch (e: Exception) {
            saveFailed = true
        } finally {
            b.recycle()
        }
    }

    // ---------------- scrolling ----------------

    private fun runGesture(s: GestureDescription.StrokeDescription): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        val g = GestureDescription.Builder().addStroke(s).build()
        val started = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }, null)
        if (!started) return false
        latch.await(5, TimeUnit.SECONDS)
        return ok
    }

    private fun preciseScroll(dragMs: Long, holdMs: Long): Boolean {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        val y1 = m.heightPixels * 0.88f
        val y2 = m.heightPixels * 0.12f
        val p1 = Path()
        p1.moveTo(x, y1)
        p1.lineTo(x, y2)
        val s1 = GestureDescription.StrokeDescription(p1, 0, dragMs, true)
        if (!runGesture(s1)) return false
        val p2 = Path()
        p2.moveTo(x, y2)
        p2.lineTo(x, y2)
        val s2 = s1.continueStroke(p2, 0, holdMs, false)
        return runGesture(s2)
    }

    private fun simpleSwipe(): Boolean {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f
        val p = Path()
        p.moveTo(x, m.heightPixels * 0.80f)
        p.lineTo(x, m.heightPixels * 0.20f)
        return runGesture(GestureDescription.StrokeDescription(p, 0, 450))
    }

    private fun scrollForwardAction(): Boolean {
        val root = rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isScrollable && n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
            for (i in 0 until n.childCount) {
                val c = n.getChild(i)
                if (c != null) queue.add(c)
            }
        }
        return false
    }

    // ---------------- notifications ----------------

    private fun notifyUser(id: Int, channel: String, text: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val b = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_camera)
            .setContentTitle("ReviewShot")
            .setContentText(text)
            .setOnlyAlertOnce(true)
        if (channel == "progress") b.setOngoing(true)
        nm.notify(id, b.build())
    }

    // ---------------- floating bubble ----------------

    fun applyFloating() {
        ui.post {
            val want = getSharedPreferences("rs", MODE_PRIVATE).getBoolean("floating", true)
            if (want && bubble == null) addBubble()
            if (!want && bubble != null) removeBubble()
        }
    }

    private fun addBubble() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density
        val size = (56 * d).toInt()
        val pad = (14 * d).toInt()

        val root = FrameLayout(this)
        val icon = ImageView(this)
        icon.setImageResource(R.drawable.ic_play)
        icon.setBackgroundResource(R.drawable.bg_bubble_idle)
        icon.setPadding(pad, pad, pad, pad)
        root.addView(icon, FrameLayout.LayoutParams(size, size))

        val badge = TextView(this)
        badge.setBackgroundResource(R.drawable.bg_badge)
        badge.setTextColor(Color.WHITE)
        badge.textSize = 10f
        badge.gravity = Gravity.CENTER
        badge.setPadding((5 * d).toInt(), 0, (5 * d).toInt(), 0)
        badge.visibility = android.view.View.GONE
        val bl = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, (18 * d).toInt())
        bl.gravity = Gravity.TOP or Gravity.END
        root.addView(badge, bl)

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = resources.displayMetrics.widthPixels - size - (8 * d).toInt()
        lp.y = (resources.displayMetrics.heightPixels * 0.4f).toInt()

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        root.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (Math.abs(dx) > 12 || Math.abs(dy) > 12) moved = true
                    if (moved) {
                        lp.x = startX + dx
                        lp.y = startY + dy
                        wm.updateViewLayout(root, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onBubbleTap()
                    true
                }
                else -> true
            }
        }

        try {
            wm.addView(root, lp)
            bubble = root
            bubbleIcon = icon
            bubbleBadge = badge
            bubbleParams = lp
            refreshBubble()
        } catch (e: Exception) {
            bubble = null
        }
    }

    private fun removeBubble() {
        val b = bubble ?: return
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(b)
        } catch (e: Exception) {
        }
        bubble = null
        bubbleIcon = null
        bubbleBadge = null
        bubbleParams = null
    }

    private fun onBubbleTap() {
        if (Shared.running) stopNow() else startJob(1000)
    }

    private fun setBubbleAlpha(a: Float) {
        ui.post { bubble?.alpha = a }
    }

    private fun refreshBubble() {
        ui.post {
            val icon = bubbleIcon
            val badge = bubbleBadge
            if (icon != null && badge != null) {
                if (Shared.running) {
                    icon.setImageResource(R.drawable.ic_stop)
                    icon.setBackgroundResource(R.drawable.bg_bubble_run)
                    badge.text = Shared.count.toString()
                    badge.visibility = android.view.View.VISIBLE
                } else {
                    icon.setImageResource(R.drawable.ic_play)
                    icon.setBackgroundResource(R.drawable.bg_bubble_idle)
                    badge.visibility = android.view.View.GONE
                }
            }
        }
    }
}
