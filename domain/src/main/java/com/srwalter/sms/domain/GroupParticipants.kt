package com.srwalter.sms.domain

import com.srwalter.sms.common.PhoneNormalize

/**
 * Build the remote participant set for an MMS conversation thread key.
 *
 * Outbound group MMS keys use only the *other* parties (not self). Inbound
 * RetrieveConf lists From + To/Cc (often including self); we drop self numbers
 * when known so inbound and outbound land in the same thread.
 */
object GroupParticipants {

    /**
     * @param from sender (From header)
     * @param toAddresses To/Cc/Bcc from the PDU
     * @param selfNumbers device line / subscription numbers (normalized or raw)
     */
    fun remoteParticipants(
        from: String?,
        toAddresses: List<String>,
        selfNumbers: Collection<String> = emptyList(),
    ): List<String> {
        val candidates = peerSetCandidates(from, toAddresses, selfNumbers)
        return candidates.firstOrNull() ?: emptyList()
    }

    /**
     * Ordered candidate participant sets for threading. First is preferred (known self
     * excluded). Further entries try treating each non-sender To as self when the device
     * MSISDN is unknown — so inbound can still match an outbound group of size N-1.
     */
    fun peerSetCandidates(
        from: String?,
        toAddresses: List<String>,
        selfNumbers: Collection<String> = emptyList(),
    ): List<List<String>> {
        val self = selfNumbers
            .map { PhoneNormalize.normalize(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val fromN = from?.let { PhoneNormalize.normalize(it) }?.takeIf { it.isNotEmpty() }
        val toN = toAddresses.map { PhoneNormalize.normalize(it.trim()) }.filter { it.isNotEmpty() }
        val all = (listOfNotNull(fromN) + toN).distinct()
        val out = ArrayList<List<String>>()

        fun addSet(selfExtra: Set<String>) {
            val remote = all.filter { addr ->
                selfExtra.none { s -> PhoneNormalize.sameAddress(s, addr) }
            }
            val chosen = when {
                remote.size >= 2 -> remote
                remote.isNotEmpty() && selfExtra.isNotEmpty() -> remote
                all.size >= 2 -> all
                else -> remote.ifEmpty { all }
            }.ifEmpty { listOfNotNull(fromN) }
            if (chosen.isNotEmpty() && out.none { it.toSet() == chosen.toSet() }) {
                out += chosen
            }
        }

        addSet(self)
        if (self.isEmpty() && toN.isNotEmpty()) {
            // Device line unknown: each To (except From) might be this handset.
            for (maybeSelf in toN) {
                if (fromN != null && PhoneNormalize.sameAddress(maybeSelf, fromN)) continue
                addSet(setOf(maybeSelf))
            }
        }
        return out
    }
}
