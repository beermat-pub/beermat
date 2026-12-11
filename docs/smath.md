# SMath Studio `.sm` import

> Status: **built** (2026-12-11, for 1.0.1): `beermat import file.sm` (module `smath`, `SmathImport`), and File → Open in the desktop app, which opens an `.sm` file converted as a new sheet to save as the `.bbm` beside it, listing what didn't come across, as for `.xmcd` ([xmcd.md](xmcd.md)). Open With, the VS Code extension's import command and its right-click on an `.sm` file do the same. Committed tests use a small synthetic fixture (`smath/src/test/resources/synthetic.sm`); a local-only test imports whatever is in `samples/smath/` (git-ignored).

Samples examined: nine worksheets from a public repository of engineering calculations and SMath plug-in examples (`defencedog/smath-devel`: two finished calculations in `calculations/`, seven plug-in examples), saved by SMath Studio 1.5 (`<?application progid="SMath Solver" version="1.5.0.9678"?>`). The repository has no licence of its own for the calculations ("the author's"), so they are kept local and never committed.

## The format, as found

- **XML**, namespace `http://smath.info/schemas/worksheet/1.0`, UTF-8 with a byte-order mark. It is read with DTDs and external entities refused, as `.xmcd` is.
- `<settings>`: `<calculation>` holds `<precision>` (decimal places shown, 4 by default), `<exponentialThreshold>`, `<trailingZeros>`; `<pageModel>` the paper, margins, header and footer; `<dependencies>` the plug-in assemblies the sheet uses (CoolProp, IF97, PsychroLib, …).
- `<regions type="content">` holds the sheet; `<regions type="header">` (and presumably `footer`) the page header's own regions.
- **A region** is `<region left top width height …>` holding one of:
  - `<math>`: `<input>` is the expression in **reverse Polish notation**, a flat list of `<e>` elements: `type="operand"` (a name, a number, `style="unit"` for a unit, `style="string"` for text), `type="operator" args="n"` (`:` for a definition, `+ - * / ^`, `≡` the boolean equals, `< > ≤ ≥ ≠`, unary `-`), `type="function" args="n"` (built-in or user functions, and the structural ones below), and `type="bracket"` (parentheses around the item before it). `<contract>` is the unit placeholder, `<result action="numeric">` the result last worked out (also RPN), `<description position="Top">` a caption above the math. `decimalPlaces` on `<math>` overrides the sheet's precision.
  - `<text>`: `<content>` of `<p>` paragraphs with `<span style="font-weight: bold">` and `<br />`.
  - `<xyplot>`: the X-Y plot (the JXCharts plug-in): `<title2d>`, `<xylabel>`, axes limits, a `<trace>` per curve (name, `isy2data`, line colour, pattern, symbol), and `<input>`, the items drawn.
  - `<area>` inside an outer region opens a collapsible area (`collapsed`, `<title>`); the regions after it, inside the same outer region, are its contents, at their own positions on the page; a region holding `<area terminator="true"/>` closes it.
- **Structural functions** in the RPN: `mat(cells…, rows, cols)` a matrix written **row by row**, `el(v, i)` and `el(M, i, j)` an element, `sys(items…, rows, cols)` a column of equations (or a plot's list of items), `line(items…, rows, cols)` a block of lines (a program, or several definitions in one region), `for(i, range, body)`, `for(start, condition, step, body)`, `while(condition, body)`, `if(condition, then, else)`, `range(a, b)` and `range(a, b, second)`, `vectorize(x)`, `eval(x)` (forces a numeric value), `col(M, j)`.
- **Names**: `.` in a name starts its subscript (`t.vec` is t with subscript vec, `P.fit(t)` a function); `_` is an ordinary character (`P_pred`), as are `'` and Greek letters.
- **Arrays count from 1**; there is no ORIGIN setting in the file.
- Results are in the unit shown: SI by default, or the placeholder's unit times whatever SMath couldn't fold into it (asked for `J`, a specific enthalpy shows as `80205.9 J·1/kg`, the `1/kg` in the result).

## Mapping

The RPN is rebuilt as a tree (a stack: operands push, an operator or function pops its `args`), then mapped onto Beermat's tree ([syntax.md](syntax.md)):

- **Statements**: `x : e` is `x := e`; with a `<result>`, `x := e = ?`; an expression with a result is `e = ? unit`. The unit placeholder is the `<contract>` times what the result kept beside it. A program definition that shows its value gets `x = ?` on the next line (a program's value can't be shown on its first line). `f(x) : …` is a function; `el(v, i) : …` an element. `action="symbolic"` is `e -> ?`.
- **A `line` at the top of a region** holding definitions becomes one statement per line in the same fence.
- **A loop at the top of a region** (`for`, `while`) changes the sheet's own variables in SMath. Beermat's programs are values, so it becomes a program defining the names it sets and ending with them: `s :=` … `s`, or `[a; b] :=` … `[a; b]` for several.
- **Programs**: `line` is a program; `:` inside it is `<-`; `for(i, range(a, b), body)` is `for i in a..b` (`range(a, b, s)` is `a, s..b`); the four-argument `for` is its start, then a `while` that steps at the end of its body; `if(c, then, else)` with lines in a branch is `if`/`otherwise` (`if(c, break, 0)`'s `0` only fills the slot, so it is left out); `break` and `continue` are themselves.
- **A program whose locals SMath keeps symbolic**: `a : diff(f(t), t)` where `t` has no value stays an expression in SMath, and `int(a, t, 0, 60)` then integrates it. Where a straight program differentiates by a name with no value, the locals are put into the last line: `int(diff(f(t), t), t, 0 s, 60 s)`, which Beermat works out numerically.
- **Expressions**: the operators map one to one (`≡` is `==`); `bracket` is parentheses; `mat` a matrix; `el` an index; `sys` a column matrix; `vectorize` is `vec`; `eval(x)` is just x; `col(M, j)` is `M^<j>`; `transpose` is `^T`; `det` is `|M|`; `var2str` is `num2str`; `substr(s, m[, n])` counts from 0 here (`substr(s, m - 1, …)`, the two-argument form running to the end); `nthroot(x, n)`, `diff(f, x)`, `int(f, x, a, b)`, `sum(f, i, a, b)`, `if`, `augment`, `stack`, `length`, `rows`, `cols`, `concat`, `num2str`, `reverse`, `time` and the usual functions keep their names; anything else keeps its name and is reported by Beermat if it doesn't exist.
- **A range as a value** is a vector in SMath; here a range is only a definition's or loop's, so it becomes `linspace(a, b, …)` with the same values.
- **`FindRoot(f ≡ g, x ≡ guess)`** is a program that sets the guess and calls `root(f - g, x)`. Several equations (a `sys`) are kept as written (not yet).
- **`at(f(t), a)`** is `f(a)`, and `at(f(t), a, b)` is `f(b) - f(a)` (only for a function of one variable called on it).
- **Names**: `a.b` is `a_b`; a name with `_` keeps it and is written in backticks in the text (`` `P_pred` ``, drawn as P_pred), so `t.x` and `t_x` stay two names, as in SMath.
- **Units** keep their names (SMath's and Beermat's agree on those met: `m`, `kg`, `s`, `sec`, `hr`, `day`, `K`, `Pa`, `MPa`, `bar`, `J`, `W`, `N`, `L`, `mol`, `%`, `Gy`); `g` (the gram) is Beermat's `\rm g`, `°` is `deg`, and SMath's molar gas constant `R.m` (written as a unit) is put in as its value, `8.3144598 J/(mol*K)` † (CODATA 2014, the value SMath 1.5 is believed to use). A number times units is written as Beermat writes units: `287 J/(kg*K)`.
- **Settings**: `origin: 1` always; `<precision>` is `result.decimals`, `<exponentialThreshold>` `result.exponential_threshold`, `<trailingZeros>` `result.trailing_zeros`; a region's own `decimalPlaces` is its `decimals=` attribute.
- **Positions**: `left` and `top` are kept as they are, as for `.xmcd`. Regions are taken top to bottom, then left to right, SMath's order.
- **Text** regions become Markdown: a bold paragraph or span is `**…**`, italic `*…*`, each paragraph and line break a paragraph of its own. A math region's description becomes a text region just above it, and the math moves down by its lines.
- **Areas** become Beermat areas (`<!-- #a1 area … collapsed -->` … `<!-- /area -->`) with their title, collapsed or not.
- **X-Y plots** become ```` ```plot ```` regions ([plots.md](plots.md)): the title, the axis labels, and a trace per item with its name, its side (`axis: right`), colour, dotted or dashed line and markers. A matrix item draws its first column against its second: the plot runs `row = 1, 2..rows(M)`, with `x: M[row, 1]`, `y: M[row, 2]`. A function defined in the plot (`f(t) : …`) goes in a math region just above it and is drawn over the x axis's range (as a parametric trace at evenly spaced points when the plot has data too); an expression in `x`, where the sheet has no `x`, likewise. The axes' limits are not kept (the range fits the data).

## Checking the import

The local test (`SmathSamplesTest`) imports every sample, checks that the text parses back, evaluates it, and compares each result the file saved with Beermat's, to the digits shown. Many samples call functions from SMath plug-ins (CoolProp, IF97 steam tables, PsychroLib, Phreeqc, SwarmFit, Optim), which Beermat doesn't have; a second pass pins each such statement to the result the file saved (as the `.xmcd` survey pins random numbers), so what follows it can be compared too, within 1% (the pinned values are rounded as shown).

On 2026-12-11, over the nine samples: every sheet imports and every statement parses back (590 statements). As imported, 212 statements evaluate without an error, and 12 of the 12 saved results among them agree; the other 212 saved results sit below a missing plug-in function. With the 149 plug-in results pinned, 68 of 75 saved results agree and none differs; the 7 left (and 118 statements) still need a plug-in function whose call has no saved result (`T_pred := swarmfit_predict(…)`, or one inside a user function).

## Known gaps

- **Plug-in functions** (CoolProp, IF97, PsychroLib, Phreeqc, SwarmFit, Optim and others) aren't in Beermat: they import as calls and show "is not defined". Their values could come from Python functions ([symbolic.md](symbolic.md#python-functions-in-a-sheet)) in the sheet's own `.py` file.
- **`strrep`** (string replace) has no Beermat function yet.
- **Symbolic use of unbound names** beyond the `diff` case above (an expression in names with no value, as the Optim examples use for their equations) shows "is not defined".
- **`FindRoot` on several equations** (`sys`) is kept as written; a solve block would do it.
- **Plot axes' limits**, scales and a second x axis are not kept; 3D and polar plots, pictures and other plug-in regions become a note.
- **The page header's and footer's regions** are not imported (a warning says so).
- **Positions**: a description above the math is drawn as a separate text region, which may sit closer to the math than in SMath.

## Still needed

- More samples: older SMath versions (other namespaces), 2D plots other than the X-Y plot, pictures, and sheets with imaginary numbers, solve blocks (`Given`?) and user units, to check the guesses above (†).
