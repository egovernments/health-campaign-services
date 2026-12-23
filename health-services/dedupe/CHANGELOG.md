# Changelog

## 0.2.0 - 2026-12-22

- Reports a double dose also when the kept child gets the dose after the merge.
- Decides up to 100 links in one call, with one result for each link.
- Returns the number of links with the search.
- Adds the records for access control, the console module and its texts in `setup/`.
- A merged link does not become `BLOCKED` when a person joins the household of the duplicate later.

## 0.1.0 - 2026-12-22

- First version: finds possible duplicate children, stores a link for review, and merges or undoes approved links through the HCM APIs.
