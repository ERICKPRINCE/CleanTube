package com.example.cleantube.diag

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReportTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("report").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    // ---- report builder ----------------------------------------------------------------------------------------

    @Test
    fun sectionsComeInOrderUnderTheirTitles() {
        val text = ReportBuilder.build(
            "CleanTube report\nGenerated: now",
            listOf(ReportSection("One") { "first" }, ReportSection("Two") { "second\n\n" })
        )
        assertEquals("CleanTube report\nGenerated: now\n\n==== One ====\nfirst\n\n==== Two ====\nsecond\n", text)
    }

    @Test
    fun aSectionThatThrowsBecomesOneLineAndTheReportCarriesOn() {
        val text = ReportBuilder.build(
            "R",
            listOf(
                ReportSection("Bad") { throw IllegalStateException("boom") },
                ReportSection("Good") { "fine" }
            )
        )
        assertTrue(text, text.contains("==== Bad ====\n(this section failed: IllegalStateException: boom)\n"))
        assertTrue(text, text.contains("==== Good ====\nfine\n"))
    }

    @Test
    fun overLongSectionsAreCutAtALineBoundaryAndSayHowMuchWentFromTheRightEnd() {
        val lines = (1..50).joinToString("\n") { "line%02d".format(it) }       // 6 chars + newline each
        val head = ReportBuilder.cap(lines, 40, Keep.HEAD)
        assertTrue(head, head.startsWith("line01\n"))
        assertTrue(head, head.contains("more characters cut)"))
        assertFalse(head, head.contains("line50"))

        val tail = ReportBuilder.cap(lines, 40, Keep.TAIL)
        assertTrue(tail, tail.startsWith("...("))
        assertTrue(tail, tail.endsWith("line50"))
        assertFalse(tail, tail.contains("line01"))
        // the cut falls on a line boundary: no half line is left
        assertTrue(tail.lines().drop(1).all { it.matches(Regex("line\\d\\d")) })

        assertEquals("short", ReportBuilder.cap("short", 40, Keep.TAIL))
    }

    // ---- counters ----------------------------------------------------------------------------------------------

    @Test
    fun countersCountSetAndListInOrder() {
        val c = CounterSet()
        assertEquals("(none yet)", c.format())
        c.inc("b")
        c.inc("b", 4)
        c.set("a", 7)
        assertEquals(5L, c.get("b"))
        assertEquals(0L, c.get("missing"))
        assertEquals("a = 7\nb = 5", c.format())
        assertEquals(listOf("a", "b"), c.snapshot().keys.toList())
    }

    // ---- notes -------------------------------------------------------------------------------------------------

    @Test
    fun notesAreListedOldestFirstWithTheirTime() {
        val notes = NotesStore(File(dir, "notes.txt"))
        assertEquals("", notes.readAll { "T$it" })
        notes.add(10, "first\nsecond line")
        notes.add(20, "  second note  ")
        notes.add(30, "   ")
        assertEquals("T10  first / second line\nT20  second note", notes.readAll { "T$it" })
        assertEquals(2, notes.count())
    }

    @Test
    fun onlyTheNewestNotesAreKeptAndEachIsCapped() {
        val notes = NotesStore(File(dir, "notes.txt"), maxNotes = 3, maxChars = 5)
        for (i in 1..6) notes.add(i.toLong(), "note-$i-long")
        assertEquals("T4  note-\nT5  note-\nT6  note-", notes.readAll { "T$it" })
    }

    // ---- checks ------------------------------------------------------------------------------------------------

    @Test
    fun checksReportOkWarnAndFailAndNeverThrow() {
        val checks = listOf(
            DiagCheck("a", "Storage") { CheckResult(CheckStatus.OK, "12 GB free") },
            DiagCheck("b", "Battery") { CheckResult(CheckStatus.WARN, "not exempt") },
            DiagCheck("c", "Broken") { throw IllegalStateException("kaput") }
        )
        val results = CheckRunner.runAll(checks, 2000)
        assertEquals(
            "[OK  ] Storage: 12 GB free\n[WARN] Battery: not exempt\n[FAIL] Broken: threw IllegalStateException: kaput",
            CheckRunner.format(results)
        )
    }

    @Test(timeout = 5000)
    fun aCheckThatHangsIsReportedAsFailedAfterItsTimeLimit() {
        val results = CheckRunner.runAll(
            listOf(
                DiagCheck("slow", "Slow") { Thread.sleep(3000); CheckResult(CheckStatus.OK, "late") },
                DiagCheck("fast", "Fast") { CheckResult(CheckStatus.OK, "ok") }
            ),
            200
        )
        assertEquals(CheckStatus.FAIL, results[0].second.status)
        assertTrue(results[0].second.detail, results[0].second.detail.startsWith("did not finish within 200 ms"))
        assertEquals(CheckStatus.OK, results[1].second.status)
    }

    @Test(timeout = 5000)
    fun aCheckCanAskForALongerTimeLimitAndAllLimitsCountFromTheStart() {
        val begun = System.nanoTime()
        val results = CheckRunner.runAll(
            listOf(
                DiagCheck("patient", "Patient", timeoutMs = 3000) { Thread.sleep(600); CheckResult(CheckStatus.OK, "done") },
                DiagCheck("slow", "Slow") { Thread.sleep(2500); CheckResult(CheckStatus.OK, "late") },
                DiagCheck("slow2", "Slow too") { Thread.sleep(2500); CheckResult(CheckStatus.OK, "late") }
            ),
            300
        )
        val tookMs = (System.nanoTime() - begun) / 1_000_000
        assertEquals(CheckStatus.OK, results[0].second.status)
        assertEquals(CheckStatus.FAIL, results[1].second.status)
        assertTrue(results[1].second.detail, results[1].second.detail.startsWith("did not finish within 300 ms"))
        assertEquals(CheckStatus.FAIL, results[2].second.status)
        // the waits are not added up: three checks over their limit still end together, long before 3 x 3000 ms
        assertTrue("took $tookMs ms", tookMs < 2500)
    }

    @Test
    fun noChecksAreSaidSoAndTheRegistryReplacesByIdAndKeepsOrder() {
        assertEquals("(no checks registered)", CheckRunner.format(emptyList()))
        DiagRegistry.addCheck(DiagCheck("reg-test-1", "One") { CheckResult(CheckStatus.OK, "v1") })
        DiagRegistry.addCheck(DiagCheck("reg-test-2", "Two") { CheckResult(CheckStatus.OK, "v1") })
        DiagRegistry.addCheck(DiagCheck("reg-test-1", "One again") { CheckResult(CheckStatus.OK, "v2") })
        val mine = DiagRegistry.checks().filter { it.id.startsWith("reg-test-") }
        assertEquals(listOf("reg-test-2", "reg-test-1"), mine.map { it.id })
        assertEquals("One again", mine.last().title)
        DiagRegistry.addTool(DiagTool("reg-tool", "Tool", "hint") { "ran" })
        assertEquals("ran", DiagRegistry.tools().first { it.id == "reg-tool" }.run())
    }

    // ---- event log filter --------------------------------------------------------------------------------------

    @Test
    fun theFilterKeepsWholeRecordsOfOneTagIncludingTheirIndentedLines() {
        val log = listOf(
            "2026-12-07T12:00:00.000+03:00 I [main] lifecycle: started",
            "2026-12-07T12:00:01.000+03:00 W [stall-watchdog] stall: blocked 2000 ms",
            "    at com.example.cleantube.A.f(A.kt:1)",
            "    at java.lang.Thread.sleep(Thread.java:1)",
            "2026-12-07T12:00:02.000+03:00 I [main] lifecycle: resumed",
            "2026-12-07T12:00:03.000+03:00 W [stall-watchdog] stall: main thread answered again after 2500 ms",
            "2026-12-07T12:00:04.000+03:00 I [main] stalls: not the same tag"
        ).joinToString("\n")
        assertEquals(
            "2026-12-07T12:00:01.000+03:00 W [stall-watchdog] stall: blocked 2000 ms\n" +
                "    at com.example.cleantube.A.f(A.kt:1)\n" +
                "    at java.lang.Thread.sleep(Thread.java:1)\n" +
                "2026-12-07T12:00:03.000+03:00 W [stall-watchdog] stall: main thread answered again after 2500 ms",
            EventLogFilter.byTag(log, "stall", 10)
        )
        assertEquals(
            "2026-12-07T12:00:03.000+03:00 W [stall-watchdog] stall: main thread answered again after 2500 ms",
            EventLogFilter.byTag(log, "stall", 1)
        )
        assertEquals("(none recorded)", EventLogFilter.byTag(log, "strictmode", 10))
        assertEquals("(none recorded)", EventLogFilter.byTag("", "stall", 10))
    }

    // ---- sizes -------------------------------------------------------------------------------------------------

    @Test
    fun sizesReadNaturally() {
        assertEquals("0 B", Sizes.human(0))
        assertEquals("1023 B", Sizes.human(1023))
        assertEquals("1.0 KB", Sizes.human(1024))
        assertEquals("1.5 KB", Sizes.human(1536))
        assertEquals("5.0 MB", Sizes.human(5L * 1024 * 1024))
        assertEquals("2.0 GB", Sizes.human(2L * 1024 * 1024 * 1024))
        assertEquals("unknown", Sizes.human(-1))
        assertTrue(Sizes.human(Long.MAX_VALUE).endsWith(" TB"))
    }
}
