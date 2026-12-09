package com.homehub.tv

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class HomeHubAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var pendingForceStopPkg: String? = null

        @Volatile
        var pendingForceStopUntil: Long = 0L

        @Volatile
        private var clickedForceStopAt: Long = 0L
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = pendingForceStopPkg ?: return
        val now = System.currentTimeMillis()
        if (now > pendingForceStopUntil) {
            pendingForceStopPkg = null
            clickedForceStopAt = 0L
            return
        }

        val root = rootInActiveWindow ?: return
        val activePkg = root.packageName?.toString() ?: ""
        if (!activePkg.contains("settings", ignoreCase = true)) return

        val confirmLabels = listOf(
            "ok", "موافق", "حسناً", "حسنا", "نعم", "تأكيد"
        )
        val forceStopLabels = listOf(
            "force stop", "إيقاف إجباري", "فرض الإيقاف", "إيقاف قسري", "إيقاف التطبيق"
        )

        if (clickedForceStopAt > 0L && (now - clickedForceStopAt) < 4000L) {
            val confirmBtn = findNodeByText(root, confirmLabels)
                ?: findSecondForceStopDialogButton(root, forceStopLabels)
            if (confirmBtn != null && confirmBtn.isEnabled) {
                clickNodeOrParent(confirmBtn)
                pendingForceStopPkg = null
                clickedForceStopAt = 0L
                handler.postDelayed({
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }, 400L)
                return
            }
        }

        val fsBtn = findNodeByText(root, forceStopLabels)
        if (fsBtn != null) {
            val clickable = getClickableParent(fsBtn)
            if (clickable != null && clickable.isEnabled && fsBtn.isEnabled) {
                clickedForceStopAt = now
                clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                // Already stopped (disabled button)
                pendingForceStopPkg = null
                clickedForceStopAt = 0L
                handler.postDelayed({
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }, 250L)
            }
        }
    }

    private fun findNodeByText(node: AccessibilityNodeInfo?, labels: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString()?.trim()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
        for (lbl in labels) {
            if (text == lbl || desc == lbl || text.contains(lbl)) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findNodeByText(node.getChild(i), labels)
            if (found != null) return found
        }
        return null
    }

    private fun findSecondForceStopDialogButton(node: AccessibilityNodeInfo?, labels: List<String>): AccessibilityNodeInfo? {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        collectNodesByText(node, labels, matches)
        return matches.lastOrNull { it.isClickable && it.isEnabled }
    }

    private fun collectNodesByText(node: AccessibilityNodeInfo?, labels: List<String>, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        val text = node.text?.toString()?.trim()?.lowercase() ?: ""
        for (lbl in labels) {
            if (text == lbl) {
                out.add(node)
                break
            }
        }
        for (i in 0 until node.childCount) {
            collectNodesByText(node.getChild(i), labels, out)
        }
    }

    private fun getClickableParent(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return node
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?) {
        val target = getClickableParent(node) ?: return
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    override fun onInterrupt() {}
}
