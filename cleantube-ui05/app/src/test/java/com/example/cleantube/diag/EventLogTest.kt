package com.example.cleantube.diag

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class EventLogTest {
    private lateinit var dir: File
    private val zone = ZoneOffset.ofHours(3)
    private val formatter = LineFormatter(zone)
    private val noon = Instant.parse("2026-12-07T09:45:03.123Z").toEpochMilli()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("eventlog").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // ---- line format -------------------------------------------------------------------------------------------

    @Test
    fun aLineStartsWithTheTimeAndNamesLevelThreadAndTag() {
        assertEquals(
            "2026-12-07T12:45:03.123+03:00 I [main] web: page started",
            formatter.format(noon, Level.INFO, "main", "web", "page started")
        )
        assertEquals(
            "2026-12-07T12:45:03.000+03:00 N [main] note: x",
            formatter.format(Instant.parse("2026-12-07T09:45:03Z").toEpochMilli(), Level.NOTE, "main", "note", "x")
        )
    }

    @Test
    fun severalLinesStayOneRecordAndControlCharactersAreCleaned() {
        assertEquals(
            "2026-12-07T12:45:03.123+03:00 E [t] x: first\n    second\n    third",
            formatter.format(noon, Level.ERROR, "t", "x", "first\nsecond\nthird")
        )
        assertEquals("a bc\td", LineFormatter.sanitize("a\u0000b\rc\td"))
    }

    @Test
    fun aVeryLongMessageIsCutWithACount() {
        val short = LineFormatter(zone, maxChars = 10)
        val line = short.format(noon, Level.INFO, "t", "x", "0123456789ABCDEF")
        assertTrue(line, line.endsWith("0123456789 ...(+6 chars)"))
    }

    // ---- rotating file -----------------------------------------------------------------------------------------

    @Test
    fun theLogNeverGrowsPastTwiceItsCap() {
        val log = RotatingLog(dir, maxBytes = 200)
        val lines = (1..100).map { "line %03d ".format(it) + "x".repeat(15) }   // 25 bytes with the newline
        for (chunk in lines.chunked(7)) log.append(chunk)
        assertTrue("total ${log.totalBytes()}", log.totalBytes() <= 400)
        assertEquals(2, log.fileCount())
        val text = log.readAll()
        assertTrue(text.contains("line 100"))
        assertFalse(text.contains("line 001"))
        // order is preserved across the two files
        val numbers = text.lines().filter { it.isNotBlank() }.map { it.substring(5, 8).toInt() }
        assertEquals(numbers.sorted(), numbers)
        assertEquals(100, numbers.last())
    }

    @Test
    fun anEmptyLogReadsAsEmptyAndCanBeClearedAndReused() {
        val log = RotatingLog(dir)
        assertEquals("", log.readAll())
        log.append(listOf("a", "b"))
        assertEquals("a\nb\n", log.readAll())
        log.clear()
        assertEquals("", log.readAll())
        log.append(listOf("c"))
        assertEquals("c\n", log.readAll())
    }

    @Test
    fun textRoundTripsAsUtf8() {
        val log = RotatingLog(dir)
        log.append(listOf("héllo ✓ …"))
        assertEquals("héllo ✓ …\n", log.readAll())
    }

    @Test
    fun manyThreadsMayWriteAtOnce() {
        val log = RotatingLog(dir, maxBytes = 10_000_000)
        val done = CountDownLatch(4)
        repeat(4) { t ->
            thread {
                repeat(500) { n -> log.append(listOf("t$t line $n")) }
                done.countDown()
            }
        }
        done.await()
        assertEquals(2000, log.readAll().lines().count { it.isNotBlank() })
        assertEquals(0, log.failures)
    }

    @Test
    fun aDiskThatRefusesNeverThrows() {
        val blocker = File(dir, "blocked")
        blocker.writeText("a plain file where the directory should be")
        val log = RotatingLog(File(blocker, "sub"))
        log.append(listOf("x"))            // must not throw
        assertEquals("", log.readAll())
        assertTrue(log.failures > 0)
    }

    // ---- logger ------------------------------------------------------------------------------------------------

    private fun newLogger(
        mirror: ((Level, String, String) -> Unit)? = null,
        cap: Long = 256 * 1024
    ) = DiagLogger(RotatingLog(dir, maxBytes = cap), formatter, mirror = mirror, clock = { noon })

    @Test
    fun loggedLinesReachTheFileAfterAFlushAndAreRedacted() {
        val logger = newLogger()
        logger.log(Level.INFO, "download", "starting url=https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abc user=a@b.co")
        assertTrue(logger.flush(2000))
        val text = logger.readAll()
        assertTrue(text, text.contains("I [") && text.contains("download: starting url=https://www.youtube.com/watch?v=dQw4w9WgXcQ (+1 params removed) user=<email>"))
        assertEquals(1, logger.recent(10).size)
        logger.shutdown()
    }

    @Test
    fun anExceptionIsWrittenWithItsClassMessageAndFrames() {
        val logger = newLogger()
        logger.log(Level.ERROR, "download", "failed", IllegalStateException("boom for x@y.org"))
        val text = logger.readAll()
        assertTrue(text, text.contains("java.lang.IllegalStateException: boom for <email>"))
        assertTrue(text, text.contains("    at "))
        logger.shutdown()
    }

    @Test
    fun theMemoryRingKeepsTheNewestLinesOnly() {
        val logger = DiagLogger(null, formatter, clock = { noon }, ringCapacity = 5)
        repeat(12) { logger.log(Level.INFO, "t", "m$it") }
        val recent = logger.recent(100)
        assertEquals(5, recent.size)
        assertTrue(recent.first().endsWith("t: m7"))
        assertTrue(recent.last().endsWith("t: m11"))
        logger.shutdown()
    }

    @Test
    fun aFailingMirrorOrRedactorNeverBreaksLogging() {
        val logger = DiagLogger(
            RotatingLog(dir), formatter, clock = { noon },
            mirror = { _, _, _ -> throw IllegalStateException("mirror down") }
        )
        logger.log(Level.INFO, "t", "still written")
        assertTrue(logger.readAll().contains("still written"))
        assertTrue(logger.stats().internalErrors >= 1)
        logger.shutdown()

        val broken = DiagLogger(RotatingLog(dir), formatter, redact = { throw IllegalStateException("x") })
        broken.log(Level.INFO, "t", "never thrown")      // must not throw
        assertTrue(broken.stats().internalErrors >= 1)
        broken.shutdown()
    }

    @Test
    fun floodingTheLogKeepsItUnderTheCap() {
        val logger = newLogger(cap = 20_000)
        repeat(5000) { logger.log(Level.INFO, "flood", "line $it " + "x".repeat(60)) }
        assertTrue(logger.flush(5000))
        val stats = logger.stats()
        assertTrue("bytes ${stats.bytesOnDisk}", stats.bytesOnDisk <= 40_200)
        assertEquals(2, stats.filesOnDisk)
        assertTrue(logger.readAll().contains("line 4999"))
        logger.shutdown()
    }

    @Test
    fun theMirrorSeesTheRedactedMessage() {
        val seen = ArrayList<String>()
        val logger = newLogger(mirror = { level, tag, message -> seen.add("${level.letter}/$tag/$message") })
        logger.log(Level.WARN, "net", "ip 203.0.113.9 refused")
        assertEquals(listOf("W/net/ip <ip> refused"), seen)
        logger.shutdown()
    }

    @Test
    fun theFacadeKeepsEarlyLinesUntilTheLoggerIsInstalled() {
        // Diag is a process-wide singleton, so this is the only test that installs one.
        Diag.i("early", "before install")
        assertFalse(Diag.isInstalled())
        val logger = newLogger()
        Diag.install(logger)
        Diag.w("late", "after install")
        val text = logger.readAll()
        assertTrue(text, text.indexOf("before install") in 0 until text.indexOf("after install"))
        assertTrue(Diag.isInstalled())
        assertEquals(2, Diag.recent(10).size)
        Diag.note("typed by me")
        assertTrue(Diag.readAll().contains("N [") && Diag.readAll().contains("note: typed by me"))
        logger.shutdown()
    }
}
