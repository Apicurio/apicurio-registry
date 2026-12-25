# Documentation navigation

The navigation of the documentation site is generated from five tables in this directory. `job-map.js` reads the tables and the content pages, and writes the sidebar, the start-page list, and one landing page per entry.

This directory is not published. Antora builds the site from `docs/antora.yml` and `docs/modules` only.

## Structure

The site has 14 categories, listed in the sidebar in this order:

> Discover, Get started, Install, Configure, Secure, Develop, Administer, Integrate, Observe, Optimize, Troubleshoot, Upgrade, Migrate, Reference

Each category except Reference holds one or more entries. An **entry** is a landing page that lists the groups of a topic. A **group** collects related links under a heading on the landing page and in the sidebar.

Each category is an Antora module. The generated files are:

| File | Purpose |
|------|---------|
| `modules/<category>/pages/<slug>.adoc` | Landing page for one entry |
| `modules/reference/pages/index.adoc` | Reference landing page |
| `modules/ROOT/nav.adoc` | Sidebar for the whole site |
| `modules/ROOT/partials/home-list.adoc` | Start-page list of categories |

The page address comes from the category module and the slug, for example `/configure/network-access-and-tls.html`. The slug comes from the `nav_title` column of `jobs.csv`. Addresses become permanent at the first publish.

Every category label in the sidebar opens a page. Categories with one entry (Discover, Get started, Install, Observe, Optimize, Troubleshoot, Upgrade) collapse: the category label links directly to the landing page of that entry. A category with several entries links to its own page, which lists the entries.

## The tables

| Table | Purpose |
|-------|---------|
| `jobs.csv` | The entries, in sidebar order, one row per entry |
| `groups.csv` | The groups of each entry, with a title and a summary |
| `sections.csv` | One row for each page and for each section that has an id |
| `pages.csv` | A short name for a page, shown in parentheses after short titles |
| `categories.csv` | A summary for each category that holds several entries |

### jobs.csv columns

| Column | Description |
|--------|-------------|
| `job` | A unique number. Reference groups use `reference` or `glossary` instead. |
| `title` | The full outcome title, visible to maintainers only. |
| `category` | The category name. |
| `statement` | The outcome statement in "When ..., I want ..., so I can ..." form. Not published. |
| `summary` | A short description shown on the landing page and the start page. The first sentence appears on the start page. |
| `status` | `accepted` or `proposed`. Not published. |
| `nav_title` | A short label for the sidebar and the landing page heading, 2 to 5 words. When empty, the full title is used. No two entries may share a label. |
| `orient` | An optional sentence shown below the abstract on the landing page, before the first heading. It tells the reader how the page is laid out, for example "Pick the data store and the installation method that fit your platform." Leave empty where it would add nothing. |

### groups.csv columns

| Column | Description |
|--------|-------------|
| `job` | The entry number from `jobs.csv`, or `reference` or `glossary`. |
| `group` | A unique key within the entry. Lowercase letters, digits, and hyphens. |
| `title` | The heading on the landing page. Names the thing a reader looks for. |
| `summary` | One sentence shown below the heading. For alternatives, say when to choose this option. For steps, say what the step achieves. Reference and glossary groups have no summary. |
| `order` | Sorts the groups within the entry. Leave gaps for new groups. |
| `status` | `accepted` or `proposed`. |

### sections.csv columns

| Column | Description |
|--------|-------------|
| `page` | The page path relative to `modules/ROOT/pages`. |
| `section` | The id as written in the source. Empty for the page-level row. |
| `job` | The entry number, `reference`, `glossary`, or `start`. |
| `group` | The group key from `groups.csv`. Empty for the start page. |
| `status` | `accepted` or `proposed`. |
| `qualifier` | Text shown in parentheses after the section title. Leave empty for most rows. Write `none` to suppress the page short name, `page` to add it to a longer title, or your own text. |

The order of the rows within each group determines the link order on the landing page and in the sidebar. Keep related sections together and in the order a reader would follow.

### pages.csv columns

| Column | Description |
|--------|-------------|
| `page` | The page path. |
| `short_name` | A short name shown in parentheses after a section title that has one or two words. |

### categories.csv columns

| Column | Description |
|--------|-------------|
| `category` | The name of a category, as written in `jobs.csv`. |
| `summary` | One or two sentences that say what the entries of the category cover. It is the abstract of the page of the category. |

A category that holds several entries needs a row, because its label in the sidebar opens a page of its own, `modules/<category>/pages/index.adoc`, which lists the entries with their summaries. A category with one entry needs no row: its label opens the landing page of that entry.

## Landing page rendering

The heading of a landing page is the label that opens it: the name of the category when the entry is the only one in its category, and the `nav_title` otherwise. The address always comes from the `nav_title`.

A landing page shows the groups of its entry in the order of `groups.csv`. An entry with one group lists the links of that group directly below the abstract, and the sidebar lists them directly below the entry, because the group would repeat the entry.

- A group with more than one link is a heading, the summary sentence, and a bullet list of the links.
- A group with one link has that link as its heading, with the title of the group as the link text, and the summary sentence below it. The sidebar shows the same link, with the same text, without a fold. So give such a group a title that names what the link opens.

The Reference page is one list. A reference group with several links is an entry with its links below it, and a reference group with one link is that link.

The list on the start page has a heading for each category. A category with one entry has the link in its heading and the first sentence of the summary below it. A category with several entries lists them, each with the first sentence of its summary.

## Add a row when you add a section

1. Give the section an id, for example `[id="my-section_{context}"]`.
2. Add a row to `sections.csv` with the page, the id, the entry number, a group key from `groups.csv`, and the status `proposed`.
3. If no group fits, add one to `groups.csv` with a title, a one-sentence summary, an order, and the status `proposed`.
4. Add an entry only when its outcome differs from every other entry and several sections serve it. Give the entry the next free number, the status `proposed`, and a row in `jobs.csv` next to the other entries of its category.
5. For a new page, add a row for the page itself and a row for each of its sections that has an id. If the page has a section title of one or two words, add a short name for the page to `pages.csv`.
6. Generate the navigation again.

When you rename an id or remove a section, change or remove its row.

## Add a category

1. Add a row to `jobs.csv` with the category name. The category appears in the sidebar in the order of its first row in `jobs.csv`.
2. Generate the navigation. The generator creates the module directory, the landing page, and the sidebar entry.
3. The start-page list and the sidebar pick up the new category automatically.

## Generate the navigation

From the root of the repository, with Node.js 20 or later:

```
node docs/job-map/job-map.js
```

Commit the tables and the generated files together. Do not edit generated files by hand. A run removes a generated file that the tables no longer produce. If the check reports an unexpected file in a category module, delete it.

## Check your change

```
node docs/job-map/job-map.js --check
node --test docs/job-map/job-map.test.js
```

The check fails when:

- a page or a section with an id has no row
- a row points at a section that does not exist
- a row names an entry or a group that is not defined, or a group holds no section
- a status is not `accepted` or `proposed`
- an accepted row is in a proposed group, or an accepted group is under a proposed entry
- two links in one group would show the same text
- two entries have the same sidebar label or the same address
- a file in a category module differs from what the tables generate

A line that starts with `note:` is not a problem. The check exits with 0 when it prints only notes.
