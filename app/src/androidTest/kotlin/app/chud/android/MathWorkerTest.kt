package app.chud.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.MathFormula
import io.ratex.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ceil

class MathWorkerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun isolatedWorkerLaysOutFractionsAndMatricesAndDrawsRealGlyphs(): Unit = runBlocking {
        val worker = MathWorkerClient(context)
        try {
            val fraction = worker.layout(MathFormula("\\frac{1}{2}", true), Color.RED)
            val glyphs = fraction.items.filterIsInstance<DisplayItem.GlyphPath>()
            assertEquals(setOf('1'.code, '2'.code), glyphs.map { it.charCode }.toSet())
            assertTrue(glyphs.first { it.charCode == '1'.code }.y < glyphs.first { it.charCode == '2'.code }.y)
            assertTrue(fraction.items.any { it is DisplayItem.Line || it is DisplayItem.Rect })
            val identity = checkNotNull(worker.lastIdentity)
            assertNotEquals(android.os.Process.myUid(), identity.uid)
            assertNotEquals(android.os.Process.myPid(), identity.pid)
            assertTrue(identity.networkDenied)
            RaTeXFontLoader.ensureLoaded(context)
            val renderer = RaTeXRenderer(fraction, 48f, RaTeXFontLoader::getTypeface)
            val bitmap = Bitmap.createBitmap(ceil(renderer.widthPx + 4).toInt(), ceil(renderer.totalHeightPx + 4).toInt(), Bitmap.Config.ARGB_8888)
            renderer.draw(Canvas(bitmap).apply { translate(2f, 2f) })
            val pixels = IntArray(bitmap.width * bitmap.height); bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue(pixels.count { Color.alpha(it) > 0 } > 40)
            assertTrue(pixels.filter { Color.alpha(it) > 0 }.all { Color.red(it) > Color.green(it) && Color.red(it) > Color.blue(it) })
            bitmap.recycle()
            val matrix = worker.layout(MathFormula("\\begin{pmatrix}1 & 2 \\\\ 3 & 4\\end{pmatrix}", true), Color.BLACK)
            val cells = matrix.items.filterIsInstance<DisplayItem.GlyphPath>().filter { it.charCode in '1'.code..'4'.code }.associateBy { it.charCode.toChar() }
            assertEquals(4, cells.size)
            assertTrue(cells.getValue('1').x < cells.getValue('2').x)
            assertTrue(cells.getValue('1').y < cells.getValue('3').y)
            assertEquals(cells.getValue('1').y, cells.getValue('2').y, 0.0001)
            assertEquals(cells.getValue('3').y, cells.getValue('4').y, 0.0001)
            assertNotNull(worker.layout(MathFormula("\\int_0^1 x^2\\,dx = \\frac{1}{3}", false), Color.WHITE))
        } finally { withContext(Dispatchers.Main) { worker.close() } }
    }

    @Test fun invalidAdmissionAndUntrustedLayoutGeometryAreRejected() {
        assertFalse(admitMath("\uD800")); assertFalse(admitMath("😀\uD800")); assertFalse(admitMath("\u0000"))
        assertTrue(admitMath("\\text{😀}"))
        assertFalse(admitMath("{".repeat(129) + "x" + "}".repeat(129)))
        assertFalse(admitMath("x".repeat(65_537)))
        assertFalse(admitMath("\\frac{1}{"))
        fun rejected(value: String) { assertTrue(runCatching { decodeMathLayout(value) }.isFailure) }
        rejected("[".repeat(33) + "]".repeat(33))
        rejected("""{"width":1e100,"height":1,"depth":0,"items":[]}""")
        rejected("""{"width":1,"height":-1,"depth":0,"items":[]}""")
        rejected("""{"width":1,"height":1,"depth":0,"items":[{"type":"Unknown"}]}""")
        val safe = DisplayList(1.0, 1.0, 0.0, emptyList())
        assertEquals(safe, decodeMathLayout(kotlinx.serialization.json.Json.encodeToString(DisplayList.serializer(), safe)))
    }

    @Test fun malformedTexDoesNotPoisonTheFollowingRequest(): Unit = runBlocking {
        val worker = MathWorkerClient(context)
        try {
            repeat(12) {
                assertTrue(runCatching { worker.layout(MathFormula("\\unknownChudMathCommand{x}", true), Color.BLACK) }.isFailure)
                assertTrue(worker.layout(MathFormula("x^2+1", false), Color.BLACK).items.isNotEmpty())
            }
        } finally { withContext(Dispatchers.Main) { worker.close() } }
    }

    @Test fun aStalledWorkerTerminatesAndTheSameClientReconnects(): Unit = runBlocking {
        val component = android.content.ComponentName(InstrumentationRegistry.getInstrumentation().context, MathFaultService::class.java)
        val worker = MathWorkerClient(context, component)
        try {
            val started = android.os.SystemClock.elapsedRealtime()
            assertTrue(runCatching { worker.layout(MathFormula("STALL", false), Color.BLACK) }.isFailure)
            assertEquals(1L, worker.layoutAttempts.get())
            assertTrue(android.os.SystemClock.elapsedRealtime() - started < 8_000)
            delay(250) // Let Android deliver the actual dead-service connection before reconnecting.
            assertEquals(1.0, worker.layout(MathFormula("x^2", false), Color.BLACK).width, 0.0)
            assertTrue(checkNotNull(worker.lastIdentity).networkDenied)
        } finally { withContext(Dispatchers.Main) { worker.close() } }
    }

    @Test fun thePipeRejectsAnOversizedDeclaredFrameBeforeAllocatingIt(): Unit = runBlocking {
        val component = android.content.ComponentName(InstrumentationRegistry.getInstrumentation().context, MathFaultService::class.java)
        val worker = MathWorkerClient(context, component)
        try {
            assertTrue(runCatching { worker.layout(MathFormula("OVERSIZED", true), Color.BLACK) }.isFailure)
            assertEquals(1L, worker.layoutAttempts.get())
            assertNotNull(worker.lastIdentity)
        } finally { withContext(Dispatchers.Main) { worker.close() } }
    }
}
