# Contributing to Gander Office

Thanks for taking a look. Gander Office is a fork of
[mokshablr/gander](https://github.com/mokshablr/gander) (MIT, by Arjun
Maniyani) narrowed to Word, Excel and PowerPoint; see README.md.

## Ground rules

- Documents are always read offline. The only network use is the manual
  update check in About; PRs that add analytics, tracking, background
  network calls or storage permissions will be declined.
- Prefer small, focused PRs over large rewrites.
- This fork opens only Word, Excel and PowerPoint files; other formats are
  out of scope here and belong upstream.

## Building

See the "Build from source" section in the README. `./gradlew assembleDebug`
produces an installable build without any signing setup.

## Testing changes

Two suites, lint and the Kotlin style check, all run by CI on every pull request:

```sh
./gradlew testDebugUnitTest      # Kotlin: routing, ranges, the port protocol
./gradlew lintDebug              # fails on any warning not in app/lint-baseline.xml
./gradlew ktlintCheck            # the Kotlin style .editorconfig sets
pip install -r tests/viewer/requirements.txt
python -m playwright install --with-deps chromium
pytest tests/viewer              # the viewer pages, in a real browser
```

The viewer tests drive the shipped HTML unmodified, against a local server
that mimics the Android side: same paths, same query parameters, same range
handling. So a change to a viewer page can be checked in a second rather than by
sideloading a build.

Device tests exist too. They need an emulator or a device:

```sh
./gradlew connectedDebugAndroidTest
```

Fixtures are generated, not hand-made. If you need a new one, add it to
`tests/fixtures/make_fixtures.py` and re-run it; see `tests/fixtures/README.md`
for the rule about invented content.

## Scope

This fork opens only `doc`/`docx`, `xls`/`xlsx` and `ppt`/`pptx`. The list of
what it opens lives in more than one place, and `FormatRegistryTest` fails
until they agree: `FileKind.kt`, both intent filters in
`AndroidManifest.xml`, the table at the top of `FileKindTest`, and
`app/src/main/assets/file_types.md`.

The viewer routes by extension first, MIME second, in `FileKind.kt`;
WebView-based renderers live in `app/src/main/assets/viewer/`.
