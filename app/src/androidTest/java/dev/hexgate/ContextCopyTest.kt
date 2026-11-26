package dev.hexgate

import android.content.ClipboardManager
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.termux.view.TerminalView
import org.junit.Assert.*
import org.junit.Test

class ContextCopyTest {
    private fun mouse(view: TerminalView, downTime: Long, action: Int, buttons: Int,
                      modifiers: Int, column: Float, y: Float) {
        val property = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply { x = column * view.mRenderer.fontWidth; this.y = y }
        val event = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), action,
            1, arrayOf(property), arrayOf(coords), modifiers, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun rightClick(view: TerminalView, modifiers: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        val y = view.mRenderer.fontLineSpacing / 2f
        mouse(view, now, MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, modifiers, 2f, y)
        mouse(view, now, MotionEvent.ACTION_UP, 0, modifiers, 2f, y)
    }

    @Test fun rightClickReportsOnlyTheRemoteSecondaryButton() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val output = java.io.ByteArrayOutputStream()
            val session = com.termux.terminal.TerminalSession(object : com.termux.terminal.TerminalSession.Transport {
                override fun send(bytes: ByteArray) { output.write(bytes) }
                override fun resize(columns: Int, rows: Int) {}
            }, QuietSessionClient())
            val view = TerminalView(instrumentation.targetContext, null)
            view.setTextSize(20)
            view.setTerminalViewClient(QuietViewClient())
            view.attachSession(session)
            view.layout(0, 0, 800, 600)
            session.receive("\u001b[?1000h\u001b[?1006h".toByteArray())
            rightClick(view, 0)
            assertEquals("\u001b[<2;3;1M\u001b[<2;3;1m", output.toString("UTF-8"))
            rightClick(view, android.view.KeyEvent.META_SHIFT_ON)
            assertEquals("Shift click stays local without a selection",
                "\u001b[<2;3;1M\u001b[<2;3;1m", output.toString("UTF-8"))
        }
    }

    @Test fun shiftRightClickAfterDragCopiesOnlyTheSelectedText() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.serviceInfo=instrumentation.uiAutomation.serviceInfo.apply {
            flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        fun terminal(v:View):TerminalView? {
            if(v is TerminalView)return v
            if(v is ViewGroup)for(i in 0 until v.childCount)terminal(v.getChildAt(i))?.let { return it }
            return null
        }
        fun find(n:AccessibilityNodeInfo, label: String = "복사"):AccessibilityNodeInfo? {
            if(n.text?.toString()==label)return n
            for(i in 0 until n.childCount)n.getChild(i)?.let { find(it, label)?.let { found -> return found } }
            return null
        }
        launchHexgateTestActivity().use { scenario ->
            lateinit var view:TerminalView
            var expected=""
            scenario.onActivity { a ->
                view=requireNotNull(terminal(a.window.decorView))
                a.model.terminal.receive("\u001b[?1002h\u001b[?1006h\u001b[2J\u001b[HCOPY한글 other text".toByteArray())
                val y = view.mRenderer.fontLineSpacing / 2f
                val now = android.os.SystemClock.uptimeMillis()
                val shift = android.view.KeyEvent.META_SHIFT_ON
                assertTrue(view.mEmulator.isMouseTrackingActive)
                mouse(view, now, MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, shift, 0.2f, y)
                mouse(view, now, MotionEvent.ACTION_MOVE, MotionEvent.BUTTON_PRIMARY, shift, 6.5f, y)
                mouse(view, now, MotionEvent.ACTION_UP, 0, shift, 6.5f, y)
                expected = requireNotNull(view.selectedText)
                assertEquals("COPY한글", expected)
                rightClick(view, 0)
            }
            instrumentation.waitForIdleSync()
            val roots = instrumentation.uiAutomation.windows.mapNotNull { it.root }
            assertFalse("Plain right click opened the clipboard menu", roots.any { find(it, "붙여넣기") != null })
            scenario.onActivity {
                assertEquals(expected, view.selectedText)
                rightClick(view, android.view.KeyEvent.META_SHIFT_ON)
            }
            Thread.sleep(500)
            val image=instrumentation.uiAutomation.takeScreenshot()
            java.io.File(instrumentation.targetContext.cacheDir,"context-copy-menu.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
            }
            image.recycle()
            var copied=false
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
            while(!copied && System.nanoTime()<deadline) {
                val roots=instrumentation.uiAutomation.windows.mapNotNull { it.root } +
                    listOfNotNull(instrumentation.uiAutomation.rootInActiveWindow)
                val node=roots.firstNotNullOfOrNull { find(it) }
                if(node!=null && node.isEnabled) {
                    val bounds=android.graphics.Rect();node.getBoundsInScreen(bounds)
                    if(!bounds.isEmpty) {
                        val now=android.os.SystemClock.uptimeMillis()
                        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                            val event=MotionEvent.obtain(now,now,action,bounds.exactCenterX(),bounds.exactCenterY(),0)
                            event.source=InputDevice.SOURCE_TOUCHSCREEN
                            instrumentation.uiAutomation.injectInputEvent(event,true);event.recycle()
                        }
                        copied=true
                    }
                }
                Thread.sleep(100)
            }
            assertTrue("Right-click copy menu was not available during selection",copied)
            scenario.onActivity { a ->
                val clipboard=a.getSystemService(ClipboardManager::class.java)
                assertEquals(expected,clipboard.primaryClip!!.getItemAt(0).coerceToText(a).toString())
                clipboard.clearPrimaryClip()
                view.stopTextSelectionMode()
            }
        }
    }
}
