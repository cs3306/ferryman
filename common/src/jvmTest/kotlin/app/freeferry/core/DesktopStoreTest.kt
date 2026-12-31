package app.freeferry.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopStoreTest {
    @Test fun oldSettingsDefaultToOrdinaryModeAndKeepBothSwitches() = fixture { home ->
        val file = File(home, "settings.json")
        file.writeText("""{"systemProxy":false}""")
        fun store() = DesktopStore(home, { testKey }, {})
        val old = store().settings()
        assertEquals(Settings(systemProxy = false), old)
        val enabled = old.copy(tunnel = true)
        store().save(enabled)
        assertEquals(enabled, store().settings())
        store().save(old)
        assertEquals(old, store().settings())
    }

    @Test fun brokenSettingsStartFreshButUnreadableOnesAreKept() = fixture { home ->
        val file = File(home, "settings.json")
        for (broken in listOf(ByteArray(0), ByteArray(512), "{\"systemProxy\":fal".encodeToByteArray())) {
            file.writeBytes(broken)
            val store = DesktopStore(home, { testKey }, {})
            assertEquals(Settings(), store.settings())
            store.save(Settings(openOnBoot = true))
            assertTrue(DesktopStore(home, { testKey }, {}).settings().openOnBoot)
        }
        file.delete()
        file.mkdir()
        assertFailsWith<IOException> { DesktopStore(home, { testKey }, {}) }
        assertTrue(file.isDirectory)
    }

    @Test fun privateFilesAndLockedKeychainCannotReplaceCiphertext() = fixture { home ->
        val id = UUID.randomUUID().toString()
        val store = DesktopStore(home, { testKey }, {})
        val settings = Settings(choice = "$id:n1", favorites = setOf("$id:n0"), systemProxy = false)
        val doc = Document("https://example.test/feed", "secret", "", "名字", 1, null)
        store.save(settings)
        store.save(Usage(100, 234))
        assertTrue(store.write(id, doc))
        val source = File(home, "$id.gcm")
        val bytes = source.readBytes()
        for (file in listOf(source, File(home, "settings.json"))) {
            if (!isWindows) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
            }
            assertFalse(file.readText().contains("secret"))
            assertFalse(file.readText().contains("example.test"))
        }
        var requestedCreation = false
        val locked = DesktopStore(home, { create ->
            requestedCreation = requestedCreation || create
            null
        }, {})
        assertEquals(listOf(id), locked.savedIds())
        assertNull(locked.read(id))
        assertFalse(locked.write(id, doc))
        assertFalse(locked.write(UUID.randomUUID().toString(), doc))
        assertFalse(requestedCreation)
        assertContentEquals(bytes, source.readBytes())
        val recovered = DesktopStore(home, { testKey }, {})
        assertEquals(settings, recovered.settings())
        assertEquals(Usage(100, 234), recovered.usage())
        assertEquals(listOf(id), recovered.savedIds())
        assertEquals(doc.body, recovered.read(id)?.body)
    }

    @Test fun loginUsesMovedAppAndCanBeDisabled() = fixture { home ->
        val directory = File(home, "agents")
        val file = File(directory, "app.freeferry.plist")
        val original = LaunchAgent(File(home, "旧位置.app"), directory)
        val store = DesktopStore(home, { testKey }, original)
        store.save(Settings(openOnBoot = true))
        assertTrue(file.readText().contains("旧位置.app"))
        val id = UUID.randomUUID().toString()
        assertTrue(store.write(id, Document(null, "test", "", "", 1, null)))
        val moved = LaunchAgent(File(home, if (isWindows) "新 位置 & 测试.app" else "新 位置 & <测试>.app"), directory)
        val desktop = Desktop()
        try {
            desktop.init({ FakeCore() }, { DesktopStore(home, { testKey }, moved) }, "1", background = true).join()
            until { desktop.state.value is FerryState.Open }
            val xml = file.readText()
            assertTrue(xml.contains(if (isWindows) "新 位置 &amp; 测试.app" else "新 位置 &amp; &lt;测试&gt;.app"))
            assertFalse(xml.contains("旧位置.app"))
            assertTrue(xml.contains("<string>--background</string>"))
            desktop.setOpenOnBoot(false)
            until { !file.exists() }
        } finally {
            desktop.shutdown()
        }
    }
}
