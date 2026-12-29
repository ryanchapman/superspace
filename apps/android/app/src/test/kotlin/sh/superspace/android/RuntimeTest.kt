package sh.superspace.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimeTest {
    @get:Rule val dir = TemporaryFolder()

    private val link = { target: String, path: String -> Files.createSymbolicLink(Path.of(path), Path.of(target)); Unit }

    private fun assets(id: String, vararg entries: Pair<String, String>): (String) -> java.io.InputStream {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use { out ->
            for ((name, text) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
            }
        }
        val all = mapOf("runtime.id" to id.toByteArray(), "links.json" to """{"bin/sh":"busybox"}""".toByteArray(), "runtime.zip" to zip.toByteArray())
        return { all.getValue(it).inputStream() }
    }

    @Test fun installsAndReplacesButKeepsTheOwnersFiles() {
        val files = dir.newFolder("files")
        fun runtime(libs: String) = Runtime(files, File(dir.root, "cache"), File(dir.root, libs))
        runtime("one").install(assets("1", "usr/bin/busybox" to "a", "usr/lib/old" to "", "app/server/main.ts" to "v1"), link)
        val mine = File(files, "home/projects/mine").apply { writeText("keep") }
        assertTrue(File(files, "usr/bin/busybox").canExecute())
        assertEquals("a", File(files, "usr/bin/sh").readText())

        // The same runtime in an app that moved: only the links follow.
        File(files, "app/marker").writeText("")
        runtime("two").install(assets("1"), link)
        assertTrue(File(files, "app/marker").exists())
        assertEquals("${dir.root}/two/libcodex.so", Files.readSymbolicLink(Path.of("$files/usr/bin/codex")).toString())
        assertTrue("${dir.root}/two/libclaude.so" in File(files, "usr/bin/claude").readText())

        runtime("two").install(assets("2", "usr/bin/busybox" to "b", "usr/lib/new" to "", "app/server/main.ts" to "v2"), link)
        assertEquals("v2", File(files, "app/server/main.ts").readText())
        assertFalse(File(files, "usr/lib/old").exists())
        assertFalse(File(files, "app/marker").exists())
        assertEquals("keep", mine.readText())
    }

    @Test fun staysInsideItsFolder() {
        val files = dir.newFolder("files")
        try {
            Runtime(files, File(dir.root, "cache"), dir.root).install(assets("1", "../../evil" to "x"), link)
            fail("unpacked it")
        } catch (_: IOException) {
            assertFalse(File(dir.root, "evil").exists())
        }
    }
}
