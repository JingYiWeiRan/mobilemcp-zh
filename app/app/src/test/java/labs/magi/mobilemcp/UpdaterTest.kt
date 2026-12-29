package labs.magi.mobilemcp

import org.junit.Assert.*
import org.junit.Test

class UpdaterTest {
    @Test fun baseUrlDerivation() {
        assertEquals("https://hub.example.com", Updater.baseUrl("wss://hub.example.com"))
        assertEquals("https://hub.example.com", Updater.baseUrl("wss://hub.example.com/device"))
        assertEquals("http://10.0.2.2:17692", Updater.baseUrl("ws://10.0.2.2:17692/device"))
        assertEquals("https://hub.example.com", Updater.baseUrl("https://hub.example.com/"))
        assertEquals("https://hub.example.com", Updater.baseUrl("hub.example.com"))
        assertNull(Updater.baseUrl(""))
        assertNull(Updater.baseUrl("   "))
    }

    @Test fun newerDetection() {
        val meta = Updater.Meta(10, "0.6.2", "abc", "")
        assertTrue(Updater.isNewer(meta, 9))
        assertFalse(Updater.isNewer(meta, 10))
        assertFalse(Updater.isNewer(meta, 11))
    }
}
