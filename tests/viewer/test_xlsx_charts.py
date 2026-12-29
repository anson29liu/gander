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


def charts_with(chart1):
    """charts.xlsx with its first chart part rewritten by [chart1]."""
    import io
    import zipfile
    from pathlib import Path

    source = Path(__file__).parent.parent / "fixtures" / "files" / "charts.xlsx"
    out = io.BytesIO()
    with zipfile.ZipFile(source) as z, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as w:
        for name in z.namelist():
            blob = z.read(name)
            if name == "xl/charts/chart1.xml":
                blob = chart1(blob.decode()).encode()
            w.writestr(name, blob)
    return out.getvalue()


def opened_made(viewer, page, made, blob, sheet):
    viewer("xlsx.html", made("charts-hostile.xlsx", blob))
    wait_for_sheet(page)
    wait_until_done(page)
    tab(page, sheet)
    page.wait_for_function(
        "() => document.querySelector('#grid .vw-art svg.vw-chart, #grid .vw-art-missing')")
    return page.evaluate("""() => {
      const box = document.querySelector('#grid .vw-art-missing');
      return {
        svg: !!document.querySelector('#grid .vw-art svg.vw-chart'),
        box: box && box.textContent,
        tabs: document.querySelectorAll('#tabs button').length,
      };
    }""")


def test_a_cache_point_with_a_huge_idx_is_a_box_not_an_array(viewer, page, made):
    # idx is file content: 99999999 must not size an array or a loop
    blob = charts_with(lambda xml: xml.replace(
        '<pt idx="3"><v>180</v></pt>', '<pt idx="99999999"><v>180</v></pt>'))
    shown = opened_made(viewer, page, made, blob, "直條圖")
    assert shown["svg"] is False
    assert "資料量過大" in shown["box"] and "為安全起見不繪製" in shown["box"]
    assert shown["tabs"] > 1  # the page is alive, not hung or crashed
    # A normal chart in the same workbook still draws
    tab(page, "折線圖")
    page.wait_for_function(
        "() => document.querySelector('#grid .vw-art svg.vw-chart')")
    assert page.evaluate(CHART)["lines"] == 2


def test_a_cache_with_too_many_points_is_a_box(viewer, page, made):
    import re

    def flood(xml):
        pts = "".join(f'<pt idx="{i % 100}"><v>{i}</v></pt>' for i in range(10002))
        return re.sub(r"(<numCache>.*?<ptCount val=\")\d+(\"/>).*?(</numCache>)",
                      lambda m: m.group(1) + "10002" + m.group(2) + pts + m.group(3),
                      xml, count=1, flags=re.S)

    shown = opened_made(viewer, page, made, charts_with(flood), "直條圖")
    assert shown["svg"] is False
    assert "資料量過大" in shown["box"]


def test_a_chart_with_too_many_series_is_a_box(viewer, page, made):
    import re

    def flood(xml):
        ser = re.search(r"<ser>.*?</ser>", xml, flags=re.S).group(0)
        return xml.replace(ser, ser * 150, 1)

    shown = opened_made(viewer, page, made, charts_with(flood), "直條圖")
    assert shown["svg"] is False
    assert "資料量過大" in shown["box"]
