package io.github.mangi.eta.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSearchAndCollectionTest {

    private data class ConversationItem(
        val id: String,
        val favorite: Boolean = false,
        val archived: Boolean = false,
    )

    private fun filter(
        items: List<ConversationItem>,
        tab: ConversationCollectionTab,
        isSearching: Boolean = false,
    ) = ConversationFavoriteArchiveRepository.filterByCollectionTab(
        items = items,
        tab = tab,
        isSearching = isSearching,
        isFavorite = { it.favorite },
        isArchived = { it.archived },
    )

    private val items = listOf(
        ConversationItem(id = "plain"),
        ConversationItem(id = "favorite", favorite = true),
        ConversationItem(id = "archived", archived = true),
        ConversationItem(id = "favorite-archived", favorite = true, archived = true),
    )

    @Test
    fun snippetCentersChineseQueryWithEllipsis() {
        val text = "先做一些准备工作，然后我们讨论全局消息搜索的实现方式，最后补充直达高亮的细节。"
        val snippet = ConversationSearchRepository.extractSearchSnippet(text, "全局消息搜索", radius = 6)

        assertTrue(snippet.contains("全局消息搜索"))
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertEquals("…然后我们讨论全局消息搜索的实现方式，…", snippet)
    }

    @Test
    fun snippetMatchesEnglishIgnoringCase() {
        val text = "The Quick Brown Fox jumps over the lazy dog"
        val snippet = ConversationSearchRepository.extractSearchSnippet(text, "quick", radius = 8)

        assertEquals("The Quick Brown F…", snippet)
        assertTrue(snippet.contains("Quick"))
    }

    @Test
    fun snippetTruncatesLongTextOnBothSides() {
        val text = "前缀".repeat(40) + "KOTLIN" + "后缀".repeat(40)
        val snippet = ConversationSearchRepository.extractSearchSnippet(text, "kotlin", radius = 4)

        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.contains("KOTLIN"))
        // radius = 4：命中词前后各保留 4 个字符。
        assertEquals("…前缀前缀KOTLIN后缀后缀…", snippet)
    }

    @Test
    fun snippetFallsBackToLeadingContextWhenQueryMisses() {
        val text = "这段正文里没有任何目标词汇"
        val snippet = ConversationSearchRepository.extractSearchSnippet(text, "不存在", radius = 4)

        assertFalse(snippet.contains("不存在"))
        assertTrue(snippet.endsWith("…"))
        // 未命中回退到正文开头，取 radius * 2 = 8 个字符。
        assertEquals("这段正文里没有任…", snippet)
    }

    @Test
    fun snippetReturnsEmptyForBlankText() {
        assertEquals("", ConversationSearchRepository.extractSearchSnippet("   ", "任意"))
    }

    @Test
    fun allTabHidesArchivedConversations() {
        val result = filter(items, ConversationCollectionTab.ALL)

        assertEquals(setOf("plain", "favorite"), result.map { it.id }.toSet())
    }

    @Test
    fun favoritesTabKeepsOnlyNotArchivedFavorites() {
        val result = filter(items, ConversationCollectionTab.FAVORITES)

        assertEquals(listOf("favorite"), result.map { it.id })
    }

    @Test
    fun archivedTabKeepsOnlyArchivedConversations() {
        val result = filter(items, ConversationCollectionTab.ARCHIVED)

        assertEquals(setOf("archived", "favorite-archived"), result.map { it.id }.toSet())
    }

    @Test
    fun searchingIgnoresCollectionTabAndKeepsArchivedHits() {
        val all = filter(items, ConversationCollectionTab.ALL, isSearching = true)
        val favorites = filter(items, ConversationCollectionTab.FAVORITES, isSearching = true)
        val archived = filter(items, ConversationCollectionTab.ARCHIVED, isSearching = true)

        assertEquals(items, all)
        assertEquals(items, favorites)
        assertEquals(items, archived)
    }
}
