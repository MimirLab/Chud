package app.chud.core.provider

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderEventInboxTest {
    @Test
    fun completeMaximumEventFitsWithoutAnActiveConsumerAndNextEventRemainsSeparate() = runBlocking<Unit> {
        val inbox = ProviderEventInbox()
        try {
            val part = "C" + "x".repeat(ProviderEventInbox.PART_CHARS)
            repeat(ProviderEventInbox.MAX_EVENT_CHARS / ProviderEventInbox.PART_CHARS) { assertTrue(inbox.offer(part)) }
            assertTrue(inbox.offer("D"))
            assertEquals(ProviderEventInbox.MAX_EVENT_CHARS, inbox.receive().length)
            assertTrue(inbox.offer("Cnext"))
            assertTrue(inbox.offer("D"))
            assertEquals("next", inbox.receive())
        } finally { inbox.close() }
    }

    @Test
    fun excessQueuedFramesDiscardEvenPreviouslyQueuedData() = runBlocking<Unit> {
        val inbox = ProviderEventInbox()
        try {
            repeat(ProviderEventInbox.MAX_EVENT_CHARS / ProviderEventInbox.PART_CHARS + 1) { assertTrue(inbox.offer("Csmall")) }
            assertFalse(inbox.offer("D"))
            assertFailsWith<ProviderFrameFailure> { inbox.receive() }
            assertFalse(inbox.offer("Cafter-failure"))
        } finally { inbox.close() }
    }

    @Test
    fun excessiveEventLengthIsRejectedEvenWhenFramesAreConsumedDuringArrival() = runBlocking<Unit> {
        val inbox = ProviderEventInbox()
        try {
            val reading = async { assertFailsWith<ProviderFrameFailure> { inbox.receive() } }
            val part = "C" + "x".repeat(ProviderEventInbox.PART_CHARS)
            repeat(ProviderEventInbox.MAX_EVENT_CHARS / ProviderEventInbox.PART_CHARS) { assertTrue(inbox.offer(part)) }
            kotlinx.coroutines.yield()
            assertTrue(inbox.offer("C!"))
            assertTrue(inbox.offer("D"))
            withTimeout(2_000) { reading.await() }
        } finally { inbox.close() }
    }

    @Test
    fun invalidOrOversizedFramesWakeTheReaderWithoutReturningPayload() = runBlocking<Unit> {
        for (invalid in listOf("", "C", "unexpected", "C" + "x".repeat(ProviderEventInbox.PART_CHARS + 1))) {
            val inbox = ProviderEventInbox()
            try {
                val reading = async { assertFailsWith<ProviderFrameFailure> { inbox.receive() } }
                assertFalse(inbox.offer(invalid))
                withTimeout(2_000) { reading.await() }
            } finally { inbox.close() }
        }
    }

    @Test
    fun rendererFailureTakesPriorityOverBufferedEvents() = runBlocking<Unit> {
        val inbox = ProviderEventInbox()
        try {
            assertTrue(inbox.offer("Cshould-not-publish"))
            assertTrue(inbox.offer("D"))
            val cause = IllegalStateException("Synthetic renderer stopped")
            inbox.fail(cause)
            assertEquals(cause, assertFailsWith<IllegalStateException> { inbox.receive() })
        } finally { inbox.close() }
    }
}
