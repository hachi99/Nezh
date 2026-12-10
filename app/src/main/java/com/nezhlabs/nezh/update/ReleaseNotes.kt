package com.nezhlabs.nezh.update

/** A piece of a release's notes, as the update screens show it. */
sealed interface NoteBlock {
    data class Heading(val text: String) : NoteBlock
    data class Bullet(val text: String, val depth: Int) : NoteBlock
    data class Paragraph(val text: String) : NoteBlock
}

private val HEADING = Regex("""#{1,6}\s+(.*)""")
private val BULLET = Regex("""( *)[*+-]\s+(.*)""")

/**
 * The structure of a release's Markdown notes that Nezh's text can show: headings, bulleted lists
 * (nested by indentation) and paragraphs (consecutive lines). Bold markers are removed; every other
 * character (links, numbering, code) stays as written, so nothing of the notes is lost.
 */
fun releaseNoteBlocks(markdown: String): List<NoteBlock> {
    val blocks = mutableListOf<NoteBlock>()
    val paragraph = mutableListOf<String>()
    fun endParagraph() {
        if (paragraph.isNotEmpty()) blocks += NoteBlock.Paragraph(paragraph.joinToString("\n"))
        paragraph.clear()
    }
    for (raw in markdown.lines()) {
        val line = raw.trimEnd('\r', ' ', '\t')
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        when {
            line.isBlank() -> endParagraph()
            heading != null -> {
                endParagraph()
                blocks += NoteBlock.Heading(heading.groupValues[1].plain())
            }
            bullet != null -> {
                endParagraph()
                blocks += NoteBlock.Bullet(bullet.groupValues[2].plain(), depth = bullet.groupValues[1].length / 2)
            }
            else -> paragraph += line.plain()
        }
    }
    endParagraph()
    return blocks
}

private fun String.plain(): String = replace("**", "")
