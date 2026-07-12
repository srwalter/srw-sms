package com.srwalter.sms.data

import android.content.Context
import android.util.Log
import com.srwalter.sms.domain.ports.MessageRepository
import java.io.File

/**
 * Delete app-private MMS files not referenced by Room attachments (PR16).
 */
object MmsOrphanGc {
    private const val TAG = "MmsOrphanGc"
    private const val MIN_AGE_MS = 60_000L // avoid racing in-flight writes
    private const val RETRIEVECONF_KEEP_MS = 7L * 24 * 60 * 60 * 1000 // 7 days

    /**
     * @return number of top-level directories removed under files/mms/
     */
    suspend fun run(context: Context, messageRepository: MessageRepository): Int {
        val referenced = messageRepository.listAllAttachmentLocalPaths().toHashSet()
        val root = File(context.filesDir, "mms")
        if (!root.isDirectory) return 0
        val now = System.currentTimeMillis()
        var removed = 0
        root.listFiles()?.forEach { child ->
            if (!child.isDirectory) return@forEach
            if (now - child.lastModified() < MIN_AGE_MS) return@forEach
            // Keep raw RetrieveConf PDUs for re-parse / diagnostics (not Room-referenced).
            val hasRetrieveConf = child.listFiles()?.any { it.name == "retrieveconf.bin" } == true
            if (hasRetrieveConf && now - child.lastModified() < RETRIEVECONF_KEEP_MS) {
                return@forEach
            }
            val anyRef = child.walkTopDown()
                .filter { it.isFile }
                .any { it.absolutePath in referenced }
            if (!anyRef) {
                if (child.deleteRecursively()) {
                    removed++
                    Log.i(TAG, "Removed orphan MMS dir ${child.name}")
                }
            }
        }
        // Outbound compose cache
        val outCache = File(context.cacheDir, "mms_out")
        if (outCache.isDirectory) {
            outCache.listFiles()?.forEach { f ->
                if (now - f.lastModified() > 24 * 60 * 60 * 1000L) {
                    f.delete()
                }
            }
        }
        return removed
    }
}
