package com.music.bitchord

import com.music.bitchord.data.Cleartext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleartextTest {

    @Test
    fun `plain http to a public host is exposed`() {
        assertTrue(Cleartext.exposed("http://cloud.example.com/remote.php/dav/files/me/Music"))
        assertTrue(Cleartext.exposed("HTTP://me:secret@203.0.113.7:8080/dav"))
        assertTrue(Cleartext.exposed("  http://8.8.8.8/  "))
        assertTrue(Cleartext.exposed("http://[2001:db8::1]:8080/"))
        assertTrue(Cleartext.exposed("http://172.32.0.1/"))
        assertTrue(Cleartext.exposed("http://100.128.0.1/"))
        assertTrue(Cleartext.exposed("http://192.168.1.1.example.com/"))
    }

    @Test
    fun `https and local addresses are not exposed`() {
        assertFalse(Cleartext.exposed("https://cloud.example.com/dav"))
        assertFalse(Cleartext.exposed("http://192.168.1.20:8080/dav"))
        assertFalse(Cleartext.exposed("http://10.0.0.5/"))
        assertFalse(Cleartext.exposed("http://172.20.1.1/"))
        assertFalse(Cleartext.exposed("http://100.101.102.103/"))
        assertFalse(Cleartext.exposed("http://localhost:5000/"))
        assertFalse(Cleartext.exposed("http://nas:5005/"))
        assertFalse(Cleartext.exposed("http://me:pw@nas.local/dav"))
        assertFalse(Cleartext.exposed("http://diskstation.lan./"))
        assertFalse(Cleartext.exposed("http://[fd12:3456::1]/"))
        assertFalse(Cleartext.exposed("http://[fe80::1%25wlan0]:8080/"))
        assertFalse(Cleartext.exposed("http://[::1]/"))
        assertFalse(Cleartext.exposed("http://[::ffff:192.168.0.2]/"))
        assertFalse(Cleartext.exposed(""))
    }
}
