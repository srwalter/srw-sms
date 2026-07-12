package com.srwalter.sms.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsContentLocationPolicyTest {

    @Test
    fun allowsHttpAndHttpsCarrierUrls() {
        assertTrue(MmsContentLocationPolicy.validate("http://mmsc.carrier.example/msg/abc").allowed)
        assertTrue(MmsContentLocationPolicy.validate("https://mmsc.example.com/x?id=1").allowed)
    }

    @Test
    fun allowsPrivateApnHosts() {
        // Carrier MMSC often only reachable on MMS APN with private addressing
        assertTrue(MmsContentLocationPolicy.validate("http://10.0.0.1/mms").allowed)
        assertTrue(MmsContentLocationPolicy.validate("http://192.168.1.1/mms").allowed)
        assertTrue(MmsContentLocationPolicy.validate("http://172.16.0.5/mms").allowed)
    }

    @Test
    fun rejectsNonHttpSchemes() {
        assertFalse(MmsContentLocationPolicy.validate("file:///etc/passwd").allowed)
        assertFalse(MmsContentLocationPolicy.validate("content://sms/1").allowed)
        assertFalse(MmsContentLocationPolicy.validate("javascript:alert(1)").allowed)
    }

    @Test
    fun rejectsLoopback() {
        assertFalse(MmsContentLocationPolicy.validate("http://127.0.0.1/m").allowed)
        assertFalse(MmsContentLocationPolicy.validate("http://localhost/m").allowed)
    }

    @Test
    fun rejectsEmpty() {
        assertFalse(MmsContentLocationPolicy.validate("").allowed)
        assertFalse(MmsContentLocationPolicy.validate("   ").allowed)
    }
}
