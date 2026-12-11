package pub.beermat.smath

import org.w3c.dom.Element
import org.w3c.dom.Node
import pub.beermat.engine.syntax.Apply
import pub.beermat.engine.syntax.Break
import pub.beermat.engine.syntax.Call
import pub.beermat.engine.syntax.Continue
import pub.beermat.engine.syntax.Define
import pub.beermat.engine.syntax.Evaluate
import pub.beermat.engine.syntax.Expr
import pub.beermat.engine.syntax.ExprStatement
import pub.beermat.engine.syntax.For
import pub.beermat.engine.syntax.Id
import pub.beermat.engine.syntax.IfThen
import pub.beermat.engine.syntax.Index
import pub.beermat.engine.syntax.Line
import pub.beermat.engine.syntax.LocalDefine
import pub.beermat.engine.syntax.Matrix
import pub.beermat.engine.syntax.Num
import pub.beermat.engine.syntax.Op
import pub.beermat.engine.syntax.Otherwise
import pub.beermat.engine.syntax.Parens
import pub.beermat.engine.syntax.Parser
import pub.beermat.engine.syntax.Placeholder
import pub.beermat.engine.syntax.Printer
import pub.beermat.engine.syntax.Program
import pub.beermat.engine.syntax.ProgramLine
import pub.beermat.engine.syntax.Range
import pub.beermat.engine.syntax.ResultSlot
import pub.beermat.engine.syntax.Statement
import pub.beermat.engine.syntax.Str
import pub.beermat.engine.syntax.Symbolic
import pub.beermat.engine.syntax.While
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow

/**
 * Imports an SMath Studio worksheet (`.sm`, schema `http://smath.info/schemas/worksheet/1.0`) as `.bbm`
 * text (docs/smath.md). A math region keeps its expression in reverse Polish notation (`<e>`
 * elements: operands, then the operator or function that takes them); it is rebuilt as a tree and
 * mapped onto Beermat's. Anything that can't be mapped becomes a `?` placeholder and is listed in
 * [Imported.warnings].
 */
object SmathImport {

    /**
     * The `.bbm` text, what could not be imported faithfully, and for each statement that shows a
     * result, the result saved in the file ([expected], in the order written).
     */
    data class Imported(val text: String, val warnings: List<String>, val expected: List<Expected> = emptyList())

    /**
     * The result saved in the file for the statement whose first line is [statement]: [values] as
     * shown (numbers of [unit], a unit in linear syntax, or plain numbers when it is null), each
     * accurate to within its [tolerances] (half the last digit shown). [values] is empty where the
     * file kept no result we can read (text, a symbolic result): the entry only keeps the order.
     */
    class Expected(
        val statement: String, val values: DoubleArray, val tolerances: DoubleArray, val unit: String?,
        /** A string result. */ val text: String? = null,
        /** The shape of a matrix result ([values] row by row). */ val rows: Int = 1, val cols: Int = 1,
    )

    /** SMath's molar gas constant `R.m` (written as a unit), as a value († CODATA 2014, as in SMath's own table). */
    private const val GAS_CONSTANT = "8.3144598 J/(mol*K)"

    fun import(input: InputStream, title: String): Imported {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // A worksheet is data: no external entities or DTDs.
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
            isXIncludeAware = false
        }
        val doc = factory.newDocumentBuilder().parse(input)
        return Importer(title).run(doc.documentElement)
    }

    /** One element of the reverse Polish notation rebuilt as a tree: [type] is `operand`, `operator`, `function` or `bracket`. */
    internal class RpnNode(val type: String, val text: String, val style: String?, val args: List<RpnNode>) {
        val isNumber get() = type == "operand" && style == null && NUMBER.matches(text)
        val isUnit get() = type == "operand" && style == "unit"
        fun isFunction(name: String) = type == "function" && text == name
        fun isOperator(name: String) = type == "operator" && text == name
        override fun toString(): String = if (args.isEmpty()) text else "$text(${args.joinToString(", ")})"
    }

    /** The `<e>` elements of [parent] in reverse Polish notation, as trees (one, for a well-formed expression). */
    internal fun tree(parent: Element): List<RpnNode> {
        val stack = ArrayDeque<RpnNode>()
        for (e in parent.elements().filter { it.localName == "e" }) {
            val type = e.attr("type")
            val n = when (type) {
                "bracket" -> 1
                "operator", "function" -> e.attr("args").toIntOrNull() ?: 0
                else -> 0
            }
            require(stack.size >= n) { "the expression's '${e.textContent}' lacks its operands" }
            val args = List(n) { stack.removeLast() }.reversed()
            stack.addLast(RpnNode(type, e.textContent, e.attr("style").ifEmpty { null }, args))
        }
        return stack.toList()
    }

    private class Importer(val title: String) {
        val warnings = linkedSetOf<String>()
        val expected = mutableListOf<Expected>()
        var mathCount = 0
        var textCount = 0
        var plotCount = 0
        var areaCount = 0
        /** The sheet's decimal places (`<precision>`), the default for regions without their own. */
        var precision = 4
        /** Names the sheet defines so far, to tell a plot's function of x from its data. */
        val defined = mutableSetOf<Id>()

        fun run(root: Element): Imported {
            val settings = root.child("settings")
            val calculation = settings?.child("calculation")
            precision = calculation?.child("precision")?.textContent?.trim()?.toIntOrNull() ?: 4
            val exponent = calculation?.child("exponentialThreshold")?.textContent?.trim()?.toIntOrNull()
            val trailing = calculation?.child("trailingZeros")?.textContent?.trim() == "true"
            // SMath counts arrays from 1, always.
            val out = mutableListOf("---", "beermat: 1", "title: ${yaml(title)}", "origin: 1", "result:", "  decimals: $precision")
            exponent?.let { out += "  exponential_threshold: $it" }
            if (trailing) out += "  trailing_zeros: true"
            out += listOf("---", "")
            for (regions in root.elements().filter { it.localName == "regions" }) {
                val type = regions.attr("type").ifEmpty { "content" }
                if (type != "content") {
                    if (regions.elements().isNotEmpty()) warnings += "the page $type's regions are not imported"
                    continue
                }
                out += regionList(regions.elements().filter { it.localName == "region" })
            }
            return Imported(out.joinToString("\n").trimEnd() + "\n", warnings.toList(), expected)
        }

        private fun Element.top() = attr("top").toFloatOrNull() ?: 0f
        private fun Element.left() = attr("left").toFloatOrNull() ?: 0f

        /** Regions in evaluation order: by their top, then left to right (SMath's order). An area's regions are inside it. */
        fun regionList(regions: List<Element>): List<String> {
            val out = mutableListOf<String>()
            for (r in regions.withIndex().sortedWith(compareBy({ it.value.top() }, { it.value.left() }, { it.index })).map { it.value }) {
                out += region(r)
            }
            return out
        }

        fun region(r: Element): List<String> {
            val x = number(r.left())
            val y = number(r.top())
            val area = r.child("area")
            if (area != null) {
                // An area's end is a region of its own holding `<area terminator="true"/>`.
                if (area.attr("terminator") == "true") return listOf("<!-- /area y=$y -->", "")
                val name = area.child("title")?.let { paragraphs(it).joinToString(" ") }?.ifBlank { null } ?: "Area"
                val collapsed = if (area.attr("collapsed") == "true") " collapsed" else ""
                val inner = r.elements().filter { it.localName == "region" }
                val lines = listOf("<!-- #a${++areaCount} area y=$y title=\"${name.replace("\"", "'")}\"$collapsed -->", "") + regionList(inner)
                // An area left open at the end of the sheet: closed below its last region.
                return if (inner.any { it.child("area")?.attr("terminator") == "true" }) lines else lines + listOf("<!-- /area y=${number((inner.maxOfOrNull { it.top() + (it.attr("height").toFloatOrNull() ?: 0f) } ?: r.top()) + 1)} -->", "")
            }
            r.child("math")?.let { return math(r, it) }
            r.child("text")?.let { t ->
                val lines = paragraphs(t)
                if (lines.isEmpty()) return emptyList()
                val w = r.attr("width").toFloatOrNull()?.let { " w=${number(it)}" } ?: ""
                return listOf("<!-- #t${++textCount} x=$x y=$y$w -->") + lines.flatMapIndexed { k, p -> if (k == 0) listOf(p) else listOf("", p) } + ""
            }
            r.child("xyplot")?.let { return plot(r, it) }
            val kind = r.elements().firstOrNull()?.localName ?: return emptyList()
            warnings += "a '$kind' region is not imported yet"
            return listOf("<!-- #t${++textCount} x=$x y=$y -->", "*(A '$kind' region from the original worksheet: not imported yet.)*", "")
        }

        // Text.

        /**
         * A text region's (or a description's, or an area title's) paragraphs as Markdown lines: a
         * line break inside a paragraph starts another; bold and italic spans become `**` and `*`.
         */
        fun paragraphs(t: Element): List<String> {
            val content = t.child("content") ?: t
            val out = mutableListOf<String>()
            for (p in content.elements().filter { it.localName == "p" }) {
                val bold = style(p, "font-weight") == "bold"
                for (part in inline(p).split('\n')) {
                    val s = part.replace(Regex("[ \\t]+"), " ").trim()
                    out += if (s.isEmpty()) "" else if (bold) "**${s.replace("**", "").trim()}**" else s
                }
            }
            return out.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
                .fold(mutableListOf<String>()) { acc, s -> if (s.isEmpty() && acc.lastOrNull()?.isEmpty() == true) acc else acc.also { it += s } }
                .filter { it.isNotEmpty() }
        }

        fun style(e: Element, key: String): String? =
            e.attr("style").split(';').map { it.trim() }.firstOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()

        fun inline(e: Element): String = buildString {
            for (n in e.childNodes.list()) {
                when {
                    n.nodeType == Node.TEXT_NODE -> append(n.textContent.replace(Regex("[\\r\\n]+\\s*"), " "))
                    n is Element && n.localName == "br" -> append('\n')
                    n is Element -> {
                        val inner = inline(n)
                        val text = inner.trim()
                        when {
                            text.isEmpty() -> append(inner)
                            style(n, "font-weight") == "bold" -> append("**$text** ")
                            style(n, "font-style") == "italic" -> append("*$text* ")
                            else -> append(inner)
                        }
                    }
                }
            }
        }

        // Math.

        fun math(r: Element, m: Element): List<String> {
            val x = number(r.left())
            var y = r.top()
            val out = mutableListOf<String>()
            // A description above the math (`position="Top"`) becomes a text region just above it.
            m.child("description")?.takeIf { it.attr("active") != "false" }?.let { d ->
                val lines = paragraphs(d)
                if (lines.isNotEmpty()) {
                    out += listOf("<!-- #t${++textCount} x=$x y=${number(y)} -->") + lines.flatMapIndexed { k, p -> if (k == 0) listOf(p) else listOf("", p) } + ""
                    if (d.attr("position").ifEmpty { "Top" } == "Top") y += DESCRIPTION_LINE * lines.size
                }
            }
            val input = m.child("input") ?: return out
            val statements = try {
                val roots = tree(input)
                if (roots.isEmpty()) return out
                if (roots.size > 1) warnings += "a region's expression has ${roots.size} parts: only the last is imported"
                val result = m.child("result")
                val contract = m.child("contract")?.let { displayUnit(m) }
                statements(roots.last(), result, contract)
            } catch (ex: IllegalArgumentException) {
                warnings += "a region could not be imported: ${ex.message}"
                return out
            }
            val printed = statements.mapNotNull { st ->
                try {
                    Printer.print(st)
                } catch (ex: IllegalArgumentException) {
                    warnings += "a statement could not be written: ${ex.message}"
                    null
                }
            }
            if (printed.isEmpty()) return out
            // The saved result, to check the import against (the local test of the samples).
            m.child("result")?.let { result -> expected += saved(printed.last().lineSequence().first().trim(), result, m) }
            statements.filterIsInstance<Define>().forEach { defined += it.names }
            val decimals = m.attr("decimalPlaces").toIntOrNull()?.takeIf { it != precision }?.let { " decimals=$it" } ?: ""
            out += listOf("```calc {#r${++mathCount} x=$x y=${number(y)}$decimals}") + printed + listOf("```", "")
            return out
        }

        /** The statements of a region: usually one; a block of definitions (`line` at the top) gives one each. */
        fun statements(root: RpnNode, result: Element?, contract: Expr?): List<Statement> {
            val symbolic = result?.attr("action") == "symbolic"
            val slot = if (result != null) ResultSlot(contract) else null
            return when {
                root.isOperator(":") -> {
                    val d = define(root)
                    if (slot != null && d.value !is Program) {
                        listOf(d.copy(result = slot))
                    } else if (slot != null && d.target is Id) {
                        // A program can't show its value on its own line: the value is shown just below it.
                        listOf(d, Evaluate(d.target, slot))
                    } else listOf(d)
                }
                root.isFunction("line") && slot == null -> root.args.dropLast(2).flatMap { statements(it, null, null) }
                // A loop at the top of a region sets the sheet's variables: a program defining them.
                (root.isFunction("for") || root.isFunction("while")) && slot == null -> listOf(loop(root))
                symbolic -> listOf(Symbolic(expr(root)))
                slot != null -> listOf(Evaluate(expr(root), slot))
                else -> listOf(ExprStatement(expr(root)))
            }
        }

        /** `target : value`. */
        fun define(n: RpnNode): Define {
            val (t, v) = n.args
            val target = target(t)
            val value = value(v)
            return Define(target, value)
        }

        /** A definition's value: a program for `line`, a loop or a programming `if`; otherwise an expression. */
        fun value(v: RpnNode): Expr = when {
            v.isFunction("line") -> Program(lines(v)).let { p -> inlined(p) ?: p }
            v.isFunction("for") || v.isFunction("while") -> Program(lines(v))
            v.isFunction("FindRoot") -> findRoot(v)
            else -> expr(v)
        }

        fun target(t: RpnNode): Expr = when {
            t.type == "function" && t.text == "el" -> Index(id(t.args[0]), t.args.drop(1).map(::expr))
            t.type == "function" && t.args.all { it.type == "operand" && it.style == null && !it.isNumber } -> Call(name(t.text), t.args.map(::id))
            t.type == "operand" && t.style == null && !t.isNumber -> name(t.text)
            else -> Id("unknown").also { warnings += "a definition target could not be imported: $t" }
        }

        fun id(n: RpnNode): Expr = if (n.type == "operand" && n.style == null && !n.isNumber) name(n.text) else expr(n)

        /**
         * SMath keeps a local whose value uses a name with no value as an expression (symbolically): in
         * `a : diff(f(t), t)`, then `int(a, t, 0, 60)`, t has none. Beermat works out each line's value, so a
         * straight program like that becomes the one expression its last line stands for, the locals put in
         * where they are used: `int(diff(f(t), t), t, 0, 60)`. Null where that isn't the case.
         */
        fun inlined(p: Program): Expr? {
            if (p.lines.isEmpty() || p.lines.any { !(it is Line || (it is LocalDefine && it.target is Id)) }) return null
            val locals = p.lines.mapNotNull { (it as? LocalDefine)?.target as? Id }.toSet()
            val bound = p.lines.flatMap { l -> boundVariables((l as? LocalDefine)?.value ?: (l as Line).expr) }.toSet()
            if (bound.none { it !in defined && it !in locals }) return null
            val values = mutableMapOf<Id, Expr>()
            var last: Expr? = null
            for (line in p.lines) {
                val e = substitute((line as? LocalDefine)?.value ?: (line as Line).expr, values)
                if (line is LocalDefine) values[line.target as Id] = e
                last = e
            }
            return last
        }

        /** The variables `diff` differentiates by (its second argument), anywhere in [e]. */
        fun boundVariables(e: Expr): List<Id> = when (e) {
            is Call -> (if ((e.fn as? Id)?.name == "diff" && e.args.size >= 2) listOfNotNull(e.args[1] as? Id) else emptyList()) +
                e.args.flatMap(::boundVariables)
            is Apply -> e.args.flatMap(::boundVariables)
            is Parens -> boundVariables(e.inner)
            is Index -> boundVariables(e.target) + e.indices.flatMap(::boundVariables)
            is Matrix -> e.rows.flatten().flatMap(::boundVariables)
            else -> emptyList()
        }

        /** [e] with each name in [values] replaced by its value (the printer adds the parentheses it needs). */
        fun substitute(e: Expr, values: Map<Id, Expr>): Expr = when (e) {
            is Id -> values[e] ?: e
            is Call -> Call(e.fn, e.args.map { substitute(it, values) })
            is Apply -> e.copy(args = e.args.map { substitute(it, values) })
            is Parens -> Parens(substitute(e.inner, values))
            is Index -> Index(substitute(e.target, values), e.indices.map { substitute(it, values) })
            is Matrix -> Matrix(e.rows.map { r -> r.map { substitute(it, values) } })
            else -> e
        }

        /**
         * A loop at the top of a region: SMath runs it on the sheet's own variables. Beermat defines the
         * names it sets from a program that ends with them (`[a; b] :=` when there are several).
         */
        fun loop(n: RpnNode): Statement {
            val body = lines(n)
            val set = assigned(body).distinct()
            if (set.isEmpty()) return ExprStatement(Program(body))
            val result = if (set.size == 1) set[0] else Matrix(set.map { listOf(it) })
            return Define(result, Program(body + Line(result)))
        }

        /** The names a program's lines set (not loop variables), in order. */
        fun assigned(lines: List<ProgramLine>): List<Id> = lines.flatMap { line ->
            when (line) {
                is LocalDefine -> when (val t = line.target) {
                    is Id -> listOf(t)
                    is Index -> listOfNotNull(t.target as? Id)
                    else -> emptyList()
                }
                is For -> assigned(line.body)
                is While -> assigned(line.body)
                is IfThen -> assigned(line.body)
                is Otherwise -> assigned(line.body)
                else -> emptyList()
            }
        }

        /** A program's lines from a `line` (a block), a loop, an `if`, an assignment or an expression. */
        fun lines(n: RpnNode): List<ProgramLine> = when {
            n.isFunction("line") -> n.args.dropLast(2).flatMap(::lines)
            n.isOperator(":") -> {
                val (t, v) = n.args
                val target = target(t)
                listOf(LocalDefine(target, value(v)))
            }
            n.isFunction("for") && n.args.size == 3 -> {
                val (v, over, body) = n.args
                listOf(For(id(v), if (over.isFunction("range")) range(over) else expr(over), lines(body)))
            }
            // `for(start, condition, step, body)`, as in C: the start, then a while loop that steps at the end of its body.
            n.isFunction("for") && n.args.size == 4 -> {
                val (start, condition, step, body) = n.args
                lines(start) + While(expr(condition), lines(body) + lines(step))
            }
            n.isFunction("while") && n.args.size == 2 -> listOf(While(expr(n.args[0]), lines(n.args[1])))
            n.isFunction("if") && n.args.size == 3 && (isBlock(n.args[1]) || isBlock(n.args[2])) ->
                listOf(IfThen(expr(n.args[0]), lines(n.args[1]))) +
                    // `if(c, break, 0)`: the 0 only fills the slot.
                    if (isControl(n.args[1]) && n.args[2].isNumber && n.args[2].text.toDoubleOrNull() == 0.0) emptyList() else listOf(Otherwise(lines(n.args[2])))
            n.type == "operand" && n.style == null && n.text == "break" -> listOf(Break)
            n.type == "operand" && n.style == null && n.text == "continue" -> listOf(Continue)
            else -> listOf(Line(expr(n)))
        }

        fun isControl(n: RpnNode) = n.type == "operand" && n.style == null && (n.text == "break" || n.text == "continue")

        /** Whether [n] has to be program lines (an assignment, a block, a loop, `break`), not an expression. */
        fun isBlock(n: RpnNode): Boolean = n.isOperator(":") || n.isFunction("line") || n.isFunction("for") || n.isFunction("while") ||
            (n.type == "operand" && n.style == null && (n.text == "break" || n.text == "continue")) ||
            (n.isFunction("if") && n.args.size == 3 && n.args.drop(1).any(::isBlock))

        /** `range(a, b)` is `a..b`; `range(a, b, s)`, `a, s..b` (s the second value). */
        fun range(n: RpnNode): Expr = when (n.args.size) {
            2 -> Range(expr(n.args[0]), null, expr(n.args[1]))
            3 -> Range(expr(n.args[0]), expr(n.args[2]), expr(n.args[1]))
            else -> unsupported("range with ${n.args.size} arguments")
        }

        /**
         * A range inside an expression is a vector in SMath; Beermat's ranges are only a definition's value
         * or a loop's, so it becomes the same values from `linspace`.
         */
        fun rangeVector(n: RpnNode): Expr {
            if (n.args.size !in 2..3) return unsupported("range with ${n.args.size} arguments")
            // The printer puts in the parentheses the tree needs.
            fun bare(e: Expr): Expr = if (e is Parens) bare(e.inner) else e
            val a = bare(expr(n.args[0]))
            val b = bare(expr(n.args[1]))
            if (n.args.size == 2) return Call(Id("linspace"), a, b, Apply(Op.ADD, Call(Id("abs"), Apply(Op.SUB, b, a)), Num("1")))
            val s = bare(expr(n.args[2]))
            val step = Apply(Op.SUB, s, a)
            val steps = Call(Id("floor"), Apply(Op.DIV, Apply(Op.SUB, b, a), step))
            return Call(Id("linspace"), a, Apply(Op.ADD, a, Apply(Op.MUL, steps, step)), Apply(Op.ADD, steps, Num("1")))
        }

        /**
         * `FindRoot(f(x) ≡ g(x), x ≡ guess)`: the root of f − g near the guess, as a program that sets the
         * guess and calls `root`. Several equations (a `sys`) are not imported yet.
         */
        fun findRoot(n: RpnNode): Expr {
            val (equation, start) = n.args.takeIf { it.size == 2 } ?: return unsupportedCall(n)
            if (!start.isOperator("≡") || equation.isFunction("sys")) return unsupportedCall(n)
            val variable = id(start.args[0])
            val f = if (equation.isOperator("≡")) Apply(Op.SUB, expr(equation.args[0]), expr(equation.args[1])) else expr(equation)
            return Program(listOf(LocalDefine(variable, expr(start.args[1])), Line(Call(Id("root"), f, variable))))
        }

        fun unsupportedCall(n: RpnNode): Expr {
            warnings += "'${n.text}' with these arguments is not imported yet: kept as written"
            return Call(name(n.text), n.args.map(::expr))
        }

        fun expr(n: RpnNode): Expr = when (n.type) {
            "operand" -> when {
                n.style == "string" -> Str(n.text)
                n.style == "unit" -> unit(n.text)
                n.isNumber -> number(n.text)
                n.text.isBlank() -> Placeholder
                else -> name(n.text)
            }
            "bracket" -> Parens(expr(n.args.single()))
            "operator" -> operator(n)
            "function" -> function(n)
            else -> unsupported("an element of type '${n.type}'")
        }

        fun number(t: String): Expr = when {
            t.endsWith(".") -> Num(t.dropLast(1))
            t.startsWith(".") -> Num("0$t")
            else -> Num(t)
        }

        fun operator(n: RpnNode): Expr {
            val a = n.args.map(::expr)
            if (a.size == 1) return when (n.text) {
                "-" -> Apply(Op.NEG, a[0])
                "+" -> Apply(Op.POS, a[0])
                "¬" -> Apply(Op.NOT, a[0])
                "!" -> Apply(Op.FACTORIAL, a[0])
                else -> unsupported("the operator '${n.text}'")
            }
            if (a.size != 2) return unsupported("the operator '${n.text}' with ${a.size} operands")
            val op = when (n.text) {
                "+" -> Op.ADD
                "-" -> Op.SUB
                "*", "·" -> Op.MUL
                "/", "÷" -> Op.DIV
                "^" -> Op.POW
                "≡", "=" -> Op.EQ
                "≠" -> Op.NE
                "<" -> Op.LT
                "≤" -> Op.LE
                ">" -> Op.GT
                "≥" -> Op.GE
                "&", "∧" -> Op.AND
                "|", "∨" -> Op.OR
                "⊕" -> Op.XOR
                "×" -> return Call(Id("cross"), a[0], a[1])
                ":" -> return unsupported("a definition inside an expression")
                else -> return unsupported("the operator '${n.text}'")
            }
            // A number times a unit is written with a space, `1.5 bar`, `287 J/(kg*K)`, as Beermat writes units.
            if (op == Op.MUL && n.args[0].isNumber && unitsOnly(n.args[1])) return withUnit(a[0], n.args[1])
            return Apply(op, a)
        }

        /** Whether [n] is made of units alone (`J/(kg*K)`, `m^3`). */
        fun unitsOnly(n: RpnNode): Boolean = when {
            n.isUnit -> n.text != "R.m"
            n.type == "bracket" -> unitsOnly(n.args.single())
            n.isOperator("*") || n.isOperator("/") -> unitsOnly(n.args[0]) && unitsOnly(n.args[1])
            n.isOperator("^") -> unitsOnly(n.args[0]) && n.args[1].let { it.isNumber || (it.isOperator("-") && it.args.size == 1 && it.args[0].isNumber) }
            else -> false
        }

        /** [number] times the units [u]: `2 J/(kg*K)` rather than `2*(J/(kg*K))` (the same, as a·(b/c) = (a·b)/c). */
        fun withUnit(number: Expr, u: RpnNode): Expr = when {
            u.type == "bracket" -> withUnit(number, u.args.single())
            u.isOperator("*") || u.isOperator("/") -> Apply(if (u.text == "*") Op.MUL else Op.DIV, withUnit(number, u.args[0]), expr(u.args[1]))
            else -> Apply(Op.MUL, number, expr(u), implicit = true)
        }

        fun function(n: RpnNode): Expr {
            val a by lazy { n.args.map(::expr) }
            fun cells(k: Int): Pair<Int, Int>? {
                val rows = n.args.getOrNull(n.args.size - 2)?.text?.toIntOrNull()
                val cols = n.args.lastOrNull()?.text?.toIntOrNull()
                return if (rows != null && cols != null && rows * cols == n.args.size - k && rows > 0 && cols > 0) rows to cols else null
            }
            return when (n.text) {
                // An element: `el(v, i)`, `el(M, i, j)`.
                "el" -> Index(expr(n.args[0]), n.args.drop(1).map(::expr))
                // A matrix, row by row, its size last; `sys` (a column of equations, or a plot's list) likewise.
                "mat", "sys" -> cells(2)?.let { (rows, cols) -> Matrix(List(rows) { r -> List(cols) { c -> a[r * cols + c] } }) }
                    ?: unsupported("a ${n.text} of the wrong size")
                "vectorize" -> Call(Id("vec"), a)
                // `eval(x)` forces a numeric evaluation: here every evaluation is numeric.
                "eval" -> a.single()
                "transpose" -> Apply(Op.TRANSPOSE, a.single())
                "col" -> Apply(Op.COLUMN, a[0], a[1])
                "det" -> Apply(Op.ABS, a.single())
                "var2str" -> Call(Id("num2str"), a)
                // SMath counts a string's characters from 1, and `substr(s, m)` runs to the end; Beermat's from 0, always with a length.
                "substr" -> {
                    // The start counted from 0: a number worked out, else `m - 1`.
                    val m = n.args.getOrNull(1)?.takeIf { it.isNumber }?.text?.toIntOrNull()
                    val start = m?.let { Num((it - 1).toString()) } ?: a.getOrNull(1)?.let { Apply(Op.SUB, it, Num("1")) }
                    when (a.size) {
                        2 -> Call(Id("substr"), a[0], start!!, Apply(Op.SUB, Call(Id("strlen"), a[0]), start))
                        3 -> Call(Id("substr"), a[0], start!!, a[2])
                        else -> Call(Id("substr"), a)
                    }
                }
                "range" -> rangeVector(n)
                "FindRoot" -> findRoot(n)
                "line", "for", "while" -> Program(lines(n))
                "if" -> if (n.args.size == 3 && n.args.drop(1).any(::isBlock)) Program(lines(n)) else Call(Id("if"), a)
                "at" -> at(n)
                else -> Call(name(n.text), a)
            }
        }

        /**
         * `at(f(t), a)` is f(a), and `at(f(t), a, b)` is f(b) − f(a): only for a function of one variable
         * called on it, which is what the samples have.
         */
        fun at(n: RpnNode): Expr {
            val f = n.args[0]
            if (f.type != "function" || f.args.size != 1 || n.args.size !in 2..3) return unsupportedCall(n)
            val fn = name(f.text)
            fun at(k: Int) = Call(fn, expr(n.args[k]))
            return if (n.args.size == 2) at(1) else Parens(Apply(Op.SUB, at(2), at(1)))
        }

        /**
         * A unit, by its SMath name. Most are Beermat's too; `g` (the gram) is Beermat's `\rm g`, `°` the degree,
         * and SMath's gas constant `R.m` is written out as its value.
         */
        fun unit(text: String): Expr = when (text) {
            "R.m" -> Parens(Parser.parseExpression(GAS_CONSTANT))
            "g" -> Id("g", style = Id.Style.UPRIGHT)
            "°" -> Id("deg")
            else -> name(text)
        }

        /**
         * The unit a result is shown in: the unit placeholder's (`<contract>`), times what the result kept
         * beside its number (asked for `J`, SMath shows J/kg as `80205.9 J·1/kg`, the `1/kg` in the result);
         * without a placeholder, the result's own unit. Null for a plain number.
         */
        fun displayUnit(m: Element): Expr? {
            val contract = m.child("contract")?.let { tree(it).lastOrNull() }
            val root = m.child("result")?.let { tree(it).lastOrNull() }
            val cell = root?.let { if (it.isFunction("mat") && it.args.size >= 3) it.args.first() else it }
            val rest = cell?.let(::unitPart)
            return when {
                contract == null -> rest?.let(::expr)
                rest == null -> expr(contract)
                rest.isOperator("/") && rest.args[0].isNumber -> Apply(Op.DIV, expr(contract), expr(rest.args[1]))
                else -> Apply(Op.MUL, expr(contract), expr(rest))
            }
        }

        /** A name: `a.b` is `a` with the subscript `b`; anything else is kept as it is (the printer quotes what needs it). */
        fun name(text: String): Id {
            val t = text.filter { it != '`' && it != '\n' && it != '\r' }
            if (t.isEmpty()) return Id("x").also { warnings += "a name with no characters imported as 'x'" }
            val dot = t.indexOf('.')
            return if (dot > 0 && dot < t.length - 1) Id(t.substring(0, dot), t.substring(dot + 1)) else Id(t)
        }

        fun unsupported(what: String): Expr {
            warnings += "$what is not supported yet: imported as ?"
            return Placeholder
        }

        // Saved results.

        fun saved(statement: String, result: Element, m: Element): Expected {
            val root = tree(result).lastOrNull()
            val decimals = m.attr("decimalPlaces").toIntOrNull() ?: precision
            val cells = when {
                root == null -> emptyList()
                root.isFunction("mat") && root.args.size >= 3 -> root.args.dropLast(2)
                else -> listOf(root)
            }
            val values = cells.map { numeric(it) }
            if (root != null && root.type == "operand" && root.style == "string") return Expected(statement, DoubleArray(0), DoubleArray(0), null, root.text)
            if (root == null || values.any { it == null } || cells.any { hasText(it) }) return Expected(statement, DoubleArray(0), DoubleArray(0), null)
            val unit = displayUnit(m)?.let { runCatching { Printer.print(it) }.getOrNull() }
            val tolerances = cells.map { 0.51 * 10.0.pow(exponent(it) - decimals) }
            val (rows, cols) = if (cells.size > 1) root.args.let { a -> (a[a.size - 2].text.toIntOrNull() ?: cells.size) to (a.last().text.toIntOrNull() ?: 1) } else 1 to 1
            return Expected(statement, values.map { it!! }.toDoubleArray(), tolerances.toDoubleArray(), unit, rows = rows, cols = cols)
        }

        fun hasText(n: RpnNode): Boolean = (n.type == "operand" && n.style == "string") || n.args.any(::hasText)

        /** A shown number's value, units counting as 1 (they are given separately); null if it isn't a number. */
        fun numeric(n: RpnNode): Double? = when {
            n.isNumber -> n.text.toDoubleOrNull()
            n.isUnit -> 1.0
            n.type == "bracket" -> numeric(n.args.single())
            n.type == "operator" && n.args.size == 1 && n.text == "-" -> numeric(n.args[0])?.let { -it }
            n.type == "operator" && n.args.size == 2 -> {
                val a = numeric(n.args[0])
                val b = if (n.text == "^" && n.args[0].isUnit) 1.0 else numeric(n.args[1])
                if (a == null || b == null) null else when (n.text) {
                    "+" -> a + b
                    "-" -> a - b
                    "*" -> a * b
                    "/" -> a / b
                    "^" -> a.pow(b)
                    else -> null
                }
            }
            else -> null
        }

        /** The power of ten a number is shown with (`8.625·10⁻⁵` → −5), 0 for plain numbers. */
        fun exponent(n: RpnNode): Int {
            if (n.type == "operator" && n.text == "*" && n.args.size == 2) {
                val p = n.args[1]
                if (p.isOperator("^") && p.args[0].text == "10") return numeric(p.args[1])?.toInt() ?: 0
                return exponent(n.args[0])
            }
            if (n.type == "operator" && n.text == "-" && n.args.size == 1) return exponent(n.args[0])
            return 0
        }

        /** The unit part of a shown result (`16.556*kg` → `kg`), null for a plain number. */
        fun unitPart(n: RpnNode): RpnNode? = when {
            n.isUnit -> n
            n.type == "bracket" -> unitPart(n.args.single())
            n.type == "operator" && n.args.size == 1 -> unitPart(n.args[0])
            n.isOperator("^") -> if (unitPart(n.args[0]) != null) n else null
            n.isOperator("*") || n.isOperator("/") -> {
                val a = unitPart(n.args[0])
                val b = unitPart(n.args[1])
                when {
                    a != null && b != null -> RpnNode("operator", n.text, null, listOf(a, b))
                    b != null && n.text == "/" -> RpnNode("operator", "/", null, listOf(RpnNode("operand", "1", null, emptyList()), b))
                    else -> a ?: b
                }
            }
            else -> null
        }

        // Plots.

        /**
         * An X-Y plot: each item of its input (a `sys` of them, or one) is a trace. A matrix's first column is x and
         * its second y, so the plot runs an index, `row`, over the rows. A function defined in the plot (`f(t) : …`),
         * or an expression in `x` where the sheet has no `x`, is drawn over the x axis's range: with data beside it,
         * as a parametric trace at evenly spaced points. Functions defined in the plot go in a math region just above it.
         */
        fun plot(r: Element, p: Element): List<String> {
            val x = number(r.left())
            val w = number(p.attr("width").toFloatOrNull() ?: r.attr("width").toFloatOrNull() ?: 420f)
            val h = number(p.attr("height").toFloatOrNull() ?: r.attr("height").toFloatOrNull() ?: 260f)
            val root = runCatching { p.child("input")?.let(::tree)?.lastOrNull() }.getOrNull()
            val items = when {
                root == null -> emptyList()
                root.isFunction("sys") && root.args.size >= 3 -> root.args.dropLast(2)
                else -> listOf(root)
            }
            if (items.isEmpty()) {
                warnings += "a plot with nothing to draw is not imported"
                return emptyList()
            }
            // Each item: a function to draw (its name, once defined), or data (a matrix).
            val definitions = mutableListOf<Statement>()
            val functionOfX = items.map { uses(it, "x") && Id("x") !in defined && !it.isOperator(":") && !it.isFunction("augment") && !it.isFunction("mat") }
            val hasData = items.indices.any { i -> !functionOfX[i] && !isFunctionDefinition(items[i]) }
            val functions: List<Id?> = items.mapIndexed { i, item ->
                when {
                    isFunctionDefinition(item) -> define(item).also { definitions += it }.names.first()
                    // Beside data, a function of x needs a name, to be called at each point.
                    functionOfX[i] && hasData -> Id("f", "plot${plotCount + 1}.${i + 1}").also { f ->
                        definitions += Define(Call(f, Id("x")), expr(item))
                    }
                    else -> null
                }
            }
            val out = mutableListOf<String>()
            var top = r.top()
            if (definitions.isNotEmpty()) {
                out += listOf("```calc {#r${++mathCount} x=$x y=${number(top)}}") + definitions.map(Printer::print) + listOf("```", "")
                definitions.filterIsInstance<Define>().forEach { defined += it.names }
                top += DESCRIPTION_LINE * definitions.size + 4
            }
            val styles = p.child("traces")?.elements()?.filter { it.localName == "trace" }.orEmpty()
            val xAxis = p.child("xaxes")
            val from = xAxis?.attr("xmin")?.toDoubleOrNull() ?: -10.0
            val to = xAxis?.attr("xmax")?.toDoubleOrNull() ?: 10.0
            val points = p.attr("points").toIntOrNull()?.coerceIn(2, 1000) ?: 100
            out += "```plot {#p${++plotCount} x=$x y=${number(top)} w=$w h=$h}"
            p.child("title2d")?.attr("title")?.takeIf { it.isNotBlank() }?.let { out += "title: ${yaml(it)}" }
            val row = Id("row")
            // With data, the plot runs over the rows; a function's points are spaced evenly over the x axis's range.
            val spaced = Apply(Op.MUL, Parens(Apply(Op.SUB, row, Num("1"))), literal((to - from) / (points - 1)))
            val along = if (from == 0.0) spaced else Apply(Op.ADD, literal(from), spaced)
            if (hasData) {
                val counts = items.filterIndexed { i, _ -> functions[i] == null && !functionOfX[i] }.map { Call(Id("rows"), expr(it)) } +
                    (if (functions.any { it != null }) listOf(Num(points.toString())) else emptyList())
                val n = if (counts.size == 1) counts[0] else Call(Id("max"), counts)
                out += "x: ${yaml("row = 1, 2..${Printer.print(n)}")}"
            } else {
                out += "x: ${yaml("${plain(from)} .. ${plain(to)}")}"
                out += "samples: $points"
            }
            out += "traces:"
            items.forEachIndexed { i, item ->
                val f = functions[i]
                when {
                    f != null && hasData -> {
                        out += "  - x: ${yaml(Printer.print(along))}"
                        out += "    y: ${yaml(Printer.print(Call(f, along)))}"
                    }
                    f != null -> out += "  - y: ${yaml(Printer.print(Call(f, Id("x"))))}"
                    functionOfX[i] -> out += "  - y: ${yaml(Printer.print(expr(item)))}"
                    else -> {
                        val e = expr(item)
                        out += "  - x: ${yaml(Printer.print(Index(e, listOf(row, Num("1")))))}"
                        out += "    y: ${yaml(Printer.print(Index(e, listOf(row, Num("2")))))}"
                    }
                }
                val style = styles.getOrNull(i)
                style?.attr("seriesname")?.takeIf { it.isNotBlank() }?.let { out += "    label: ${yaml(it)}" }
                if (style?.attr("isy2data") == "true") out += "    axis: right"
                traceStyle(style)?.let { out += "    style: $it" }
            }
            val labels = p.child("xylabel")
            val axes = listOfNotNull(
                labels?.attr("xlabel")?.takeIf { it.isNotBlank() }?.let { "  x: { label: ${yaml(it, flow = true)} }" },
                labels?.attr("ylabel")?.takeIf { it.isNotBlank() }?.let { "  y: { label: ${yaml(it, flow = true)} }" },
                labels?.attr("y2label")?.takeIf { it.isNotBlank() && styles.any { s -> s.attr("isy2data") == "true" } }?.let { "  y2: { label: ${yaml(it, flow = true)} }" },
            )
            if (axes.isNotEmpty()) out += listOf("axes:") + axes
            warnings += "a plot keeps its traces, titles and styles, not its axes' limits"
            return out + listOf("```", "")
        }

        /** `f(t) : …` in a plot: a function, drawn over the x axis. */
        fun isFunctionDefinition(n: RpnNode) = n.isOperator(":") && n.args[0].type == "function" && n.args[0].text != "el"

        /** A number in the tree: a negative one is a negation. */
        fun literal(d: Double): Expr = if (d < 0) Apply(Op.NEG, Num(plain(-d))) else Num(plain(d))

        /** A number as plain text: `0.5`, `60`. */
        fun plain(d: Double): String = if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toBigDecimal().stripTrailingZeros().toPlainString()

        fun traceStyle(t: Element?): String? {
            t ?: return null
            val parts = mutableListOf<String>()
            val method = t.attr("plotmethod")
            when {
                method.equals("Points", ignoreCase = true) -> parts += "line: none"
                t.attr("linepattern").equals("Dash", ignoreCase = true) -> parts += "line: dash"
                t.attr("linepattern").equals("Dot", ignoreCase = true) -> parts += "line: dot"
            }
            when (t.attr("symboltype").lowercase()) {
                "circle" -> parts += "marker: circle"
                "box", "square", "diamond", "triangle" -> parts += "marker: square"
            }
            COLOURS[t.attr("linecolor").lowercase()]?.let { parts += "color: \"$it\"" }
            return if (parts.isEmpty()) null else parts.joinToString(", ", "{ ", " }")
        }

        fun uses(n: RpnNode, name: String): Boolean = (n.type == "operand" && n.style == null && n.text == name) || n.args.any { uses(it, name) }

        fun number(f: Float): String = if (f == Math.rint(f.toDouble()).toFloat()) f.toInt().toString() else f.toString()

        /** A YAML scalar, quoted where it has to be. */
        fun yaml(s: String, flow: Boolean = false): String {
            val special = s.isEmpty() || s.first() in "[]{}-*&!|>'\"%@`,?#:" || ": " in s || " #" in s || s != s.trim() ||
                (flow && s.any { it in ",[]{}" })
            return if (special) "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else s
        }
    }

    /** The height a description's line takes above its math, in points. */
    private const val DESCRIPTION_LINE = 16f

    private val NUMBER = Regex("""(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?""")

    /** SMath's (.NET's) colour names, for the ones a plot commonly uses. */
    private val COLOURS = mapOf(
        "black" to "#000000", "blue" to "#0000ff", "red" to "#ff0000", "green" to "#008000", "orange" to "#ffa500",
        "purple" to "#800080", "gray" to "#808080", "grey" to "#808080", "dodgerblue" to "#1e90ff", "crimson" to "#dc143c",
        "darkgreen" to "#006400", "darkblue" to "#00008b", "darkred" to "#8b0000", "magenta" to "#ff00ff", "cyan" to "#00ffff",
        "brown" to "#a52a2a", "navy" to "#000080", "teal" to "#008080", "olive" to "#808000", "forestgreen" to "#228b22",
        "darkorange" to "#ff8c00", "goldenrod" to "#daa520", "steelblue" to "#4682b4", "limegreen" to "#32cd32",
        "seagreen" to "#2e8b57", "royalblue" to "#4169e1", "firebrick" to "#b22222", "indigo" to "#4b0082", "violet" to "#ee82ee",
        "deepskyblue" to "#00bfff", "darkviolet" to "#9400d3", "darkcyan" to "#008b8b", "tomato" to "#ff6347", "gold" to "#ffd700",
    )

    private fun Element.attr(name: String): String = getAttribute(name)

    private fun Element.elements(): List<Element> = childNodes.list().filterIsInstance<Element>()

    private fun Element.child(name: String): Element? = elements().firstOrNull { it.localName == name }

    private fun org.w3c.dom.NodeList.list(): List<Node> = (0 until length).map { item(it) }
}
