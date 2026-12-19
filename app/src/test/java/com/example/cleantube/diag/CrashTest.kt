package com.example.cleantube.diag

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("crash").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun deep(depth: Int): Throwable =
        if (depth == 0) IllegalStateException("root") else RuntimeException("level $depth", deep(depth - 1))

    @Test
    fun stackTextListsTheCauseChainAndCapsFrames() {
        val text = CrashFormat.stackText(RuntimeException("outer", IllegalArgumentException("inner")), maxFrames = 2)
        val lines = text.lines()
        assertEquals("java.lang.RuntimeException: outer", lines[0])
        assertTrue(text, text.contains("Caused by: java.lang.IllegalArgumentException: inner"))
        assertTrue(text, text.contains("    ... "))
        assertTrue(text, text.contains(" more"))
    }

    @Test
    fun stackTextStopsAtTheCauseLimitAndSurvivesACycle() {
        val limited = CrashFormat.stackText(deep(20), maxFrames = 1, maxCauses = 3)
        assertEquals(4, limited.lines().count { it.startsWith("java.lang") || it.startsWith("Caused by") })

        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val cyclic = CrashFormat.stackText(a, maxFrames = 1)
        assertEquals(2, cyclic.lines().count { it.startsWith("java.lang") || it.startsWith("Caused by") })
    }

    @Test
    fun stackTextToleratesAMessageThatThrows() {
        val nasty = object : RuntimeException() {
            override val message: String get() = throw IllegalStateException("no message for you")
        }
        assertTrue(CrashFormat.stackText(nasty, maxFrames = 1).startsWith("com.example.cleantube.diag.CrashTest$"))
    }

    @Test
    fun theStoreKeepsTheNewestFiveNewestFirst() {
        val store = CrashStore(dir, keep = 5)
        for (i in 1..7) assertNotNull(store.write(1000L + i, "crash $i"))
        assertEquals(5, store.count())
        assertEquals(listOf(1007L, 1006L, 1005L, 1004L, 1003L), store.files().map { store.epochOf(it) })
        val recent = store.readRecent(2, 5)
        assertEquals(2, recent.size)
        assertEquals(1007L, recent[0].first)
        assertEquals("crash\n...(cut)", recent[0].second)
    }

    @Test
    fun theStoreOnAnUnwritableDiskReturnsNull() {
        val blocker = File(dir, "blocked")
        blocker.writeText("file")
        assertNull(CrashStore(File(blocker, "sub")).write(1L, "x"))
    }

    private fun handler(
        store: CrashStore,
        previous: Thread.UncaughtExceptionHandler?,
        header: () -> String = { "App: test 1.0\n" },
        logged: MutableList<String> = ArrayList()
    ) = CrashHandler(
        store = store,
        previous = previous,
        header = header,
        recentLines = { listOf("line one", "line two a@b.co") },
        redact = Redactor::redact,
        clock = { 5_000L },
        formatTime = { "T$it" },
        flushLog = { },
        logLine = { message, error -> logged.add("$message | ${error.message}") }
    )

    @Test
    fun aCrashIsWrittenBeforeTheOldHandlerRuns() {
        val store = CrashStore(dir)
        var previousSaw: String? = null
        var fileExistedWhenPreviousRan = false
        val previous = Thread.UncaughtExceptionHandler { t, e ->
            previousSaw = "${t.name}:${e.message}"
            fileExistedWhenPreviousRan = store.count() == 1
        }
        val logged = ArrayList<String>()
        val h = handler(store, previous, logged = logged)
        h.uncaughtException(Thread.currentThread(), IllegalStateException("boom for jane@example.org"))

        assertTrue(fileExistedWhenPreviousRan)
        assertEquals("${Thread.currentThread().name}:boom for jane@example.org", previousSaw)
        val text = store.readRecent(1, 10_000).single().second
        assertTrue(text, text.startsWith("CleanTube crash\nTime: T5000\nThread: ${Thread.currentThread().name}\nApp: test 1.0\n"))
        assertTrue(text, text.contains("java.lang.IllegalStateException: boom for <email>"))
        assertTrue(text, text.contains("Last events before the crash:\nline one\nline two <email>\n"))
        assertFalse(text.contains("jane@example.org"))
        assertEquals(1, logged.size)
    }

    @Test
    fun theOldHandlerStillRunsWhenWritingFailsOrTheHeaderThrows() {
        val blocker = File(dir, "blocked")
        blocker.writeText("file")
        var calls = 0
        val previous = Thread.UncaughtExceptionHandler { _, _ -> calls++ }
        handler(CrashStore(File(blocker, "sub")), previous).uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertEquals(1, calls)

        val store = CrashStore(dir)
        handler(store, previous, header = { throw IllegalStateException("header broke") })
            .uncaughtException(Thread.currentThread(), RuntimeException("y"))
        assertEquals(2, calls)
        assertEquals(1, store.count())     // the crash was still recorded, without a header
    }

    @Test
    fun aSecondCrashWhileHandlingOnlyReachesTheOldHandler() {
        val store = CrashStore(dir)
        var calls = 0
        val previous = Thread.UncaughtExceptionHandler { _, _ -> calls++ }
        val h = handler(store, previous)
        h.uncaughtException(Thread.currentThread(), RuntimeException("first"))
        h.uncaughtException(Thread.currentThread(), RuntimeException("second"))
        assertEquals(2, calls)
        assertEquals(1, store.count())
    }

    @Test
    fun noOldHandlerIsFine() {
        handler(CrashStore(dir), null).uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertEquals(1, CrashStore(dir).count())
    }
}
