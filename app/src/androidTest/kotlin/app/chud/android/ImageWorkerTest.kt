package app.chud.android

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import android.os.*
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ImageWorkerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun client() = ImageWorkerClient(context, ComponentName(instrumentation.context, ImageFaultService::class.java))
    private suspend fun dispatched(worker: ImageWorkerClient) = withTimeout(5_000) {
        while (worker.lastIdentity == null) delay(10)
    }
    private fun png(width: Int = 40, height: Int = 20): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(31, 125, 209)) }
        return try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() } }
        finally { bitmap.recycle() }
    }

    @Test fun compressedParsersRefuseToRunUnderTheCredentialOwningIdentity() {
        assertFalse(Process.isIsolated())
        val avif = instrumentation.context.assets.open("image-fixture.avif").use { it.readBytes() }
        assertTrue(runCatching { ReplyImageDecoder.decode(png()).also { it.recycle() } }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { AvifPreview.decode(avif).also { it.recycle() } }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun realRasterAndSvgDecodeOutsideTheSessionUidWithoutNetworkPermission(): Unit = runBlocking {
        val worker = ImageWorkerClient(context)
        try {
            val image = worker.decode(png())
            try { assertEquals(40, image.width); assertEquals(20, image.height); assertEquals(Color.rgb(31,125,209), image.getPixel(5,5)) }
            finally { image.recycle() }
            val identity = checkNotNull(worker.lastIdentity)
            assertNotEquals(context.applicationInfo.uid, identity.uid)
            assertNotEquals(Process.myPid(), identity.pid)
            assertTrue(identity.networkDenied)
            val svg = worker.decode("<svg xmlns='http://www.w3.org/2000/svg' width='40' height='20'><rect width='40' height='20' fill='red'/></svg>".toByteArray())
            try { assertEquals(2048,svg.width); assertEquals(1024,svg.height); assertEquals(Color.RED,svg.getPixel(100,100)) }
            finally { svg.recycle() }
        } finally { worker.close() }
    }

    @Test fun isolatedUidCannotOpenTheAppPrivateCanaryOrConnectToAListeningSocket(): Unit = runBlocking {
        val canary = File(context.filesDir,"image-worker-fixture-canary").apply { writeText("synthetic-private-canary") }
        val worker = client()
        try {
            assertTrue(canary.canRead())
            java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
                val result = worker.decode("ACCESS:${listener.localPort}:${canary.absolutePath}".toByteArray())
                try {
                    val diagnostic=result.getPixel(0,1)
                    assertEquals("known existing private file must remain inaccessible; errno=${Color.red(diagnostic)}",Color.GREEN,result.getPixel(0,0))
                    assertEquals("raw connect to a live listener must fail with EACCES/EPERM; errno=${Color.green(diagnostic)}",Color.GREEN,result.getPixel(1,0))
                } finally { result.recycle() }
            }
        } finally { worker.close(); canary.delete() }
    }

    @Test fun invalidFrameDimensionsLengthsIdentityStatusAndFramingCannotReachABitmap(): Unit = runBlocking {
        val worker = client()
        try {
            for (mode in listOf("OVERSIZED","LENGTH","WRONG_ID","APPLICATION_UID","STATUS","NETWORK","TRUNCATED","TRAILING")) {
                assertTrue(mode,runCatching { worker.decode(mode.toByteArray()).also { it.recycle() } }.isFailure)
            }
            val good = worker.decode("VALID".toByteArray())
            try { assertEquals(2,good.width);assertEquals(Color.BLUE,good.getPixel(0,0)) }
            finally { good.recycle() }
        } finally { worker.close() }
    }

    @Test fun aStalledWorkerIsBoundedAndTheSameClientCanReconnect(): Unit = runBlocking {
        val worker = client()
        try {
            val pending = async(start=CoroutineStart.UNDISPATCHED) { runCatching { worker.decode("HANG".toByteArray()) } }
            dispatched(worker)
            val started = SystemClock.elapsedRealtime()
            assertTrue(pending.await().isFailure)
            assertTrue(SystemClock.elapsedRealtime()-started < 10_000)
            val good = worker.decode("VALID".toByteArray());good.recycle()
        } finally { worker.close() }
    }

    @Test fun cancellationAndCloseInterruptAStalledPipeWithoutWaitingForTheDeadline(): Unit = runBlocking {
        val worker = client()
        try {
            val job = launch(start=CoroutineStart.UNDISPATCHED) { worker.decode("HANG".toByteArray()) }
            dispatched(worker)
            val started = SystemClock.elapsedRealtime();job.cancelAndJoin()
            assertTrue(SystemClock.elapsedRealtime()-started < 2_000)
            val pending = async(start=CoroutineStart.UNDISPATCHED) { runCatching { worker.decode("HANG".toByteArray()) } }
            // Last identity is cleared at admission, so wait for this request's actual header.
            dispatched(worker);worker.close()
            assertTrue(withTimeout(2_000) { pending.await().isFailure })
            assertTrue(runCatching { worker.decode("VALID".toByteArray()) }.isFailure)
        } finally { worker.close() }
    }

    @Test fun malformedCodecInputCannotPoisonTheNextDecodeAndAdmissionIsBounded(): Unit = runBlocking {
        val worker = ImageWorkerClient(context)
        try {
            assertTrue(runCatching { worker.decode(byteArrayOf()) }.isFailure)
            assertTrue(runCatching { worker.decode(ByteArray(MAX_IMAGE_INPUT+1)) }.isFailure)
            assertNull(worker.lastIdentity)
            assertTrue(runCatching { worker.decode("not an image".toByteArray()) }.isFailure)
            val good = worker.decode(png());good.recycle()
        } finally { worker.close() }
    }

    @Test fun leavingTheReaderCannotInstallALateImageOrStartAnotherLoad(): Unit = runBlocking {
        val start = CompletableDeferred<Unit>();val finish = CompletableDeferred<ByteArray>()
        var loads = 0
        val cache = ReplyImages(context) { loads++;start.complete(Unit);finish.await() }
        val target = EmbeddedImageTarget("a".repeat(64),"fixture","head","node","message","sediment://file_fixture",false)
        val bytes = png()
        try {
            val pending = async { runCatching { cache.read(target) } }
            start.await();cache.close();finish.complete(bytes)
            assertTrue(pending.await().isFailure);assertTrue(bytes.all { it == 0.toByte() })
            assertNull(cache.cached(target));assertTrue(runCatching { cache.read(target) }.isFailure)
            assertEquals(1,loads)
        } finally { cache.close() }
    }

    @Test fun jpegWebpGifAndTransparentPngMatchThePlatformPixelInterpretation(): Unit = runBlocking {
        val source = Bitmap.createBitmap(16,12,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.argb(128,64,130,224)) }
        val examples = try { listOf(Bitmap.CompressFormat.PNG,Bitmap.CompressFormat.JPEG,Bitmap.CompressFormat.WEBP_LOSSLESS).map { format ->
            ByteArrayOutputStream().use { source.compress(format,100,it);it.toByteArray() }
        } + listOf(instrumentation.context.assets.open("image-fixture.gif").use { it.readBytes() }) }
        finally { source.recycle() }
        val worker = ImageWorkerClient(context)
        try { for (bytes in examples) {
            val baseline = checkNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size))
            val decoded = worker.decode(bytes)
            try { assertEquals(baseline.width,decoded.width);assertEquals(baseline.height,decoded.height)
                assertEquals(baseline.getPixel(8,6),decoded.getPixel(8,6)) }
            finally { baseline.recycle();decoded.recycle() }
        } } finally { worker.close() }
    }

    @Test fun avifPreservesOpaquePixelsAndTheKnownTransparentFixtureColor(): Unit = runBlocking {
        for (name in listOf("image-fixture.avif","image-fixture-alpha.avif")) {
        val bytes = instrumentation.context.assets.open(name).use { it.readBytes() }
        val baseline = android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)
        org.junit.Assume.assumeTrue("Original platform AVIF support is absent on this image",baseline != null)
        val original = checkNotNull(baseline)
        val worker = ImageWorkerClient(context)
        try {
            val decoded = worker.decode(bytes)
            try { assertEquals(original.width,decoded.width);assertEquals(original.height,decoded.height)
                if (name == "image-fixture-alpha.avif") {
                    // Host Pillow independently decodes this fixed fixture to RGBA(30,125,207,128).
                    // Use normal Android ARGB quantization, not the platform AVIF alpha bug.
                    val reference = Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.argb(128,30,125,207))
                    }
                    try { assertEquals(reference.getPixel(0,0),decoded.getPixel(8,6)) }
                    finally { reference.recycle() }
                    File(context.cacheDir,"chud-synthetic-avif-alpha.json").writeText(org.json.JSONObject()
                        .put("platform_argb",original.getPixel(8,6)).put("worker_argb",decoded.getPixel(8,6))
                        .put("platform_premultiplied",original.isPremultiplied).toString())
                } else assertEquals(original.getPixel(8,6),decoded.getPixel(8,6)) }
            finally { decoded.recycle() }
        } finally { original.recycle();worker.close() }
        }
    }

    @Test fun avifCodedPixelBudgetCannotBeBypassedWithASmallDisplayAperture(): Unit = runBlocking {
        // Real 4098x4096 coded image, with a centred 18x12 clean aperture.
        // The former metadata-only display bound accepted it and decoded all coded pixels.
        val bytes = instrumentation.context.assets.open("image-coded-over-budget-small-crop.avif").use { it.readBytes() }
        val worker = ImageWorkerClient(context)
        try {
            assertTrue(runCatching { worker.decode(bytes).also { it.recycle() } }.isFailure)
            assertNotNull("A real worker rejection is required", worker.lastIdentity)
        } finally { worker.close() }
    }

    @Test fun syntheticAvifDecodeCostsRemainVisibleDuringCodecUpdates(): Unit = runBlocking {
        val bytes = instrumentation.context.assets.open("image-cost.avif").use { it.readBytes() }
        val worker = ImageWorkerClient(context)
        try {
            fun clock() = SystemClock.elapsedRealtimeNanos()
            val samples = (1..4).map {
                val started = clock()
                val image = worker.decode(bytes)
                try { assertEquals(1024, image.width); assertEquals(768, image.height) }
                finally { image.recycle() }
                (clock() - started) / 1_000_000.0
            }
            File(context.cacheDir,"chud-synthetic-avif-cost.json").writeText(org.json.JSONObject()
                .put("fixture","1024x768 synthetic noisy grayscale AVIF").put("encoded_bytes",bytes.size)
                .put("first_request_ms",samples.first()).put("warm_median_ms",samples.drop(1).sorted()[1]).toString())
        } finally { worker.close() }
    }

    @Test fun syntheticColdWarmAndCacheHitCostsAreRecordedWithoutAccountData(): Unit = runBlocking {
        val bytes = png(1024,768)
        fun clock() = SystemClock.elapsedRealtimeNanos()
        fun ms(start:Long) = (clock()-start)/1_000_000.0
        val baselineStart = clock()
        android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size).recycle()
        val baseline = ms(baselineStart)
        val worker = ImageWorkerClient(context)
        try {
            val start = clock();worker.decode(bytes).recycle();val first = ms(start)
            val warm = (1..3).map { val began=clock();worker.decode(bytes).recycle();ms(began) }.sorted()[1]
            var loads = 0
            val cache = ReplyImages(context) { loads++;bytes.copyOf() }
            try {
                val target = EmbeddedImageTarget("a".repeat(64),"fixture","head","node","message","sediment://file_fixture",false)
                val image = cache.read(target)
                val began=clock();val same=cache.read(target.copy(head="later-head"));val hit=ms(began)
                assertSame(image,same);assertEquals(1,loads)
                File(context.cacheDir,"chud-synthetic-image-timings.json").writeText(org.json.JSONObject()
                    .put("fixture","1024x768 synthetic PNG").put("in_process_baseline_ms",baseline)
                    .put("first_worker_request_ms",first).put("warm_worker_median_ms",warm)
                    .put("gallery_cache_hit_ms",hit).put("gallery_load_calls",loads).toString())
            } finally { cache.close() }
        } finally { worker.close() }
    }
}
