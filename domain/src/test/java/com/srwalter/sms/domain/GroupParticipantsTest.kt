package com.srwalter.sms.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupParticipantsTest {

    @Test
    fun excludesSelfFromGroupKey() {
        val peers = GroupParticipants.remoteParticipants(
            from = "+12702173262",
            toAddresses = listOf("+15023190218", "+15022656502"),
            selfNumbers = listOf("+15023190218", "5023190218"),
        )
        assertEquals(
            listOf("+12702173262", "+15022656502"),
            peers.sorted(),
        )
    }

    @Test
    fun withoutSelfKeepsAllWhenMultiParty() {
        val peers = GroupParticipants.remoteParticipants(
            from = "+12702173262",
            toAddresses = listOf("+15022656502"),
            selfNumbers = emptyList(),
        )
        assertEquals(2, peers.size)
        assertTrue(peers.contains("+12702173262"))
        assertTrue(peers.contains("+15022656502"))
    }

    @Test
    fun guessesSelfWhenUnknown_prefersOutboundSizedGroup() {
        val sets = GroupParticipants.peerSetCandidates(
            from = "+12702173262",
            toAddresses = listOf("+15023190218", "+15022656502"),
            selfNumbers = emptyList(),
        )
        // Candidates should include the 2-party set (excluding one To as self)
        assertTrue(
            sets.any {
                it.toSet() == setOf("+12702173262", "+15022656502")
            },
        )
    }

    @Test
    fun singlePartyFallsBackToSender() {
        val peers = GroupParticipants.remoteParticipants(
            from = "+15551212",
            toAddresses = emptyList(),
            selfNumbers = emptyList(),
        )
        assertEquals(listOf("+15551212"), peers)
    }
}
