package com.nezhlabs.nezh.update

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {

    @Test
    fun githubGeneratedNotesKeepTheirHeadingsListsAndParagraphs() {
        val body = """
            ## What's Changed
            * feat(player): add sleep timer by @someone in https://github.com/hachi99/Nezh/pull/12
            * fix: **queue** order
              - nested detail

            **Full Changelog**: https://github.com/hachi99/Nezh/compare/v1.0.0...v1.1.0
        """.trimIndent()
        assertEquals(
            listOf(
                NoteBlock.Heading("What's Changed"),
                NoteBlock.Bullet("feat(player): add sleep timer by @someone in https://github.com/hachi99/Nezh/pull/12", depth = 0),
                NoteBlock.Bullet("fix: queue order", depth = 0),
                NoteBlock.Bullet("nested detail", depth = 1),
                NoteBlock.Paragraph("Full Changelog: https://github.com/hachi99/Nezh/compare/v1.0.0...v1.1.0"),
            ),
            releaseNoteBlocks(body),
        )
    }

    @Test
    fun consecutiveLinesStayTogetherAndNothingIsDropped() {
        val body = "First line\r\nsecond line\n\n\n# Title\n1. numbered\n```\ncode\n```"
        assertEquals(
            listOf(
                NoteBlock.Paragraph("First line\nsecond line"),
                NoteBlock.Heading("Title"),
                NoteBlock.Paragraph("1. numbered\n```\ncode\n```"),
            ),
            releaseNoteBlocks(body),
        )
    }

    @Test
    fun emptyNotesHaveNoBlocks() {
        assertEquals(emptyList<NoteBlock>(), releaseNoteBlocks(""))
        assertEquals(emptyList<NoteBlock>(), releaseNoteBlocks("  \n\n "))
    }
}
