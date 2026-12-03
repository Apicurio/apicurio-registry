# Documentation job map

The job map places every page of the Apicurio Registry documentation, and every section that has an id, under the job that a user wants to get done. `job-map.js` reads the job map and generates a navigation by job in `docs/modules/jtbd`.

This directory is not published. Antora builds the site from `docs/antora.yml` and `docs/modules` only.

The navigation by job is a preview, and the job map is open for review. It changes no page.

## Jobs, groups, and the map

A **job** is an outcome that a user wants. Job 3 is "Run a registry whose content survives restarts and fits your infrastructure". Its statement has the form "When ..., I want to ..., so I can ...". A job is not a feature. Its title states the outcome, and does not name the feature that provides it.

A **group** is one step of a job. Job 3 has the groups "Comparison of data store options", "Install with Docker", and seven more, in the order of the work.

The **map** has one row for each page and for each section that has an id. The row names the job and the group that the section helps with:

```
page,section,job,group,status,qualifier
getting-started/assembly-installing-registry-docker.adoc,installing-registry-sql-storage_{context},3,install-with-docker,proposed,
```

This row places "Installing Apicurio Registry with SQL database storage" in the group `install-with-docker` of job 3. The page of job 3 shows it there.

## The tables

`jobs.csv` lists the jobs in the order of the navigation, and `groups.csv` the groups of each job. `sections.csv` is the map. `pages.csv` gives a short name to a page.

- `job` is a job number, `reference`, `glossary`, or `start` for the start page of the site.
- `status` is `accepted` for a placement that comes from the first draft of the job map, and `proposed` for a first placement that needs a review. A group and a job have the same two values. The project team has not reviewed either kind. The status is the record of what still needs a review. The navigation does not show the status.
- `section` is the id as written in the page. The row for a page has the id of its title, if any.
- `order` sorts the groups of a job. Leave gaps for new groups.
- `qualifier` is text that the navigation shows in parentheses after the section title. Leave it empty in most rows. A title of one or two words, such as "Overview", gets the `short_name` of its page from `pages.csv`. Write `none` to show such a title alone, `page` to add the short name to a longer title, or text of your own.

The groups of `reference` and `glossary` have no summary. Every group of a job has one.

## Sections, ids, and conditions

A heading without an id has no row. It belongs to the nearest section above it that has a row, and the navigation cannot link to it. The check prints the number of such headings as a note and does not fail. To link to a heading, give it an id and add a row. A heading that a page includes from a partial counts as a heading of that page.

The generator reads the `ifdef` and `ifndef` conditions in the pages. A section inside `ifdef::service-registry-downstream[]` needs a row like any other section. This site does not show that section, so the navigation leaves it out. No column records the conditions.

## The two forms of the navigation

`docs/antora.yml` decides the form of `docs/modules/jtbd/nav.adoc`.

- When `antora.yml` lists the file with the current navigation, the file is a short list below the current chapters. It has the heading "Documentation by job (preview)", the categories, and a link to the page of each job. It has no groups and no links to sections, so the sidebar of every page stays small.
- When `antora.yml` lists the file alone, the file is the whole sidebar, with every group and every link to a section.

In both forms, the page of a job lists its groups and their sections, and the overview page lists the reference groups. The overview page has one note, which says that the navigation by job is a preview. The generated files include the shared attributes file, so a title keeps an attribute such as `{registry}` as the page writes it.

## Add a row when you add a section

1. Give the section an id, for example `[id="my-section_{context}"]`.
2. Add a row to `sections.csv` with the page, the id, the job, a group of that job from `groups.csv`, and the status `proposed`.
3. If no group fits, add one to `groups.csv` with a title, a one-sentence summary, an order, and the status `proposed`.
4. Add a job only when its outcome differs from the outcome of every other job, and several sections serve it. Give the job the next free number, the status `proposed`, and a row in `jobs.csv` next to the other jobs of its category.
5. For a new page, add one more row for the page itself. If the page has a section title of one or two words, also add a short name for the page to `pages.csv`.
6. Generate the navigation again.

When you rename an id or remove a section, change or remove its row.

## Generate the navigation

From the root of the repository, with Node.js 20 or later and nothing else:

```
node docs/job-map/job-map.js
```

Commit the tables and the files in `docs/modules/jtbd` together. Do not edit the generated files by hand, because the next run overwrites them. The directory holds generated files only. A run removes a generated file that the tables no longer produce, such as the page of a job that you removed. If the check reports a file there that the tables do not generate, delete the file.

## Check your change

```
node docs/job-map/job-map.js --check
node --test docs/job-map/job-map.test.js
```

The check writes nothing. It fails, and names each problem, when:

- a page, or a section with an id, has no row
- a row points at a section that does not exist
- a row names a job or a group that is not defined, or a group holds no section
- a status is not `accepted` or `proposed`
- an accepted row is in a proposed group, or an accepted group is under a proposed job
- two links in one group would show the same text
- a file in `docs/modules/jtbd` differs from what the tables generate

The last case also happens when you change a section title. Generate the navigation again.

A line that starts with `note:` is not a problem. The check exits with 0 when it prints only notes.
