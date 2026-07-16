package com.srwalter.sms.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ThreadEntity::class,
        ThreadParticipantEntity::class,
        MessageEntity::class,
        AttachmentEntity::class,
        SpamRuleEntity::class,
        SelfWriteLogEntity::class,
        PendingProviderDeleteEntity::class,
        PendingReconcileEntity::class,
        NotificationRateStateEntity::class,
        NotificationFolderPrefsEntity::class,
        MmsPendingEntity::class,
        PendingNotificationEntity::class,
        AppMetaEntity::class,
    ],
    version = 10,
    exportSchema = false,
)
abstract class SrwSmsDatabase : RoomDatabase() {
    abstract fun threadDao(): ThreadDao
    abstract fun participantDao(): ParticipantDao
    abstract fun messageDao(): MessageDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun spamRuleDao(): SpamRuleDao
    abstract fun selfWriteLogDao(): SelfWriteLogDao
    abstract fun pendingDeleteDao(): PendingDeleteDao
    abstract fun pendingReconcileDao(): PendingReconcileDao
    abstract fun rateStateDao(): RateStateDao
    abstract fun notificationFolderPrefsDao(): NotificationFolderPrefsDao
    abstract fun mmsPendingDao(): MmsPendingDao
    abstract fun pendingNotificationDao(): PendingNotificationDao
    abstract fun appMetaDao(): AppMetaDao

    companion object {
        const val NAME = "srw_sms.db"

        fun build(context: Context): SrwSmsDatabase =
            Room.databaseBuilder(context, SrwSmsDatabase::class.java, NAME)
                .addMigrations(
                    Migrations.MIGRATION_6_7,
                    Migrations.MIGRATION_7_8,
                    Migrations.MIGRATION_8_9,
                    Migrations.MIGRATION_9_10,
                )
                // Pre-v6 installs still wipe; v6+ is additive and preserves data.
                .fallbackToDestructiveMigrationFrom(1, 2, 3, 4, 5)
                .build()
    }
}
