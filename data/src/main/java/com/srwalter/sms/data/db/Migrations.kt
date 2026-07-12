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
        val needle = targetBody.trim()
        if (needle.isEmpty()) return null
        candidates.firstOrNull { it.body.trim() == needle }?.id?.let { return it }
        candidates.firstOrNull {
            val b = it.body.trim()
            b.contains(needle) || (needle.contains(b) && b.length >= 3)
        }?.id?.let { return it }
        val compact = needle.replace(Regex("\\s+"), " ")
        return candidates.firstOrNull {
            it.body.trim().replace(Regex("\\s+"), " ")
                .equals(compact, ignoreCase = true)
        }?.id
    }
}
