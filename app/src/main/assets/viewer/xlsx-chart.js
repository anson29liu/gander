/*
 * An Excel chart, drawn as SVG where the workbook anchors it.
 *
 * The chart part (xl/charts/*.xml) is read for what it says: its type, title,
 * series names, categories and values, colours and data labels. Values come
 * from the caches Excel writes beside each reference (numCache/strCache), so
 * a chart draws as Excel last calculated it; a file whose charts carry no
 * cache, as openpyxl writes them, has its references read from the cells
 * instead, through the resolver xlsx.js hands in. Nothing is fetched and no
 * library is involved: the SVG is built with DOM calls, its text as text, and
 * its look from the page's stylesheet, so the viewer's policy is untouched.
 *
 * Drawn: bar and column charts (grouped, stacked and percent-stacked), line,
 * pie, doughnut and scatter, and a bar chart with a line over it. Anything
 * else (radar, area, bubble, surface, stock...) is left to the box that says
 * so, in words, where it would have been.
 */

/* The chart types drawn, and the words for the ones that are not */
var VW_CHART_TYPES = {
  barChart: "bar", lineChart: "line", pieChart: "pie",
  doughnutChart: "doughnut", scatterChart: "scatter"
};
var VW_CHART_NAMES = {
  barChart: "長條圖", lineChart: "折線圖", pieChart: "圓餅圖",
  doughnutChart: "環圈圖", scatterChart: "散佈圖", areaChart: "區域圖",
  radarChart: "雷達圖", bubbleChart: "泡泡圖", surfaceChart: "曲面圖",
  stockChart: "股價圖", ofPieChart: "子母圓餅圖"
};

/*
 * Bounds on what a chart part may ask the page to hold and draw. A chart
 * part is file content, not trusted input: a cache point's idx was once
 * used straight as an array index, so idx="99999999" asked for an array
 * (and a gap-filling loop) of that size. Anything past these bounds is
 * not drawn at all; the sheet shows the box that says the chart was too
 * large to draw safely, where the chart would have been. The idx and
 * per-run bounds match Sheet.chartRef's 10,000-cell reference bound.
 */
var VW_CHART_MAX_IDX = 10000;
var VW_CHART_MAX_PT = 10000;
var VW_CHART_MAX_TOTAL_PT = 50000;
var VW_CHART_MAX_SER = 100;
var VW_CHART_MAX_PLOTS = 10;
var VW_CHART_MAX_SVG = 20000;
/*
 * The part itself, before any of it is read into a model: its size as it came
 * out of the package, how many elements it holds and how deep they nest, and
 * how much chart XML one workbook may carry in all, in parts and in bytes.
 * A real chart part is tens of kilobytes, a few thousand elements, a dozen
 * levels deep; these bounds are far past that and far short of what would
 * stall the page. A part past them is not parsed at all: its chart is the
 * oversized box, and the workbook's other charts still draw.
 */
var VW_CHART_MAX_XML_BYTES = 4 * 1024 * 1024;
var VW_CHART_MAX_XML_TOTAL_BYTES = 16 * 1024 * 1024;
var VW_CHART_MAX_XML_NODES = 250000;
var VW_CHART_MAX_XML_DEPTH = 64;
var VW_CHART_MAX_CHARTS = 100;

/*
 * Whether one chart part's XML is within the bounds above, counted in one
 * pass over the text as it is scanned: elements and nesting depth accumulate
 * as each tag is met and the scan stops the moment a bound is passed, so
 * nothing is first built into a list of the part's elements. [bytes] is the
 * part's size out of the package where the caller has it, else the text's
 * length stands in. Comments, processing instructions, declarations and
 * CDATA are stepped over, and a ">" inside a quoted attribute value does not
 * end a tag. Malformed nesting is not judged here beyond depth never going
 * below nought; the readers that follow already cope with it by finding
 * nothing.
 */
function vwChartXmlWithinLimits(xml, bytes) {
  if (!xml) return false;
  if ((bytes === undefined || bytes === null ? xml.length : bytes) >
      VW_CHART_MAX_XML_BYTES) return false;
  var nodes = 0, depth = 0, at = 0, length = xml.length;
  while (at < length) {
    var open = xml.indexOf("<", at);
    if (open < 0) break;
    if (xml.startsWith("<!--", open)) {
      var commentEnd = xml.indexOf("-->", open + 4);
      if (commentEnd < 0) return false;
      at = commentEnd + 3;
      continue;
    }
    if (xml.startsWith("<![CDATA[", open)) {
      var cdataEnd = xml.indexOf("]]>", open + 9);
      if (cdataEnd < 0) return false;
      at = cdataEnd + 3;
      continue;
    }
    var i = open + 1, quote = null;
    while (i < length) {
      var ch = xml.charAt(i);
      if (quote) {
        if (ch === quote) quote = null;
      } else if (ch === '"' || ch === "'") {
        quote = ch;
      } else if (ch === ">") {
        break;
      }
      i++;
    }
    if (i >= length) return false;
    var tag = xml.slice(open + 1, i);
    at = i + 1;
    if (!tag || tag.charAt(0) === "?" || tag.charAt(0) === "!") continue;
    if (tag.charAt(0) === "/") {
      if (depth > 0) depth--;
      continue;
    }
    nodes++;
    if (nodes > VW_CHART_MAX_XML_NODES) return false;
    if (tag.charAt(tag.length - 1) !== "/") {
      depth++;
      if (depth > VW_CHART_MAX_XML_DEPTH) return false;
    }
  }
  return true;
}

/* Office's accent colours, for a series that names none of its own */
var VW_CHART_PALETTE = ["4472C4", "ED7D31", "A5A5A5", "FFC000", "5B9BD5",
  "70AD47", "264478", "9E480E", "636363", "997300", "255E91", "43682B"];

/* A colour element (srgbClr, sysClr or schemeClr) as hex, or null */
function vwChartColour(xml, theme) {
  if (!xml) return null;
  var m = /<(?:[\w.-]+:)?srgbClr\b[^>]*?\bval\s*=\s*["']([0-9A-Fa-f]{6})["']/.exec(xml) ||
    /<(?:[\w.-]+:)?sysClr\b[^>]*?\blastClr\s*=\s*["']([0-9A-Fa-f]{6})["']/.exec(xml);
  var hex = m ? m[1].toUpperCase() : null;
  if (!hex) {
    var scheme = /<(?:[\w.-]+:)?schemeClr\b[^>]*?\bval\s*=\s*["'](\w+)["']/.exec(xml);
    if (scheme && theme) {
      var at = VW_XL_SCHEME.indexOf(scheme[1]);
      if (at >= 0) hex = theme[at];
    }
  }
  if (!hex) return null;
  var tint = /<(?:[\w.-]+:)?tint\b[^>]*?\bval\s*=\s*["'](-?\d+)["']/.exec(xml);
  if (tint) return vwTint(hex, Math.max(-1, Math.min(1, +tint[1] / 100000)));
  var lumOff = /<(?:[\w.-]+:)?lumOff\b[^>]*?\bval\s*=\s*["'](\d+)["']/.exec(xml);
  if (lumOff) return vwTint(hex, Math.min(1, +lumOff[1] / 100000));
  var lumMod = /<(?:[\w.-]+:)?lumMod\b[^>]*?\bval\s*=\s*["'](\d+)["']/.exec(xml);
  if (lumMod) return vwTint(hex, -Math.min(1, 1 - +lumMod[1] / 100000));
  return hex;
}

/* The solid fill colour inside a spPr, or null where it sets none */
function vwChartFill(spPr, theme) {
  if (!spPr) return null;
  var fill = vwXmlFirst(spPr, "solidFill");
  return fill ? vwChartColour(fill[1], theme) : null;
}

/* The line colour inside a spPr, or null */
function vwChartLineColour(spPr, theme) {
  if (!spPr) return null;
  var line = vwXmlFirst(spPr, "ln");
  return line ? vwChartFill(line[1], theme) : null;
}

/*
 * One referenced run of values as the chart part holds it: the cache Excel
 * wrote, if any, and the reference, for the cells to answer where there is
 * no cache. Numbers stay numbers, text stays text, a gap is null.
 */
function vwChartRun(xml, numeric, budget) {
  if (!xml) return null;
  var lit = vwXmlFirst(xml, numeric ? "numLit" : "strLit") || vwXmlFirst(xml, "numLit") ||
    vwXmlFirst(xml, "strLit");
  var cache = vwXmlFirst(xml, "numCache") || vwXmlFirst(xml, "strCache");
  var ref = vwXmlFirst(xml, "f");
  var body = lit ? lit[1] : cache ? cache[1] : null;
  var values = null;
  if (body !== null) {
    values = [];
    // Counted as each point is met, against what is left of the chart's
    // budget, and the scan stops at the first point past it: a cache of a
    // million points is never first gathered into a list to be measured.
    var room = budget ?
      Math.min(VW_CHART_MAX_PT, VW_CHART_MAX_TOTAL_PT - budget.pt) : VW_CHART_MAX_PT;
    var seen = 0;
    vwXmlEach(body, "pt", 0, function (pt, order) {
      seen++;
      if (seen > room) {
        if (budget) budget.oversized = true;
        return false;
      }
      var raw = vwXmlAttr(pt[0], "idx");
      var at = raw === null ? order : (/^\d{1,6}$/.test(raw) ? +raw : NaN);
      if (!(at >= 0 && at <= VW_CHART_MAX_IDX)) {
        // An idx outside the bound is not an index into anything: the
        // chart is too large to draw safely, and no array is sized by it
        if (budget) budget.oversized = true;
        return false;
      }
      var v = vwXmlFirst(pt[1], "v");
      var text = v ? vwXmlUnescape(v[1]) : "";
      values[at] = numeric ? (text === "" ? null : +text) : text;
      return true;
    });
    if (budget) budget.pt += Math.min(seen, Math.max(room, 0));
    if (budget && budget.oversized) {
      values = [];
    } else {
      for (var i = 0; i < values.length; i++) if (values[i] === undefined) values[i] = null;
    }
  }
  return { values: values, ref: ref ? vwXmlUnescape(ref[1]) : null };
}

/* A series name or title: literal text, a cached reference, or a reference */
function vwChartText(xml, budget) {
  if (!xml) return null;
  var rich = vwXmlFirst(xml, "rich");
  if (rich) return { text: vwDrawnText(rich[1]), ref: null };
  var run = vwChartRun(xml, false, budget);
  if (run && run.values && run.values.length) return { text: String(run.values[0]), ref: null };
  var v = vwXmlFirst(xml, "v");
  if (v) return { text: vwXmlUnescape(v[1]), ref: null };
  return run && run.ref ? { text: null, ref: run.ref } : null;
}

/* One series of a chart */
function vwChartSeries(ser, theme, scatter, budget) {
  var tx = vwXmlFirst(ser, "tx");
  var spPr = vwXmlFirst(ser, "spPr");
  var marker = vwXmlFirst(ser, "marker");
  var symbol = marker ? vwXmlFirst(marker[1], "symbol") : null;
  var out = {
    name: tx ? vwChartText(tx[1], budget) : null,
    cats: null, vals: null, xs: null,
    fill: vwChartFill(spPr && spPr[1], theme),
    line: vwChartLineColour(spPr && spPr[1], theme),
    marker: symbol ? vwXmlAttr(symbol[0], "val") : null,
    markerFill: marker ? vwChartFill(marker[1], theme) : null,
    points: {}
  };
  var dRoom = budget ?
    Math.min(VW_CHART_MAX_PT, VW_CHART_MAX_TOTAL_PT - budget.pt) : VW_CHART_MAX_PT;
  var dSeen = 0;
  vwXmlEach(ser, "dPt", 0, function (dPt) {
    dSeen++;
    if (dSeen > dRoom) {
      if (budget) budget.oversized = true;
      return false;
    }
    var idx = vwXmlFirst(dPt[1], "idx");
    var raw = idx ? vwXmlAttr(idx[0], "val") : null;
    var at = raw !== null && /^\d{1,6}$/.test(raw) ? +raw : NaN;
    if (!(at >= 0 && at <= VW_CHART_MAX_IDX)) {
      if (budget) budget.oversized = true;
      return false;
    }
    var own = vwXmlFirst(dPt[1], "spPr");
    var colour = vwChartFill(own && own[1], theme);
    if (colour) out.points[at] = colour;
    return true;
  });
  if (budget) budget.pt += Math.min(dSeen, Math.max(dRoom, 0));
  if (scatter) {
    var xVal = vwXmlFirst(ser, "xVal"), yVal = vwXmlFirst(ser, "yVal");
    out.xs = xVal ? vwChartRun(xVal[1], true, budget) : null;
    out.vals = yVal ? vwChartRun(yVal[1], true, budget) : null;
  } else {
    var cat = vwXmlFirst(ser, "cat"), val = vwXmlFirst(ser, "val");
    out.cats = cat ? vwChartRun(cat[1], false, budget) : null;
    out.vals = val ? vwChartRun(val[1], true, budget) : null;
  }
  return out;
}

/* A switch inside a dLbls, as Excel writes it */
function vwChartLabelFlag(dLbls, name) {
  if (!dLbls) return false;
  var el = vwXmlFirst(dLbls, name);
  return !!el && !/^(0|false)$/i.test(vwXmlAttr(el[0], "val") || "");
}

/*
 * A chart part read into what the drawing needs, or { unsupported: name }
 * where its type is not one Gander draws. Series values may still be
 * references; vwChartResolve answers those from the cells.
 */
function vwParseChart(xml, theme, bytes) {
  if (!xml) return null;
  if (!vwChartXmlWithinLimits(xml, bytes)) {
    return { plots: [], unsupported: null, oversized: true };
  }
  var chart = vwXmlFirst(xml, "chart");
  if (!chart) return null;
  var body = chart[1];
  var plot = vwXmlFirst(body, "plotArea");
  if (!plot) return null;
  var head = body.split(/<(?:[\w.-]+:)?plotArea[\s>]/)[0];
  var budget = { pt: 0, oversized: false };
  var titleEl = vwXmlFirst(head, "title");
  var model = {
    title: titleEl ? vwChartText(titleEl[1], budget) : null,
    plots: [], legend: null, valMin: null, valMax: null,
    catTitle: null, valTitle: null, labels: null, unsupported: null,
    oversized: false
  };
  var plotCount = 0, serCount = 0;
  var legend = vwXmlFirst(body, "legend");
  if (legend) {
    var pos = vwXmlFirst(legend[1], "legendPos");
    model.legend = pos ? vwXmlAttr(pos[0], "val") || "r" : "r";
  }
  Object.keys(VW_CHART_NAMES).forEach(function (tag) {
    vwXmlEach(plot[1], tag, 0, function (found) {
      plotCount++;
      if (plotCount > VW_CHART_MAX_PLOTS) budget.oversized = true;
      if (budget.oversized) return false;
      var kind = VW_CHART_TYPES[tag];
      if (!kind) {
        if (!model.unsupported) model.unsupported = VW_CHART_NAMES[tag];
        return true;
      }
      var inner = found[1];
      var barDir = vwXmlFirst(inner, "barDir");
      var grouping = vwXmlFirst(inner, "grouping");
      var hole = vwXmlFirst(inner, "holeSize");
      var firstSlice = vwXmlFirst(inner, "firstSliceAng");
      var style = vwXmlFirst(inner, "scatterStyle");
      var dLbls = vwXmlFirst(inner, "dLbls");
      var vary = vwXmlFirst(inner, "varyColors");
      var series = [];
      vwXmlEach(inner, "ser", 0, function (ser) {
        serCount++;
        if (serCount > VW_CHART_MAX_SER) {
          budget.oversized = true;
          return false;
        }
        series.push(vwChartSeries(ser[1], theme, kind === "scatter", budget));
        return !budget.oversized;
      });
      model.plots.push({
        kind: kind,
        horizontal: !!(barDir && vwXmlAttr(barDir[0], "val") === "bar"),
        grouping: grouping ? vwXmlAttr(grouping[0], "val") || "clustered" : "clustered",
        hole: hole ? Math.max(0, Math.min(90, +vwXmlAttr(hole[0], "val") || 50)) : 50,
        firstSlice: firstSlice ? +vwXmlAttr(firstSlice[0], "val") || 0 : 0,
        scatterStyle: style ? vwXmlAttr(style[0], "val") || "" : "",
        varyColors: !vary || !/^(0|false)$/i.test(vwXmlAttr(vary[0], "val") || ""),
        labels: dLbls ? {
          val: vwChartLabelFlag(dLbls[1], "showVal"),
          cat: vwChartLabelFlag(dLbls[1], "showCatName"),
          ser: vwChartLabelFlag(dLbls[1], "showSerName"),
          percent: vwChartLabelFlag(dLbls[1], "showPercent")
        } : null,
        series: series
      });
      return !budget.oversized;
    });
  });
  ["catAx", "valAx"].forEach(function (tag) {
    var axisCount = 0;
    vwXmlEach(plot[1], tag, 0, function (ax) {
      axisCount++;
      if (axisCount > VW_CHART_MAX_PLOTS) {
        budget.oversized = true;
        return false;
      }
      var axTitle = vwXmlFirst(ax[1], "title");
      if (axTitle) {
        var text = vwChartText(axTitle[1], budget);
        if (tag === "catAx" && !model.catTitle) model.catTitle = text;
        if (tag === "valAx" && !model.valTitle) model.valTitle = text;
      }
      if (tag === "valAx") {
        var scaling = vwXmlFirst(ax[1], "scaling");
        if (scaling) {
          var min = vwXmlFirst(scaling[1], "min"), max = vwXmlFirst(scaling[1], "max");
          if (min && model.valMin === null) model.valMin = +vwXmlAttr(min[0], "val");
          if (max && model.valMax === null) model.valMax = +vwXmlAttr(max[0], "val");
        }
      }
      return true;
    });
  });
  model.oversized = budget.oversized;
  if (!model.plots.length) return model.unsupported || model.oversized ? model : null;
  // A pie, doughnut or scatter stands alone; bars and lines may share a plot
  var alone = model.plots.filter(function (p) {
    return p.kind === "pie" || p.kind === "doughnut" || p.kind === "scatter";
  });
  if (alone.length) model.plots = [alone[0]];
  return model;
}

/*
 * How many SVG elements drawing [model] would make, counted generously:
 * every bar, slice, marker, polyline and data label (with its leader line),
 * every category label, every legend entry's swatch and text, the gridlines
 * and tick labels of both axes, the zero line, and the titles. A pie's
 * legend lists its categories, so it grows with the slices and is counted
 * with them; leaving it out once let a pie draw well past the bound. Counted
 * before anything is drawn, from the resolved values where they are there
 * and the caches where they are not. The drawing itself also counts, and
 * stops at the same bound (see vwSvg), so an undercount here cannot put more
 * than VW_CHART_MAX_SVG elements in the page.
 */
function vwChartSvgEstimate(model) {
  // The svg, its ground, the chart title and the two axis titles
  var total = 8, cats = 0, seriesTotal = 0;
  var first = model.plots[0];
  model.plots.forEach(function (plot) {
    plot.series.forEach(function (ser) {
      seriesTotal++;
      var values = ser.values || (ser.vals && ser.vals.values) || [];
      var catValues = ser.catValues || (ser.cats && ser.cats.values) || [];
      var xValues = ser.xValues || (ser.xs && ser.xs.values) || [];
      var points = Math.max(values.length, xValues.length);
      cats = Math.max(cats, values.length, catValues.length);
      if (plot.kind === "pie" || plot.kind === "doughnut") {
        // A slice apiece, and a leader line and label where labels are asked
        total += points;
        if (plot.labels && (plot.labels.val || plot.labels.cat ||
            plot.labels.percent || plot.labels.ser)) total += points * 2;
      } else if (plot.kind === "scatter") {
        // A marker apiece and the joining line
        total += points + 1;
      } else if (plot.kind === "line") {
        // The polyline, a marker apiece where a symbol is named, labels
        total += points + 1;
        if (ser.marker && ser.marker !== "none") total += points;
        if (plot.labels && plot.labels.val) total += points;
      } else {
        // A bar apiece, and its value label where labels are asked
        total += points;
        if (plot.labels && plot.labels.val) total += points;
      }
    });
  });
  if (first && (first.kind === "pie" || first.kind === "doughnut")) {
    // The legend lists the first series' categories: swatch and text apiece
    if (model.legend !== null && first.series[0]) {
      var ser = first.series[0];
      var values = ser.values || (ser.vals && ser.vals.values) || [];
      total += values.length * 2;
    }
  } else if (first && first.kind === "scatter") {
    // Gridlines and tick labels on both axes (ticks are capped at 20)
    total += 20 * 2 + 20;
    if (model.legend !== null && seriesTotal > 1) total += seriesTotal * 2;
  } else {
    // Category labels, gridlines with their tick labels, the zero line,
    // and the legend's swatch and text for each series
    total += cats + 20 * 2 + 1;
    if (model.legend !== null && seriesTotal > 1) total += seriesTotal * 2;
  }
  return total;
}

/* Whether a parsed chart is one Gander draws, within the bounds above */
function vwChartDrawable(model) {
  if (!model || !model.plots || !model.plots.length ||
      !model.plots.some(function (p) { return p.series.length; })) return false;
  if (model.oversized) return false;
  if (vwChartSvgEstimate(model) > VW_CHART_MAX_SVG) {
    model.oversized = true;
    return false;
  }
  return true;
}

/*
 * References answered from the cells: [resolve] takes a reference such as
 * 'Sheet 1'!$B$2:$B$5 and how many values may be taken, and gives its values
 * in order, or null. Cached values
 * are left as Excel wrote them. A series name with no text becomes its
 * number, as Excel labels an unnamed series.
 */
function vwChartResolve(model, resolve) {
  var held = 0;
  function run(r, numeric) {
    if (!r) return [];
    if (r.values) {
      held += r.values.length;
      if (held > VW_CHART_MAX_TOTAL_PT) model.oversized = true;
      return r.values;
    }
    // The reference is answered against what is left of the chart's budget,
    // so the resolver is never asked for more values than may be held, and
    // a resolver that hands back more anyway is cut to the budget and the
    // chart marked oversized rather than the excess kept.
    var room = Math.min(VW_CHART_MAX_PT, VW_CHART_MAX_TOTAL_PT - held);
    if (room <= 0) {
      model.oversized = true;
      return [];
    }
    var got = r.ref && resolve ? resolve(r.ref, room) : null;
    if (!got) return [];
    if (got.length > room) {
      model.oversized = true;
      got = got.slice(0, room);
    }
    held += got.length;
    return got.map(function (v) {
      if (v === null || v === undefined || v === "") return numeric ? null : "";
      return numeric ? (typeof v === "number" ? v : +v) : String(v);
    });
  }
  function text(t) {
    if (!t) return "";
    if (t.text !== null && t.text !== undefined) return t.text;
    var got = t.ref && resolve ? resolve(t.ref, 1) : null;
    return got && got.length && got[0] !== null && got[0] !== undefined ? String(got[0]) : "";
  }
  model.titleText = text(model.title);
  model.catTitleText = text(model.catTitle);
  model.valTitleText = text(model.valTitle);
  var number = 0;
  model.plots.forEach(function (plot) {
    plot.series.forEach(function (ser) {
      number++;
      ser.nameText = text(ser.name) || ("系列 " + number);
      if (model.oversized) {
        ser.catValues = [];
        ser.values = [];
        ser.xValues = [];
        return;
      }
      ser.catValues = run(ser.cats, false);
      ser.values = run(ser.vals, true);
      ser.xValues = run(ser.xs, true);
    });
  });
  return model;
}

/* A number as a chart labels it: grouped, and no longer than it needs to be */
function vwChartNumber(v) {
  if (v === null || v === undefined || !isFinite(v)) return "";
  var rounded = Math.abs(v) >= 1000 || v === Math.round(v) ? Math.round(v) :
    Math.round(v * 100) / 100;
  var parts = String(rounded).split(".");
  parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, ",");
  return parts.join(".");
}

/* Axis ticks from [min] to [max] in round steps, about [want] of them */
function vwChartTicks(min, max, want) {
  if (!(max > min)) max = min + 1;
  var span = max - min;
  var step = Math.pow(10, Math.floor(Math.log(span / want) / Math.LN10));
  [1, 2, 2.5, 5, 10].forEach(function (m) {
    if (span / (step * m) <= want * 1.4 && span / (step * m) >= want * 0.5) step *= m;
  });
  var first = Math.ceil(min / step) * step, ticks = [];
  for (var v = first; v <= max + step / 1000 && ticks.length < 20; v += step) {
    ticks.push(Math.round(v / step) * step);
  }
  return { step: step, ticks: ticks, min: Math.min(min, first - step), max: max };
}

var VW_SVG = "http://www.w3.org/2000/svg";

/*
 * One chart drawing's element counter, made fresh in vwChartElement and
 * threaded through the drawing helpers, so a drawing's count is its own
 * even if drawings ever nest or interleave. vwChartSvgEstimate counts
 * before drawing; this counts during it, as the hard bound: the element
 * past VW_CHART_MAX_SVG is never created, the drawing is abandoned and
 * the chart becomes the oversized box instead.
 */
function vwSvg(count, tag, attrs, text) {
  count.made++;
  if (count.made > VW_CHART_MAX_SVG) {
    var over = new Error("chart svg element bound");
    over.vwChartOversized = true;
    throw over;
  }
  var el = document.createElementNS(VW_SVG, tag);
  Object.keys(attrs || {}).forEach(function (name) {
    el.setAttribute(name, attrs[name]);
  });
  if (text !== undefined && text !== null) el.textContent = text;
  return el;
}

/* Text cut to [room] px at about [px] a character, with an ellipsis where it was cut */
function vwChartCut(text, room, px) {
  var most = Math.max(1, Math.floor(room / px));
  return text.length > most ? text.slice(0, Math.max(1, most - 1)) + "…" : text;
}

/*
 * The chart as an SVG element [width] by [height], the size its anchor gives
 * it. It scales with that box as the sheet zooms, as a picture does. Colours
 * a series names are presentation attributes; everything else, the ground,
 * the ink and the gridlines among them, is the stylesheet's, so night mode
 * is a matter of the page's class and no inline style is written here.
 */
function vwChartElement(model, width, height) {
  try {
    return vwChartDraw(model, width, height, { made: 0 });
  } catch (e) {
    if (e && e.vwChartOversized) {
      model.oversized = true;
      return null;
    }
    throw e;
  }
}

function vwChartDraw(model, width, height, count) {
  var svg = vwSvg(count, "svg", {
    "class": "vw-chart", viewBox: "0 0 " + width + " " + height,
    preserveAspectRatio: "none", role: "img"
  });
  svg.appendChild(vwSvg(count, "rect", {
    "class": "vw-chart-bg", x: 0, y: 0, width: width, height: height
  }));
  var plot = model.plots[0];
  var top = 6, bottom = height - 6, left = 8, right = width - 8;
  if (model.titleText) {
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-title", x: width / 2, y: top + 13, "text-anchor": "middle"
    }, vwChartCut(model.titleText, width - 16, 8)));
    top += 24;
  }
  var legendNames = vwChartLegendNames(model);
  if (legendNames.length && model.legend !== null) {
    var atRight = model.legend === "r" || model.legend === "l";
    if (atRight) {
      var legendW = Math.min(150, Math.max(64, width * 0.32));
      vwChartLegend(svg, legendNames, model.legend === "l" ? left : right - legendW,
        top, legendW, bottom - top, false, count);
      if (model.legend === "l") left += legendW; else right -= legendW;
    } else {
      var legendH = vwChartLegend(svg, legendNames, left,
        model.legend === "t" ? top : bottom - 20, right - left, 20, true, count);
      if (model.legend === "t") top += legendH; else bottom -= legendH;
    }
  }
  var box = { x: left, y: top, w: Math.max(10, right - left), h: Math.max(10, bottom - top) };
  if (plot.kind === "pie" || plot.kind === "doughnut") {
    vwChartPie(svg, model, plot, box, count);
  } else if (plot.kind === "scatter") {
    vwChartScatter(svg, model, plot, box, count);
  } else {
    vwChartCartesian(svg, model, box, count);
  }
  return svg;
}

/* What the legend lists: series names, or a pie's categories */
function vwChartLegendNames(model) {
  var plot = model.plots[0];
  if (plot.kind === "pie" || plot.kind === "doughnut") {
    var ser = plot.series[0];
    if (!ser) return [];
    return ser.values.map(function (v, i) {
      return {
        name: ser.catValues[i] !== undefined && ser.catValues[i] !== "" ?
          String(ser.catValues[i]) : ("項目 " + (i + 1)),
        colour: vwChartPointColour(plot, ser, 0, i)
      };
    }).filter(function (entry, i) { return ser.values[i] !== null; });
  }
  var names = [], at = 0;
  model.plots.forEach(function (p) {
    p.series.forEach(function (ser) {
      names.push({ name: ser.nameText, colour: vwChartSeriesColour(p, ser, at) });
      at++;
    });
  });
  return names.length > 1 ? names : [];
}

function vwChartSeriesColour(plot, ser, at) {
  return ser.fill || ser.line || VW_CHART_PALETTE[at % VW_CHART_PALETTE.length];
}

function vwChartPointColour(plot, ser, seriesAt, pointAt) {
  if (ser.points[pointAt]) return ser.points[pointAt];
  if ((plot.kind === "pie" || plot.kind === "doughnut") && plot.varyColors) {
    return VW_CHART_PALETTE[pointAt % VW_CHART_PALETTE.length];
  }
  return vwChartSeriesColour(plot, ser, seriesAt);
}

/* The legend, down the side or along the foot; answers the height it took */
function vwChartLegend(svg, names, x, y, w, h, along, count) {
  var rowH = 16, cx = x, cy = y, used = rowH;
  names.forEach(function (entry) {
    var textW = Math.min(w - 18, entry.name.length * 11 + 8);
    if (along && cx + 18 + textW > x + w && cx > x) {
      cx = x;
      cy += rowH;
      used += rowH;
    }
    if (!along && cy + rowH > y + h) return;
    svg.appendChild(vwSvg(count, "rect", {
      x: cx + 2, y: cy + 3, width: 10, height: 10, fill: "#" + entry.colour
    }));
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-legend", x: cx + 16, y: cy + 12
    }, vwChartCut(entry.name, (along ? textW : w - 18), 6.5)));
    if (along) cx += 22 + textW; else cy += rowH;
  });
  return used;
}

/* Bar, column and line plots on shared category and value axes */
function vwChartCartesian(svg, model, box, count) {
  var horizontal = model.plots.some(function (p) { return p.kind === "bar" && p.horizontal; });
  var cats = [];
  model.plots.forEach(function (plot) {
    plot.series.forEach(function (ser) {
      ser.catValues.forEach(function (cat, i) {
        if (cats[i] === undefined || cats[i] === "") cats[i] = cat;
      });
      while (cats.length < ser.values.length) cats.push("");
    });
  });
  var count = Math.max(1, cats.length);
  var stacked = model.plots.some(function (p) {
    return p.grouping === "stacked" || p.grouping === "percentStacked";
  });
  var percent = model.plots.some(function (p) { return p.grouping === "percentStacked"; });
  var lo = 0, hi = 0;
  if (percent) {
    hi = 100;
  } else if (stacked) {
    for (var i = 0; i < count; i++) {
      var up = 0, down = 0;
      model.plots.forEach(function (plot) {
        if (plot.kind !== "bar") return;
        plot.series.forEach(function (ser) {
          var v = ser.values[i];
          if (typeof v === "number" && isFinite(v)) {
            if (v >= 0) up += v; else down += v;
          }
        });
      });
      hi = Math.max(hi, up);
      lo = Math.min(lo, down);
    }
  } else {
    model.plots.forEach(function (plot) {
      plot.series.forEach(function (ser) {
        ser.values.forEach(function (v) {
          if (typeof v === "number" && isFinite(v)) {
            hi = Math.max(hi, v);
            lo = Math.min(lo, v);
          }
        });
      });
    });
  }
  var hasBar = model.plots.some(function (p) { return p.kind === "bar"; });
  if (!hasBar && !percent) {
    // A line alone is read against its own range, not from nought
    var span = (hi - lo) || Math.abs(hi) || 1;
    lo -= span * 0.08;
    hi += span * 0.08;
  }
  if (model.valMin !== null && isFinite(model.valMin)) lo = model.valMin;
  if (model.valMax !== null && isFinite(model.valMax)) hi = model.valMax;
  if (!(hi > lo)) hi = lo + 1;
  var axis = vwChartTicks(lo, hi, 5);
  lo = Math.min(lo, axis.min);
  hi = Math.max(hi, axis.ticks.length ? axis.ticks[axis.ticks.length - 1] : hi);

  var catRoom = horizontal ? Math.min(120, Math.max(36, box.w * 0.28)) : 18;
  var valRoom = horizontal ? 18 : Math.min(64, Math.max(30, box.w * 0.16));
  var plotBox = horizontal ?
    { x: box.x + catRoom, y: box.y + 4, w: box.w - catRoom - 8, h: box.h - 24 } :
    { x: box.x + valRoom, y: box.y + 4, w: box.w - valRoom - 8, h: box.h - 26 };
  if (model.valTitleText && !horizontal) plotBox.x += 14, plotBox.w -= 14;
  if (model.catTitleText && !horizontal) plotBox.h -= 14;
  plotBox.w = Math.max(10, plotBox.w);
  plotBox.h = Math.max(10, plotBox.h);

  function valueAt(v) {
    var share = (v - lo) / (hi - lo);
    return horizontal ? plotBox.x + share * plotBox.w :
      plotBox.y + plotBox.h - share * plotBox.h;
  }
  // Gridlines and value labels
  axis.ticks.forEach(function (tick) {
    var at = valueAt(tick);
    svg.appendChild(vwSvg(count, "line", horizontal ? {
      "class": "vw-chart-grid", x1: at, y1: plotBox.y, x2: at, y2: plotBox.y + plotBox.h
    } : {
      "class": "vw-chart-grid", x1: plotBox.x, y1: at, x2: plotBox.x + plotBox.w, y2: at
    }));
    svg.appendChild(vwSvg(count, "text", horizontal ? {
      "class": "vw-chart-axis", x: at, y: plotBox.y + plotBox.h + 14, "text-anchor": "middle"
    } : {
      "class": "vw-chart-axis", x: plotBox.x - 4, y: at + 3.5, "text-anchor": "end"
    }, vwChartNumber(tick) + (percent ? "%" : "")));
  });
  // The zero line, where the values cross it
  if (lo < 0 && hi > 0) {
    var zero = valueAt(0);
    svg.appendChild(vwSvg(count, "line", horizontal ? {
      "class": "vw-chart-zero", x1: zero, y1: plotBox.y, x2: zero, y2: plotBox.y + plotBox.h
    } : {
      "class": "vw-chart-zero", x1: plotBox.x, y1: zero, x2: plotBox.x + plotBox.w, y2: zero
    }));
  }
  var slot = (horizontal ? plotBox.h : plotBox.w) / count;
  function catAt(i) {
    return (horizontal ? plotBox.y : plotBox.x) + slot * (i + 0.5);
  }
  // Category labels, turned where they would run into each other
  var longest = cats.reduce(function (m, c) {
    return Math.max(m, String(c === null || c === undefined ? "" : c).length);
  }, 0);
  var turn = !horizontal && longest * 6.5 > slot && longest > 3;
  cats.forEach(function (cat, i) {
    var label = cat === null || cat === undefined || cat === "" ? String(i + 1) : String(cat);
    if (horizontal) {
      svg.appendChild(vwSvg(count, "text", {
        "class": "vw-chart-axis", x: plotBox.x - 4, y: catAt(i) + 3.5, "text-anchor": "end"
      }, vwChartCut(label, catRoom - 8, 6.5)));
    } else if (turn) {
      svg.appendChild(vwSvg(count, "text", {
        "class": "vw-chart-axis", x: catAt(i), y: plotBox.y + plotBox.h + 12,
        "text-anchor": "end",
        transform: "rotate(-35 " + catAt(i) + " " + (plotBox.y + plotBox.h + 12) + ")"
      }, vwChartCut(label, 90, 6.5)));
    } else {
      svg.appendChild(vwSvg(count, "text", {
        "class": "vw-chart-axis", x: catAt(i), y: plotBox.y + plotBox.h + 14,
        "text-anchor": "middle"
      }, vwChartCut(label, Math.max(slot, 24), 6.5)));
    }
  });
  if (model.catTitleText && !horizontal) {
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-axis-title", x: plotBox.x + plotBox.w / 2,
      y: box.y + box.h - 2, "text-anchor": "middle"
    }, vwChartCut(model.catTitleText, plotBox.w, 7)));
  }
  if (model.valTitleText && !horizontal) {
    var midY = plotBox.y + plotBox.h / 2;
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-axis-title", x: box.x + 10, y: midY, "text-anchor": "middle",
      transform: "rotate(-90 " + (box.x + 10) + " " + midY + ")"
    }, vwChartCut(model.valTitleText, plotBox.h, 7)));
  }

  var seriesAt = 0;
  model.plots.forEach(function (plot) {
    if (plot.kind === "bar") {
      vwChartBars(svg, plot, {
        horizontal: horizontal, count: count, slot: slot, catAt: catAt,
        valueAt: valueAt, stacked: stacked, percent: percent,
        plotBox: plotBox, seriesAt: seriesAt
      }, count);
    } else if (plot.kind === "line") {
      plot.series.forEach(function (ser, s) {
        vwChartLine(svg, plot, ser, seriesAt + s, catAt, valueAt, percent, count);
      });
    }
    seriesAt += plot.series.length;
  });
}

/* The bars of one bar plot, grouped or stacked */
function vwChartBars(svg, plot, geo, count) {
  var series = plot.series, n = series.length;
  var totals = [];
  if (geo.percent) {
    for (var i = 0; i < geo.count; i++) {
      totals[i] = series.reduce(function (sum, ser) {
        var v = ser.values[i];
        return sum + (typeof v === "number" && isFinite(v) ? Math.abs(v) : 0);
      }, 0) || 1;
    }
  }
  function shown(ser, i) {
    var v = ser.values[i];
    if (typeof v !== "number" || !isFinite(v)) return null;
    return geo.percent ? v / totals[i] * 100 : v;
  }
  var band = geo.slot * 0.72;
  var barW = geo.stacked ? band : band / Math.max(1, n);
  for (var c = 0; c < geo.count; c++) {
    var up = 0, down = 0;
    series.forEach(function (ser, s) {
      var v = shown(ser, c);
      if (v === null) return;
      var from, to;
      if (geo.stacked) {
        if (v >= 0) { from = up; up += v; to = up; }
        else { from = down; down += v; to = down; }
      } else {
        from = 0;
        to = v;
      }
      var a = geo.valueAt(from), b = geo.valueAt(to);
      var start = geo.catAt(c) - band / 2 + (geo.stacked ? 0 : s * barW);
      var colour = vwChartPointColour(plot, ser, geo.seriesAt + s, c);
      svg.appendChild(vwSvg(count, "rect", geo.horizontal ? {
        "class": "vw-chart-bar", x: Math.min(a, b), y: start,
        width: Math.max(1, Math.abs(b - a)), height: Math.max(1, barW - 1),
        fill: "#" + colour
      } : {
        "class": "vw-chart-bar", x: start, y: Math.min(a, b),
        width: Math.max(1, barW - 1), height: Math.max(1, Math.abs(b - a)),
        fill: "#" + colour
      }));
      if (plot.labels && plot.labels.val) {
        var labelAt = geo.stacked ? (a + b) / 2 : b + (v >= 0 ? (geo.horizontal ? 3 : -3) :
          (geo.horizontal ? -3 : 11));
        svg.appendChild(vwSvg(count, "text", geo.horizontal ? {
          "class": "vw-chart-label",
          x: geo.stacked ? labelAt : b + (v >= 0 ? 3 : -3),
          y: start + barW / 2 + 3.5,
          "text-anchor": geo.stacked ? "middle" : v >= 0 ? "start" : "end"
        } : {
          "class": "vw-chart-label", x: start + barW / 2,
          y: geo.stacked ? labelAt + 3.5 : labelAt,
          "text-anchor": "middle"
        }, vwChartNumber(ser.values[c])));
      }
    });
  }
}

/* One line series over the categories */
function vwChartLine(svg, plot, ser, at, catAt, valueAt, percent, count) {
  var colour = ser.line || ser.fill || VW_CHART_PALETTE[at % VW_CHART_PALETTE.length];
  var points = [], run = [];
  ser.values.forEach(function (v, i) {
    if (typeof v === "number" && isFinite(v)) {
      run.push(catAt(i) + "," + valueAt(v));
      points.push([catAt(i), valueAt(v), v]);
    } else if (run.length) {
      points.push(null);
      run = [];
    }
  });
  var runs = [[]];
  ser.values.forEach(function (v, i) {
    if (typeof v === "number" && isFinite(v)) {
      runs[runs.length - 1].push(catAt(i) + "," + valueAt(v));
    } else if (runs[runs.length - 1].length) {
      runs.push([]);
    }
  });
  runs.forEach(function (one) {
    if (one.length > 1) {
      svg.appendChild(vwSvg(count, "polyline", {
        "class": "vw-chart-line", points: one.join(" "), fill: "none",
        stroke: "#" + colour
      }));
    }
  });
  if (ser.marker && ser.marker !== "none") {
    points.forEach(function (p) {
      if (p) {
        svg.appendChild(vwSvg(count, "circle", {
          "class": "vw-chart-marker", cx: p[0], cy: p[1], r: 3,
          fill: "#" + (ser.markerFill || colour)
        }));
      }
    });
  }
  if (plot.labels && plot.labels.val) {
    points.forEach(function (p) {
      if (p) {
        svg.appendChild(vwSvg(count, "text", {
          "class": "vw-chart-label", x: p[0], y: p[1] - 6, "text-anchor": "middle"
        }, vwChartNumber(p[2])));
      }
    });
  }
}

/* A pie or doughnut: the first series, slice by slice */
function vwChartPie(svg, model, plot, box, count) {
  var ser = plot.series[0];
  if (!ser) return;
  var total = ser.values.reduce(function (sum, v) {
    return sum + (typeof v === "number" && isFinite(v) && v > 0 ? v : 0);
  }, 0);
  if (!(total > 0)) return;
  var cx = box.x + box.w / 2, cy = box.y + box.h / 2;
  var r = Math.max(10, Math.min(box.w, box.h) / 2 - 26);
  var inner = plot.kind === "doughnut" ? r * plot.hole / 100 : 0;
  var angle = -90 + plot.firstSlice;
  function point(radius, deg) {
    var rad = deg * Math.PI / 180;
    return [cx + radius * Math.cos(rad), cy + radius * Math.sin(rad)];
  }
  ser.values.forEach(function (v, i) {
    if (typeof v !== "number" || !isFinite(v) || v <= 0) return;
    var sweep = v / total * 360;
    var colour = vwChartPointColour(plot, ser, 0, i);
    var path;
    if (sweep >= 359.99) {
      path = inner > 0 ?
        "M " + (cx - r) + " " + cy + " a " + r + " " + r + " 0 1 0 " + 2 * r + " 0" +
        " a " + r + " " + r + " 0 1 0 " + -2 * r + " 0" +
        " M " + (cx - inner) + " " + cy + " a " + inner + " " + inner + " 0 1 1 " +
        2 * inner + " 0 a " + inner + " " + inner + " 0 1 1 " + -2 * inner + " 0 Z" :
        "M " + (cx - r) + " " + cy + " a " + r + " " + r + " 0 1 0 " + 2 * r + " 0" +
        " a " + r + " " + r + " 0 1 0 " + -2 * r + " 0 Z";
    } else {
      var a0 = point(r, angle), a1 = point(r, angle + sweep);
      var large = sweep > 180 ? 1 : 0;
      if (inner > 0) {
        var b1 = point(inner, angle + sweep), b0 = point(inner, angle);
        path = "M " + a0[0] + " " + a0[1] +
          " A " + r + " " + r + " 0 " + large + " 1 " + a1[0] + " " + a1[1] +
          " L " + b1[0] + " " + b1[1] +
          " A " + inner + " " + inner + " 0 " + large + " 0 " + b0[0] + " " + b0[1] + " Z";
      } else {
        path = "M " + cx + " " + cy + " L " + a0[0] + " " + a0[1] +
          " A " + r + " " + r + " 0 " + large + " 1 " + a1[0] + " " + a1[1] + " Z";
      }
    }
    svg.appendChild(vwSvg(count, "path", {
      "class": "vw-chart-slice", d: path, fill: "#" + colour,
      "fill-rule": "evenodd"
    }));
    var labels = plot.labels;
    if (labels && (labels.val || labels.cat || labels.percent || labels.ser)) {
      var mid = angle + sweep / 2;
      var at = point(r + 12, mid);
      var parts = [];
      if (labels.cat && ser.catValues[i]) parts.push(String(ser.catValues[i]));
      if (labels.val) parts.push(vwChartNumber(v));
      if (labels.percent) parts.push(Math.round(v / total * 100) + "%");
      if (parts.length) {
        var edge = point(r, mid);
        svg.appendChild(vwSvg(count, "line", {
          "class": "vw-chart-leader", x1: edge[0], y1: edge[1], x2: at[0], y2: at[1]
        }));
        svg.appendChild(vwSvg(count, "text", {
          "class": "vw-chart-label", x: at[0], y: at[1] + 3.5,
          "text-anchor": at[0] >= cx ? "start" : "end"
        }, parts.join(" ")));
      }
    }
    angle += sweep;
  });
}

/* A scatter plot: points at their x and y, joined where the style joins them */
function vwChartScatter(svg, model, plot, box, count) {
  var xLo = Infinity, xHi = -Infinity, yLo = Infinity, yHi = -Infinity;
  plot.series.forEach(function (ser) {
    ser.values.forEach(function (v, i) {
      var x = ser.xValues[i];
      if (typeof v === "number" && isFinite(v) && typeof x === "number" && isFinite(x)) {
        xLo = Math.min(xLo, x);
        xHi = Math.max(xHi, x);
        yLo = Math.min(yLo, v);
        yHi = Math.max(yHi, v);
      }
    });
  });
  if (!isFinite(xLo)) return;
  var xPad = (xHi - xLo || Math.abs(xHi) || 1) * 0.06;
  var yPad = (yHi - yLo || Math.abs(yHi) || 1) * 0.08;
  xLo -= xPad;
  xHi += xPad;
  yLo -= yPad;
  yHi += yPad;
  if (model.valMin !== null && isFinite(model.valMin)) yLo = model.valMin;
  if (model.valMax !== null && isFinite(model.valMax)) yHi = model.valMax;
  var plotBox = { x: box.x + 44, y: box.y + 4, w: box.w - 52, h: box.h - 28 };
  plotBox.w = Math.max(10, plotBox.w);
  plotBox.h = Math.max(10, plotBox.h);
  function xAt(x) { return plotBox.x + (x - xLo) / (xHi - xLo) * plotBox.w; }
  function yAt(y) { return plotBox.y + plotBox.h - (y - yLo) / (yHi - yLo) * plotBox.h; }
  vwChartTicks(yLo, yHi, 5).ticks.forEach(function (tick) {
    svg.appendChild(vwSvg(count, "line", {
      "class": "vw-chart-grid", x1: plotBox.x, y1: yAt(tick),
      x2: plotBox.x + plotBox.w, y2: yAt(tick)
    }));
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-axis", x: plotBox.x - 4, y: yAt(tick) + 3.5, "text-anchor": "end"
    }, vwChartNumber(tick)));
  });
  vwChartTicks(xLo, xHi, 5).ticks.forEach(function (tick) {
    svg.appendChild(vwSvg(count, "text", {
      "class": "vw-chart-axis", x: xAt(tick), y: plotBox.y + plotBox.h + 14,
      "text-anchor": "middle"
    }, vwChartNumber(tick)));
  });
  var joined = /line|smooth/.test(plot.scatterStyle);
  plot.series.forEach(function (ser, s) {
    var colour = ser.line || ser.fill || VW_CHART_PALETTE[s % VW_CHART_PALETTE.length];
    var points = [];
    ser.values.forEach(function (v, i) {
      var x = ser.xValues[i];
      if (typeof v === "number" && isFinite(v) && typeof x === "number" && isFinite(x)) {
        points.push([xAt(x), yAt(v)]);
      }
    });
    if (joined && points.length > 1) {
      svg.appendChild(vwSvg(count, "polyline", {
        "class": "vw-chart-line", fill: "none", stroke: "#" + colour,
        points: points.map(function (p) { return p[0] + "," + p[1]; }).join(" ")
      }));
    }
    points.forEach(function (p) {
      svg.appendChild(vwSvg(count, "circle", {
        "class": "vw-chart-marker", cx: p[0], cy: p[1], r: 3.5,
        fill: "#" + (ser.markerFill || colour)
      }));
    });
  });
}
