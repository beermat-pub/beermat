---
title: Open SMath Studio files
description: Convert SMath Studio .sm worksheets to Beermat worksheets, and what to check afterwards.
---

Beermat imports SMath Studio worksheets (`.sm` files). The import makes a new `.bbm` file and leaves the original as it was.

## Open one

**File → Open…** and choose the `.sm` file. It opens converted, as a new sheet, and Beermat lists anything it couldn't bring across. **Save** keeps it as a `.bbm` file of the same name beside the original (if there is one already, Beermat asks where to save).

## Convert from a terminal

With the [`beermat` command](../../start/install/#the-beermat-command):

```text
beermat import pump-test.sm
```

This writes `pump-test.bbm` beside it (or choose the name with `--out other.bbm`), and lists anything it couldn't bring across.

## What comes across

- Math, with units and the unit each result was shown in. Names keep their characters: `t.vec` becomes t with the subscript vec, and a name such as `P_pred` keeps its underscore.
- Text, with bold and italic, and the descriptions above math.
- Programs (`line`, `for`, `while`, `if`, `break`), matrices, element access, functions, sums, integrals and derivatives.
- Arrays count from 1, as they did.
- Areas, collapsed or not.
- X-Y plots, with their title, labels, curves, colours and second y axis.

## What to check

After importing, run [`beermat check`](../../reference/command-line/) on the new file, or look for red errors on the page:

- **Functions from SMath plug-ins** (such as CoolProp, steam tables or psychrometrics) aren't in Beermat; they show as not defined. A [Python function](../python/) can stand in for one.
- **A loop at the top of a region** that changed the sheet's variables becomes a program that defines them.
- **A range used as a value** becomes a vector from `linspace`, with the same values.
- **Plots** fit their axes to the data; set limits again where you need them.
- **The page header's regions** aren't imported.
