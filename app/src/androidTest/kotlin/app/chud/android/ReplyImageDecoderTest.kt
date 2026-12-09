package app.chud.android

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class ReplyImageDecoderTest {
    private val worker = ImageWorkerClient(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)
    @org.junit.After fun closeWorker() { worker.close() }
    private fun decode(bytes: ByteArray) = kotlinx.coroutines.runBlocking { worker.decode(bytes) }
    @Test fun avifCanRemainEmbeddedInAPassiveDiagramWithoutOpeningExternalResources() {
        val encoded = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
            .open("image-fixture.avif").use { it.readBytes() }
        val diagram = "<svg xmlns='http://www.w3.org/2000/svg' width='16' height='12'><image width='16' height='12' href='data:image/avif;base64," +
            Base64.encodeToString(encoded,Base64.NO_WRAP) + "'/></svg>"
        val original = decode(encoded)
        val rendered = decode(diagram.toByteArray())
        try { assertEquals(original.getPixel(8,6),rendered.getPixel(rendered.width/2,rendered.height/2)) }
        finally { original.recycle();rendered.recycle() }
    }
    @Test fun inlineAvifCanonicalizationPreservesNamespacesEntitiesAndCdata() {
        val encoded = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
            .open("image-fixture.avif").use { it.readBytes() }
        val diagram = """<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="16" height="12">
            <style><![CDATA[.label {fill:white}]]></style>
            <image width="16" height="12" xlink:href="data:image/avif;b&#97;se64,""" +
            Base64.encodeToString(encoded, Base64.NO_WRAP) + """"/>
            <text class="label" x="0" y="2" font-size="1">A &amp; B</text></svg>"""
        val original = decode(encoded)
        val rendered = decode(diagram.toByteArray())
        try { assertEquals(original.getPixel(8,6), rendered.getPixel(rendered.width/2, rendered.height/2)) }
        finally { original.recycle(); rendered.recycle() }
    }
    @Test fun svgRendersPathsLabelsAndInternalReferencesAtBoundedDimensions() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="6000" height="3000" viewBox="0 0 600 300">
            <defs><rect id="box" x="10" y="20" width="180" height="80" rx="8" fill="#397156"/></defs>
            <rect width="600" height="300" fill="white"/><use href="#box"/><path d="M200 60H350" stroke="#123456" stroke-width="8"/>
            <text x="25" y="65" fill="white" font-size="18">Native diagram</text></svg>"""
        val bitmap = decode(svg.toByteArray())
        try {
            assertEquals(2048, bitmap.width); assertEquals(1024, bitmap.height)
            assertEquals(Color.WHITE, bitmap.getPixel(0, 0))
            assertEquals(Color.rgb(57, 113, 86), bitmap.getPixel(80, 100))
        } finally { bitmap.recycle() }
        val intrinsic = decode(("<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">" + "<svg xmlns='http://www.w3.org/2000/svg' width='80' height='40'><rect width='80' height='40' fill='red'/></svg>").toByteArray())
        try { assertEquals(2048, intrinsic.width); assertEquals(1024, intrinsic.height); assertEquals(Color.RED, intrinsic.getPixel(1024, 512)) }
        finally { intrinsic.recycle() }
    }
    @Test fun passiveSvgRejectsEntitiesLinkedResourcesRecursiveReferencesAndOversizedStructure() {
        val invalid = listOf(
            "<!DOCTYPE svg [<!ENTITY e SYSTEM 'file:///private'>]><svg xmlns='http://www.w3.org/2000/svg'><text>&e;</text></svg>",
            "<?xml-stylesheet href='https://example.invalid/style.css'?><svg xmlns='http://www.w3.org/2000/svg'/>",
            "<svg xmlns='http://www.w3.org/2000/svg'><image href='https://example.invalid/image.png'/></svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'><use id='a' href='#a'/></svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'><g id='a'><use href='#b'/></g><g id='b'><use href='#a'/></g></svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'><pattern id='p'><rect fill='url(#p)'/></pattern></svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'><foreignObject>HTML</foreignObject></svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'>" + "<g>".repeat(130) + "</g>".repeat(130) + "</svg>",
            "<svg xmlns='http://www.w3.org/2000/svg'>" + "<path/>".repeat(20_001) + "</svg>",
        )
        val expanding = "<svg xmlns='http://www.w3.org/2000/svg'><defs><g id='n0'><rect width='1' height='1'/></g>" +
            (1..22).joinToString("") { n -> "<g id='n$n'><use href='#n${n-1}'/><use href='#n${n-1}'/></g>" } +
            "</defs><use href='#n22'/></svg>"
        val stylesheet = "<svg xmlns='http://www.w3.org/2000/svg'><style>.p {fill:url(#p)}</style><pattern id='p'><rect class='p'/></pattern></svg>"
        for ((index, svg) in (invalid + expanding + stylesheet + stylesheet.replace("url(#p)", "u&#114;l(#p)")).withIndex()) {
            try { decode(svg.toByteArray()).recycle(); fail("Accepted invalid vector $index") }
            catch (_: ImageUnavailable) {
                assertNotNull("The worker must evaluate invalid vector $index, rather than lose its transport", worker.lastIdentity)
            }
        }
    }
    @Test fun embeddedRasterMustFitTheSameBoundedPassivePreview() {
        fun svg(bitmap: Bitmap): ByteArray {
            val data = ByteArrayOutputStream().use { output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray() }
            return ("<svg xmlns='http://www.w3.org/2000/svg' width='80' height='40'><image width='80' height='40' href='data:image/png;base64," +
                Base64.encodeToString(data, Base64.NO_WRAP) + "'/></svg>").toByteArray()
        }
        val small = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val rendered = try { decode(svg(small)) } finally { small.recycle() }
        try { assertEquals(Color.BLUE, rendered.getPixel(rendered.width / 2, rendered.height / 2)) } finally { rendered.recycle() }
        val large = Bitmap.createBitmap(2049, 1, Bitmap.Config.ARGB_8888)
        try {
            try { decode(svg(large)).recycle(); fail("Accepted oversized embedded raster") }
            catch (_: ImageUnavailable) {}
        } finally { large.recycle() }
    }
}
