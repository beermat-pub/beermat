package pub.beermat.format

import kotlin.test.Test
import kotlin.test.assertEquals
import pub.beermat.format.PlotSlots.Kind
import pub.beermat.format.PlotSlots.Slot

/** A plot's slots read from its YAML and written back (docs/plots.md#editing-on-the-plot). */
class PlotSlotsTest {

    private val body = """
        x: 0 m .. L
        samples: 50
        traces:
          - y: M(x)
            unit: kN*m
            style: { line: dash }
          - V(x)
        axes:
          y: { min: -10, grid: false }
    """.trimIndent().lines()

    private fun texts(b: List<String>) = PlotSlots.read(b).associate { (slot, text) -> slot to text }

    @Test
    fun `the slots of a plot`() {
        assertEquals(
            listOf(
                Slot(Kind.Y, 0) to "M(x)", Slot(Kind.Y, 1) to "V(x)", Slot(Kind.X) to "x", Slot(Kind.X_MIN) to "0 m",
                Slot(Kind.X_MAX) to "L", Slot(Kind.Y_MIN) to "-10", Slot(Kind.Y_MAX) to null,
            ),
            PlotSlots.read(body),
        )
        // A stepped range, another variable; data without a range, its ends being the axis's limits.
        assertEquals("t", texts(listOf("x: t = 0, 0.5 .. 3"))[Slot(Kind.X)])
        assertEquals("3", texts(listOf("x: t = 0, 0.5 .. 3"))[Slot(Kind.X_MAX)])
        val data = texts(listOf("x: d", "axes:", "  x: { max: 8 }"))
        assertEquals("d", data[Slot(Kind.X)])
        assertEquals("8", data[Slot(Kind.X_MAX)])
        assertEquals(null, data[Slot(Kind.X_MIN)])
        // An empty plot has one empty y.
        assertEquals(Slot(Kind.Y, 0) to null, PlotSlots.read(emptyList()).first())
    }

    @Test
    fun `writing a slot keeps the other settings`() {
        val b = PlotSlots.write(body, Slot(Kind.Y, 0), "σ_max(x)")
        assertEquals(
            """
            x: 0 m .. L
            samples: 50
            traces:
              - y: σ_max(x)
                unit: kN*m
                style:
                  line: dash
              - V(x)
            axes:
              y:
                min: -10
                grid: false
            """.trimIndent(),
            b.joinToString("\n"),
        )
        assertEquals("V(x)", texts(b)[Slot(Kind.Y, 1)])
        // The x variable, then the range's ends; both ends gone leave the variable as data.
        assertEquals("x: t = 0 m .. L", PlotSlots.write(body, Slot(Kind.X), "t").first())
        assertEquals("x: 1 m .. L", PlotSlots.write(body, Slot(Kind.X_MIN), "1 m").first())
        assertEquals("x: t = 0, 0.5 .. 4", PlotSlots.write(listOf("x: t = 0, 0.5 .. 3"), Slot(Kind.X_MAX), "4").first())
        assertEquals("x: x", PlotSlots.write(PlotSlots.write(listOf("x: 0 .. 1"), Slot(Kind.X_MIN), null), Slot(Kind.X_MAX), null).first())
        // Data without a range: the ends are the axis's limits.
        assertEquals(listOf("x: d", "axes:", "  x:", "    min: 2"), PlotSlots.write(listOf("x: d"), Slot(Kind.X_MIN), "2"))
        // The y limits: numbers stay numbers, expressions text; emptied, they go.
        assertEquals("    max: 20", PlotSlots.write(body, Slot(Kind.Y_MAX), "20").last())
        assertEquals("    max: 20 kN*m", PlotSlots.write(body, Slot(Kind.Y_MAX), "20 kN*m").last())
        assertEquals(null, texts(PlotSlots.write(body, Slot(Kind.Y_MIN), null))[Slot(Kind.Y_MIN)])
    }

    @Test
    fun `adding and removing traces`() {
        val added = PlotSlots.addTrace(body, 0)
        assertEquals(listOf("M(x)", null, "V(x)"), PlotSlots.read(added).filter { it.first.kind == Kind.Y }.map { it.second })
        // An emptied y removes its trace, but not the last one.
        val back = PlotSlots.write(added, Slot(Kind.Y, 1), null)
        assertEquals(listOf("M(x)", "V(x)"), PlotSlots.read(back).filter { it.first.kind == Kind.Y }.map { it.second })
        assertEquals(listOf("V(x)"), PlotSlots.read(PlotSlots.removeTrace(back, 0)).filter { it.first.kind == Kind.Y }.map { it.second })
        val one = listOf("x: 0 .. 1", "traces:", "  - y: x")
        assertEquals(one, PlotSlots.removeTrace(one, 0))
        assertEquals(null, texts(PlotSlots.write(one, Slot(Kind.Y, 0), null))[Slot(Kind.Y, 0)])
    }
}
