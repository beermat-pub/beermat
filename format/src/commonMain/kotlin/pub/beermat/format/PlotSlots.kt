package pub.beermat.format

import it.krzeminski.snakeyaml.engine.kmp.api.Dump
import it.krzeminski.snakeyaml.engine.kmp.api.DumpSettings
import it.krzeminski.snakeyaml.engine.kmp.api.Load
import it.krzeminski.snakeyaml.engine.kmp.api.LoadSettings
import it.krzeminski.snakeyaml.engine.kmp.common.FlowStyle
import pub.beermat.engine.syntax.Define
import pub.beermat.engine.syntax.Id
import pub.beermat.engine.syntax.Parser
import pub.beermat.engine.syntax.Printer
import pub.beermat.engine.syntax.Range

/**
 * A plot's settings as the slots drawn around it (docs/plots.md#editing-on-the-plot): each
 * trace's y, the x variable (or the data), the ends of x, and the y axis's limits. [read] gets
 * them from the plot's YAML, [write] puts one back, keeping the other settings.
 */
object PlotSlots {
    enum class Kind { Y, X, X_MIN, X_MAX, Y_MIN, Y_MAX }

    /** A slot: its [kind], and for a y, the [trace] it belongs to. */
    data class Slot(val kind: Kind, val trace: Int = 0)

    /** The slots in order (each trace's y, then x, its two ends, then the y axis's min and max), with their text; null when empty. */
    fun read(body: List<String>): List<Pair<Slot, String?>> {
        val yaml = load(body)
        val traces = yaml["traces"] as? List<*> ?: emptyList<Any?>()
        val ys = if (traces.isEmpty()) listOf(Slot(Kind.Y, 0) to null) else traces.mapIndexed { k, t -> Slot(Kind.Y, k) to yOf(t) }
        val x = XSpec.of(yaml)
        return ys + listOf(
            Slot(Kind.X) to x.subject,
            Slot(Kind.X_MIN) to x.min,
            Slot(Kind.X_MAX) to x.max,
            Slot(Kind.Y_MIN) to limit(yaml, "y", "min"),
            Slot(Kind.Y_MAX) to limit(yaml, "y", "max"),
        )
    }

    /** [body] with [slot] set to [text] (null to empty it); an empty y removes its trace when there are others. */
    fun write(body: List<String>, slot: Slot, text: String?): List<String> {
        val yaml = load(body)
        val t = text?.trim()?.takeIf { it.isNotEmpty() && it != "?" }
        when (slot.kind) {
            Kind.Y -> {
                val traces = traceList(yaml)
                while (traces.size <= slot.trace) traces += linkedMapOf<Any?, Any?>()
                if (t == null && traces.size > 1) {
                    traces.removeAt(slot.trace)
                } else {
                    val trace = traceMap(traces, slot.trace)
                    if (t == null) trace.remove("y") else trace["y"] = t
                }
            }
            Kind.X -> {
                val x = XSpec.of(yaml)
                yaml["x"] = when {
                    t == null -> null
                    // In a range, x names the variable; anything but a name is data instead.
                    x.range && NAME.matches(t) -> XSpec(t, true, x.min, x.step, x.max).text()
                    else -> t
                }
                if (yaml["x"] == null) yaml.remove("x")
            }
            Kind.X_MIN, Kind.X_MAX -> {
                val x = XSpec.of(yaml)
                if (x.range) {
                    val min = if (slot.kind == Kind.X_MIN) t else x.min
                    val max = if (slot.kind == Kind.X_MAX) t else x.max
                    // Both ends gone: the variable alone, read as data.
                    yaml["x"] = if (min == null && max == null) x.subject else XSpec(x.subject, true, min, x.step, max).text()
                } else {
                    setLimit(yaml, "x", if (slot.kind == Kind.X_MIN) "min" else "max", t)
                }
            }
            Kind.Y_MIN -> setLimit(yaml, "y", "min", t)
            Kind.Y_MAX -> setLimit(yaml, "y", "max", t)
        }
        return dump(yaml)
    }

    /** [body] with an empty trace after trace [after] (`,` in a y slot). */
    fun addTrace(body: List<String>, after: Int): List<String> {
        val yaml = load(body)
        val traces = traceList(yaml)
        traces.add((after + 1).coerceIn(0, traces.size), linkedMapOf<Any?, Any?>())
        return dump(yaml)
    }

    /** [body] without trace [k]; the last trace stays. */
    fun removeTrace(body: List<String>, k: Int): List<String> {
        val yaml = load(body)
        val traces = traceList(yaml)
        if (traces.size <= 1 || k !in traces.indices) return body
        traces.removeAt(k)
        return dump(yaml)
    }

    /**
     * The `x:` setting: the variable (or the data, without a range) as [subject], and the range's
     * ends and step. `x: 0 .. L` is x from 0 to L; `x: t = 0 s .. 10 s` another variable; `x: d` data.
     */
    private data class XSpec(val subject: String?, val range: Boolean, val min: String?, val step: String?, val max: String?) {
        fun text(): String {
            val ends = "${min ?: "?"}${step?.let { ", $it" } ?: ""} .. ${max ?: "?"}"
            return if (subject == null || subject == "x") ends else "$subject = $ends"
        }

        companion object {
            fun of(yaml: Map<*, *>): XSpec {
                val spec = yaml["x"]?.toString()?.trim() ?: return XSpec("x", true, null, null, null)
                val m = Regex("""([\p{L}][\p{L}\p{N}'_]*)\s*=(?!=)\s*(.*)""").matchEntire(spec)
                val (name, rest) = m?.let { it.groupValues[1] to it.groupValues[2] } ?: ("x" to spec)
                val value = runCatching { (Parser.parseStatement("${name.takeIf { NAME.matches(it) } ?: "x"} := $rest") as Define).value }.getOrNull()
                if (value is Range) return XSpec(name, true, value.first.print(), value.second?.print(), value.last.print())
                return XSpec(rest, false, limit(yaml, "x", "min"), null, limit(yaml, "x", "max"))
            }

            private fun pub.beermat.engine.syntax.Expr.print() = Printer.print(this).takeIf { it != "?" }
        }
    }

    private val NAME = Regex("""[\p{L}∇∂°][\p{L}\p{N}'_.∇∂°]*""")

    private fun yOf(t: Any?): String? = ((t as? Map<*, *>)?.get("y") ?: t as? String)?.toString()

    private fun limit(yaml: Map<*, *>, axis: String, key: String): String? =
        (((yaml["axes"] as? Map<*, *>)?.get(axis) as? Map<*, *>)?.get(key))?.let { v -> if (v is Double && v == kotlin.math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString() }

    @Suppress("UNCHECKED_CAST")
    private fun setLimit(yaml: MutableMap<Any?, Any?>, axis: String, key: String, text: String?) {
        val axes = (yaml["axes"] as? MutableMap<Any?, Any?>) ?: linkedMapOf<Any?, Any?>().also { yaml["axes"] = it }
        val a = (axes[axis] as? MutableMap<Any?, Any?>) ?: linkedMapOf<Any?, Any?>().also { axes[axis] = it }
        if (text == null) a.remove(key) else a[key] = text.toLongOrNull() ?: text.toDoubleOrNull() ?: text
        if (a.isEmpty()) axes.remove(axis)
        if (axes.isEmpty()) yaml.remove("axes")
    }

    @Suppress("UNCHECKED_CAST")
    private fun traceList(yaml: MutableMap<Any?, Any?>): MutableList<Any?> =
        (yaml["traces"] as? MutableList<Any?>) ?: mutableListOf<Any?>().also { yaml["traces"] = it }

    /** Trace [k] as a map (a bare `- sin(x)` becomes `- y: sin(x)`). */
    @Suppress("UNCHECKED_CAST")
    private fun traceMap(traces: MutableList<Any?>, k: Int): MutableMap<Any?, Any?> =
        traces[k] as? MutableMap<Any?, Any?> ?: linkedMapOf<Any?, Any?>("y" to traces[k]?.toString()).also { traces[k] = it }

    /** The YAML as nested mutable maps and lists, in its order; empty when it isn't a map. */
    private fun load(body: List<String>): MutableMap<Any?, Any?> {
        val loaded = runCatching { Load(LoadSettings()).loadOne(body.joinToString("\n")) }.getOrNull()
        @Suppress("UNCHECKED_CAST")
        return (mutable(loaded) as? MutableMap<Any?, Any?>) ?: linkedMapOf()
    }

    private fun mutable(v: Any?): Any? = when (v) {
        is Map<*, *> -> v.entries.associateTo(linkedMapOf<Any?, Any?>()) { (k, x) -> k to mutable(x) }
        is List<*> -> v.mapTo(mutableListOf<Any?>()) { mutable(it) }
        else -> v
    }

    private val settings = DumpSettings(defaultFlowStyle = FlowStyle.BLOCK, indicatorIndent = 2, indentWithIndicator = true, width = 1000, isSplitLines = false)

    private fun dump(yaml: Map<Any?, Any?>): List<String> = Dump(settings).dumpToString(yaml).trimEnd().lines()
}
