package app.freeferry.core

import java.io.File
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeWindows : WindowsApi {
    val commands = mutableListOf<String?>()
    val inputs = mutableListOf<ByteArray>()
    val outputs = mutableListOf<ByteArray>()
    var onWrite: (ByteArray) -> ByteArray = { it }

    override fun protect(bytes: ByteArray): ByteArray {
        inputs.add(bytes)
        return onWrite(byteArrayOf(42) + bytes.reversedArray())
    }

    override fun unprotect(bytes: ByteArray): ByteArray {
        check(bytes.first() == 42.toByte())
        return bytes.copyOfRange(1, bytes.size).reversedArray().also { outputs.add(it) }
    }

    override fun setRun(command: String?) {
        commands.add(command)
    }
}

class WindowsTest {
    @Test fun createOnlyWhenAllowedAndWipeEveryCopy() = fixture { home ->
        val file = File(home, "key.bin")
        val api = FakeWindows()
        assertNull(windowsKey(home, false, api))
        assertFalse(file.exists())
        val key = assertNotNull(windowsKey(home, true, api))
        assertTrue(file.isFile)
        val original = key.encoded
        assertEquals(32, original.size)
        key.destroy()
        assertTrue(key.isDestroyed)
        assertFailsWith<IllegalStateException> { key.encoded }
        for (create in listOf(false, true)) {
            val loaded = assertNotNull(windowsKey(home, create, api))
            val copy = loaded.encoded
            assertTrue(original.contentEquals(copy))
            copy.fill(0)
            loaded.destroy()
        }
        original.fill(0)
        assertEquals(1, api.inputs.size)
        assertEquals(3, api.outputs.size)
        for (bytes in api.inputs + api.outputs) assertContentEquals(ByteArray(32), bytes)
    }

    @Test fun unreadableKeyIsNeverReplaced() = fixture { home ->
        val file = File(home, "key.bin")
        val api = FakeWindows()
        for (bad in listOf(byteArrayOf(), byteArrayOf(1, 2), byteArrayOf(42, 8), ByteArray(32_000))) {
            file.writeBytes(bad)
            assertNull(windowsKey(home, true, api))
            assertContentEquals(bad, file.readBytes())
        }
        assertTrue(api.inputs.isEmpty())
        assertContentEquals(byteArrayOf(0), api.outputs.single())
    }

    @Test fun badWriteOrDifferentReadbackDoesNotSaveSubscription() = fixture { home ->
        val api = FakeWindows()
        val key = File(home, "key.bin")
        api.onWrite = { it.apply { this[1] = this[1].inc() } }
        val store = windowsStore(home, File(home, "FreeFerry.exe"), api)
        val doc = Document(null, "test", "", "", 1, null)
        assertFalse(store.write(UUID.randomUUID().toString(), doc))
        assertTrue(home.listFiles().orEmpty().none { it.extension == "gcm" })
        assertContentEquals(ByteArray(32), api.outputs.single())
        assertTrue(key.delete())
        api.onWrite = { error("failed") }
        assertNull(windowsKey(home, true, api))
        assertFalse(key.exists())
        for (input in api.inputs) assertContentEquals(ByteArray(32), input)
    }

    @Test fun fileCreatedDuringProtectWins() = fixture { home ->
        val api = FakeWindows()
        val file = File(home, "key.bin")
        val original = byteArrayOf(1, 2, 3)
        api.onWrite = {
            file.writeBytes(original)
            it
        }
        assertNull(windowsKey(home, true, api))
        assertContentEquals(original, file.readBytes())
        assertTrue(home.listFiles().orEmpty().none { it.extension == "tmp" })
    }

    @Test fun existingSubscriptionsSurviveDpapiFailure() = fixture { home ->
        val api = FakeWindows()
        val app = File(home, "FreeFerry.exe")
        val id = UUID.randomUUID().toString()
        val doc = Document(null, "test", "", "", 1, null)
        val store = windowsStore(home, app, api)
        assertTrue(store.write(id, doc))
        store.clearKey()
        assertNull(store.read(id))
        val file = File(home, "$id.gcm")
        val original = file.readBytes()
        val key = File(home, "key.bin")
        val blob = key.readBytes()
        key.writeBytes(byteArrayOf(1, 2))
        val locked = windowsStore(home, app, api)
        assertEquals(listOf(id), locked.savedIds())
        assertNull(locked.read(id))
        assertFalse(locked.write(id, doc))
        assertFalse(locked.write(UUID.randomUUID().toString(), doc))
        assertContentEquals(byteArrayOf(1, 2), key.readBytes())
        assertContentEquals(original, file.readBytes())
        key.writeBytes(blob)
        assertEquals(listOf(id), locked.savedIds())
        assertEquals(doc.body, locked.read(id)?.body)
        locked.clearKey()
    }

    @Test fun keychainUsesTheItemThatActuallyExistsAfterAdd() {
        var stored: ByteArray? = null
        val loaded = desktopKey(true, { stored }, verifyValue = false) {
            stored = testKey.encoded
        }
        assertEquals(testKey, loaded)
        assertContentEquals(ByteArray(32), stored)
    }

    @Test fun runFollowsTheMovedExeAndIsRemovedWhenDisabled() = fixture { dir ->
        val home = File(dir, "用户 数据")
        val old = File(dir, "旧 位置/FreeFerry.exe")
        val moved = File(dir, "移动 后/FreeFerry.exe")
        val api = FakeWindows()
        val store = windowsStore(home, old, api)
        assertFalse(store.settings().openOnBoot)
        assertTrue(api.commands.isEmpty())
        store.save(Settings(openOnBoot = true))
        val id = UUID.randomUUID().toString()
        assertTrue(store.write(id, Document(null, "中文\r\n内容", "", "", 1, null)))
        store.clearKey()
        val next = windowsStore(home, moved, api)
        assertTrue(next.settings().openOnBoot)
        assertEquals(listOf(id), next.savedIds())
        assertEquals("中文\r\n内容", next.read(id)?.body)
        next.clearKey()
        next.save(Settings(openOnBoot = false))
        assertEquals(listOf("\"${old.absolutePath}\" --background", "\"${moved.absolutePath}\" --background", null), api.commands)
        assertFalse(windowsStore(home, old, api).settings().openOnBoot)
        assertEquals(3, api.commands.size)
    }

    @Test fun sharingViolationsAreRetriedBrieflyOnlyOnWindows() {
        var attempts = 0
        retrySharingViolation(windows = true) {
            if (++attempts < 3) throw AccessDeniedException("target")
        }
        assertEquals(3, attempts)
        attempts = 0
        assertFailsWith<FileSystemException> {
            retrySharingViolation(windows = true) {
                attempts++
                throw FileSystemException("target")
            }
        }
        assertEquals(4, attempts)
        assertFailsWith<AccessDeniedException> {
            retrySharingViolation(windows = false) {
                attempts++
                throw AccessDeniedException("target")
            }
        }
        assertEquals(5, attempts)
    }
}
