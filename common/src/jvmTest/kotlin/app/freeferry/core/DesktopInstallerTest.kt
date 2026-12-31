package app.freeferry.core

import app.freeferry.core.Update.Reason
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private val update = UpdateFile(Release("1.1.0", emptyList(), "1", "2", 7), "Ferry.dmg", "0".repeat(64))

private class FakeCommands(home: File) : UpdateCommands {
    val root = home.canonicalFile
    val app = root.resolve("Ferry '测' $1.app").apply { mkdir(); resolve("old").writeText("old") }
    val dmg = root.resolve("Ferry.dmg").apply { writeText("package") }
    val calls = mutableListOf<List<String>>()
    val starts = mutableListOf<List<String>>()
    var identifier = "app.freeferry"
    var version = "1.1.0"
    var badSignature = 0
    var failLaunch = false
    var signatures = 0
    var detached = false

    private fun inside(name: String): File {
        val path = File(name).canonicalFile
        check(path.toPath().startsWith(root.toPath()) && path != root)
        return path
    }

    override fun run(vararg args: String): String {
        calls.add(args.toList())
        when (args.first()) {
            "/usr/bin/hdiutil" -> if (args[1] == "attach") {
                check(args.slice(2..4) == listOf("-nobrowse", "-readonly", "-mountpoint"))
                val bundle = inside(args[5]).resolve("FreeFerry.app")
                bundle.resolve("Contents").mkdirs()
                bundle.resolve("Contents/Info.plist").writeText("test")
                bundle.resolve("new").writeText("new")
            } else {
                check(args[1] == "detach")
                inside(args[2]).resolve("FreeFerry.app").deleteRecursively()
                detached = true
            }
            "/usr/bin/ditto" -> check(inside(args[1]).copyRecursively(inside(args[2])))
            "/usr/bin/codesign" -> {
                check(args.slice(1..3) == listOf("--verify", "--deep", "--strict"))
                check(inside(args.last()).resolve("new").isFile)
                if (++signatures == badSignature) throw IOException()
            }
            "/usr/bin/plutil" -> return when (args[2]) {
                "CFBundleIdentifier" -> identifier
                "CFBundleShortVersionString" -> version
                else -> error("字段")
            }
            else -> error("命令")
        }
        return ""
    }

    override fun start(vararg args: String) {
        starts.add(args.toList())
        if (failLaunch) throw IOException()
    }

    fun mac(
        writable: Boolean = true,
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to) },
        leave: () -> Unit = { error("提前退出") },
    ) = DesktopInstaller(app, false, { false }, leave, this, writable = { writable }, move = move)

    fun assertIntact() {
        assertEquals("old", app.resolve("old").readText())
        assertFalse(app.resolve("new").exists())
        assertEquals(setOf(app.name, dmg.name), root.list()!!.toSet())
    }
}

class DesktopInstallerTest {
    @Test fun macSwapsVerifiedBundleAndPassesAllPathsAsArguments() = fixture { home ->
        val fake = FakeCommands(home)
        val leave = CompletableDeferred<Unit>()
        coroutineScope {
            val job = launch { fake.mac { leave.complete(Unit) }.install(fake.dmg, update, true) }
            leave.await()
            job.cancelAndJoin()
        }
        assertTrue(fake.detached)
        assertEquals(2, fake.signatures)
        assertEquals("new", fake.app.resolve("new").readText())
        val args = fake.starts.single()
        assertEquals(listOf("/usr/bin/nohup", "/bin/sh", "-c"), args.take(3))
        assertFalse(args[3].contains(fake.root.path))
        assertEquals(fake.app.path, args[6])
        val old = File(args[7])
        assertTrue(old.toPath().startsWith(fake.root.toPath()))
        assertEquals("old", old.resolve("old").readText())
        assertEquals(listOf("--updated", "--connect", "--background"), args.takeLast(3))
    }

    @Test fun secondMoveFailsAndFirstIsUndone() = fixture { home ->
        val fake = FakeCommands(home)
        var count = 0
        val mac = fake.mac(move = { from, to ->
            if (++count == 2) throw IOException()
            Files.move(from, to)
        })
        assertFailsWith<IOException> { mac.install(fake.dmg, update, false) }
        assertEquals(3, count)
        assertTrue(fake.detached)
        assertTrue(fake.starts.isEmpty())
        fake.assertIntact()
    }

    @Test fun cannotLaunchRestoresOldBundleToo() = fixture { home ->
        val fake = FakeCommands(home)
        fake.failLaunch = true
        assertFailsWith<IOException> { fake.mac().install(fake.dmg, update, false) }
        fake.assertIntact()
    }

    @Test fun failedRollbackLeavesRecoverableOriginal() = fixture { home ->
        val fake = FakeCommands(home)
        var count = 0
        val mac = fake.mac(move = { from, to ->
            if (++count > 1) throw IOException()
            Files.move(from, to)
        })
        assertFailsWith<IOException> { mac.install(fake.dmg, update, false) }
        val stage = fake.root.listFiles()!!.single { it.name.startsWith(".freeferry-") }
        assertEquals("old", stage.resolve("old.app/old").readText())
        assertFalse(stage.resolve("new.app").exists())
    }

    @Test fun eitherSignatureWrongBundleOrWrongVersionPreventsSwapAndUnmounts() = fixture { home ->
        for (failure in listOf("first", "second", "id", "version")) {
            val fake = FakeCommands(home)
            when (failure) {
                "first" -> fake.badSignature = 1
                "second" -> fake.badSignature = 2
                "id" -> fake.identifier = "other"
                "version" -> fake.version = "1.0.0"
            }
            assertEquals(Reason.Untrusted, fake.mac().install(fake.dmg, update, false))
            assertTrue(fake.detached)
            assertTrue(fake.starts.isEmpty())
            fake.assertIntact()
        }
    }

    @Test fun readOnlyOrTranslocatedOpensOnlyDmg() = fixture { home ->
        for (writable in listOf(false, true)) {
            val dir = home.resolve(if (writable) "AppTranslocation" else "readonly").apply { mkdir() }
            val fake = FakeCommands(dir)
            assertEquals(Reason.Manual, fake.mac(writable).install(fake.dmg, update, false))
            assertEquals(listOf("/usr/bin/open", fake.dmg.path), fake.starts.single())
            assertTrue(fake.calls.isEmpty())
            fake.assertIntact()
        }
    }

    @Test fun windowsStartsSilentInstallerThenOnlyWaitsForQuit() = fixture { home ->
        val fake = FakeCommands(home)
        val exe = home.resolve("Ferry Setup.exe").apply { writeText("package") }
        for (connected in listOf(true, false)) {
            val waits = mutableListOf<Long>()
            val windows = DesktopInstaller(fake.app, true, { !connected }, { error("退出") }, fake, { waits.add(it) })
            assertEquals(Reason.Failed, windows.install(exe, update, connected))
            val expected = listOf(exe.absolutePath, "/S", "/THEN", "--updated") +
                if (connected) listOf("--connect", "--background") else emptyList()
            assertEquals(expected, fake.starts.last())
            assertEquals(listOf(600_000L), waits)
        }
        assertTrue(fake.calls.isEmpty())
    }
}
