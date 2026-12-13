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
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// Activity aur Service ke beech shared status
object Shared {
    @Volatile var status: String = "Ready. Folder chuno, phir START dabao."
    @Volatile var running: Boolean = false
    @Volatile var stopRequested: Boolean = false
}

class ReviewService : AccessibilityService() {

    companion object {
        @Volatile var instance: ReviewService? = null
    }

    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val saveExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var saveFailed = false

    @Volatile
    private var worker: Thread? = null

    private var receiverOn = false

    // Screen lock hote hi foran ruk jao
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopNow()
        }
    }

    override fun onServiceConnected() {
        instance = this
        if (!receiverOn) {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            receiverOn = true
        }
    }

    override fun onDestroy() {
        stopNow()
        if (receiverOn) {
            try {
                unregisterReceiver(screenOffReceiver)
            } catch (e: Exception) {
            }
            receiverOn = false
        }
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    // ------------------------------------------------------------------
    // STOP: foran ruk jao (thread ko interrupt kar do)
    // ------------------------------------------------------------------
    fun stopNow() {
        Shared.stopRequested = true
        worker?.interrupt()
    }

    // ------------------------------------------------------------------
    // START
    // ------------------------------------------------------------------
    fun startJob() {
        if (Shared.running) {
            return
        }
        Shared.running = true
        Shared.stopRequested = false
        saveFailed = false
        val t = Thread {
            try {
                runJob()
            } catch (e: InterruptedException) {
                Shared.status = "Ruk gaya (stop ya screen lock)."
                notifyUser(2, "ReviewShot ruk gaya", "Tumne stop kiya ya screen lock hui.", false)
            } catch (e: Exception) {
                fail("Error: " + e.toString())
            } finally {
                Shared.running = false
                getSystemService(NotificationManager::class.java).cancel(1)
            }
        }
        worker = t
        t.start()
    }

    // ------------------------------------------------------------------
    // MAIN KAAM: screen ka screenshot, poori screen scroll, dobara screenshot ...
    // jab tak end na aa jaye
    // ------------------------------------------------------------------
    private fun runJob() {
        // 1) Countdown: is dauran jo screen scroll karwani hai woh kholo
        for (sec in 8 downTo 1) {
            Shared.status = "$sec sec mein shuru hoga. Jo screen scroll karwani hai woh kholo."
            Thread.sleep(1000)
        }

        val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
        if (pkg == "com.example.reviewshot") {
            fail("ReviewShot hi khuli hai. Doosri screen kholo aur dobara START karo.")
            return
        }

        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
        var shotNo = 0
        var sameCount = 0
        var lastHash = 0L
        var first = true

        while (shotNo < 1000) {
            if (Shared.stopRequested) {
                throw InterruptedException()
            }
            if (saveFailed) {
                fail("Screenshot save nahi hua. Folder dobara chuno.")
                return
            }

            // 2) Poori screen ka screenshot. Do baar le kar dekhta hai ke screen thehar gayi hai
            //    (images load ho chuki hain), tabhi aage barhta hai
            var bmp: Bitmap? = null
            var hash = 0L
            for (t in 1..4) {
                val a = takeShot()
                if (a == null) {
                    break
                }
                val ha = shotHash(a)
                Thread.sleep(380)
                val b = takeShot()
                if (b == null) {
                    bmp = a
                    hash = ha
                    break
                }
                val hb = shotHash(b)
                if (ha == hb || t == 4) {
                    a.recycle()
                    bmp = b
                    hash = hb
                    break
                }
                a.recycle()
                b.recycle()
                Thread.sleep(150)
            }
            if (bmp == null) {
                fail("Screenshot nahi ban saka")
                return
            }

            if (first || hash != lastHash) {
                shotNo++
                val name = "shot_" + stamp + "_" + shotNo.toString().padStart(4, '0') + ".jpg"
                val toSave: Bitmap = bmp
                // Save peeche (background) mein hota hai, scroll ruka nahi rehta
                saveExecutor.execute {
                    val ok = saveShot(toSave, name)
                    toSave.recycle()
                    if (!ok) {
                        saveFailed = true
                    }
                }
                sameCount = 0
                Shared.status = "$shotNo screenshots ho gaye"
                notifyUser(1, "ReviewShot chal raha hai", Shared.status, false)
            } else {
                sameCount++
                bmp.recycle()
            }
            first = false
            lastHash = hash

            // 3) Screen 3 baar lagatar wohi rahi to list khatam
            if (sameCount >= 3) {
                break
            }

            // 4) Poori screen scroll karo. Atak jaye to doosra tareeqa
            if (sameCount == 2) {
                scrollForwardAction()
            } else {
                val ok = preciseScroll()
                if (!ok) {
                    simpleSwipe()
                }
            }
            Thread.sleep(500L + 700L * sameCount)
        }

        // Baqi bache hue screenshots save hone ka intezar
        saveExecutor.submit(Runnable { }).get(30, TimeUnit.SECONDS)
        if (saveFailed) {
            fail("Screenshot save nahi hua. Folder dobara chuno.")
            return
        }

        val summary = "Total $shotNo screenshots ho gaye."
        Shared.status = "Khatam. $summary"
        notifyUser(2, "ReviewShot: kaam mukammal", summary, true)
    }

    // ------------------------------------------------------------------
    // Scroll: ek poori screen (thoda sa overlap), ungli rok kar uthate hain taake fling na ho
    // ------------------------------------------------------------------
    private fun preciseScroll(): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val fromY = dm.heightPixels * 0.88f
        val toY = dm.heightPixels * 0.12f

        val p1 = Path()
        p1.moveTo(x, fromY)
        p1.lineTo(x, toY)
        val s1 = GestureDescription.StrokeDescription(p1, 0, 500, true)
        if (!dispatchStroke(s1)) {
            return false
        }

        // Ungli wahin 150 ms rok kar chhodo (fling nahi hoga)
        val p2 = Path()
        p2.moveTo(x, toY)
        val s2 = s1.continueStroke(p2, 0, 150, false)
        return dispatchStroke(s2)
    }

    private fun simpleSwipe() {
        val dm = resources.displayMetrics
        val p = Path()
        p.moveTo(dm.widthPixels / 2f, dm.heightPixels * 0.88f)
        p.lineTo(dm.widthPixels / 2f, dm.heightPixels * 0.12f)
        dispatchStroke(GestureDescription.StrokeDescription(p, 0, 600))
    }

    private fun dispatchStroke(stroke: GestureDescription.StrokeDescription): Boolean {
        val latch = CountDownLatch(1)
        var completed = false
        val g = GestureDescription.Builder().addStroke(stroke).build()
        val sent = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                completed = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }, null)
        if (!sent) {
            return false
        }
        latch.await(10, TimeUnit.SECONDS)
        return completed
    }

    // Backup tareeqa: list ko system se "agla page" kehna
    private fun scrollForwardAction() {
        val list = findScrollable(rootInActiveWindow)
        list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun findScrollable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) {
            return null
        }
        if (node.isScrollable) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.height() > 800) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findScrollable(node.getChild(i))
            if (found != null) {
                return found
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // Screenshot lena
    // ------------------------------------------------------------------
    private fun takeShot(): Bitmap? {
        var r = takeShotOnce()
        if (r == null) {
            Thread.sleep(450)
            r = takeShotOnce()
        }
        return r
    }

    private fun takeShotOnce(): Bitmap? {
        val latch = CountDownLatch(1)
        var result: Bitmap? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                result = hw?.copy(Bitmap.Config.ARGB_8888, false)
                screenshot.hardwareBuffer.close()
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                latch.countDown()
            }
        })
        latch.await(10, TimeUnit.SECONDS)
        return result
    }

    // Screenshot ka chhota sa "fingerprint": do screenshot same hain ya nahi
    private fun shotHash(bmp: Bitmap): Long {
        var h = 1125899906842597L
        var y = (bmp.height * 0.08).toInt()
        val yEnd = (bmp.height * 0.92).toInt()
        while (y < yEnd) {
            var x = 0
            while (x < bmp.width) {
                h = h * 31 + (bmp.getPixel(x, y) and 0x00F0F0F0)
                x += 24
            }
            y += 24
        }
        return h
    }

    // ------------------------------------------------------------------
    // Save: tumhare chune hue folder mein. Folder na chuna ho to Pictures/ReviewShot
    // ------------------------------------------------------------------
    private fun saveShot(bmp: Bitmap, name: String): Boolean {
        val treeStr = getSharedPreferences("rs", Context.MODE_PRIVATE).getString("tree", null)

        if (treeStr != null) {
            try {
                val tree = Uri.parse(treeStr)
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val doc = DocumentsContract.createDocument(contentResolver, parent, "image/jpeg", name) ?: return false
                val out = contentResolver.openOutputStream(doc) ?: return false
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.close()
                return true
            } catch (e: Exception) {
                return false
            }
        }

        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name)
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ReviewShot/")
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        val out = contentResolver.openOutputStream(uri) ?: return false
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        out.close()
        return true
    }

    // ------------------------------------------------------------------
    // Notification (tune)
    // ------------------------------------------------------------------
    private fun notifyUser(id: Int, title: String, text: String, loud: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("done", "Kaam khatam", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("progress", "Progress", NotificationManager.IMPORTANCE_LOW))
        val channelId = if (loud) "done" else "progress"
        val n = Notification.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .build()
        if (loud) {
            nm.cancel(1)
        }
        nm.notify(id, n)
    }

    private fun fail(reason: String) {
        Shared.status = "Ruk gaya: $reason"
        notifyUser(2, "ReviewShot ruk gaya", reason, true)
    }
}
