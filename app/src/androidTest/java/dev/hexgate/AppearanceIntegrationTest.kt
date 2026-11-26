package dev.hexgate

import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.termux.view.TerminalView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AppearanceIntegrationTest {
    @Test fun bundledFontsKeepAsciiCellsAndRequiredGlyphs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TerminalFonts.choices.forEach { font ->
            val paint = Paint().apply { typeface = TerminalFonts.load(context, font.id); textSize = 32f }
            val cell = paint.measureText("0")
            "iW1l|┌─┐".forEach { assertEquals("${font.label}: cell width for $it",cell,paint.measureText(it.toString()),0.05f) }
            assertTrue("${font.label}: Powerline glyph missing",paint.hasGlyph(""))
            assertTrue("${font.label}: terminal icon missing",paint.hasGlyph(""))
            assertTrue("${font.label}: Korean fallback missing",paint.hasGlyph("한"))
        }
    }

    @Test fun herdrIconsRenderBetweenNormalCellsInEveryFace() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val icons = context.resources.getFont(com.termux.view.R.font.herdr_agent_icons)
        val mimo = context.resources.getFont(com.termux.view.R.font.herdr_agent_mimo)
        val codes = (0xe1a0..0xe1ba) + (0xe1c0..0xe1c5)
        instrumentation.runOnMainSync {
            val session = com.termux.terminal.TerminalSession(object : com.termux.terminal.TerminalSession.Transport {
                override fun send(bytes: ByteArray) {}
                override fun resize(columns: Int, rows: Int) {}
            }, QuietSessionClient())
            val view = TerminalView(context, null)
            view.setTerminalViewClient(QuietViewClient())
            view.setTextSize(40)
            view.attachSession(session)
            view.layout(0, 0, 640, 240)
            for (font in TerminalFonts.choices) {
                val base = TerminalFonts.load(context, font.id)
                view.setTypeface(base)
                val renderer = view.mRenderer
                val cell = renderer.fontWidth
                val baseline = renderer.fontLineSpacing.toFloat()
                val output = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
                val expected = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = 40f
                    color = session.emulator.mColors.mCurrentColors[com.termux.terminal.TextStyle.COLOR_INDEX_FOREGROUND]
                }
                for (code in codes) {
                    val sample = "A${code.toChar()}B"
                    // The sidebar appends an invisible state tag after its icon.
                    session.receive("\u001b[?25l\rA${code.toChar()}\u2061B".toByteArray())
                    output.eraseColor(0)
                    expected.eraseColor(0)
                    renderer.render(session.emulator, Canvas(output), 0, -1, -1, -1, -1)
                    val canvas = Canvas(expected)
                    for ((column, ch) in sample.withIndex()) {
                        paint.typeface = when (column) {
                            1 -> if (code == 0xe1b7) mimo else icons
                            else -> base
                        }
                        val text = ch.toString()
                        val width = paint.measureText(text)
                        canvas.save()
                        if (kotlin.math.abs(width / cell - 1f) > 0.01f) {
                            canvas.scale(cell / width, 1f)
                            canvas.drawText(text, column * width, baseline, paint)
                        } else {
                            canvas.drawText(text, column * cell, baseline, paint)
                        }
                        canvas.restore()
                    }
                    assertTrue("${font.label} U+${code.toString(16)}", output.sameAs(expected))
                }
                output.recycle()
                expected.recycle()
            }
        }
    }

    @Test fun changingFacesKeepsLiveSshAndPersistsAcrossRecreation() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeNotNull(args.getString("sshHost"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val key = File("/data/local/tmp/hexgate-test-key").readText()
        val fingerprint = requireNotNull(args.getString("sshFingerprint"))
        val profile = Profile(name = "Hexgate UI verification", host = args.getString("sshHost")!!,port = 22222,
            user = args.getString("sshUser","testuser"),herdrSession = "hexgate-appearance-${System.currentTimeMillis()}")
        val oldFont = ProfileStore(context).fontId()
        launchHexgateTestActivity().use { scenario ->
            lateinit var model: TerminalModel
            fun await(message: String, predicate: (MainActivity) -> Boolean) {
                val deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(20)
                var ready = false
                while(System.nanoTime()<deadline && !ready) { scenario.onActivity { ready=predicate(it) }; Thread.sleep(50) }
                assertTrue(message,ready)
            }
            fun terminal(v: View): TerminalView? {
                if(v is TerminalView)return v
                if(v is ViewGroup)for(i in 0 until v.childCount)terminal(v.getChildAt(i))?.let { return it }
                return null
            }
            try {
                scenario.onActivity { model=it.model;model.store.trust(profile.host,profile.port,fingerprint);model.save(profile,key);model.connect(profile) }
                await("Herdr shell not ready") { it.model.connected && it.model.terminal.emulator.screen.transcriptText.lines().any { row -> row.contains(profile.user) && row.trimEnd().lastOrNull() in listOf('$','#','%') } }
                for(font in TerminalFonts.choices) {
                    val face = TerminalFonts.load(context,font.id)
                    scenario.onActivity { model.updateFont(font.id) }
                    await("Native face ${font.id} was not applied") { terminal(it.window.decorView)?.tag === face && it.model.connected }
                    // Font metrics resize the remote PTY; type only after the native face
                    // and terminal geometry have settled, rather than during SIGWINCH.
                    var previousColumns=-1
                    var stable=0
                    await("Font ${font.id} geometry did not settle") {
                        val columns=model.terminal.emulator.mColumns
                        stable=if(columns==previousColumns)stable+1 else 0
                        previousColumns=columns
                        stable>=3
                    }
                    scenario.onActivity { model.sendKey("printf 'FONT_${font.id} 0O 1lI 한글 ┌─┐  \\n'\r") }
                    await("SSH font sample ${font.id} did not arrive") { it.model.terminal.emulator.screen.transcriptText.lines().any { row -> row.contains("FONT_${font.id}") && !row.contains("printf") } }
                    Thread.sleep(500)
                    val image=instrumentation.uiAutomation.takeScreenshot()
                    File(context.cacheDir,"appearance-${font.id}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }; image.recycle()
                }
                scenario.recreate()
                await("Recreation lost connection/font") { it.model===model && it.model.connected && it.model.fontId=="source" && ProfileStore(context).fontId()=="source" }
            } finally {
                scenario.onActivity { model.updateFont(oldFont);model.disconnect();model.delete(profile) }
                val cleanup=SshConnection()
                try { cleanup.connect(profile.copy(herdrSession=""),key,"") { it==fingerprint };cleanup.exec("\"\$HOME/.local/bin/herdr\" --session "+SshConnection.quote(profile.herdrSession)+" server stop") }
                finally { cleanup.shutdown() }
            }
        }
    }
}
