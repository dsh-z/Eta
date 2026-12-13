package io.github.mangi.eta.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 一轮 Arena 对比中单个模型的作答快照。
 */
internal data class ArenaAnswerRecord(
    val localModelId: String,
    val apiModelId: String,
    val displayName: String,
    val providerName: String = "",
    val status: String = "",
    val reasoning: String = "",
    val content: String = "",
    val elapsedMs: Long = 0L,
    val ttftMs: Long? = null,
    val tokensPerSecond: Double? = null,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val estimatedUsd: Double? = null,
    val hasPricing: Boolean = false,
    val isFreeChannel: Boolean = false,
)

/**
 * 一轮 Arena 对比的历史记录。
 */
internal data class ArenaRoundRecord(
    val id: String,
    val prompt: String,
    val createdAt: Long,
    val thinkingEnabled: Boolean = true,
    val blindMode: Boolean = false,
    val winnerLocalModelId: String? = null,
    val winnerApiModelId: String? = null,
    val answers: List<ArenaAnswerRecord> = emptyList(),
)

/**
 * Arena 排行榜中的一行聚合结果。
 */
internal data class ArenaModelRankRow(
    val apiModelId: String,
    val displayName: String,
    val rounds: Int,
    val wins: Int,
    val winRate: Double,
    val avgTtftMs: Double?,
    val avgTokPerSec: Double?,
    val totalTokens: Long,
    val totalCostUsd: Double,
)

/**
 * 纯函数聚合：按胜率降序、胜场降序、参与轮次降序排序。
 * 无投票轮次仍计入参与轮次，但不会产生胜场。
 */
internal fun computeArenaLeaderboard(rounds: List<ArenaRoundRecord>): List<ArenaModelRankRow> {
    class Accumulator(
        var displayName: String,
        var rounds: Int = 0,
        var wins: Int = 0,
        var ttftSumMs: Double = 0.0,
        var ttftSamples: Int = 0,
        var tpsSum: Double = 0.0,
        var tpsSamples: Int = 0,
        var totalTokens: Long = 0L,
        var totalCostUsd: Double = 0.0,
    )

    val byModel = linkedMapOf<String, Accumulator>()
    rounds.forEach { round ->
        val winnerApi = round.winnerApiModelId?.trim()?.takeIf { it.isNotEmpty() }
        val winnerLocal = round.winnerLocalModelId?.trim()?.takeIf { it.isNotEmpty() }
        round.answers.forEach { answer ->
            val apiModelId = answer.apiModelId.trim()
            val localModelId = answer.localModelId.trim()
            val modelKey = apiModelId.ifEmpty { localModelId }.lowercase(Locale.US)
            if (modelKey.isEmpty()) return@forEach
            val accumulator = byModel.getOrPut(modelKey) {
                Accumulator(displayName = answer.displayName.trim().ifEmpty { modelKey })
            }
            accumulator.rounds += 1
            if (answer.displayName.isNotBlank()) accumulator.displayName = answer.displayName.trim()
            val isWinner = (winnerApi != null && winnerApi.equals(apiModelId, ignoreCase = true)) ||
                (winnerLocal != null && winnerLocal == localModelId)
            if (isWinner) accumulator.wins += 1
            answer.ttftMs?.takeIf { it >= 0L }?.let {
                accumulator.ttftSumMs += it.toDouble()
                accumulator.ttftSamples += 1
            }
            answer.tokensPerSecond?.takeIf { it > 0.0 && it.isFinite() }?.let {
                accumulator.tpsSum += it
                accumulator.tpsSamples += 1
            }
            accumulator.totalTokens += answer.inputTokens.coerceAtLeast(0L) + answer.outputTokens.coerceAtLeast(0L)
            accumulator.totalCostUsd += (answer.estimatedUsd ?: 0.0).coerceAtLeast(0.0)
        }
    }

    return byModel.map { (modelKey, accumulator) ->
        val participation = accumulator.rounds.coerceAtLeast(1)
        ArenaModelRankRow(
            apiModelId = modelKey,
            displayName = accumulator.displayName,
            rounds = accumulator.rounds,
            wins = accumulator.wins,
            winRate = accumulator.wins.toDouble() / participation.toDouble(),
            avgTtftMs = if (accumulator.ttftSamples > 0) accumulator.ttftSumMs / accumulator.ttftSamples else null,
            avgTokPerSec = if (accumulator.tpsSamples > 0) accumulator.tpsSum / accumulator.tpsSamples else null,
            totalTokens = accumulator.totalTokens,
            totalCostUsd = accumulator.totalCostUsd,
        )
    }.sortedWith(
        compareByDescending<ArenaModelRankRow> { it.winRate }
            .thenByDescending { it.wins }
            .thenByDescending { it.rounds }
            .thenBy { it.displayName.lowercase(Locale.US) },
    )
}

/**
 * Arena 对比历史的独立 SQLite 持久化仓库。
 *
 * 刻意使用独立于主 Room 数据库的 SQLiteOpenHelper（eta_arena.db），避免影响会话数据。
 * 数据库只保留最近 [MAX_STORED_ROUNDS] 轮，写入时自动清理旧记录。
 */
internal object ArenaHistoryRepository {
    const val MAX_STORED_ROUNDS = 100

    private const val DB_NAME = "eta_arena.db"
    private const val DB_VERSION = 1

    private const val TABLE_ROUNDS = "arena_rounds"
    private const val TABLE_ANSWERS = "arena_answers"

    private const val COL_ID = "id"
    private const val COL_PROMPT = "prompt"
    private const val COL_CREATED_AT = "created_at"
    private const val COL_THINKING_ENABLED = "thinking_enabled"
    private const val COL_BLIND_MODE = "blind_mode"
    private const val COL_WINNER_LOCAL = "winner_local_model_id"
    private const val COL_WINNER_API = "winner_api_model_id"

    private const val COL_ROUND_ID = "round_id"
    private const val COL_POSITION = "position"
    private const val COL_LOCAL_MODEL_ID = "local_model_id"
    private const val COL_API_MODEL_ID = "api_model_id"
    private const val COL_DISPLAY_NAME = "display_name"
    private const val COL_PROVIDER_NAME = "provider_name"
    private const val COL_STATUS = "status"
    private const val COL_REASONING = "reasoning"
    private const val COL_CONTENT = "content"
    private const val COL_ELAPSED_MS = "elapsed_ms"
    private const val COL_TTFT_MS = "ttft_ms"
    private const val COL_TOKENS_PER_SECOND = "tokens_per_second"
    private const val COL_INPUT_TOKENS = "input_tokens"
    private const val COL_OUTPUT_TOKENS = "output_tokens"
    private const val COL_CACHED_TOKENS = "cached_tokens"
    private const val COL_CACHE_WRITE_TOKENS = "cache_write_tokens"
    private const val COL_ESTIMATED_USD = "estimated_usd"
    private const val COL_HAS_PRICING = "has_pricing"
    private const val COL_IS_FREE_CHANNEL = "is_free_channel"

    @Volatile
    private var helper: ArenaDbHelper? = null

    private fun helper(context: Context): ArenaDbHelper = synchronized(this) {
        helper ?: ArenaDbHelper(context.applicationContext).also { helper = it }
    }

    suspend fun saveRound(context: Context, round: ArenaRoundRecord) = withContext(Dispatchers.IO) {
        if (round.id.isBlank()) return@withContext
        val db = helper(context).writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(TABLE_ROUNDS, null, roundValues(round), SQLiteDatabase.CONFLICT_REPLACE)
            db.delete(TABLE_ANSWERS, "$COL_ROUND_ID = ?", arrayOf(round.id))
            round.answers.forEachIndexed { index, answer ->
                db.insertWithOnConflict(
                    TABLE_ANSWERS,
                    null,
                    answerValues(round.id, index, answer),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            pruneOldRounds(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun updateRoundWinner(
        context: Context,
        roundId: String,
        winnerLocalModelId: String,
        winnerApiModelId: String,
    ) = withContext(Dispatchers.IO) {
        if (roundId.isBlank()) return@withContext
        val values = ContentValues().apply {
            put(COL_WINNER_LOCAL, winnerLocalModelId.takeIf { it.isNotBlank() })
            put(COL_WINNER_API, winnerApiModelId.takeIf { it.isNotBlank() })
        }
        helper(context).writableDatabase.update(
            TABLE_ROUNDS,
            values,
            "$COL_ID = ?",
            arrayOf(roundId),
        )
    }

    suspend fun loadRecentRounds(context: Context, limit: Int = 50): List<ArenaRoundRecord> =
        withContext(Dispatchers.IO) {
            val safeLimit = limit.coerceAtLeast(1)
            val db = helper(context).readableDatabase
            val rounds = mutableListOf<ArenaRoundRecord>()
            val answersByRound = linkedMapOf<String, MutableList<ArenaAnswerRecord>>()
            db.query(
                TABLE_ROUNDS,
                null,
                null,
                null,
                null,
                null,
                "$COL_CREATED_AT DESC, $COL_ID DESC",
                safeLimit.toString(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    rounds += readRound(cursor)
                }
            }
            if (rounds.isEmpty()) return@withContext emptyList()
            loadAnswers(db, rounds.map { it.id }).forEach { answer ->
                answersByRound.getOrPut(answer.first) { mutableListOf() }.add(answer.second)
            }
            rounds.map { round ->
                round.copy(answers = answersByRound[round.id].orEmpty())
            }
        }

    suspend fun deleteRound(context: Context, roundId: String) = withContext(Dispatchers.IO) {
        if (roundId.isBlank()) return@withContext
        val db = helper(context).writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_ANSWERS, "$COL_ROUND_ID = ?", arrayOf(roundId))
            db.delete(TABLE_ROUNDS, "$COL_ID = ?", arrayOf(roundId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun clearHistory(context: Context) = withContext(Dispatchers.IO) {
        val db = helper(context).writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_ANSWERS, null, null)
            db.delete(TABLE_ROUNDS, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    suspend fun loadLeaderboard(context: Context): List<ArenaModelRankRow> =
        computeArenaLeaderboard(loadRecentRounds(context, MAX_STORED_ROUNDS))

    private fun loadAnswers(
        db: SQLiteDatabase,
        roundIds: List<String>,
    ): List<Pair<String, ArenaAnswerRecord>> {
        if (roundIds.isEmpty()) return emptyList()
        val placeholders = roundIds.joinToString(",") { "?" }
        val result = mutableListOf<Pair<String, ArenaAnswerRecord>>()
        db.rawQuery(
            "SELECT * FROM $TABLE_ANSWERS WHERE $COL_ROUND_ID IN ($placeholders) " +
                "ORDER BY $COL_ROUND_ID ASC, $COL_POSITION ASC",
            roundIds.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val roundId = cursor.getStringOrEmpty(COL_ROUND_ID)
                result += roundId to readAnswer(cursor)
            }
        }
        return result
    }

    private fun readRound(cursor: Cursor): ArenaRoundRecord = ArenaRoundRecord(
        id = cursor.getStringOrEmpty(COL_ID),
        prompt = cursor.getStringOrEmpty(COL_PROMPT),
        createdAt = cursor.getLongOrZero(COL_CREATED_AT),
        thinkingEnabled = cursor.getIntOrZero(COL_THINKING_ENABLED) != 0,
        blindMode = cursor.getIntOrZero(COL_BLIND_MODE) != 0,
        winnerLocalModelId = cursor.getStringOrNull(COL_WINNER_LOCAL),
        winnerApiModelId = cursor.getStringOrNull(COL_WINNER_API),
    )

    private fun readAnswer(cursor: Cursor): ArenaAnswerRecord = ArenaAnswerRecord(
        localModelId = cursor.getStringOrEmpty(COL_LOCAL_MODEL_ID),
        apiModelId = cursor.getStringOrEmpty(COL_API_MODEL_ID),
        displayName = cursor.getStringOrEmpty(COL_DISPLAY_NAME),
        providerName = cursor.getStringOrEmpty(COL_PROVIDER_NAME),
        status = cursor.getStringOrEmpty(COL_STATUS),
        reasoning = cursor.getStringOrEmpty(COL_REASONING),
        content = cursor.getStringOrEmpty(COL_CONTENT),
        elapsedMs = cursor.getLongOrZero(COL_ELAPSED_MS),
        ttftMs = cursor.getLongOrNull(COL_TTFT_MS),
        tokensPerSecond = cursor.getDoubleOrNull(COL_TOKENS_PER_SECOND),
        inputTokens = cursor.getLongOrZero(COL_INPUT_TOKENS),
        outputTokens = cursor.getLongOrZero(COL_OUTPUT_TOKENS),
        cachedTokens = cursor.getLongOrZero(COL_CACHED_TOKENS),
        cacheWriteTokens = cursor.getLongOrZero(COL_CACHE_WRITE_TOKENS),
        estimatedUsd = cursor.getDoubleOrNull(COL_ESTIMATED_USD),
        hasPricing = cursor.getIntOrZero(COL_HAS_PRICING) != 0,
        isFreeChannel = cursor.getIntOrZero(COL_IS_FREE_CHANNEL) != 0,
    )

    private fun roundValues(round: ArenaRoundRecord): ContentValues = ContentValues().apply {
        put(COL_ID, round.id)
        put(COL_PROMPT, round.prompt)
        put(COL_CREATED_AT, round.createdAt)
        put(COL_THINKING_ENABLED, if (round.thinkingEnabled) 1 else 0)
        put(COL_BLIND_MODE, if (round.blindMode) 1 else 0)
        put(COL_WINNER_LOCAL, round.winnerLocalModelId?.takeIf { it.isNotBlank() })
        put(COL_WINNER_API, round.winnerApiModelId?.takeIf { it.isNotBlank() })
    }

    private fun answerValues(
        roundId: String,
        position: Int,
        answer: ArenaAnswerRecord,
    ): ContentValues = ContentValues().apply {
        put(COL_ROUND_ID, roundId)
        put(COL_POSITION, position)
        put(COL_LOCAL_MODEL_ID, answer.localModelId)
        put(COL_API_MODEL_ID, answer.apiModelId)
        put(COL_DISPLAY_NAME, answer.displayName)
        put(COL_PROVIDER_NAME, answer.providerName)
        put(COL_STATUS, answer.status)
        put(COL_REASONING, answer.reasoning)
        put(COL_CONTENT, answer.content)
        put(COL_ELAPSED_MS, answer.elapsedMs)
        put(COL_TTFT_MS, answer.ttftMs)
        put(COL_TOKENS_PER_SECOND, answer.tokensPerSecond)
        put(COL_INPUT_TOKENS, answer.inputTokens)
        put(COL_OUTPUT_TOKENS, answer.outputTokens)
        put(COL_CACHED_TOKENS, answer.cachedTokens)
        put(COL_CACHE_WRITE_TOKENS, answer.cacheWriteTokens)
        put(COL_ESTIMATED_USD, answer.estimatedUsd)
        put(COL_HAS_PRICING, if (answer.hasPricing) 1 else 0)
        put(COL_IS_FREE_CHANNEL, if (answer.isFreeChannel) 1 else 0)
    }

    private fun pruneOldRounds(db: SQLiteDatabase) {
        db.execSQL(
            "DELETE FROM $TABLE_ROUNDS WHERE $COL_ID NOT IN (" +
                "SELECT $COL_ID FROM $TABLE_ROUNDS ORDER BY $COL_CREATED_AT DESC, $COL_ID DESC " +
                "LIMIT $MAX_STORED_ROUNDS)",
        )
        db.execSQL(
            "DELETE FROM $TABLE_ANSWERS WHERE $COL_ROUND_ID NOT IN (SELECT $COL_ID FROM $TABLE_ROUNDS)",
        )
    }

    private fun Cursor.getStringOrEmpty(column: String): String =
        getStringOrNull(column).orEmpty()

    private fun Cursor.getStringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return getString(index)
    }

    private fun Cursor.getLongOrZero(column: String): Long = getLongOrNull(column) ?: 0L

    private fun Cursor.getLongOrNull(column: String): Long? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return getLong(index)
    }

    private fun Cursor.getIntOrZero(column: String): Int {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return 0
        return getInt(index)
    }

    private fun Cursor.getDoubleOrNull(column: String): Double? {
        val index = getColumnIndex(column)
        if (index < 0 || isNull(index)) return null
        return getDouble(index)
    }

    private class ArenaDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE $TABLE_ROUNDS (" +
                    "$COL_ID TEXT PRIMARY KEY NOT NULL, " +
                    "$COL_PROMPT TEXT NOT NULL, " +
                    "$COL_CREATED_AT INTEGER NOT NULL, " +
                    "$COL_THINKING_ENABLED INTEGER NOT NULL DEFAULT 1, " +
                    "$COL_BLIND_MODE INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_WINNER_LOCAL TEXT, " +
                    "$COL_WINNER_API TEXT)",
            )
            db.execSQL(
                "CREATE TABLE $TABLE_ANSWERS (" +
                    "$COL_ROUND_ID TEXT NOT NULL, " +
                    "$COL_POSITION INTEGER NOT NULL, " +
                    "$COL_LOCAL_MODEL_ID TEXT NOT NULL, " +
                    "$COL_API_MODEL_ID TEXT NOT NULL, " +
                    "$COL_DISPLAY_NAME TEXT NOT NULL, " +
                    "$COL_PROVIDER_NAME TEXT NOT NULL DEFAULT '', " +
                    "$COL_STATUS TEXT NOT NULL DEFAULT '', " +
                    "$COL_REASONING TEXT NOT NULL DEFAULT '', " +
                    "$COL_CONTENT TEXT NOT NULL DEFAULT '', " +
                    "$COL_ELAPSED_MS INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_TTFT_MS INTEGER, " +
                    "$COL_TOKENS_PER_SECOND REAL, " +
                    "$COL_INPUT_TOKENS INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_OUTPUT_TOKENS INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_CACHED_TOKENS INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_CACHE_WRITE_TOKENS INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_ESTIMATED_USD REAL, " +
                    "$COL_HAS_PRICING INTEGER NOT NULL DEFAULT 0, " +
                    "$COL_IS_FREE_CHANNEL INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY ($COL_ROUND_ID, $COL_POSITION), " +
                    "FOREIGN KEY ($COL_ROUND_ID) REFERENCES $TABLE_ROUNDS($COL_ID) ON DELETE CASCADE)",
            )
            db.execSQL(
                "CREATE INDEX idx_arena_rounds_created_at ON $TABLE_ROUNDS($COL_CREATED_AT DESC)",
            )
            db.execSQL(
                "CREATE INDEX idx_arena_answers_round_id ON $TABLE_ANSWERS($COL_ROUND_ID)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS $TABLE_ANSWERS")
            db.execSQL("DROP TABLE IF EXISTS $TABLE_ROUNDS")
            onCreate(db)
        }
    }
}
