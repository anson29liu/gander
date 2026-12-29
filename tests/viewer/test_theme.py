"""
Dark mode, on every page, without a reference screenshot.

Structural rather than visual: what matters is that a page asked to be dark is
dark and still readable. The exact shades are not pinned here.

The pages fall into two families, and the split is a design decision rather
than an oversight. A page of prose follows the system scheme, because it is
the reading surface itself. A page that shows a document *on* something -- a
slide -- keeps a fixed dark ground in both schemes, so the white paper reads
as the content and the surround recedes. Inverting that surround in light
mode would put a white document on a white desk.

Night mode, issue #19, is a third thing and is deliberately not in this file's
two families. It turns a document itself over, it is asked for rather than
inherited from the system. The one assertion about it that belongs here is
the boundary: dark mode on the phone must not turn a document over by itself.
"""

import pytest

from test_cards import contrast as contrast_on_page

# Pages that follow prefers-color-scheme.
THEMED = [
    ("docx.html", "report.docx"),
    ("prose.html", "legacy.doc"),
    ("unsupported.html", "unknown.xyz"),
]

# A sheet, which follows Night mode rather than the system (#87).
SHEET = ("xlsx.html", "budget.xlsx")

# Pages whose ground is fixed, and dark, whatever the system says.
FIXED_GROUND = [
    ("pptx.html", "deck.pptx"),
]

# Of the themed pages, these are the ones whose words Gander itself styles.
# docx.html and prose.html render the document's own paper, black on white,
# inside the themed surround, so their ink is not Gander's to colour.
PROSE = [
    ("unsupported.html", "unknown.xyz", ".card"),
]

ALL_PAGES = THEMED + FIXED_GROUND + [SHEET]

LUMINANCE = """(selector) => {
  const el = selector ? document.querySelector(selector) : document.body;
  if (!el) return null;
  const rgb = getComputedStyle(el).backgroundColor
    .match(/\\d+(\\.\\d+)?/g).slice(0, 3).map(Number);
  const f = c => { const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4); };
  return 0.2126 * f(rgb[0]) + 0.7152 * f(rgb[1]) + 0.0722 * f(rgb[2]);
}"""


def ground(page, selector=None):
    return page.evaluate(LUMINANCE, selector)


def loaded(page):
    """
    A page's ground is a stylesheet rule, and nothing in any page's script touches
    it, so it is final once the page has loaded.
    """
    page.wait_for_load_state("load")
    return page


def contrast(a, b):
    lighter, darker = max(a, b), min(a, b)
    return (lighter + 0.05) / (darker + 0.05)


# ---------------------------------------------------------------------------
# The pages that follow the system
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("html,fixture", THEMED, ids=[p[0] for p in THEMED])
def test_a_reading_page_goes_dark_when_asked_and_light_again(viewer, page, html, fixture):
    page.emulate_media(color_scheme="dark")
    viewer(html, fixture)
    loaded(page)
    assert ground(page) < 0.2, f"{html} stayed light under a dark colour scheme"
    page.emulate_media(color_scheme="light")
    assert ground(page) > 0.5, f"{html} was dark under a light colour scheme"


@pytest.mark.parametrize("scheme", ["light", "dark"])
@pytest.mark.parametrize("html,fixture,selector", PROSE, ids=[p[0] for p in PROSE])
def test_prose_stays_readable_in_both_schemes(
    viewer, page, html, fixture, selector, scheme
):
    """
    Dark is not the same as legible. A theme that darkens the ground and
    leaves the ink where it was is worse than no theme at all, and it is
    exactly the kind of thing nobody notices until a reader reports it.
    """
    page.emulate_media(color_scheme=scheme)
    viewer(html, fixture)
    loaded(page)
    ratio = contrast_on_page(page, selector)
    assert ratio >= 4.5, \
        f"{html} text measures {ratio:.2f}:1 in {scheme}, below the 4.5 WCAG AA asks"


# ---------------------------------------------------------------------------
# A sheet, which goes dark with Night mode and not with the system
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("scheme", ["light", "dark"])
def test_a_sheet_keeps_its_own_colours_whatever_the_system_says(viewer, page, scheme):
    """A dark phone left a sheet no way to be white, as #87 asked for, where a Word page is."""
    page.emulate_media(color_scheme=scheme)
    viewer(*SHEET, night="0")
    loaded(page)
    assert ground(page) > 0.9, f"a sheet went dark under {scheme} with Night mode off"


@pytest.mark.parametrize("scheme", ["light", "dark"])
def test_a_sheet_goes_dark_with_night_mode_whatever_the_system_says(viewer, page, scheme):
    page.emulate_media(color_scheme=scheme)
    viewer(*SHEET, night="1")
    loaded(page)
    assert ground(page) < 0.05, f"a sheet stayed light under {scheme} with Night mode on"


# ---------------------------------------------------------------------------
# The pages that hold a document on a fixed ground
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("html,fixture", FIXED_GROUND, ids=[p[0] for p in FIXED_GROUND])
def test_a_document_ground_is_the_same_dark_in_both_schemes(viewer, page, html, fixture):
    grounds = {}
    for scheme in ("light", "dark"):
        page.emulate_media(color_scheme=scheme)
        viewer(html, fixture)
        loaded(page)
        grounds[scheme] = ground(page)
        assert grounds[scheme] < 0.25, \
            f"{html} ground went light under {scheme}; the paper would vanish into it"
    assert abs(grounds["light"] - grounds["dark"]) < 0.02, \
        f"{html} ground shifted with the scheme; it is meant to be fixed"


def test_the_system_scheme_does_not_turn_a_word_page_over(viewer, page):
    """
    The line between dark mode and night mode: a document is paper and stays
    as it was printed until somebody asks for otherwise.
    """
    page.emulate_media(color_scheme="dark")
    viewer("docx.html", "report.docx")
    loaded(page)
    page.wait_for_selector("#container section.docx", timeout=25000)
    paper = page.evaluate(
        "() => getComputedStyle(document.querySelector('#container section.docx')).backgroundColor")
    assert paper == "rgb(255, 255, 255)", "the phone's dark mode turned a Word page over on its own"


# ---------------------------------------------------------------------------

@pytest.mark.parametrize("html,fixture", ALL_PAGES, ids=[p[0] for p in ALL_PAGES])
def test_every_page_paints_its_own_ground(viewer, page, html, fixture):
    """
    A transparent body borrows whatever is behind it, which in a WebView is
    white, so a dark page would flash white on every load.
    """
    page.emulate_media(color_scheme="dark")
    viewer(html, fixture)
    loaded(page)
    painted = page.evaluate("() => getComputedStyle(document.body).backgroundColor")
    assert painted not in ("rgba(0, 0, 0, 0)", "transparent"), \
        f"{html} left its background transparent"
