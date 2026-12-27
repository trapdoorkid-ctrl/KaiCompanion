package com.kai.companion

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Kai's hands. This is the maximum device control Android allows an app
 * without root: see/tap/swipe/type on whatever app is in front of the user,
 * driven through the Accessibility framework.
 *
 * Everything here re-reads the live window tree on each call (node references
 * go stale the moment the screen changes), and destructive taps (Delete,
 * Pay, Uninstall, ...) must pass [confirmHandler] first, which the overlay
 * service wires to an on-screen "Kai wants to tap X — Do it / Cancel" prompt.
 */
class KaiAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: KaiAccessibilityService? = null

        /** Set by the overlay layer. Returns true only if the user tapped "Do it". */
        @Volatile
        var confirmHandler: ((String) -> Boolean)? = null

        @Volatile
        var currentPackage: String = ""
            private set

        @Volatile
        var currentClass: String = ""
            private set

        private val notificationRing = ArrayDeque<String>()

        private fun recordNotification(text: String) {
            synchronized(notificationRing) {
                notificationRing.addFirst(text)
                while (notificationRing.size > 25) notificationRing.removeLast()
            }
        }

        fun recentNotifications(): List<String> = synchronized(notificationRing) {
            notificationRing.toList()
        }

        private val DESTRUCTIVE = Regex(
            "\\b(delete|remove|uninstall|erase|wipe|format|factory reset|pay|buy|purchase|checkout|transfer|send money|confirm payment|destroy|overwrite)\\b",
            RegexOption.IGNORE_CASE
        )

        fun isDestructive(label: String): Boolean = DESTRUCTIVE.containsMatchIn(label)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val myExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kai-accessibility").apply { isDaemon = true }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        try {
            when (e.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    currentPackage = e.packageName?.toString().orEmpty()
                    currentClass = e.className?.toString().orEmpty()
                }
                AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                    val text = e.text?.joinToString(" ") { it.toString() }.orEmpty().trim()
                    if (text.isNotEmpty()) {
                        recordNotification("${e.packageName}: $text")
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        myExecutor.shutdownNow()
    }

    // ------------------------------------------------------------------
    // Threading helpers
    // ------------------------------------------------------------------

    private fun <T> onMainBlocking(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Any? = null
        var error: Throwable? = null
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(8, TimeUnit.SECONDS)) throw IllegalStateException("Timed out talking to the screen")
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun dispatchStrokes(
        strokes: List<Pair<GestureDescriptionStroke, Long>>,
        timeoutMs: Long = 3000
    ): Boolean {
        val builder = GestureDescription.Builder()
        for ((stroke, startAt) in strokes) {
            builder.addStroke(stroke.toAndroid(startAt))
        }
        val description = builder.build()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Already on main: dispatch and report acceptance. Completion
            // callbacks are delivered on main too, so waiting would deadlock.
            return try {
                dispatchGesture(description, null, mainHandler)
            } catch (_: Exception) {
                false
            }
        }
        var accepted = false
        var completed = false
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                accepted = dispatchGesture(description, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed = true
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        latch.countDown()
                    }
                }, mainHandler)
                if (!accepted) latch.countDown()
            } catch (_: Exception) {
                latch.countDown()
            }
        }
        latch.await(timeoutMs + 2500, TimeUnit.MILLISECONDS)
        return accepted && completed
    }

    private class GestureDescriptionStroke(
        val path: Path,
        val durationMs: Long,
        val willContinue: Boolean = false
    ) {
        fun toAndroid(startTimeMs: Long): GestureDescription.StrokeDescription =
            GestureDescription.StrokeDescription(path, startTimeMs, durationMs, willContinue)
    }

    private fun linePath(x1: Float, y1: Float, x2: Float, y2: Float): Path {
        val p = Path()
        p.moveTo(x1, y1)
        val mx = (x1 + x2) / 2f
        val my = (y1 + y2) / 2f
        p.cubicTo(
            x1 + (mx - x1) * 0.3f, y1 + (my - y1) * 0.3f,
            x2 - (mx - x1) * 0.3f, y2 - (my - y1) * 0.3f,
            x2, y2
        )
        return p
    }

    // ------------------------------------------------------------------
    // Gestures: tap / long-press / swipe / drag / pinch
    // ------------------------------------------------------------------

    fun tapAt(x: Int, y: Int): String {
        demandPointOnScreen(x, y)?.let { return it }
        confirmIfDestructiveAt(x, y)?.let { return it }
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x + 1f, y.toFloat())
        }
        val ok = dispatchStrokes(listOf(GestureDescriptionStroke(path, 70) to 0L))
        return if (ok) "Tapped at ($x, $y)" else "Tap at ($x, $y) was not accepted by Android"
    }

    fun longPressAt(x: Int, y: Int, durationMs: Long = 650): String {
        demandPointOnScreen(x, y)?.let { return it }
        confirmIfDestructiveAt(x, y)?.let { return it }
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x + 1f, y.toFloat())
        }
        val ok = dispatchStrokes(listOf(GestureDescriptionStroke(path, durationMs.coerceIn(350, 2500)) to 0L))
        return if (ok) "Long-pressed at ($x, $y)" else "Long-press at ($x, $y) was not accepted by Android"
    }

    fun swipeCoords(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350, drag: Boolean = false): String {
        val d = durationMs.coerceIn(120, 3000)
        val ok = dispatchStrokes(listOf(GestureDescriptionStroke(linePath(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat()), d) to 0L))
        val what = if (drag) "Dragged" else "Swiped"
        return if (ok) "$what from ($x1, $y1) to ($x2, $y2)" else "$what was not accepted by Android"
    }

    fun pinchZoom(zoomIn: Boolean): String {
        val (w, h) = screenPx()
        val cx = w / 2f
        val cy = h / 2f
        val startGap = if (zoomIn) 60f else 220f
        val endGap = if (zoomIn) 220f else 60f
        val left = GestureDescriptionStroke(linePath(cx - startGap, cy, cx - endGap, cy), 380)
        val right = GestureDescriptionStroke(linePath(cx + startGap, cy, cx + endGap, cy), 380)
        val ok = dispatchStrokes(listOf(left to 0L, right to 0L))
        return if (ok) {
            if (zoomIn) "Pinched out (zoomed in)" else "Pinched in (zoomed out)"
        } else {
            "Pinch was not accepted by Android"
        }
    }

    private fun demandPointOnScreen(x: Int, y: Int): String? {
        val (w, h) = screenPx()
        return if (x !in 0 until w || y !in 0 until h) {
            "Point ($x, $y) is outside the ${w}x$h screen. Use the center coordinates from read_screen."
        } else null
    }

    private fun confirmIfDestructiveAt(x: Int, y: Int): String? {
        val label = elementLabelAt(x, y) ?: return null
        if (!isDestructive(label)) return null
        val ok = confirmHandler?.invoke("Kai is about to tap \"$label\"") ?: false
        return if (ok) null else "Cancelled: tapping \"$label\" needs your OK first (you didn't confirm)."
    }

    private fun elementLabelAt(x: Int, y: Int): String? {
        var best: String? = null
        var bestArea = Int.MAX_VALUE
        for (root in readableRoots()) {
            val found = findAtPoint(root, x, y, 0, bestArea)
            if (found != null) {
                best = found.first
                bestArea = found.second
            }
        }
        return best
    }

    private fun findAtPoint(
        node: AccessibilityNodeInfo?,
        x: Int,
        y: Int,
        depth: Int,
        maxArea: Int
    ): Pair<String, Int>? {
        if (node == null || depth > 14) return null
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x, y)) return null
        val area = abs(bounds.width()) * abs(bounds.height())
        var result: Pair<String, Int>? = null
        val label = nodeLabel(node)
        if (label.isNotBlank() && area < maxArea) result = label to area
        for (i in 0 until node.childCount) {
            val child = findAtPoint(node.getChild(i), x, y, depth + 1, result?.second ?: maxArea)
            if (child != null && (result == null || child.second < result.second)) result = child
        }
        return result
    }

    // ------------------------------------------------------------------
    // Reading the screen
    // ------------------------------------------------------------------

    data class UiElement(
        val label: String,
        val text: String,
        val desc: String,
        val id: String,
        val cls: String,
        val bounds: Rect,
        val clickable: Boolean,
        val scrollable: Boolean,
        val editable: Boolean,
        val enabled: Boolean,
        val focused: Boolean,
        val checked: Boolean,
        val selected: Boolean,
        val password: Boolean
    ) {
        val centerX: Int get() = (bounds.left + bounds.right) / 2
        val centerY: Int get() = (bounds.top + bounds.bottom) / 2
        fun displayLabel(): String = text.ifBlank { desc }
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return "[password field]"
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) return t
        return node.contentDescription?.toString()?.trim().orEmpty()
    }

    /** Roots worth reading: the foreground app first, never Kai's own overlay windows. */
    private fun readableRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            rootInActiveWindow?.let { if (it.packageName?.toString() != packageName) roots.add(it) }
        } catch (_: Exception) {
        }
        try {
            val wins = windows.orEmpty()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive != true }
                .sortedByDescending { it.layer }
            for (w in wins) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == packageName) continue
                roots.add(r)
                if (roots.size >= 3) break
            }
        } catch (_: Exception) {
        }
        return roots
    }

    private fun collectElements(
        node: AccessibilityNodeInfo?,
        out: MutableList<UiElement>,
        depth: Int,
        maxElements: Int
    ) {
        if (node == null || depth > 14 || out.size >= maxElements) return
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val text = if (node.isPassword) "" else node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val id = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
        val interesting = text.isNotEmpty() || desc.isNotEmpty() || node.isClickable ||
            node.isScrollable || node.isEditable || id.isNotEmpty()
        val onScreen = bounds.width() > 0 && bounds.height() > 0 &&
            bounds.right > 0 && bounds.bottom > 0
        if (interesting && (onScreen || node.isFocused)) {
            out.add(
                UiElement(
                    label = nodeLabel(node),
                    text = text,
                    desc = desc,
                    id = id,
                    cls = node.className?.toString()?.substringAfterLast('.').orEmpty(),
                    bounds = Rect(bounds),
                    clickable = node.isClickable,
                    scrollable = node.isScrollable,
                    editable = node.isEditable,
                    enabled = node.isEnabled,
                    focused = node.isFocused,
                    checked = node.isChecked,
                    selected = node.isSelected,
                    password = node.isPassword
                )
            )
        }
        for (i in 0 until node.childCount) {
            collectElements(node.getChild(i), out, depth + 1, maxElements)
        }
    }

    fun collectVisibleElements(maxElements: Int = 140): List<UiElement> {
        val out = mutableListOf<UiElement>()
        for (root in readableRoots()) {
            collectElements(root, out, 0, maxElements)
            if (out.isNotEmpty()) break
        }
        return out
    }

    fun currentAppLabel(): String {
        val pkg = currentPackage.ifBlank {
            readableRoots().firstOrNull()?.packageName?.toString().orEmpty()
        }
        return if (pkg.isEmpty()) "unknown app" else pkg
    }

    fun readVisibleScreenText(): String {
        val elements = collectVisibleElements(160)
        val sb = StringBuilder()
        for (e in elements) {
            val s = e.displayLabel()
            if (s.isNotEmpty()) sb.append(s).append("\n")
            if (sb.length > 2500) break
        }
        val text = sb.toString().trim()
        return if (text.isEmpty()) "Screen has no readable text (it may be a secure window like a banking or password screen, which Android hides from accessibility)." else text.take(2500)
    }

    /** Structured dump an agent brain can act on: labels, ids, bounds, centers, states. */
    fun structuredScreen(maxChars: Int = 6500): String {
        val (w, h) = screenPx()
        val elements = collectVisibleElements(140)
        val sb = StringBuilder()
        sb.append("app=").append(currentAppLabel())
        if (currentClass.isNotEmpty()) sb.append(" activity=").append(currentClass.substringAfterLast('.'))
        sb.append(" screen=${w}x$h (tap_at uses these pixel coordinates)\n")
        if (elements.isEmpty()) {
            sb.append("No visible elements. The screen may be a secure window, still loading, or have no labeled controls.")
            return sb.toString()
        }
        elements.forEachIndexed { i, e ->
            val flags = mutableListOf<String>()
            if (e.clickable) flags.add("clickable")
            if (e.scrollable) flags.add("scrollable")
            if (e.editable) flags.add("editable")
            if (e.focused) flags.add("focused")
            if (e.checked) flags.add("checked")
            if (e.selected) flags.add("selected")
            if (!e.enabled) flags.add("disabled")
            if (e.password) flags.add("password")
            val shown = e.displayLabel().replace("\n", " ").take(90)
            sb.append("#").append(i)
                .append(" \"").append(shown).append("\"")
            if (e.id.isNotEmpty()) sb.append(" id=").append(e.id)
            if (e.cls.isNotEmpty()) sb.append(" <").append(e.cls).append(">")
            sb.append(" center=").append(e.centerX).append(",").append(e.centerY)
            sb.append(" bounds=").append(e.bounds.left).append(",").append(e.bounds.top)
                .append("-").append(e.bounds.right).append(",").append(e.bounds.bottom)
            if (flags.isNotEmpty()) sb.append(" [").append(flags.joinToString(" ")).append("]")
            sb.append("\n")
            if (sb.length > maxChars) return@forEachIndexed
        }
        return sb.toString().take(maxChars)
    }

    // ------------------------------------------------------------------
    // Acting on elements by text
    // ------------------------------------------------------------------

    private fun scoreMatch(e: UiElement, query: String): Int {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val candidates = listOf(e.text, e.desc, e.id.replace('_', ' '), e.id)
            .map { it.lowercase().trim() }.filter { it.isNotEmpty() }
        var best = 0
        for (c in candidates) {
            val s = when {
                c == q -> 100
                c.startsWith(q) -> 80
                c.contains(q) -> 60
                q.contains(c) && c.length >= 3 -> 40
                else -> {
                    // Fuzzy: every word of the query present?
                    val words = q.split(Regex("\\s+")).filter { it.length > 1 }
                    if (words.isNotEmpty() && words.all { c.contains(it) }) 35 else 0
                }
            }
            if (s > best) best = s
        }
        if (best > 0 && e.clickable) best += 5
        if (best > 0 && e.enabled) best += 2
        return best
    }

    private fun findBestNode(query: String): Pair<AccessibilityNodeInfo, UiElement>? {
        var bestNode: AccessibilityNodeInfo? = null
        var bestElement: UiElement? = null
        var bestScore = 0
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val element = UiElement(
                label = nodeLabel(node),
                text = if (node.isPassword) "" else node.text?.toString()?.trim().orEmpty(),
                desc = node.contentDescription?.toString()?.trim().orEmpty(),
                id = node.viewIdResourceName?.substringAfterLast('/').orEmpty(),
                cls = "",
                bounds = Rect(bounds),
                clickable = node.isClickable,
                scrollable = node.isScrollable,
                editable = node.isEditable,
                enabled = node.isEnabled,
                focused = node.isFocused,
                checked = node.isChecked,
                selected = node.isSelected,
                password = node.isPassword
            )
            val score = scoreMatch(element, query)
            val visible = bounds.width() > 0 && bounds.height() > 0 && bounds.right > 0 && bounds.bottom > 0
            if (score > bestScore && visible && node.isEnabled) {
                bestScore = score
                bestNode = node
                bestElement = element
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        for (root in readableRoots()) {
            visit(root, 0)
            if (bestScore >= 100) break
        }
        val n = bestNode
        val el = bestElement
        return if (n != null && el != null) n to el else null
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var hops = 0
        while (cur != null && hops < 8) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = cur.parent
            hops++
        }
        return null
    }

    fun tapText(query: String, longPress: Boolean = false): String {
        val (node, element) = findBestNode(query) ?: run {
            val visible = collectVisibleElements(40)
                .map { it.displayLabel() }.filter { it.isNotBlank() }.distinct().take(14)
            val hint = if (visible.isEmpty()) "" else " Visible labels: ${visible.joinToString(", ")}"
            return "Could not find anything matching \"$query\" on this screen.$hint"
        }
        val label = element.displayLabel().ifBlank { query }
        if (isDestructive(label)) {
            val ok = confirmHandler?.invoke("Kai is about to tap \"$label\"") ?: false
            if (!ok) return "Cancelled: tapping \"$label\" needs your OK first (you didn't confirm)."
        }
        if (longPress) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                return "Long-pressed \"${label.take(60)}\""
            }
            return longPressAt(element.centerX, element.centerY)
        }
        val target = clickableAncestor(node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return "Tapped \"${label.take(60)}\""
        }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val tapResult = tapAt(element.centerX, element.centerY)
        return if (tapResult.startsWith("Tapped")) "Tapped \"$label\"" else "Found \"$label\" but tapping it failed: $tapResult"
    }

    // ------------------------------------------------------------------
    // Scrolling / typing / clipboard / keys
    // ------------------------------------------------------------------

    fun scrollScreen(direction: String, pages: Int = 1): String {
        val dir = direction.lowercase()
        val times = pages.coerceIn(1, 5)
        val (w, h) = screenPx()
        // Prefer a real node action on the biggest scrollable element.
        val scrollable = collectVisibleElements(140)
            .filter { it.scrollable && it.enabled }
            .maxByOrNull { it.bounds.width() * it.bounds.height() }
        if (scrollable != null && (dir == "up" || dir == "down")) {
            val node = findBestNode(scrollable.displayLabel().ifBlank { scrollable.id })?.first
            val action = if (dir == "down") {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            var okCount = 0
            // ACTION_SCROLL_* is issued on the scrollable node itself.
            val target = findScrollableNode() ?: node
            repeat(times) {
                val ok = target?.performAction(action) == true
                if (ok) okCount++
                try {
                    Thread.sleep(160)
                } catch (_: InterruptedException) {
                }
            }
            if (okCount > 0) return "Scrolled $dir ${okCount}x (element scroll)"
        }
        // Fallback: a swipe through the middle of the screen.
        val cx = w / 2
        val cy = h / 2
        val spanY = (h * 0.32f).toInt()
        val spanX = (w * 0.32f).toInt()
        var last: String = ""
        repeat(times) {
            last = when (dir) {
                "down" -> swipeCoords(cx, cy + spanY, cx, cy - spanY, 320)
                "up" -> swipeCoords(cx, cy - spanY, cx, cy + spanY, 320)
                "right" -> swipeCoords(cx + spanX, cy, cx - spanX, cy, 320)
                "left" -> swipeCoords(cx - spanX, cy, cx + spanX, cy, 320)
                else -> "Unknown scroll direction \"$direction\" (use up/down/left/right)"
            }
            if (last.startsWith("Unknown")) return last
            try {
                Thread.sleep(140)
            } catch (_: InterruptedException) {
            }
        }
        return "Scrolled $dir ${times}x (swipe)"
    }

    private fun findScrollableNode(): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 14) return null
            if (node.isScrollable && node.isEnabled) return node
            for (i in 0 until node.childCount) {
                search(node.getChild(i), depth + 1)?.let { return it }
            }
            return null
        }
        for (root in readableRoots()) search(root, 0)?.let { return it }
        return null
    }

    private fun findEditableNode(): AccessibilityNodeInfo? {
        // 1) Focused editable wins.
        // 2) Otherwise the first visible editable.
        var firstEditable: AccessibilityNodeInfo? = null
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || firstEditable != null) return
            val editable = node.isEditable || node.className?.toString()?.endsWith("EditText") == true
            if (editable && node.isEnabled) {
                if (node.isFocused) {
                    firstEditable = node
                    return
                }
                if (firstEditable == null) firstEditable = node
                // Keep searching for a focused one only if current pick is unfocused:
                // (simple approach: first focused found replaces; handled by recursion order)
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        // Do two passes: focused first, then any.
        fun pass(wantFocused: Boolean): AccessibilityNodeInfo? {
            var found: AccessibilityNodeInfo? = null
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 14 || found != null) return
                val editable = node.isEditable || node.className?.toString()?.endsWith("EditText") == true
                if (editable && node.isEnabled && (!wantFocused || node.isFocused)) {
                    found = node
                    return
                }
                for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
            }
            for (root in readableRoots()) {
                walk(root, 0)
                if (found != null) break
            }
            return found
        }
        return pass(true) ?: pass(false) ?: firstEditable
    }

    fun typeText(text: String, append: Boolean = false): String {
        val node = findEditableNode()
            ?: return "No text field is visible right now. Open the screen where you want me to type (or tap the field first), then ask again."
        val wasPassword = node.isPassword
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!node.isFocused) {
            val b = Rect()
            node.getBoundsInScreen(b)
            if (b.width() > 0 && b.height() > 0) {
                dispatchStrokes(
                    listOf(
                        GestureDescriptionStroke(
                            Path().apply {
                                moveTo(b.centerX().toFloat(), b.centerY().toFloat())
                                lineTo(b.centerX() + 1f, b.centerY().toFloat())
                            }, 70
                        ) to 0L
                    )
                )
                try {
                    Thread.sleep(220)
                } catch (_: InterruptedException) {
                }
            }
        }
        val fresh = findEditableNode() ?: node
        val current = fresh.text?.toString().orEmpty()
        val newText = if (append && current.isNotEmpty()) current + text else text
        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                newText
            )
        }
        val ok = fresh.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            return if (wasPassword) "Typed into the password field (kept secret)" else "Typed \"$text\""
        }
        // Fallback: clipboard + paste.
        setClipboard(text)
        val pasted = fresh.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        return if (pasted) {
            if (wasPassword) "Pasted into the password field (kept secret)" else "Pasted \"$text\" into the field"
        } else {
            "Found a text field, but Android would not let me put text in it"
        }
    }

    private fun performImeEnter(node: AccessibilityNodeInfo): Boolean =
        Build.VERSION.SDK_INT >= 30 &&
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)

    fun pressImeEnter(): String {
        val node = findEditableNode()
        if (node != null && performImeEnter(node)) {
            return "Pressed Enter"
        }
        // Focused node of any kind as a last resort.
        var focused: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 14 || focused != null) return
            if (n.isFocused) {
                focused = n
                return
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        for (root in readableRoots()) {
            walk(root, 0)
            if (focused != null) break
        }
        return if (focused?.let { performImeEnter(it) } == true) {
            "Pressed Enter"
        } else {
            "No focused text field to press Enter in"
        }
    }

    fun setClipboard(text: String): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Kai", text))
        return "Copied to clipboard"
    }

    fun getClipboard(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return "Clipboard is empty"
        if (clip.itemCount == 0) return "Clipboard is empty"
        val text = clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        return if (text.isEmpty()) "Clipboard is empty" else text.take(500)
    }

    // ------------------------------------------------------------------
    // Global navigation keys
    // ------------------------------------------------------------------

    fun doGlobal(actionName: String): String {
        val code = when (actionName.lowercase().trim()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent", "recent_apps" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog", "power" -> GLOBAL_ACTION_POWER_DIALOG
            "split_screen", "split" -> if (Build.VERSION.SDK_INT >= 24) GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN else -1
            "lock_screen", "lock" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_LOCK_SCREEN else -1
            "screenshot" -> return captureScreenshotSummary()
            else -> return "Unknown action \"$actionName\" (use home, back, recents, notifications, quick_settings, power_dialog, split_screen, lock_screen, screenshot)"
        }
        if (code < 0) return "That action needs a newer Android version"
        val ok = try {
            performGlobalAction(code)
        } catch (_: Exception) {
            false
        }
        return if (ok) "Executed $actionName" else "Android would not execute $actionName"
    }

    // ------------------------------------------------------------------
    // Screenshots (Android 11+)
    // ------------------------------------------------------------------

    @RequiresApi(Build.VERSION_CODES.R)
    private fun captureScreenshotBitmap(maxWidth: Int = 1080): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        val displayId = wm.defaultDisplay.displayId
        var bitmap: Bitmap? = null
        val latch = CountDownLatch(1)
        try {
            takeScreenshot(
                displayId,
                mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        try {
                            val hw = result.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(hw, null)
                            // Copy out to a software bitmap before closing the buffer.
                            bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, true) ?: wrapped
                        } catch (_: Exception) {
                            bitmap = null
                        } finally {
                            try {
                                result.hardwareBuffer.close()
                            } catch (_: Exception) {
                            }
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            if (!latch.await(6, TimeUnit.SECONDS)) return null
        } catch (_: Exception) {
            return null
        }
        val bmp = bitmap ?: return null
        return if (bmp.width > maxWidth && bmp.width > 0) {
            val scale = maxWidth.toFloat() / bmp.width.toFloat()
            val scaled = Bitmap.createScaledBitmap(
                bmp,
                maxWidth,
                (bmp.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== bmp) bmp.recycle()
            scaled
        } else {
            bmp
        }
    }

    /** JPEG bytes (downscaled) or null, for sending to a vision model. */
    fun captureScreenshotJpeg(maxBytesQuality: Int = 82): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val bmp = captureScreenshotBitmap(1080) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, maxBytesQuality, out)
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            bmp.recycle()
        }
    }

    fun captureScreenshotBase64(): String? {
        val jpeg = captureScreenshotJpeg() ?: return null
        return Base64.encodeToString(jpeg, Base64.NO_WRAP)
    }

    /** Saves to Pictures/Kai (gallery) and returns a human summary. */
    fun captureScreenshotSummary(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Screenshots need Android 11 or newer on this phone"
        }
        val bmp = captureScreenshotBitmap() ?: return "Could not capture the screen right now"
        val name = "kai_screen_${System.currentTimeMillis()}.jpg"
        var savedWhere = ""
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kai")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                savedWhere = "Pictures/Kai"
            }
        } catch (_: Exception) {
        }
        if (savedWhere.isEmpty()) {
            try {
                val dir = File(cacheDir, "screenshots").apply { mkdirs() }
                val f = File(dir, name)
                FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, out) }
                savedWhere = f.absolutePath
            } catch (_: Exception) {
            }
        }
        bmp.recycle()
        return if (savedWhere.isEmpty()) "Screenshot captured (could not save the file)"
        else "Screenshot saved to $savedWhere"
    }

    fun readNotificationsText(): String {
        val list = recentNotifications()
        return if (list.isEmpty()) {
            "No notifications have come in since Kai started. (Kai only sees notifications while he is running.)"
        } else {
            "Recent notifications:\n" + list.joinToString("\n")
        }
    }

    // ------------------------------------------------------------------
    // Misc
    // ------------------------------------------------------------------

    fun screenPx(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }
}
