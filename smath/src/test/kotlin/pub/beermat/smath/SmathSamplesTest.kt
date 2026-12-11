package pub.beermat.smath

import pub.beermat.engine.eval.ArrayValue
import pub.beermat.engine.eval.Scalar
import pub.beermat.engine.eval.Text
import pub.beermat.engine.eval.Value
import pub.beermat.engine.syntax.Unparsed
import pub.beermat.format.Annotation
import pub.beermat.format.Calculation
import pub.beermat.format.WorksheetText
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Runs only where SMath samples are present in `samples/smath/` (git-ignored; never committed): imports
 * each, checks the text parses back, evaluates it, and compares the results with those the file saved.
 * The imported sheets are written to `smath/build/samples/` to look at.
 *
 * Many sample sheets call functions from SMath plug-ins that Beermat doesn't have. To check the rest of
 * the import past them, a second pass "pins" each such statement to the result the file saved (as the
 * `.xmcd` survey pins random numbers), so the statements below it can be compared too.
 */
class SmathSamplesTest {

    private class Score(var compared: Int = 0, var agree: Int = 0, var failed: Int = 0, val differ: MutableList<String> = mutableListOf())

    @Test
    fun `local samples import, parse back and evaluate`() {
        val folder = File("samples/smath").takeIf { it.isDirectory } ?: return
        val files = folder.walkTopDown().filter { it.isFile && it.name.endsWith(".sm") }.sortedBy { it.path }.toList()
        val outDir = File("smath/build/samples").apply { mkdirs() }
        var statements = 0
        var errors = 0
        var pinnedErrors = 0
        var pinnedCount = 0
        val total = Score()
        val totalPinned = Score()
        val reasons = mutableMapOf<String, Int>()
        for (file in files) {
            val imported = file.inputStream().use { SmathImport.import(it, file.nameWithoutExtension) }
            File(outDir, file.nameWithoutExtension + ".bbm").writeText(imported.text)
            val calc = Calculation.of(WorksheetText.read(imported.text))
            File(outDir, file.nameWithoutExtension + ".evaluated.bbm").writeText(WorksheetText.write(calc.written()))
            val syntaxErrors = calc.lines.filter { it.parsed is Unparsed }
            val evalErrors = calc.lines.filter { it.parsed !is Unparsed && it.annotation is Annotation.Error }
            statements += calc.lines.size
            errors += syntaxErrors.size + evalErrors.size
            val score = compare(imported.expected, calc)
            total.add(score)

            // The second pass: missing plug-in functions' results pinned to the saved ones.
            val (pinnedText, pins) = pinned(imported, calc)
            val pinnedCalc = Calculation.of(WorksheetText.read(pinnedText))
            File(outDir, file.nameWithoutExtension + ".pinned.bbm").writeText(WorksheetText.write(pinnedCalc.written()))
            val pinnedScore = compare(imported.expected, pinnedCalc, relative = 0.01)
            totalPinned.add(pinnedScore)
            pinnedCount += pins
            val stillFailing = pinnedCalc.lines.filter { it.annotation is Annotation.Error }
            pinnedErrors += stillFailing.size

            println("${file.name}: ${calc.lines.size} statements, ${syntaxErrors.size} syntax errors, ${evalErrors.size} evaluation errors; " +
                "results ${score.agree} of ${score.compared} agree; with $pins pinned: ${stillFailing.size} errors, ${pinnedScore.agree} of ${pinnedScore.compared} agree")
            imported.warnings.forEach { println("  warning: $it") }
            syntaxErrors.take(10).forEach { println("  syntax: ${it.statement.lineSequence().first()}: ${it.annotation}") }
            stillFailing.forEach { reasons.merge(rootCause((it.annotation as Annotation.Error).message), 1, Int::plus) }
            stillFailing.filter { "has an error" !in (it.annotation as Annotation.Error).message }.take(15)
                .forEach { println("  error (pinned): ${it.statement.lineSequence().first()}: ${(it.annotation as Annotation.Error).message}") }
            pinnedScore.differ.filter { "Error(" !in it }.take(20).forEach { println("  differs (pinned): $it") }
            assertTrue(syntaxErrors.isEmpty(), "${file.name}: the imported text must parse back")
        }
        println("TOTAL: ${files.size} sheets, $statements statements, $errors with errors; saved results: ${total.agree} of ${total.compared} agree, ${total.failed} errors, ${total.compared - total.agree - total.failed} differ")
        println("TOTAL with $pinnedCount plug-in results pinned: $pinnedErrors errors; saved results (within 1%): ${totalPinned.agree} of ${totalPinned.compared} agree, ${totalPinned.failed} errors, ${totalPinned.compared - totalPinned.agree - totalPinned.failed} differ")
        reasons.entries.sortedByDescending { it.value }.take(25).forEach { (m, n) -> println("  x$n $m") }
    }

    private fun Score.add(s: Score) {
        compared += s.compared
        agree += s.agree
        failed += s.failed
    }

    /** The first error in a chain of "x has an error: …". */
    private fun rootCause(message: String) = message.split(": ").let { parts -> parts.dropWhile { it.endsWith("has an error") }.joinToString(": ") }

    /**
     * The imported text with each statement that calls a function Beermat lacks (its own error, "… is not
     * defined") and has a saved number replaced by a definition of that number; and how many.
     */
    private fun pinned(imported: SmathImport.Imported, calc: Calculation): Pair<String, Int> {
        var text = imported.text
        var pins = 0
        var k = 0
        for (e in imported.expected) {
            while (k < calc.lines.size && calc.lines[k].statement.lineSequence().first().trim() != e.statement) k++
            if (k >= calc.lines.size) break
            val line = calc.lines[k++]
            val error = (line.annotation as? Annotation.Error)?.message ?: continue
            if (!error.endsWith("is not defined") || "has an error" in error || e.values.isEmpty() || " := " !in e.statement) continue
            if (e.unit?.contains('°') == true) continue
            val numbers = e.values.map { if (it < 0) "-${-it}" else "$it" }
            val value = if (numbers.size == 1) numbers[0] else (0 until e.rows).joinToString("; ", "[", "]") { r -> (0 until e.cols).joinToString(", ") { c -> numbers[r * e.cols + c] } }
            val target = e.statement.substringBefore(" := ")
            val unit = e.unit?.let { "*($it)" } ?: ""
            val replacement = "$target := $value$unit = ?${e.unit?.let { " $it" } ?: ""}"
            val at = text.indexOf("\n" + e.statement + "\n")
            if (at < 0) continue
            text = text.substring(0, at + 1) + replacement + text.substring(at + 1 + e.statement.length)
            pins++
        }
        return text to pins
    }

    /**
     * The saved results against [calc]'s, to the digits shown; with [relative], also those within that
     * fraction (pinned values are rounded as shown, so what is worked out from them is a little off).
     */
    private fun compare(expected: List<SmathImport.Expected>, calc: Calculation, relative: Double = 0.0): Score {
        // One small sheet gives each unit's size in SI.
        val units = expected.mapNotNull { it.unit }.distinct().filter { '°' !in it }
        val sizes = if (units.isEmpty()) emptyMap() else {
            val text = "---\nbeermat: 1\n---\n\n```calc\n" + units.joinToString("\n") { "1*($it) = ?" } + "\n```\n"
            val c = Calculation.of(WorksheetText.read(text))
            units.zip(c.lines).mapNotNull { (u, l) -> (l.shown?.value as? Scalar)?.q?.value?.re?.let { u to it } }.toMap()
        }
        val score = Score()
        var k = 0
        for (e in expected) {
            // The statement that shows it: the next one with this first line (a pinned one has another).
            val at = (k until calc.lines.size).firstOrNull { calc.lines[it].statement.lineSequence().first().trim() == e.statement }
            if (at == null) {
                if (" := " in e.statement) k = (k until calc.lines.size).firstOrNull { calc.lines[it].statement.startsWith(e.statement.substringBefore(" := ") + " := ") }?.plus(1) ?: k
                continue
            }
            val line = calc.lines[at]
            k = at + 1
            // A clock reading (`time(1) - t0`) is never the same twice.
            if ("time(" in e.statement) continue
            if (e.text != null) {
                score.compared++
                if ((line.shown?.value as? Text)?.value == e.text) score.agree++ else {
                    score.differ += "${e.statement}: expected \"${e.text}\", got ${line.annotation}"
                    if (line.annotation is Annotation.Error) score.failed++
                }
                continue
            }
            if (e.values.isEmpty() || (e.unit != null && e.unit !in sizes)) continue
            score.compared++
            val size = e.unit?.let { sizes.getValue(it) } ?: 1.0
            val got = line.shown?.value?.let(::numbers)
            if (got == null || got.size != e.values.size) {
                score.differ += "${e.statement}: ${line.annotation}"
                if (line.annotation is Annotation.Error) score.failed++
                continue
            }
            val ok = got.indices.all { i -> abs(got[i] / size - e.values[i]) <= e.tolerances[i] + maxOf(1e-9, relative) * abs(e.values[i]) }
            if (ok) score.agree++ else score.differ += "${e.statement}: expected ${e.values.toList()} ${e.unit ?: ""}, got ${got.map { it / size }}"
        }
        return score
    }

    private fun numbers(v: Value): List<Double>? = when (v) {
        is Scalar -> listOf(v.q.value.re)
        is ArrayValue -> v.elements.map { (it as? Scalar)?.q?.value?.re ?: return null }
        else -> null
    }
}
