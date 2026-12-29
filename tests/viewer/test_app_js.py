"""
app.js, the runtime every viewer page shares.

Its functions are globals on every page, so they are called directly rather
than exercised through a document.
"""

import pytest

from helpers import wait_until_done


@pytest.fixture
def loaded(viewer, page):
    """Any page will do; unsupported.html is the smallest that loads app.js."""
    viewer("unsupported.html", "unknown.xyz")
    page.wait_for_function("() => typeof vwFetchDoc === 'function'", timeout=15000)
    return page


# ---------------------------------------------------------------------------
# vwEncodingOf: a byte order mark, else the guessed code page, else UTF-8
# ---------------------------------------------------------------------------

def encoding_of(page, *byte_values, guessed=None):
    return page.evaluate(
        "([b, g]) => vwEncodingOf(new Uint8Array(b), g)", [list(byte_values), guessed]
    )


def test_the_guessed_code_page_is_used_when_there_is_no_mark(loaded):
    assert encoding_of(loaded, 0xC4, 0xE3, guessed="gb18030") == "gb18030"


def test_a_mark_beats_the_guessed_code_page(loaded):
    assert encoding_of(loaded, 0xFF, 0xFE, 0x41, 0x00, guessed="gb18030") == "utf-16le"


def test_a_little_endian_mark_is_recognised(loaded):
    assert encoding_of(loaded, 0xFF, 0xFE, 0x41, 0x00) == "utf-16le"


def test_a_big_endian_mark_is_recognised(loaded):
    assert encoding_of(loaded, 0xFE, 0xFF, 0x00, 0x41) == "utf-16be"


def test_anything_unmarked_is_read_as_utf8(loaded):
    assert encoding_of(loaded, 0x48, 0x65, 0x6C, 0x6C, 0x6F) == "utf-8"
    assert encoding_of(loaded, 0xEF, 0xBB, 0xBF, 0x41) == "utf-8"


def test_a_file_too_short_to_carry_a_mark_is_read_as_utf8(loaded):
    assert encoding_of(loaded) == "utf-8"
    assert encoding_of(loaded, 0xFF) == "utf-8"


# ---------------------------------------------------------------------------
# vwDocUrl: where every page fetches its document from
# ---------------------------------------------------------------------------

def test_the_document_is_always_fetched_from_the_same_path(loaded):
    assert loaded.evaluate("() => vwDocUrl()") == "/doc/file.xyz"


def test_a_file_with_no_extension_still_has_a_url(viewer, page):
    viewer("unsupported.html", "unknown.xyz", ext="")
    page.wait_for_function("() => typeof vwDocUrl === 'function'", timeout=15000)
    assert page.evaluate("() => vwDocUrl()") == "/doc/file"


# ---------------------------------------------------------------------------
# The status card
# ---------------------------------------------------------------------------

def test_an_error_is_shown_as_a_title_and_a_detail(loaded):
    loaded.evaluate("() => vwError('Something went wrong', 'and here is why')")
    assert loaded.text_content(".vw-error-title") == "Something went wrong"
    assert loaded.text_content(".vw-error-detail") == "and here is why"


def test_error_text_is_set_as_text_rather_than_markup(loaded):
    """
    The detail is often an exception message carrying content from the
    document, which is untrusted. It is written with textContent.
    """
    loaded.evaluate("() => vwError('t', '<img src=x onerror=\"window.__xss=1\">')")
    loaded.wait_for_timeout(200)
    assert loaded.evaluate("() => window.__xss") is None
    assert loaded.query_selector(".vw-error-detail img") is None


@pytest.fixture
def opening(viewer, page):
    """A page whose document never arrives, so it is still opening."""
    page.route("**/doc/**", lambda route: None)
    viewer("unsupported.html", "unknown.xyz")
    page.wait_for_function("() => typeof vwFetchDoc === 'function'", timeout=15000)
    return page


def test_a_resize_observers_notice_of_sizes_left_for_the_next_frame_brings_no_card(opening):
    """
    Chromium 102 sends the first as a sheet with wrapped text opens, over a sheet that drew;
    newer Chromium words it the second way. Any other error while the page opens still brings the card.
    """
    for notice in ("ResizeObserver loop limit exceeded",
                   "ResizeObserver loop completed with undelivered notifications."):
        opening.evaluate("(m) => window.dispatchEvent(new ErrorEvent('error', { message: m }))", notice)
    assert opening.query_selector(".vw-error-title") is None
    opening.evaluate("() => window.dispatchEvent(new ErrorEvent('error', { message: 'TypeError: x is undefined' }))")
    assert opening.text_content(".vw-error-title") == "Something went wrong while rendering"
    assert opening.text_content(".vw-error-detail") == "TypeError: x is undefined"


@pytest.mark.parametrize("html, fixture, shown", [
    ("docx.html", "report.docx", "#container"),
    ("xlsx.html", "budget.xlsx", "#grid"),
    ("pptx.html", "deck.pptx", "#result"),
])
def test_an_error_after_the_document_has_drawn_leaves_it_and_its_tools_alone(
        viewer, page, port, html, fixture, shown):
    """
    A late script error used to put the failed card over a drawn document and tell the app, which
    then took away Search, Night mode and Print. It is still left to the engine to log.
    """
    thrown = []
    page.on("pageerror", lambda e: thrown.append(str(e)))
    viewer(html, fixture)
    wait_until_done(page, timeout=30000)
    channel = port()
    page.evaluate("() => setTimeout(() => { throw new Error('late and unrelated'); })")
    page.wait_for_timeout(500)
    # A handler that returned true would have kept it out of the log as well
    assert any("late and unrelated" in t for t in thrown)
    assert page.query_selector(".vw-error") is None
    assert "failed" not in channel.messages()
    assert page.is_visible(shown)


@pytest.mark.parametrize("html, fixture, shown", [
    ("docx.html", "report.docx", "#container"),
    ("prose.html", "legacy.doc", "#container"),
    ("xlsx.html", "budget.xlsx", "#grid"),
    # No pptx.html: upstream never had it here either. Its status-done step runs
    # in a polling interval, so a throw there is not the opening-steps catch
    # this test is about; the late-error test above covers a drawn deck.
])
def test_a_step_that_fails_after_the_document_has_drawn_leaves_it_and_its_tools_alone(
        viewer, page, port, html, fixture, shown):
    """
    After drawing, a page goes on to put back the place last read, follow pages or list contents,
    and a throw there reached the catch for a document that could not be opened, which put the
    card over it. Here the step is the one that says the document is drawn, made to throw after.
    """
    logged = []
    page.on("console", lambda m: logged.append(m.text) if m.type == "error" else None)
    held, opened = [], []
    page.route("**/doc/**", lambda route: route.continue_() if opened else held.append(route))
    viewer(html, fixture)
    page.wait_for_function("() => typeof vwStatusDone === 'function'", timeout=15000)
    channel = port()
    page.evaluate("""() => {
      const done = vwStatusDone;
      window.vwStatusDone = function () { done(); window.vwThrown = true; throw new Error('late step'); };
    }""")
    opened.append(True)
    for route in held:
        route.continue_()
    page.wait_for_function("() => window.vwThrown === true", timeout=30000)
    page.wait_for_timeout(500)
    assert page.query_selector(".vw-error") is None
    assert "failed" not in channel.messages()
    assert page.is_visible(shown)
    assert any("late step" in text for text in logged)


