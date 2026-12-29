"""
Excel charts drawn where the workbook anchors them: xlsx-chart.js.

charts.xlsx holds one of each kind Gander Office draws (grouped column,
stacked bar, line, pie, doughnut, scatter) and a radar chart, which it does
not. The column chart carries Excel's value caches; the rest have only
references, read from the Data sheet's cells. What is checked is that the
SVG is really drawn: bars, slices and points in the series' colours, with
the title, categories and value labels the chart names.
"""

from helpers import wait_until_done
from test_xlsx import wait_for_sheet
from test_xlsx_layout import tab

CHART = """() => {
  const svg = document.querySelector('#grid .vw-art svg.vw-chart');
  if (!svg) return null;
  const box = svg.getBoundingClientRect();
  const texts = [...svg.querySelectorAll('text')].map(t => t.textContent);
  return {
    width: box.width, height: box.height, texts,
    bars: [...svg.querySelectorAll('.vw-chart-bar')].map(r => r.getAttribute('fill')),
    slices: [...svg.querySelectorAll('.vw-chart-slice')].map(r => r.getAttribute('fill')),
    lines: svg.querySelectorAll('.vw-chart-line').length,
    markers: svg.querySelectorAll('.vw-chart-marker').length,
    title: (svg.querySelector('.vw-chart-title') || {}).textContent || null,
    labels: [...svg.querySelectorAll('.vw-chart-label')].map(t => t.textContent),
    legend: [...svg.querySelectorAll('.vw-chart-legend')].map(t => t.textContent),
  };
}"""


def opened(viewer, page, sheet, **params):
    viewer("xlsx.html", "charts.xlsx", **params)
    wait_for_sheet(page)
    wait_until_done(page)
    tab(page, sheet)
    page.wait_for_function(
        "() => document.querySelector('#grid .vw-art svg.vw-chart, #grid .vw-art-missing')")
    return page.evaluate(CHART)


def test_a_column_chart_is_drawn_from_its_caches(viewer, page):
    chart = opened(viewer, page, "直條圖")
    assert chart["title"] == "各區月營收"
    assert chart["width"] > 300 and chart["height"] > 200
    # Two series of four, in the colours the chart names
    assert sorted(chart["bars"]) == ["#2E75B6"] * 4 + ["#C00000"] * 4
    assert chart["legend"] == ["北區", "南區"]
    for word in ("一月", "二月", "三月", "四月", "萬元", "月份"):
        assert word in chart["texts"], word
    # Value labels, as the chart asks for them
    for value in ("120", "150", "90", "180", "80", "95", "130", "110"):
        assert value in chart["labels"], value


def test_a_stacked_bar_chart_is_drawn_from_its_references(viewer, page):
    chart = opened(viewer, page, "橫條堆疊")
    assert chart["title"] == "各區月營收（堆疊）"
    assert len(chart["bars"]) == 8
    # No colours named, so the Office palette, a colour a series
    assert sorted(chart["bars"]) == ["#4472C4"] * 4 + ["#ED7D31"] * 4
    assert chart["legend"] == ["北區", "南區"]
    for word in ("一月", "四月"):
        assert word in chart["texts"], word


def test_a_line_chart_is_drawn_with_its_markers(viewer, page):
    chart = opened(viewer, page, "折線圖")
    assert chart["title"] == "營收趨勢"
    assert chart["lines"] == 2
    assert chart["markers"] == 8
    assert chart["legend"] == ["北區", "南區"]


def test_a_pie_chart_is_drawn_with_category_and_percent_labels(viewer, page):
    chart = opened(viewer, page, "圓餅圖")
    assert chart["title"] == "北區占比"
    assert len(chart["slices"]) == 4
    # The first slice keeps the colour the chart gives it alone
    assert chart["slices"][0] == "#548235"
    # 120, 150, 90 and 180 of 540
    for label in ("一月 22%", "二月 28%", "三月 17%", "四月 33%"):
        assert label in chart["labels"], label


def test_a_doughnut_chart_is_drawn(viewer, page):
    chart = opened(viewer, page, "環圈圖")
    assert chart["title"] == "南區占比"
    assert len(chart["slices"]) == 4
    assert chart["labels"]  # percents, as the chart asks


def test_a_scatter_chart_is_drawn(viewer, page):
    chart = opened(viewer, page, "散佈圖")
    assert chart["title"] == "散佈"
    assert chart["markers"] == 5


def test_a_radar_chart_is_a_box_that_says_so_in_words(viewer, page):
    opened(viewer, page, "雷達圖")
    box = page.evaluate("""() => {
      const b = document.querySelector('#grid .vw-art-missing');
      return b && b.textContent;
    }""")
    assert box and "能力雷達" in box and "雷達圖" in box and "尚不支援" in box


def test_a_chart_is_readable_at_night(viewer, page):
    chart = opened(viewer, page, "直條圖", night=1)
    assert chart["title"] == "各區月營收"
    assert len(chart["bars"]) == 8
    ground = page.evaluate(
        "() => getComputedStyle(document.querySelector('.vw-chart-bg')).fill")
    ink = page.evaluate(
        "() => getComputedStyle(document.querySelector('.vw-chart-title')).fill")
    assert ground != ink
