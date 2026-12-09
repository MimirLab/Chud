package app.chud.core

import kotlin.test.*

class ReplyMediaTest {
    @Test fun filesUseMarkdownLinksAndPreservePathSemantics() {
        val files = generatedFiles("""
            [Download ZIP](sandbox:/mnt/data/a%20b+test.zip)
            [Other](<sandbox:/mnt/data/report(2).pdf>)
            [Reference][packet]
            [packet]: sandbox:/mnt/data/a%20b+test.zip
            `[fake](sandbox:/mnt/data/secret.txt)`
            ```text
            [fake](sandbox:/mnt/data/code.txt)
            ```
            <a href="sandbox:/mnt/data/html.txt">HTML</a>
            [bad](sandbox://other/path)
            [bad](sandbox:/mnt/data/../private)
            [bad](sandbox:/mnt/data/%00inert)
            [external](https://example.org/file.zip)
        """.trimIndent())
        assertEquals(listOf("/mnt/data/a b+test.zip", "/mnt/data/report(2).pdf"), files.map { it.path })
        assertEquals("a b+test.zip", files.first().name)
        assertEquals("report(2).pdf", files.last().name)
        assertEquals("safe.txt", downloadName("../../safe.txt"))
        assertEquals("ChatGPT file", downloadName(".."))
    }
    @Test fun referenceLinksRetainTheCompleteSourceRevision() {
        val text = "[Download packet][packet]\n\n[packet]: sandbox:/mnt/data/packet.zip"
        val file = generatedFiles(text).single()
        assertEquals("/mnt/data/packet.zip", file.path)
        val changed = generatedFiles(text + "\nNew source content").single()
        assertEquals(file.href, changed.href)
        assertNotEquals(file.sourceDigest, changed.sourceDigest)
    }
    @Test fun markdownImagesKeepTheirSourceWithoutTurningCodeOrRemoteImagesIntoFetches() {
        val text = """
            Before **![Flow *diagram*](sandbox:/mnt/data/flow.svg)** after.
            [![Plot][plot]](https://example.org/details)

            [plot]: sandbox:/mnt/data/plot.png

            `[fake](sandbox:/mnt/data/code.zip) ![fake](sandbox:/mnt/data/code.png)`
            ```markdown
            ![fake](sandbox:/mnt/data/fenced.png)
            ```
            <img src="sandbox:/mnt/data/html.png">

            ![Remote](https://example.org/remote.png)
            [Packet](sandbox:/mnt/data/packet.zip)
        """.trimIndent()
        val media = markdownMedia(text)
        assertEquals(listOf("sandbox:/mnt/data/flow.svg", "sandbox:/mnt/data/plot.png"), media.images.map { it.assetPointer })
        assertEquals(listOf("Flow diagram", "Plot"), media.images.map { it.alt })
        assertEquals(listOf("packet.zip"), media.files.map { it.name })
        assertEquals(media.files.single().sourceDigest, media.images.first().file?.sourceDigest)
        assertNotEquals(media.images.first().file?.sourceDigest, markdownMedia(text + " More text.").images.first().file?.sourceDigest)
        val first = message("one", "assistant").copy(blocks = listOf(ConversationBlock("text", text, text, markdownImages = media.images)))
        val second = first.copy(id = "two", sourceMessageId = "source-two")
        val gallery = listOf(first, second).replyGalleries().getValue("one")
        assertEquals(4, gallery.size) // A reused sandbox path in another source message is a distinct artifact.
        assertEquals(4, gallery.map { it.key }.toSet().size)
        val changed = first.copy(blocks = listOf(first.blocks.single().copy(markdownImages = markdownMedia(text + " More text.").images)))
        assertEquals(gallery.first().key, listOf(changed).replyGalleries().getValue("one").first().key)
    }

    @Test fun imageFileLinksOfferAnExplicitPreviewWithoutInventingTranscriptBlocks() {
        val source = "[Diagram](sandbox:/mnt/data/diagram.SVG) [Packet](sandbox:/mnt/data/packet.zip)"
        val files = generatedFiles(source)
        val reply = message("reply", "assistant").copy(blocks = listOf(ConversationBlock("text", source, source)), files = files)
        val gallery = listOf(reply).replyGalleries().getValue("reply")
        assertEquals(1, gallery.size)
        assertEquals("diagram.SVG", gallery.single().image.alt)
        assertEquals(files.first(), gallery.single().image.file)
        assertTrue(reply.blocks.all { it.image == null && it.markdownImages.isEmpty() })
    }

    @Test fun aLateFirstImageDoesNotChangeItsPromptsLogicalGallery() {
        val prompt = message("u", "user")
        val late = message("early", "tool", "one")
        val existing = message("later", "assistant", "two")
        val before = listOf(prompt, existing).replyGalleries().getValue("later")
        val after = listOf(prompt, late, existing).replyGalleries().getValue("early")
        assertEquals(before.first().galleryId, after.first().galleryId)
        assertEquals(before.first().key, after.last().key)
        val attachment = prompt.copy(blocks = late.blocks)
        val attachments = listOf(attachment, existing).replyGalleries().getValue("u")
        assertNotEquals(attachments.first().galleryId, before.first().galleryId)
    }

    private fun message(id: String, role: String, vararg pointers: String, hidden: Boolean = false) = ConversationMessage(
        id, id, null, pointers.map { ConversationBlock("image_asset_pointer", "{}", image = ConversationImage(it, 80, 80)) },
        sourceMessageId = "source-$id", authorRole = role, isHidden = hidden,
    )
    @Test fun galleryOwnershipFollowsTheSelectedPromptAndKeepsUserAttachmentsSeparate() {
        val user = message("u", "user", "user-image")
        val tool = message("tool", "tool", "one", "two")
        val final = message("final", "assistant", "two", "three")
        val next = message("next", "user")
        val other = message("other", "assistant", "four")
        val galleries = listOf(user, tool, message("hidden", "tool", "private", hidden = true), final, next, other).replyGalleries()
        assertEquals(listOf("u", "tool", "other"), galleries.keys.toList())
        assertEquals(listOf("one", "two", "three"), galleries.getValue("tool").map { it.image.assetPointer })
        assertEquals(listOf("tool", "tool", "final"), galleries.getValue("tool").map { it.node })
        assertEquals("source-final", galleries.getValue("tool").last().message)
        assertEquals(listOf("u"), listOf(user, next).replyGalleries().keys.toList())
        assertEquals(listOf("one", "two"), listOf(user, tool).replyGalleries().getValue("tool").map { it.image.assetPointer })
    }
}
