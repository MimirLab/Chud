package app.chud.core.provider

import app.chud.core.*
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlin.test.*

class WritingEmailTest {
    private val raw = ":::writing{id=\"mail\" variant=\"email\" subject=\"Workshop &amp; notes\" recipient=\"reader@example.test\" cc=\"copy@example.test\" bcc=\"quiet@example.test\"}\nDraft body\n:::"
    private fun message(text: String = raw, record: String? = null): ConversationMessage {
        val value = JsonObject().apply {
            addProperty("id", "message"); add("author", JsonObject().apply { addProperty("role", "assistant") })
            add("content", JsonObject().apply { addProperty("content_type", "text"); add("parts", JsonArray().apply { add(text) }) })
            if (record != null) add("metadata", JsonObject().apply { add("writing_blocks", JsonObject().apply { add("mail", JsonParser.parseString(record)) }) })
        }
        val envelope = JsonObject().apply { addProperty("scope", "a".repeat(64)); add("payload", JsonObject().apply { add("message", value) }) }
        return ProviderResponse.parse(envelope.toString()).streamMessage()
    }

    @Test fun rawHeadersAndCopyAreReadableWithoutProtocolAttributes() {
        val value = message(); val doc = value.blocks.single().documents.single()
        assertEquals(WritingEmailHeaders("Workshop & notes", "reader@example.test", "copy@example.test", "quiet@example.test"), doc.emailHeaders)
        val expected = "To: reader@example.test\nCc: copy@example.test\nBcc: quiet@example.test\nSubject: Workshop & notes\n\nDraft body\n"
        assertEquals(expected, value.textWithSources())
        assertEquals(expected, writingMarkdownForCopy(raw))
        assertNotNull(value.writingSaveTarget("00000000-0000-4000-8000-000000000088", "head", doc))
    }

    @Test fun anEmptyEmailBodyStillCopiesItsHeadersWithinTheOriginalQuote() {
        val empty = raw.replace("Draft body\n", "")
        val expected = "To: reader@example.test\nCc: copy@example.test\nBcc: quiet@example.test\nSubject: Workshop & notes"
        assertEquals(expected, writingMarkdownForCopy(empty).trimEnd())
        assertEquals(expected.lines().joinToString("\n") { "> $it" },
            writingMarkdownForCopy(empty.lines().joinToString("\n") { "> $it" }).trimEnd())
    }

    @Test fun savedMetadataOverridesOldHeadersAndExplicitNullDoesNotResurrectThem() {
        val value = message(record = """{"id":"mail","index":0,"variant":"email","content":"Saved body","subject":"Old top-level subject",
            "metadata":{"subject":"New subject","recipient":null,"cc":"","bcc":"new@example.test","extension":{"keep":"server-side"}}}""")
        val doc = value.blocks.single().documents.single()
        assertEquals(WritingEmailHeaders("New subject", null, "", "new@example.test"), doc.emailHeaders)
        val copy = value.textWithSources()
        assertTrue(copy.contains("Subject: New subject")); assertTrue(copy.contains("Bcc: new@example.test"))
        assertFalse(copy.contains("reader@example.test")); assertFalse(copy.contains("Old top-level")); assertFalse(copy.contains("Workshop"))
        assertFalse(doc.toString().contains("server-side"))
    }

    @Test fun structuredContactsProjectOnlyDisplayedAddresses() {
        val value = message(record = """{"id":"mail","index":0,"variant":"email","content":"Body","metadata":{"subject":"Contacts",
            "recipient":"old@example.test","contacts":{"recipient":[{"email":"contact@example.test","id":"opaque-contact","name":"Unused label","avatar_url":"https://example.invalid/avatar"},7,{"email":false}],"cc":[]}}}""")
        val doc = value.blocks.single().documents.single()
        assertEquals("contact@example.test", doc.emailHeaders?.recipient)
        assertEquals("", doc.emailHeaders?.cc); assertEquals("", doc.emailHeaders?.bcc)
        assertFalse(doc.toString().contains("opaque-contact")); assertFalse(doc.toString().contains("Unused label"))
        assertFalse(value.textWithSources().contains("old@example.test"))
    }

    @Test fun documentVariantAndQuotedCopyDoNotBorrowObsoleteEmailHeaders() {
        val changed = message(record = """{"id":"mail","index":0,"variant":"document","content":"Document body"}""")
        assertNull(changed.blocks.single().documents.single().emailHeaders)
        assertFalse(changed.textWithSources().contains("Subject:"))
        val quoted = message(raw.lines().joinToString("\n") { "> $it" } + "\n\nOutside")
        assertEquals("> To: reader@example.test\n> Cc: copy@example.test\n> Bcc: quiet@example.test\n> Subject: Workshop & notes\n> \n> Draft body\n\nOutside", quoted.textWithSources())
    }

    @Test fun rawEncodedExtensionsAndMalformedHeadersStayReadOnlyAndDigestsDistinguishEmptyFromNull() {
        for (text in listOf(raw.replace(" subject=", " metadata=\"%7B%7D\" subject="), raw.replace(" subject=", " broken subject="))) {
            val value = message(text); val doc = value.blocks.single().documents.single()
            assertFalse(doc.firstSaveReady)
            assertNull(value.writingSaveTarget("00000000-0000-4000-8000-000000000088", "head", doc))
        }
        val headers = WritingEmailHeaders("🛠 e\u0301", null, "", null)
        assertEquals("532ed7837bd48a03645581fa39f02c500d9ad88e444ac642a528b29a07f96aab", writingEmailDigest(headers))
        assertEquals(writingEmailDigest(headers), writingEmailDigest(headers.copy()))
        assertNotEquals(writingEmailDigest(headers), writingEmailDigest(headers.copy(recipient = "")))
        assertNotEquals(writingEmailDigest(headers), writingEmailDigest(headers.copy(subject = "🛠 é")))
    }
}
