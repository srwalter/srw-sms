package com.srwalter.sms.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.srwalter.sms.domain.ReactionParser

/**
 * Non-destructive schema migrations.
 *
 * Keep [fallbackToDestructiveMigrationFrom] only for older versions that still lack a path.
 */
object Migrations {

    /**
     * v6 → v7: reaction columns on [messages], then backfill from existing bodies.
     *
     * - [reaction_emoji]: glyph when the row is a reaction (not a normal bubble)
     * - [reaction_to_message_id]: target message id in the same thread (nullable if unmatched)
     */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE messages ADD COLUMN reaction_emoji TEXT DEFAULT NULL",
            )
            db.execSQL(
                "ALTER TABLE messages ADD COLUMN reaction_to_message_id INTEGER DEFAULT NULL",
            )
            backfillReactions(db)
        }
    }

    /**
     * v7 → v8: re-run reaction backfill with improved [ReactionParser]
     * (ZWSP/hair-space RCS wrappers + group MMS emoji-to forms).
     * No schema change.
     */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            backfillReactions(db)
            // Refresh thread snippets when the latest row is a reaction.
            db.query(
                """
                SELECT t.id, m.reaction_emoji, m.body
                FROM threads t
                JOIN messages m ON m.id = (
                    SELECT m2.id FROM messages m2
                    WHERE m2.thread_id = t.id
                    ORDER BY m2.timestamp DESC, m2.id DESC
                    LIMIT 1
                )
                WHERE m.reaction_emoji IS NOT NULL
                """.trimIndent(),
            ).use { c ->
                val idIdx = c.getColumnIndex("id")
                val emojiIdx = c.getColumnIndex("reaction_emoji")
                while (c.moveToNext()) {
                    val threadId = c.getLong(idIdx)
                    val emoji = c.getString(emojiIdx) ?: continue
                    db.execSQL(
                        "UPDATE threads SET snippet = ? WHERE id = ?",
                        arrayOf("Reacted $emoji", threadId),
                    )
                }
            }
        }
    }

    /**
     * v9 → v10: add per-conversation snooze column on [threads].
     */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE threads ADD COLUMN notification_snoozed_until_epoch_millis INTEGER DEFAULT NULL",
            )
        }
    }

    /**
     * v8 → v9: add [pending_notifications] table for rate-limit deferred notifications.
     */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE pending_notifications (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    thread_id INTEGER NOT NULL,
                    folder_name TEXT NOT NULL,
                    enqueued_at_elapsed_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX index_pending_notifications_enqueued_at_elapsed_ms ON pending_notifications(enqueued_at_elapsed_ms)",
            )
        }
    }

    private data class MsgRow(
        val id: Long,
        val threadId: Long,
        val body: String,
        val timestamp: Long,
    )

    /**
     * Scan all message bodies with [ReactionParser] and attach emoji → target when possible.
     */
    internal fun backfillReactions(db: SupportSQLiteDatabase) {
        val all = ArrayList<MsgRow>()
        db.query("SELECT id, thread_id, body, timestamp FROM messages").use { c ->
            val idIdx = c.getColumnIndex("id")
            val threadIdx = c.getColumnIndex("thread_id")
            val bodyIdx = c.getColumnIndex("body")
            val tsIdx = c.getColumnIndex("timestamp")
            while (c.moveToNext()) {
                all += MsgRow(
                    id = c.getLong(idIdx),
                    threadId = c.getLong(threadIdx),
                    body = if (bodyIdx >= 0 && !c.isNull(bodyIdx)) c.getString(bodyIdx) else "",
                    timestamp = if (tsIdx >= 0) c.getLong(tsIdx) else 0L,
                )
            }
        }
        if (all.isEmpty()) return

        val reactionIds = HashSet<Long>()
        val parsedById = HashMap<Long, ReactionParser.ParsedReaction>()
        for (row in all) {
            val parsed = ReactionParser.parse(row.body) ?: continue
            reactionIds += row.id
            parsedById[row.id] = parsed
        }
        if (parsedById.isEmpty()) return

        val byThread = all.groupBy { it.threadId }
        for ((id, reaction) in parsedById) {
            val row = all.first { it.id == id }
            val candidates = byThread[row.threadId]
                .orEmpty()
                .filter { it.id != id && it.id !in reactionIds }
                .sortedByDescending { it.timestamp }
            val targetId = matchTarget(candidates, reaction.targetBody)
            if (targetId != null) {
                db.execSQL(
                    "UPDATE messages SET reaction_emoji = ?, reaction_to_message_id = ? WHERE id = ?",
                    arrayOf(reaction.emoji, targetId, id),
                )
            } else {
                // Still mark as reaction so UI hides the raw "Liked …" row when possible
                db.execSQL(
                    "UPDATE messages SET reaction_emoji = ?, reaction_to_message_id = NULL WHERE id = ?",
                    arrayOf(reaction.emoji, id),
                )
            }
        }
    }

    private fun matchTarget(candidates: List<MsgRow>, targetBody: String): Long? {
        val needle = ReactionParser.normalizeText(targetBody)
        if (needle.isEmpty()) return null
        fun bodyOf(row: MsgRow) = ReactionParser.normalizeText(row.body)
        candidates.firstOrNull { bodyOf(it) == needle }?.id?.let { return it }
        candidates.firstOrNull {
            val b = bodyOf(it)
            b.contains(needle) || (needle.contains(b) && b.length >= 3)
        }?.id?.let { return it }
        return candidates.firstOrNull {
            bodyOf(it).equals(needle, ignoreCase = true)
        }?.id
    }
}
