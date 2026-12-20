# Sumika — work plan

Working order for building the app end to end. Every step ends with a real check on the
emulator (or a unit test where the logic allows it) before the next one starts. A step is
"done" only when its check passed; anything not verified is written in the step's notes.

Rules while working alone:
- English UI only; translations are a later block.
- Hybris Android look: read the matching Hybris Compose screen before building a new one.
- No servers of ours. Public APIs only where a feature needs them (AniList, Jikan).
- Commit locally after every block; never push, publish or release without an explicit OK.
- Never download or install anything new without an explicit OK (extensions already
  installed on the emulator: MangaDex, Mangaworld).

## Block A — Read a manga (phase 1)

| # | Step | Check |
|---|------|-------|
| A1 | Database (Room): series, chapters, progress, read time | Build; unit tests for chapter-number parsing and chapter sync |
| A2 | Series page: cover header, cover colour, AniList/MAL scores, add to library, chapters with date/scanlator/progress/read time | Open a MangaDex and a Mangaworld series from Explore; screenshot |
| A3 | Online reader: RTL / LTR / vertical pages with zoom, long strip, tap zones, page slider, next/previous chapter, end card | Read a full Mangaworld chapter and a MangaDex chapter; progress and read time saved in the DB |
| A3b | Reader options: scale type (fit screen / width / height / original / smart), background (black / white / grey / auto), page gap in strip, side padding in strip, keep screen on, show page number, tap zones on/off and inverted, volume keys to turn pages, double-tap zoom, auto-scroll for the long strip and auto page-turn with adjustable speed, brightness filter, grayscale / invert colours, crop white borders | Each option toggled on the emulator changes the page as expected |
| A4 | Explore search + source filters (tags, sort) | Search on both sources; apply a genre and a sort filter |
| A5 | Settings download icon like Hybris (`Icons.Rounded.Download`) | Screenshot of Settings |
| A6 | Cover loading speed | Measured with empty caches, compared with the earlier baseline |

## Block B — Daily use (phase 2)

| # | Step | Check |
|---|------|-------|
| B1 | Library: grid of saved series, categories, filters (unread, downloaded, completed), sort | Add/remove series; filters change the grid |
| B2 | History: Home row "Recently read" + full vertical list; read time and last read on every item | Read two chapters, both appear in order with times |
| B3 | Updates: Library top-right button checks followed series; list with chapter and release date; background check with WorkManager | New chapters appear after a check (simulate by deleting a chapter row) |
| B4 | Home: Continue reading card (cover colour), Popular from the favourite source (chosen by the user), recommendations from the user's genres | Pick a favourite source; Home shows its popular list |
| B5 | Downloads: queue, pause/resume, survives restart, offline reading, delete | Download a chapter, airplane mode, read it |
| B6 | Settings pages: reader defaults, downloads, library, storage (clear cache), security (app lock) | Each toggle changes behaviour |

## Block C — First public release (phase 3)

| # | Step | Check |
|---|------|-------|
| C1 | Release signing key kept outside the repo; in-app updater works across versions | Install v(n) then update to v(n+1) from the app |
| C2 | R8 release build keeps extensions working | Release APK: install MangaDex, browse, read |
| C3 | GitHub Release with the APK | Needs the user's OK |

## Block D — Tracking and backup (phase 4)

| # | Step | Check |
|---|------|-------|
| D1 | AniList and MyAnimeList tracking (OAuth in the browser, no server of ours) | Login, progress synced after reading |
| D2 | Backup/restore, including Mihon `.tachibk` import | Round-trip backup; import a Mihon backup made on the emulator |
| D3 | Local files: CBZ / ZIP / folders / EPUB images | Read a CBZ from the device |

## Block E — Beyond Mihon

| # | Step | Check |
|---|------|-------|
| E1 | Volumes view for chapters | Grouped list on a series with volume numbers |
| E2 | Same series from more sources (merge, pick per chapter) | Merge MangaDex + Mangaworld copies |
| E3 | Sync through a folder the user picks (no server) | Two installs share progress via the folder |
| E4 | Translations into other languages | App in another language shows that language everywhere |
