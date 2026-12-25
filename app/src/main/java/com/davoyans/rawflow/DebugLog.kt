package com.davoyans.rawflow

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the app did and what it found, kept on the phone only and copied by the user when something looks wrong.
 * It holds file names, sizes, slider values and errors, never picture content or the place a photo was taken.
 */
object DebugLog {
    private const val LINES = 400
    private var file: File? = null
    private val lines = ArrayDeque<String>()
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun start(context: Context) {
        val target = File(context.filesDir, "debug.log")
        synchronized(lines) { file = target; runCatching { if (target.exists()) lines.addAll(target.readLines().takeLast(LINES / 2)) } }
        val earlier = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            add("CRASH", "in ${thread.name}: ${describe(error)}"); runCatching { target.writeText(text()) }
            earlier?.uncaughtException(thread, error)
        }
        add("app", "started, version ${version(context)}")
    }
    fun add(area: String, message: String) {
        android.util.Log.i("RawFlow", "$area: $message")
        synchronized(lines) {
            lines.addLast("${SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())} $area: $message")
            while (lines.size > LINES) lines.removeFirst()
        }
        file?.let { target -> writer.execute { runCatching { target.writeText(text()) } } }
    }
    fun error(area: String, what: String, error: Throwable) = add(area, "FAILED $what: ${describe(error)}")
    private fun text() = synchronized(lines) { lines.joinToString("\n") }
    private fun describe(error: Throwable): String = generateSequence(error) { it.cause.takeIf { c -> c !== it } }.take(4).joinToString(" <- ") { e ->
        "${e.javaClass.simpleName}(${e.message.orEmpty().take(200)})" + e.stackTrace.take(3).joinToString("") { " at ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
    }

    fun version(context: Context): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" } }.getOrDefault("?")

    fun report(app: RawFlowApp): String {
        val info = runCatching { app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES) }.getOrNull()
        val key = runCatching { java.security.MessageDigest.getInstance("SHA-256").digest(info!!.signingInfo!!.apkContentsSigners[0].toByteArray()).take(4).joinToString("") { "%02x".format(it) } }.getOrDefault("?")
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        fun time(at: Long?) = at?.let { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(it)) } ?: "?"
        val settings = app.settings.values.value
        return listOf("RawFlow debug info",
            "Version ${version(app)}, signing key $key", "Installed ${time(info?.firstInstallTime)}, updated ${time(info?.lastUpdateTime)}, copied ${time(System.currentTimeMillis())}",
            "Phone ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.firstOrNull()}",
            "Memory ${memory.availMem / 1048576} of ${memory.totalMem / 1048576} MB free, app limit ${Runtime.getRuntime().maxMemory() / 1048576} MB",
            "Photo access ${app.originals.allowed}, all files ${Environment.isExternalStorageManager()}",
            "Settings style=${settings.style} strength=${settings.strength} paused=${settings.paused} location=${settings.keepGps}", "", text()).joinToString("\n")
    }
    fun copy(context: Context) {
        val text = report(context.applicationContext as RawFlowApp)
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("RawFlow debug info", text))
        android.widget.Toast.makeText(context, R.string.debug_copied, android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Runs one step on its own: it is logged with its time, and its failure never stops the steps after it. */
internal inline fun <T> logged(area: String, what: String, fallback: T, result: (T) -> String = { "done" }, step: () -> T): T {
    val start = System.nanoTime()
    return try { step().also { DebugLog.add(area, "$what: ${result(it)}, ${(System.nanoTime() - start) / 1_000_000} ms") } }
    catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw e }
    catch (e: Exception) { DebugLog.error(area, what, e); fallback }
    catch (e: LinkageError) { DebugLog.error(area, what, e); fallback }
}
