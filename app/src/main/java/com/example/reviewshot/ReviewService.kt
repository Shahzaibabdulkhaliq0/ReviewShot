package com.example.reviewshot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Environment
import android.provider.MediaStore
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

// Activity aur Service ke beech shared status
object Shared {
    @Volatile var status: String = "Ready. Category aur App name likho, phir START dabao."
    @Volatile var running: Boolean = false
    @Volatile var stopRequested: Boolean = false
}

// Screen ka ek element (text, description, jagah)
class Item(val node: AccessibilityNodeInfo, val text: String, val desc: String, val rect: Rect) {
    val label: String get() = (text + " " + desc).trim()
}

class ReviewService : AccessibilityService() {

    companion object {
        @Volatile var instance: ReviewService? = null
    }

    private val shotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    // ------------------------------------------------------------------
    // START: Activity isko call karti hai
    // ------------------------------------------------------------------
    fun startJob(category: String, appName: String) {
        Shared.running = true
        Shared.stopRequested = false
        Thread {
            try {
                runJob(category, appName)
            } catch (e: Exception) {
                fail("Error: " + e.toString())
            } finally {
                Shared.running = false
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // MAIN KAAM: upar se neeche, 5 star se 1 star tak
    // ------------------------------------------------------------------
    private fun runJob(category: String, appName: String) {
        val illegal = Regex("[\\\\/:*?\"<>|]")
        val cat = category.replace(illegal, "_")
        val app = appName.replace(illegal, "_")
        val counts = IntArray(6)

        // 1) 10 second countdown (is dauran Play Store ka reviews page kholo)
        for (sec in 10 downTo 1) {
            Shared.status = "Start hone mein $sec sec... Play Store ka reviews page kholo"
            Thread.sleep(1000)
        }

        // 2) Check: Play Store screen par hain?
        if (readScreen().isEmpty()) {
            fail("Play Store ki screen nahi mili. Reviews page khol kar dobara START karo.")
            return
        }

        // 3) 5 se 1 star tak
        for (star in 5 downTo 1) {

            if (Shared.stopRequested) {
                finish("Stop kar diya", counts)
                return
            }

            // A) Page ke top par jao (Search reviews bar dikhne tak)
            Shared.status = "${star}★: page ke top par ja raha hoon"
            var atTop = false
            for (tries in 1..80) {
                val now = readScreen()
                if (now.any { it.label.contains("Search reviews", ignoreCase = true) }) {
                    atTop = true
                    break
                }
                swipe(0.25f, 0.85f, 250)
                Thread.sleep(900)
            }
            if (!atTop) {
                fail("Reviews page ka top nahi mila (Search reviews bar nahi dikha)")
                return
            }
            Thread.sleep(2500)   // fling khatam hone do, warna chip hil raha hota hai

            // B+C) Rating chip se bottom sheet kholo (kai tareeqon se), phir star ka option dabao
            Shared.status = "${star}★: rating filter select kar raha hoon"
            val menuRegex = Regex("(?i)^\\s*" + star + "\\s*-?\\s*(★|stars?)?\\s*(selected)?\\s*\$")
            var chosen = false
            if (openRatingSheet()) {
                var menuItem: Item? = null
                for (attempt in 1..3) {
                    val sheetItems = readScreen()
                    menuItem = sheetItems.firstOrNull {
                        (menuRegex.matches(it.text) || menuRegex.matches(it.desc)) &&
                            it.node.isClickable &&
                            it.rect.width() > 600
                    }
                    if (menuItem != null) {
                        break
                    }
                    Thread.sleep(1000)
                }
                if (menuItem != null) {
                    clickItem(menuItem, false)
                    Thread.sleep(3500)
                    chosen = true
                } else {
                    dumpScreen("${star}★ sheet khul gayi lekin option nahi mila")
                }
            } else {
                dumpScreen("${star}★ rating sheet khul nahi saki (6 tareeqe try kiye)")
            }

            // D) Agar app khud select na kar saki, to tum khud select karo. App intezar karegi
            if (!chosen) {
                Shared.status = "${star}★: Rating chip se ${star} ★ khud select karo (90 sec ka time)"
                notifyUser(3, "ReviewShot: ${star}★ khud select karo", "Rating chip dabao aur ${star} ★ chuno. Phir app khud aage chalegi.", true)
                for (w in 1..90) {
                    if (Shared.stopRequested || starSelected(star)) {
                        break
                    }
                    Thread.sleep(1000)
                }
                Thread.sleep(3000)
            }

            if (Shared.stopRequested) {
                finish("Stop kar diya", counts)
                return
            }

            // E) Check: rating chip mein ab wohi number dikh raha hai?
            if (!starSelected(star)) {
                dumpScreen("${star}★ select hone ka confirm nahi hua")
                fail("${star}★ filter lag gaya ya nahi, confirm nahi hua. Debug file save hui hai.")
                return
            }

            // F) Screenshot lo, scroll karo, jab tak list khatam na ho
            val folder = Environment.DIRECTORY_PICTURES + "/reviews/" + cat + "/" + app + "/" + star + "★/"
            val taken = scrollAndShoot(folder, "${star}star_", "${star}★", counts.sum())
            if (taken < 0) {
                return
            }
            counts[star] = taken
            if (Shared.stopRequested) {
                finish("Stop kar diya", counts)
                return
            }
        }

        finish("Kaam mukammal", counts)
    }

    // ------------------------------------------------------------------
    // SIMPLE MODE: jahan screen hai wahin se scroll + screenshots, ek hi folder mein
    // (star filter tum khud lagao)
    // ------------------------------------------------------------------
    fun startSimpleJob(category: String, appName: String) {
        Shared.running = true
        Shared.stopRequested = false
        Thread {
            try {
                runSimple(category, appName)
            } catch (e: Exception) {
                fail("Error: " + e.toString())
            } finally {
                Shared.running = false
            }
        }.start()
    }

    private fun runSimple(category: String, appName: String) {
        val illegal = Regex("[\\\\/:*?\"<>|]")
        val cat = category.replace(illegal, "_")
        val app = appName.replace(illegal, "_")

        for (sec in 10 downTo 1) {
            Shared.status = "Simple mode: $sec sec mein shuru. Play Store reviews page kholo"
            Thread.sleep(1000)
        }
        if (readScreen().isEmpty()) {
            fail("Play Store ki screen nahi mili. Reviews page khol kar dobara START karo.")
            return
        }

        val folder = Environment.DIRECTORY_PICTURES + "/reviews/" + cat + "/" + app + "/"
        val taken = scrollAndShoot(folder, "shot_", "Simple", 0)
        if (taken < 0) {
            return
        }
        val title = if (Shared.stopRequested) "Stop kar diya" else "Kaam mukammal"
        val summary = "Total $taken screenshots. Folder: Pictures/reviews/$cat/$app"
        Shared.status = "$title. $summary"
        notifyUser(2, "ReviewShot: $title", summary, true)
    }

    // Scroll + screenshot loop. Return: kitne screenshots bane, ya -1 agar masla aaya
    private fun scrollAndShoot(folder: String, prefix: String, label: String, totalSoFar: Int): Int {
        var shotNo = 0
        var sameHash = 0
        var sameTree = 0
        var lastHash = 0L
        var lastTree = 0
        var first = true

        while (shotNo < 500) {
            if (Shared.stopRequested) {
                return shotNo
            }

            val bmp = takeShot()
            if (bmp == null) {
                fail("Screenshot nahi ban saka")
                return -1
            }
            val hash = shotHash(bmp)
            val tree = signature(readScreen())

            if (first || hash != lastHash) {
                shotNo++
                val name = prefix + shotNo.toString().padStart(3, '0') + ".jpg"
                val saved = saveShot(bmp, folder, name)
                if (!saved) {
                    bmp.recycle()
                    fail("Screenshot save nahi hua: $folder")
                    return -1
                }
                sameHash = 0
                sameTree = 0
                Shared.status = "$label: $shotNo screenshots (total ${totalSoFar + shotNo})"
                notifyUser(1, "ReviewShot chal raha hai", Shared.status, false)
            } else {
                sameHash++
                if (tree == lastTree) {
                    sameTree++
                }
            }
            first = false
            lastHash = hash
            lastTree = tree
            bmp.recycle()

            // List khatam: screen bhi wohi, aur tree bhi wohi, 3 baar lagatar
            if (sameHash >= 3 && sameTree >= 3) {
                break
            }

            // Scroll karo (thoda overlap ke saath). Atak jaye to doosra tareeqa
            if (sameHash == 2) {
                scrollForwardAction()
            } else {
                swipe(0.78f, 0.28f, 900)
            }
            Thread.sleep(1800L + 700L * sameHash)
        }
        return shotNo
    }

    private fun scrollForwardAction() {
        val items = readScreen()
        val list = items.firstOrNull { it.node.isScrollable && it.rect.height() > 800 }
        list?.node?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    // Screenshot ka chhota sa "fingerprint": do screenshot same hain ya nahi
    private fun shotHash(bmp: Bitmap): Long {
        var h = 1125899906842597L
        var y = (bmp.height * 0.08).toInt()
        val yEnd = (bmp.height * 0.92).toInt()
        while (y < yEnd) {
            var x = 0
            while (x < bmp.width) {
                h = h * 31 + bmp.getPixel(x, y)
                x += 24
            }
            y += 24
        }
        return h
    }

    // ------------------------------------------------------------------
    // Helper: screen ke saare nodes padhna (sirf Play Store ki windows)
    // ------------------------------------------------------------------
    private fun readScreen(): List<Item> {
        val out = ArrayList<Item>()
        for (w in windows) {
            val r = w.root
            if (r != null && r.packageName?.toString() == "com.android.vending") {
                r.refresh()
                collect(r, out)
            }
        }
        if (out.isEmpty()) {
            val r = rootInActiveWindow
            if (r != null && r.packageName?.toString() == "com.android.vending") {
                r.refresh()
                collect(r, out)
            }
        }
        return out
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<Item>) {
        if (node == null) {
            return
        }
        if (node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val t = node.text?.toString() ?: ""
            val d = node.contentDescription?.toString() ?: ""
            out.add(Item(node, t, d, rect))
        }
        for (i in 0 until node.childCount) {
            collect(node.getChild(i), out)
        }
    }

    private fun signature(items: List<Item>): Int {
        return items.joinToString("|") { it.text + "~" + it.desc }.hashCode()
    }

    // Sort chip (Most relevant / Newest / Rating) ka box
    private fun findSortRect(items: List<Item>): Rect? {
        val names = listOf("most relevant", "newest", "rating")
        val sortItem = items.firstOrNull {
            names.contains(it.text.trim().lowercase()) || names.contains(it.desc.trim().lowercase())
        } ?: return null

        var box: AccessibilityNodeInfo? = sortItem.node
        var hops = 0
        while (box != null && !box.isClickable && hops < 5) {
            box = box.parent
            hops++
        }
        val rect = Rect()
        if (box != null && box.isClickable) {
            box.getBoundsInScreen(rect)
        } else {
            rect.set(sortItem.rect)
        }
        return rect
    }

    // Sort chip ke bilkul right wala (usi row ka) pehla chip = rating chip
    private fun findRatingChip(items: List<Item>, sortRect: Rect): Item? {
        val rowY = sortRect.centerY()
        val candidates = items.filter {
            it.rect.left >= sortRect.right - 5 &&
                abs(it.rect.centerY() - rowY) < 90 &&
                (it.text.isNotEmpty() || it.desc.isNotEmpty())
        }.sortedBy { it.rect.left }
        return candidates.firstOrNull()
    }

    // ------------------------------------------------------------------
    // Helper: rating sheet kholna (kai tareeqe) aur check karna
    // ------------------------------------------------------------------
    private fun isSheetOpen(items: List<Item>): Boolean {
        return items.any { it.text.trim() == "Rating" && it.rect.top > 900 }
    }

    private fun starSelected(star: Int): Boolean {
        val items = readScreen()
        val sortRect = findSortRect(items) ?: return false
        val rowRegex = Regex("(?i)(^|[^0-9.])" + star + "([^0-9.]|\$)")
        return items.any {
            it.rect.left >= sortRect.right - 5 &&
                abs(it.rect.centerY() - sortRect.centerY()) < 90 &&
                (rowRegex.containsMatchIn(it.text) || rowRegex.containsMatchIn(it.desc))
        }
    }

    private fun openRatingSheet(): Boolean {
        for (way in 1..6) {
            val items = readScreen()
            if (isSheetOpen(items)) {
                return true
            }
            val sortRect = findSortRect(items)
            val chip = if (sortRect == null) null else findRatingChip(items, sortRect)
            if (chip == null) {
                Thread.sleep(1500)
                continue
            }
            var box: AccessibilityNodeInfo? = chip.node
            var hops = 0
            while (box != null && !box.isClickable && hops < 6) {
                box = box.parent
                hops++
            }
            val boxRect = Rect()
            if (box != null && box.isClickable) {
                box.getBoundsInScreen(boxRect)
            } else {
                boxRect.set(chip.rect)
            }

            if (way == 1) {
                box?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else if (way == 2) {
                chip.node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                Thread.sleep(300)
                box?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else if (way == 3) {
                tapAt(boxRect.centerX(), boxRect.centerY())
            } else if (way == 4) {
                tapAt(boxRect.right - 70, boxRect.centerY())
            } else if (way == 5) {
                tapAt(boxRect.left + 70, boxRect.centerY())
            } else {
                chip.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            Thread.sleep(1500)
            if (isSheetOpen(readScreen())) {
                return true
            }
        }
        return false
    }

    private fun tapAt(x: Int, y: Int) {
        val p = Path()
        p.moveTo(x.toFloat(), y.toFloat())
        gesture(p, 60)
    }

    // ------------------------------------------------------------------
    // Helper: click / tap
    // ------------------------------------------------------------------
    private fun clickItem(item: Item, forceTap: Boolean) {
        var done = false
        if (!forceTap) {
            var target: AccessibilityNodeInfo? = item.node
            var hops = 0
            while (target != null && !target.isClickable && hops < 6) {
                target = target.parent
                hops++
            }
            if (target != null && target.isClickable) {
                done = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        if (!done) {
            val p = Path()
            p.moveTo(item.rect.centerX().toFloat(), item.rect.centerY().toFloat())
            gesture(p, 60)
        }
    }

    // ------------------------------------------------------------------
    // Helper: swipe / gesture
    // ------------------------------------------------------------------
    private fun swipe(fromFrac: Float, toFrac: Float, ms: Long): Boolean {
        val dm = resources.displayMetrics
        val p = Path()
        p.moveTo(dm.widthPixels / 2f, dm.heightPixels * fromFrac)
        p.lineTo(dm.widthPixels / 2f, dm.heightPixels * toFrac)
        return gesture(p, ms)
    }

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val latch = CountDownLatch(1)
        var completed = false
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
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

    // ------------------------------------------------------------------
    // Helper: screenshot lena aur save karna
    // ------------------------------------------------------------------
    private fun takeShot(): Bitmap? {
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

    private fun saveShot(bmp: Bitmap, relativePath: String, name: String): Boolean {
        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name)
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        values.put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        val out = contentResolver.openOutputStream(uri) ?: return false
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        out.close()
        return true
    }

    // Masla aaye to screen ke saare texts ek file mein likh deta hai (fix karne ke liye)
    private fun dumpScreen(title: String) {
        try {
            val sb = StringBuilder()
            sb.append(title).append("\n")
            sb.append("windows: ")
            for (w in windows) {
                sb.append(w.type).append(":").append(w.root?.packageName).append(" ")
            }
            sb.append("\n\n")
            for (item in readScreen()) {
                sb.append(item.rect.toShortString())
                sb.append(" | text='").append(item.text).append("'")
                sb.append(" | desc='").append(item.desc).append("'")
                sb.append(" | class=").append(item.node.className)
                sb.append(" | clickable=").append(item.node.isClickable)
                sb.append(" | enabled=").append(item.node.isEnabled)
                sb.append(" | checked=").append(item.node.isChecked)
                sb.append("\n")
            }
            val values = ContentValues()
            values.put(MediaStore.Downloads.DISPLAY_NAME, "dump_" + System.currentTimeMillis() + ".txt")
            values.put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            values.put(MediaStore.Downloads.RELATIVE_PATH, "Download/ReviewShot_debug/")
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                val out = contentResolver.openOutputStream(uri)
                out?.write(sb.toString().toByteArray())
                out?.close()
            }
        } catch (e: Exception) {
            // debug file na bane to koi masla nahi
        }
    }

    // ------------------------------------------------------------------
    // Helper: notification (tune) aur khatma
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
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .build()
        if (loud) {
            nm.cancel(1)
        }
        nm.notify(id, n)
    }

    private fun finish(title: String, counts: IntArray) {
        val summary = "5★ ${counts[5]}, 4★ ${counts[4]}, 3★ ${counts[3]}, 2★ ${counts[2]}, 1★ ${counts[1]} (total ${counts.sum()}). Pictures/reviews folder dekho."
        Shared.status = "$title. $summary"
        notifyUser(2, "ReviewShot: $title", summary, true)
    }

    private fun fail(reason: String) {
        Shared.status = "Ruk gaya: $reason"
        dumpScreen("FAIL: $reason")
        notifyUser(2, "ReviewShot ruk gaya", reason, true)
    }
}
