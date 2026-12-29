package sh.superspace.android

import android.content.Context
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * What runs on the phone, inside the app's own files (apps/android/build-runtime.ts makes it):
 *
 *   files/usr       Node, git, bash and small tools, replaced as a whole by an app update
 *   files/app       the Superspace host
 *   files/home      the agents' home folder: their logins, settings, and projects/
 *   files/state     the host's sessions, database and key
 *
 * Claude Code, Codex and the musl loader stay where Android unpacked them, exactly as published.
 */
class Runtime(private val files: File, private val cache: File, private val libs: File) {
    /** Programs have this path built in. Android's own name for it, /data/user/0/…, is a link to the same place. */
    constructor(context: Context) : this(
        File("/data/data/${context.packageName}/files"),
        File("/data/data/${context.packageName}/cache"),
        File(context.applicationInfo.nativeLibraryDir),
    )

    private val usr = File(files, "usr")
    private val app = File(files, "app")
    private val home = File(files, "home")
    private val projects = File(home, "projects")
    private val state = File(files, "state")
    private val installed = File(files, "runtime.id")

    /** Unpacks the runtime if this version of the app brought another one. Takes a while on a slow phone. */
    fun install(open: (String) -> InputStream, link: (target: String, path: String) -> Unit = Os::symlink) {
        for (dir in listOf(home, projects, state, cache)) if (!dir.isDirectory && !dir.mkdirs()) throw IOException("No storage")
        val id = open("runtime.id").use { it.readBytes().decodeToString() }
        if (!installed.exists() || installed.readText() != id) {
            installed.delete()
            val fresh = File(files, "runtime.new")
            fresh.deleteRecursively()
            open("runtime.zip").use { unpack(it, fresh) }
            val links = JSONObject(open("links.json").use { it.readBytes().decodeToString() })
            for (path in links.keys()) {
                val at = File(fresh, "usr/$path")
                at.parentFile!!.mkdirs()
                link(links.getString(path), at.path)
            }
            for (dir in PROGRAMS) File(fresh, "usr/$dir").walk().filter { it.isFile }.forEach { it.setExecutable(true) }
            for (dir in listOf(usr, app)) {
                dir.deleteRecursively()
                if (!File(fresh, dir.name).renameTo(dir)) throw IOException("Could not put ${dir.name} in place")
            }
            fresh.deleteRecursively()
            installed.writeText(id)
        }
        // Android moves these with every update of the app.
        relink("lib/ld-musl-aarch64.so.1", "libmusl_loader.so", link)
        relink("bin/codex", "libcodex.so", link)
        // Claude Code names its loader by a path Android can't have, so the loader is told to start it.
        File(usr, "bin/claude").run {
            writeText("#!$usr/bin/bash\nexec $libs/libmusl_loader.so $libs/libclaude.so \"$@\"\n")
            setExecutable(true)
        }
    }

    private fun relink(path: String, lib: String, link: (String, String) -> Unit) {
        val at = File(usr, path)
        at.delete()
        link(File(libs, lib).path, at.path)
    }

    private fun unpack(from: InputStream, to: File) {
        val root = to.path + "/"
        ZipInputStream(from.buffered(1 shl 16)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(to, entry.name)
                if (!out.normalize().path.startsWith(root)) throw IOException("Bad path in the runtime")
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile!!.mkdirs()
                    out.outputStream().use { zip.copyTo(it, 1 shl 16) }
                }
            }
        }
    }

    /** The key the page needs to change anything. The host makes it on its first start. */
    fun pairingKey(): String = File(state, "secret").readText().trim()

    fun host(proxy: NetworkProxy): Process = start(
        proxy, app, listOf("$usr/bin/node", "server/main.ts"),
        mapOf(
            "PORT" to "${HostAddress.PHONE_PORT}",
            "SUPERSPACE_PHONE" to "1",
            "SUPERSPACE_SERVICE" to "1",
            "SUPERSPACE_STATE_DIR" to "$state",
            "SUPERSPACE_PROJECTS_DIR" to "$projects",
            "SUPERSPACE_NODE" to "$usr/bin/node",
            "SUPERSPACE_GIT" to "$usr/bin/git",
            "SUPERSPACE_CLAUDE_BIN" to "$usr/bin/claude",
            "SUPERSPACE_CODEX_BIN" to "$usr/bin/codex",
            // Nothing but the app on this phone uses this host.
            "SUPERSPACE_SERVE_SOCKET" to "off",
            "SUPERSPACE_PREVIEW_PORT" to "off",
        ),
    )

    fun agent(proxy: NetworkProxy, name: String, vararg args: String): Process =
        start(proxy, projects, listOf("$usr/bin/$name") + args)

    private fun start(proxy: NetworkProxy, dir: File, command: List<String>, extra: Map<String, String> = emptyMap()): Process =
        ProcessBuilder(command).directory(dir).redirectErrorStream(true).apply {
            // Nothing from the app's own environment: its LD_ settings are for Android programs.
            environment().clear()
            environment().putAll(
                mapOf(
                    "HOME" to "$home",
                    "TMPDIR" to "$cache",
                    "LANG" to "C.UTF-8",
                    "TERM" to "xterm-256color",
                    "TERMINFO" to "$usr/share/terminfo",
                    "SHELL" to "$usr/bin/bash",
                    "PATH" to "$home/.local/bin:$usr/bin:/system/bin",
                    "HTTPS_PROXY" to proxy.url,
                    "https_proxy" to proxy.url,
                    "NO_PROXY" to "127.0.0.1,localhost",
                    "no_proxy" to "127.0.0.1,localhost",
                    "NODE_USE_ENV_PROXY" to "1",
                    "SSL_CERT_FILE" to "$usr/etc/ca-certificates.crt",
                    "GIT_SSL_CAINFO" to "$usr/etc/ca-certificates.crt",
                    "GIT_EXEC_PATH" to "$usr/libexec/git-core",
                    "GIT_TEMPLATE_DIR" to "$usr/share/git-core/templates",
                    "npm_config_prefix" to "$home/.local",
                    "npm_config_script_shell" to "$usr/bin/bash",
                    // The app brings Claude Code's updates.
                    "DISABLE_AUTOUPDATER" to "1",
                    // Its own finds nothing when Claude Code is started through the loader.
                    "USE_BUILTIN_RIPGREP" to "0",
                ) + extra,
            )
        }.start()

    /** Ends everything started from here that is still running: sessions outlive the host on purpose. */
    fun stopAll() {
        val self = android.os.Process.myPid()
        for (proc in File("/proc").listFiles().orEmpty()) {
            val pid = proc.name.toIntOrNull()?.takeIf { it != self } ?: continue
            val program = try {
                Os.readlink("$proc/exe")
            } catch (_: android.system.ErrnoException) {
                continue // Not ours, or gone.
            }
            if (program.startsWith("$usr/") || program.startsWith("$libs/")) android.os.Process.killProcess(pid)
        }
    }

    private companion object {
        val PROGRAMS = listOf("bin", "libexec", "lib/node_modules/npm/bin")
    }
}
