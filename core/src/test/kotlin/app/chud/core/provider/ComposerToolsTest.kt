package app.chud.core.provider

import app.chud.core.ComposerToolChoice
import kotlin.test.*

class ComposerToolsTest {
    private val target = ComposerToolsTarget("synthetic-model", null, false, false)
    private fun packet(extra: String = "") = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"target":{
        "model":"synthetic-model","project":null,"workMode":false,"temporary":false},"tools":[
        {"id":"note","title":"Create document","description":"Write a document","available":true,"unavailable":null},
        {"id":"picture_v2","title":"Create image","available":false,"unavailable":"model"}$extra]}}""")
    @Test fun typedControlsKeepTheirRequestedContextAndUnavailableMeaning() {
        val result = packet().composerTools(target)
        assertEquals(target, result.target); assertEquals(listOf("note", "picture_v2"), result.tools.map { it.id })
        assertEquals(ComposerToolUnavailable.MODEL, result.tools.last().unavailable)
        assertEquals(ComposerToolChoice("note", "Create document"), ComposerToolChoice(result.tools.first().id, result.tools.first().title))
        for (changed in listOf(target.copy(model = "other"), target.copy(workMode = true), target.copy(temporary = true), target.copy(project = "g-p-" + "0".repeat(32))))
            assertFailsWith<IllegalArgumentException> { packet().composerTools(changed) }
    }
    @Test fun duplicateControlsMalformedLabelsAndContradictoryAvailabilityFailClosed() {
        assertFailsWith<IllegalArgumentException> { packet(""",{"id":"note","title":"Duplicate","available":true}""").composerTools(target) }
        val source = """{"scope":"${"a".repeat(64)}","payload":{"target":{"model":"synthetic-model","project":null,"workMode":false,"temporary":false},"tools":[%s]}}"""
        for (item in listOf("""{"id":"note","title":7,"available":true}""", """{"id":"note","title":"Document","available":true,"unavailable":"account"}""",
            """{"id":"note","title":"Document","available":false}""", """{"id":"foreign/path","title":"Document","available":true}"""))
            assertFailsWith<IllegalArgumentException> { ProviderResponse.parse(source.format(item)).composerTools(target) }
        assertFailsWith<IllegalArgumentException> { ComposerToolChoice("foreign/path", "Tool") }
    }
}
