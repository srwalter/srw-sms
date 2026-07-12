package com.srwalter.sms.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Non-destructive schema migrations.
 *
 * Keep [fallbackToDestructiveMigration] only for older versions that still lack a path.
 */
object Migrations {

    /**
     * v6 → v7: reaction attachment columns on [messages].
     *
     * - [reaction_emoji]: glyph when the row is a reaction (not a normal bubble)
     * - [reaction_to_message_id]: target message id in the same thread
     */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE messages ADD COLUMN reaction_emoji TEXT DEFAULT NULL",
            )
            db.execSQL(
                "ALTER TABLE messages ADD COLUMN reaction_to_message_id INTEGER DEFAULT NULL",
            )
        }
    }
}
