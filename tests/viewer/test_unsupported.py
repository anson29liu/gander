"""unsupported.html: the card for a format this fork does not open."""


def test_the_file_is_named(viewer, page):
    viewer("unsupported.html", "unknown.xyz")
    page.wait_for_selector("#fname", timeout=10000)
    assert page.text_content("#fname").strip() == "unknown.xyz"


def test_it_says_office_only_and_offers_no_text_view(viewer, page):
    viewer("unsupported.html", "unknown.xyz")
    page.wait_for_selector("#fname", timeout=10000)
    body = page.text_content("body")
    assert "Word, Excel and PowerPoint" in body
    assert page.query_selector("#asText") is None
