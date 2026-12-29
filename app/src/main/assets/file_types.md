# File types

Gander Office opens Word, Excel and PowerPoint files, and nothing else.
Documents are read offline on the phone and are never uploaded.

### Word

- `.docx`
- `.doc` (Word 97-2003)

### Excel

- `.xlsx`
- `.xls` (Excel 97-2003)
- Password-protected Excel files open with their password. The password is
  used to read the file and is not saved.

### PowerPoint

- `.pptx`
- `.ppt` (PowerPoint 97-2003), shown as an outline of each slide's text and
  pictures rather than the slide layout.

### Known limits

- Password-protected Word and PowerPoint files have no password prompt and
  cannot be opened. Only Excel has one.
- Macro-enabled and template relatives (`.docm`, `.xlsm`, `.pptm`, `.dotx`,
  `.xltx`, `.potx` and the like) are not opened, and neither are CSV,
  OpenDocument (`.odt`, `.ods`) or Rich Text (`.rtf`) files.
- Anything else shows a card saying it cannot be opened here, with a way to
  hand it to another app.
