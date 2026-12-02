package com.hachicorp.nezh.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.hachicorp.nezh.R

/**
 * The app's main sections, in their default bar order. [key] is what is stored on disk: it must
 * never change, whatever the enum constant is called.
 */
enum class Section(val key: String, @param:StringRes val label: Int, @param:DrawableRes val icon: Int) {
    MUSIC("music", R.string.section_music, R.drawable.ic_music_note),
    ARTISTS("artists", R.string.section_artists, R.drawable.ic_person),
    ALBUMS("albums", R.string.section_albums, R.drawable.ic_album),
    GENRES("genres", R.string.section_genres, R.drawable.ic_category),
    PLAYLISTS("playlists", R.string.section_playlists, R.drawable.ic_playlist),
    SEARCH("search", R.string.section_search, R.drawable.ic_search),

    /** Always in the bar: it leads to the hidden sections and to everything else. */
    MORE("more", R.string.section_more, R.drawable.ic_more_horiz);

    val canHide: Boolean get() = this != MORE

    /** Hidden until the user shows it: new installs, and configurations saved before it existed. */
    val hiddenByDefault: Boolean get() = this == GENRES

    companion object {
        fun ofKey(key: String): Section? = entries.firstOrNull { it.key == key }
    }
}

/**
 * The bar's configuration: the order of all the sections and which ones are hidden. Built only
 * through [of], so [order] always holds every section exactly once and [MORE][Section.MORE] is
 * never hidden. Any number of the others may be hidden, all of them included.
 */
@ConsistentCopyVisibility
data class SectionLayout private constructor(val order: List<Section>, val hidden: Set<Section>) {

    /** What the bar shows, in order. Never empty: Más is always there. */
    val bar: List<Section> = order.filter { it !in hidden }

    /** The hidden sections, in their order, as Más lists them. */
    val hiddenInOrder: List<Section> = order.filter { it in hidden }

    fun isVisible(section: Section): Boolean = section !in hidden

    /** Shows or hides [section]; the order is kept. Más cannot be hidden: asking for it changes nothing. */
    fun withVisible(section: Section, visible: Boolean): SectionLayout =
        of(order, if (visible) hidden - section else hidden + section)

    /** [order] with the section at [from] moved to [to] (positions in [order]); visibility is kept. */
    fun moved(from: Int, to: Int): SectionLayout {
        if (from !in order.indices || to !in order.indices) return this
        val reordered = order.toMutableList().apply { add(to, removeAt(from)) }
        return of(reordered, hidden)
    }

    /**
     * The section to open when the app starts: the last one visited if it is still in the bar, else
     * Música, else Más (always in the bar).
     */
    fun startSection(lastVisited: Section?): Section = when {
        lastVisited != null && isVisible(lastVisited) -> lastVisited
        isVisible(Section.MUSIC) -> Section.MUSIC
        else -> Section.MORE
    }

    companion object {
        /** Every section in its default order; those [hidden by default][Section.hiddenByDefault] hidden. */
        val Default = of(emptyList(), emptySet())

        /**
         * A valid layout from any [order] and [hidden]: repeated sections keep their first place,
         * and Más is never hidden. Sections missing from [order] (a configuration saved before they
         * existed) are added after the others, in their default order, with their default visibility.
         */
        fun of(order: List<Section>, hidden: Set<Section>): SectionLayout {
            val complete = (order + Section.entries).distinct()
            val missing = Section.entries.filter { it !in order }
            val allHidden = hidden + missing.filter { it.hiddenByDefault }
            return SectionLayout(complete, allHidden.filterTo(LinkedHashSet()) { it.canHide })
        }
    }
}

/** What is stored: the bar's configuration and the last section visited. */
data class SectionSettings(val layout: SectionLayout = SectionLayout.Default, val lastVisited: Section? = null)
