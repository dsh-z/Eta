package io.github.mangi.eta.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaHistoryRepositoryTest {

    private fun answer(
        localModelId: String,
        apiModelId: String = localModelId,
        displayName: String = apiModelId,
        ttftMs: Long? = null,
        tokensPerSecond: Double? = null,
        inputTokens: Long = 0L,
        outputTokens: Long = 0L,
        estimatedUsd: Double? = null,
    ) = ArenaAnswerRecord(
        localModelId = localModelId,
        apiModelId = apiModelId,
        displayName = displayName,
        ttftMs = ttftMs,
        tokensPerSecond = tokensPerSecond,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        estimatedUsd = estimatedUsd,
    )

    private fun round(
        id: String,
        answers: List<ArenaAnswerRecord>,
        winnerApiModelId: String? = null,
        winnerLocalModelId: String? = null,
    ) = ArenaRoundRecord(
        id = id,
        prompt = "prompt-$id",
        createdAt = id.hashCode().toLong(),
        winnerApiModelId = winnerApiModelId,
        winnerLocalModelId = winnerLocalModelId,
        answers = answers,
    )

    @Test
    fun `win rate uses participation rounds and vote wins`() {
        val rows = computeArenaLeaderboard(
            listOf(
                round(
                    id = "r1",
                    answers = listOf(answer("a"), answer("b")),
                    winnerApiModelId = "a",
                ),
                round(
                    id = "r2",
                    answers = listOf(answer("a"), answer("b")),
                    winnerApiModelId = "b",
                ),
            ),
        )

        assertEquals(2, rows.size)
        val a = rows.first { it.apiModelId == "a" }
        val b = rows.first { it.apiModelId == "b" }
        assertEquals(2, a.rounds)
        assertEquals(1, a.wins)
        assertEquals(0.5, a.winRate, 1e-9)
        assertEquals(2, b.rounds)
        assertEquals(1, b.wins)
        assertEquals(0.5, b.winRate, 1e-9)
    }

    @Test
    fun `multi round aggregation averages ttft tok per second tokens and cost`() {
        val rows = computeArenaLeaderboard(
            listOf(
                round(
                    id = "r1",
                    answers = listOf(
                        answer(
                            localModelId = "a",
                            ttftMs = 100L,
                            tokensPerSecond = 10.0,
                            inputTokens = 100L,
                            outputTokens = 200L,
                            estimatedUsd = 0.002,
                        ),
                    ),
                ),
                round(
                    id = "r2",
                    answers = listOf(
                        answer(
                            localModelId = "a",
                            ttftMs = 300L,
                            tokensPerSecond = 30.0,
                            inputTokens = 300L,
                            outputTokens = 400L,
                            estimatedUsd = 0.006,
                        ),
                    ),
                ),
            ),
        )

        val a = rows.single()
        assertEquals(2, a.rounds)
        assertEquals(0, a.wins)
        assertEquals(200.0, a.avgTtftMs!!, 1e-9)
        assertEquals(20.0, a.avgTokPerSec!!, 1e-9)
        assertEquals(1_000L, a.totalTokens)
        assertEquals(0.008, a.totalCostUsd, 1e-9)
    }

    @Test
    fun `sorting prioritizes win rate then wins then rounds`() {
        val rows = computeArenaLeaderboard(
            listOf(
                round("r1", listOf(answer("c"), answer("b"), answer("a"), answer("f"), answer("g")), winnerApiModelId = "c"),
                round("r2", listOf(answer("b"), answer("a"), answer("f"), answer("g")), winnerApiModelId = "b"),
                round("r3", listOf(answer("a"), answer("f"), answer("g")), winnerApiModelId = "a"),
                round("r4", listOf(answer("a"), answer("d"), answer("g")), winnerApiModelId = "a"),
                round("r5", listOf(answer("d")), winnerApiModelId = "d"),
                round("r6", listOf(answer("h")), winnerApiModelId = null),
            ),
        )

        assertEquals(listOf("c", "a", "b", "d", "g", "f", "h"), rows.map { it.apiModelId })
        assertEquals(1.0, rows[0].winRate, 1e-9)
        assertEquals(0.5, rows[1].winRate, 1e-9)
        assertEquals(2, rows[1].wins)
        assertEquals(4, rows[1].rounds)
        assertEquals(0.5, rows[2].winRate, 1e-9)
        assertEquals(1, rows[2].wins)
        assertEquals(2, rows[2].rounds)
        assertEquals(0.0, rows[4].winRate, 1e-9)
        assertEquals(4, rows[4].rounds)
        assertEquals(3, rows[5].rounds)
        assertEquals(1, rows[6].rounds)
    }

    @Test
    fun `rounds without votes count participation but no wins`() {
        val rows = computeArenaLeaderboard(
            listOf(
                round(
                    id = "r1",
                    answers = listOf(answer("a"), answer("b")),
                    winnerApiModelId = null,
                    winnerLocalModelId = null,
                ),
            ),
        )

        assertEquals(2, rows.size)
        rows.forEach { row ->
            assertEquals(1, row.rounds)
            assertEquals(0, row.wins)
            assertEquals(0.0, row.winRate, 1e-9)
            assertNull(row.avgTtftMs)
            assertNull(row.avgTokPerSec)
        }
    }

    @Test
    fun `rounds tie breaker prefers more participation and blank api id falls back to local id`() {
        val rows = computeArenaLeaderboard(
            listOf(
                round("r1", listOf(answer(localModelId = "z-model", apiModelId = ""))),
                round("r2", listOf(answer(localModelId = "z-model", apiModelId = ""))),
                round("r3", listOf(answer(localModelId = "a-model", apiModelId = ""))),
            ),
        )

        assertEquals(2, rows.size)
        assertEquals("z-model", rows[0].apiModelId)
        assertEquals(2, rows[0].rounds)
        assertEquals("a-model", rows[1].apiModelId)
        assertEquals(1, rows[1].rounds)
    }

    @Test
    fun `empty history produces empty leaderboard`() {
        assertTrue(computeArenaLeaderboard(emptyList()).isEmpty())
    }
}
