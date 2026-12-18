---
name: pdf-processing
description: Extracts text and tables from PDF files and merges PDFs. Use when the user works with PDF documents.
license: Apache-2.0
compatibility: Requires Python 3 and the pdfplumber package
metadata:
  author: example-org
  version: "1.0"
allowed-tools: Bash(python3:*) Read
---
# PDF processing

1. Read the PDF with `scripts/extract.py <file>`.
2. Summarise the extracted text for the user.

---

Example configuration, which is part of the instructions, not the frontmatter:

```yaml
---
pages: all
---
```
