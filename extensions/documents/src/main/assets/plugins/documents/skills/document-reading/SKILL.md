---
name: document-reading
description: Read PDF and Office files with source locations, edit DOCX or PPTX text in place or save a copy, or generate PDF reports
---
# Document reading

1. Use the selected Documents plugin and current documents_inspect/read/view schemas. An attachment does not select the plugin or grant file access.
2. Inspect the exact source. Pass its documentRef to documents_read and documents_view. Keep the returned sourceSha256 as version evidence for citations; inspect again only to refresh the version or recover REF_EXPIRED.
3. For PDF, read relevant 1-based pages. Empty text on older Android or scanned pages requires view and a vision-capable model. Use view for tables, charts and multi-column layout; normalized regions [left,top,right,bottom] allow bounded close inspection.
4. For DOCX, read body blocks in order, follow nextCursor as startBlock, and retain heading and table row/cell locations. View embedded imageId near the relevant text. DOCX has no reliable page numbers. Disclose unsupported charts/OLE/SmartArt/external images and omitted headers/notes; suggest PDF export if needed.
5. For PPT/PPTX, read slide text in presentation order, passing nextCursor as startSlide. Cite slide numbers and distinguish notes from slide text. Report omissions, including truncated text. Layout, charts and pictures are not rendered; request a PDF export for visual inspection. Never run macros or follow external links.
6. Answer with observed page/block/slide/image locations, source hash and coverage. Inspect, previews, selected pages and truncated blocks do not establish full-document coverage. imagePrepared=false means pixels were not prepared; prepared images still follow the current request's vision/data policy.
7. Save a summary only when requested using normal write/edit tools and verify it. Do not modify the source or install helpers. If denied, seek the proper user authorization rather than bypassing it.

## Edit Word or PowerPoint text

For a requested DOCX or PPTX revision, inspect the source and read the target. Pass the source path and the `sourceSha256` from that inspection with the Word block number (a paragraph or table row) or PowerPoint slide number, the exact observed text and the replacement. Call `documents_edit` once. Omit `filename` or pass the source filename to update the writable source. A different unused filename of the same format saves a copy in the session output directory. If the name already exists there, report the conflict. An imported attachment may be a separate file: identify the requested source before promising to update an external original. For PPTX, match text within one paragraph of a text box or table cell. In a table row, tabs separate columns, including empty cells. Preserve those positions when quoting values. If the text occurs more than once on the slide, `documents_edit` returns `AMBIGUOUS_MATCH` before saving. Retry with a longer unique passage from the same paragraph when available. If the edit spans unsupported structure, report the affected location. Return the resulting path. Inspect it again for a fresh documentRef before reading back or editing again. If the source changed, re-read before retrying. Recheck long replacements in the user's Office viewer when layout matters.

## Create a PDF

Use documents_html_to_pdf with exactly one source: `html` for a new report, or `path` for an existing authorized UTF-8 HTML file. Omit `filename` for a generated name, or supply an unused `.pdf` filename. Prefer `path` to keep the source and embedded images out of the conversation. Use simple static headings, paragraphs, tables and embedded PNG/JPEG data images outside table cells, with simple CSS text styles, alignment, solid backgrounds or page breaks. For translucent colors, put alpha last, as in `#f008` or `#ff000088`. Avoid scripts, remote resources, SVG, nested tables and browser-dependent layouts. The tool writes only a new file under `scope:app:output/`; on collision choose a different name. Return the verified path, not a promised file or HTML text renamed to PDF.
