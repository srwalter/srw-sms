package com.srwalter.sms.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsContentLocationPolicyTest {

    @Test
    fun allowsHttpAndHttpsCarrierStyleUrls() {
        assertTrue(MmsContentLocationPolicy.validate("http://mmsc.carrier.example/msg/abc").allowed)
        assertTrue(MmsContentLocationPolicy.validate("https://mmsc.example.com/x?id=1").allowed)
    }

    @Test
    fun rejectsNonHttpSchemes() {
        assertFalse(MmsContentLocationPolicy.validate("file:///etc/passwd").allowed)
        assertFalse(MmsContentLocationPolicy.validate("content://sms/1").allowed)
        assertFalse(MmsContentLocationPolicy.validate("javascript:alert(1)").allowed)
    }

    @Test
    fun rejectsPrivateAndLocalHosts() {
        assertFalse(MmsContentLocationPolicy.validate("http://127.0.0.1/m").allowed)
        assertFalse(MmsContentLocationPolicy.validate("http://192.168.1.1/m").allowed)
        assertFalse(MmsContentLocationPolicy.validate("http://169.254.1.1/m").allowed)
        assertFalse(MmsContentLocationPolicy.validate("http://localhost/m").allowed)
    }

    @Test
    fun rejectsEmpty() {
        assertFalse(MmsContentLocationPolicy.validate("").allowed)
        assertFalse(MmsContentLocationPolicy.validate("   ").allowed)
    }
}
