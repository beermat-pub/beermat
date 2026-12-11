package pub.beermat.smath

import pub.beermat.format.Annotation
import pub.beermat.format.Calculation
import pub.beermat.format.WorksheetText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmathImportTest {

    private fun synthetic() = SmathImport.import(javaClass.getResourceAsStream("/synthetic.sm")!!, "Synthetic")

    @Test
    fun `imports a synthetic worksheet`() {
        val imported = synthetic()
        assertEquals(EXPECTED, imported.text)
        assertEquals(
            listOf("a plot keeps its traces, titles and styles, not its axes' limits", "the page header's regions are not imported"),
            imported.warnings,
        )
    }

    @Test
    fun `the imported sheet evaluates as SMath did`() {
        val imported = synthetic()
        val calc = Calculation.of(WorksheetText.read(imported.text))
        val errors = calc.lines.filter { it.annotation is Annotation.Error }
        assertEquals(emptyList(), errors.map { it.statement to it.annotation })
        val results = calc.lines.mapNotNull { (it.annotation as? Annotation.Result)?.text }
        // M_max in kN*m (SMath asked for kN and kept the metre beside it), K[1, 2] counting from 1, the loops, the root.
        assertEquals(listOf("54 kN*m", "2", "20", "9"), results)
        val r = calc.lines.single { it.statement.startsWith("r :=") }.shown
        assertEquals(null, r)
        // The saved results, in order, with their units.
        assertEquals(listOf("M_max := q*L^2/8 = ? kN*m", "K[1, 2] = ?", "s = ?", "n = ?"), imported.expected.map { it.statement })
        assertEquals(listOf(54.0), imported.expected[0].values.toList())
        assertEquals("kN*m", imported.expected[0].unit)
    }

    @Test
    fun `names, units and calls`() {
        fun one(rpn: String): String {
            val xml = """<?xml version="1.0" encoding="utf-8"?><worksheet xmlns="http://smath.info/schemas/worksheet/1.0"><regions type="content">
                |<region left="0" top="0"><math><input>$rpn</input></math></region></regions></worksheet>""".trimMargin()
            val lines = SmathImport.import(xml.byteInputStream(), "One").text.lines()
            return lines[lines.indexOfFirst { it.startsWith("```calc") } + 1]
        }
        fun op(t: String, s: String? = null) = "<e type=\"operand\"${s?.let { " style=\"$it\"" } ?: ""}>$t</e>"
        fun fn(t: String, n: Int) = "<e type=\"function\" args=\"$n\">$t</e>"
        fun bin(t: String) = "<e type=\"operator\" args=\"2\">$t</e>"
        // `a.b` is a subscript; `_` is part of the name; `g` is the gram; R.m the gas constant.
        assertEquals("t_vec := `P_pred`", one(op("t.vec") + op("P_pred") + bin(":")))
        assertEquals("m := 5 \\rm g", one(op("m") + op("5") + op("g", "unit") + bin("*") + bin(":")))
        assertEquals("R := (8.3144598 J/(mol*K))", one(op("R") + op("R.m", "unit") + bin(":")))
        assertEquals("c := 287 J/(kg*K)", one(op("c") + op("287") + op("J", "unit") + op("kg", "unit") + op("K", "unit") + bin("*") + bin("/") + bin("*") + bin(":")))
        // Strings count from 1 in SMath, from 0 here.
        assertEquals("u := substr(\"abc\", 1, strlen(\"abc\") - 1)", one(op("u") + op("abc", "string") + op("2") + fn("substr", 2) + bin(":")))
        // A range as a value is a vector.
        assertEquals("v := linspace(1, 4, abs(4 - 1) + 1)", one(op("v") + op("1") + op("4") + fn("range", 2) + bin(":")))
        // at(f(t), a, b) is f(b) - f(a).
        assertEquals("d := (F(2) - F(1))", one(op("d") + op("t") + fn("F", 1) + op("1") + op("2") + fn("at", 3) + bin(":")))
        // A column, a transpose, vectorize, eval.
        assertEquals("w := vec(M^<2>^T)", one(op("w") + op("M") + op("2") + fn("col", 2) + fn("transpose", 1) + fn("eval", 1) + fn("vectorize", 1) + bin(":")))
    }

    @Test
    fun `a symbolic diff in a program becomes one expression`() {
        // a : diff(f(t), t); int(a, t, 0, 1): t has no value, so SMath keeps a as an expression.
        val rpn = """<e type="operand">y</e><e type="operand">a</e><e type="operand">t</e><e type="function" args="1">f</e><e type="operand">t</e>""" +
            """<e type="function" args="2">diff</e><e type="operator" args="2">:</e><e type="operand">a</e><e type="operand">t</e><e type="operand">0</e>""" +
            """<e type="operand">1</e><e type="function" args="4">int</e><e type="operand">2</e><e type="operand">1</e><e type="function" args="4">line</e><e type="operator" args="2">:</e>"""
        val xml = """<?xml version="1.0" encoding="utf-8"?><worksheet xmlns="http://smath.info/schemas/worksheet/1.0"><regions type="content">
            |<region left="0" top="0"><math><input><e type="operand">f</e><e type="operand">t</e><e type="function" args="1">f</e><e type="operand">t</e><e type="operand">3</e><e type="operator" args="2">^</e><e type="operator" args="2">:</e></input></math></region>
            |<region left="0" top="30"><math><input>$rpn</input><result action="numeric"><e type="operand">1</e></result></math></region></regions></worksheet>""".trimMargin()
        val text = SmathImport.import(xml.byteInputStream(), "Diff").text
        assertTrue("y := int(diff(f(t), t), t, 0, 1) = ?" in text, text)
        val calc = Calculation.of(WorksheetText.read(text))
        assertEquals(Annotation.Result("1"), calc.lines.last().annotation)
    }

    @Test
    fun `no external entities`() {
        val xml = """<?xml version="1.0"?><!DOCTYPE worksheet [<!ENTITY x SYSTEM "file:///etc/passwd">]><worksheet xmlns="http://smath.info/schemas/worksheet/1.0"><regions/></worksheet>"""
        val failed = runCatching { SmathImport.import(xml.byteInputStream(), "Evil") }
        assertTrue(failed.isFailure)
    }

    companion object {
        val EXPECTED = """
            |---
            |beermat: 1
            |title: Synthetic
            |origin: 1
            |result:
            |  decimals: 4
            |  exponential_threshold: 5
            |---
            |
            |<!-- #t1 x=18 y=9 w=400 -->
            |**A synthetic sheet:** a beam
            |
            |and a loop
            |
            |```calc {#r1 x=18 y=45}
            |L := 6 m
            |```
            |
            |```calc {#r2 x=200 y=45}
            |q := 12 kN/m
            |```
            |
            |<!-- #t2 x=18 y=81 -->
            |Mid-span moment
            |
            |```calc {#r3 x=18 y=97 decimals=2}
            |M_max := q*L^2/8 = ? kN*m
            |```
            |
            |```calc {#r4 x=18 y=135}
            |K := [1, 2; 3, 4]
            |```
            |
            |```calc {#r5 x=250 y=135}
            |K[1, 2] = ?
            |```
            |
            |```calc {#r6 x=18 y=189}
            |f(x) := x^2 + (-x)
            |```
            |
            |```calc {#r7 x=18 y=225}
            |s := 0
            |s :=
            |  for i in 1..4
            |    s <- s + f(i)
            |  s
            |```
            |
            |```calc {#r8 x=250 y=225}
            |s = ?
            |```
            |
            |<!-- #a1 area y=300 title="Loops" collapsed -->
            |
            |```calc {#r9 x=18 y=320}
            |n :=
            |  k <- 0
            |  while k < 10
            |    k <- k + 3
            |    break if k > 7
            |  k
            |n = ?
            |```
            |
            |<!-- /area y=420 -->
            |
            |```calc {#r10 x=18 y=450}
            |r :=
            |  r <- 1
            |  root(r^2 - 2, r)
            |```
            |
            |```plot {#p1 x=18 y=500 w=300 h=200}
            |title: Squares
            |x: row = 1, 2..rows(K)
            |traces:
            |  - x: K[row, 1]
            |    y: K[row, 2]
            |    label: Data
            |    style: { marker: circle, color: "#ff0000" }
            |axes:
            |  x: { label: x }
            |  y: { label: x² }
            |```
        """.trimMargin() + "\n"
    }
}
