package app.chud.core.provider

import kotlin.test.*

class ActivityTimingTest {
    private fun timing(metadata: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"message":{
        "id":"synthetic","metadata":$metadata}}}""").messageActivityTiming()

    @Test fun reportedEpochTimesAndDurationRetainTheirUnitsAndPreferTheReportedInterval() {
        val data = timing("""{"reasoning_start_time":1000.25,"reasoning_end_time":1132.75,"finished_duration_sec":130}""")
        assertEquals(ActivityTiming(1_000_250, 1_132_750, 130_000), data)
        assertEquals(ActivityClock(1_000_250, 1_132_750, 132_500), mapOf("source" to requireNotNull(data)).activityClock())
    }

    @Test fun revisionsAndRetractionsDoNotDoubleCountFinishedDurations() {
        var sources = emptyMap<String, ActivityTiming>().receiveActivityTiming("a", ActivityTiming(durationMs = 3_000))
        sources = sources.receiveActivityTiming("a", ActivityTiming(durationMs = 5_000))
        sources = sources.receiveActivityTiming("b", ActivityTiming(durationMs = 7_000))
        assertEquals(12_000, sources.activityClock().durationMs)
        assertEquals(7_000, sources.receiveActivityTiming("a", null).activityClock().durationMs)
    }

    @Test fun missingOrMalformedTimesDoNotInventAWorkDuration() {
        for (metadata in listOf("{}", """{"finished_duration_sec":"132"}""", """{"finished_duration_sec":-1}""",
            """{"reasoning_start_time":1e999}""")) assertNull(timing(metadata))
        val backwards = requireNotNull(timing("""{"reasoning_start_time":10,"reasoning_end_time":9}"""))
        assertEquals(ActivityTiming(startedAtMs = 10_000), backwards)
        assertFalse(mapOf("source" to backwards).activityClock().completed)
        assertTrue(mapOf("source" to ActivityTiming(durationMs = 0)).activityClock().completed)
    }

    @Test fun historicalClocksAndActivityKeepTheSelectedTaskAndItsAcceptedInstructionsTogether() {
        val id = "00000000-0000-4000-8000-a00000001002"
        val thread = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"conversation_origin":"tpp","current_node":"answer","mapping":{
            "prompt":{"message":{"id":"source-prompt","author":{"role":"user"},"content":"Synthetic request","metadata":{"chime_version":3,"turn_id":"task"}}},
            "progress":{"parent":"prompt","message":{"id":"source-progress","author":{"role":"assistant"},"channel":"commentary","content":{"content_type":"text","parts":["Checking synthetic references"]},"metadata":{"reasoning_start_time":1000,"chime_version":3,"turn_id":"task"}}},
            "control":{"parent":"progress","message":{"id":"source-control","author":{"role":"user"},"content":"Synthetic same-task instruction","metadata":{"chime_version":3,"turn_id":"task"}}},
            "recap":{"parent":"control","message":{"id":"source-recap","author":{"role":"assistant"},"content":{"content_type":"reasoning_recap","content":"Checked references"},"metadata":{"reasoning_end_time":1132,"finished_duration_sec":132,"chime_version":3,"turn_id":"task"}}},
            "answer":{"parent":"recap","message":{"id":"source-answer","author":{"role":"assistant"},"content":"Synthetic final","end_turn":true,"metadata":{"chime_version":3,"turn_id":"task"}}},
            "sibling":{"parent":"prompt","message":{"id":"source-sibling","author":{"role":"assistant"},"content":"Other branch","end_turn":true,"metadata":{"finished_duration_sec":9999}}}
        }}}""").thread(id)
        assertEquals("prompt", thread.activityPromptId("source-control"))
        assertEquals(setOf("prompt"), thread.activityGroups().keys)
        assertEquals(ActivityClock(1_000_000, 1_132_000, 132_000, ActivityState.COMPLETE), thread.activityClocks()["prompt"])
        assertEquals(setOf("source-progress", "source-recap"), thread.activityTimingSources("prompt").keys)
        assertEquals(9_999_000, thread.activityClocks("sibling")["prompt"]?.durationMs)
    }
}
