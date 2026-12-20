# Sumika – development plan

Sumika (住みか, "shelter, home") is an open-source, Android-only manga reader.
The reference features are those of Mihon (list in `MIHON-FEATURES.md`), the visual style
is that of Hybris Android (`DESIGN.md`), and the code is written from scratch.

## Fixed constraints

| Constraint | Decision |
|---|---|
| License | Apache-2.0 |
| Servers | None of our own: everything is local; sync only to the user's own spaces (a folder they choose, synced by their own cloud, their own WebDAV) |
| Distribution | GitHub only (Releases). No Play Store |
| Extensions | Full compatibility with Tachiyomi/Mihon extensions (lib 1.6), installed as **private extensions** (APK copied into the app's internal folder and loaded with a class loader, without installing it in the system) |
| Code | Our own UI, architecture and data model. Only exception: the contract with the extensions (`eu.kanade.tachiyomi.source.*`, `eu.kanade.tachiyomi.network.*`, Injekt, OkHttp, jsoup, RxJava 1) must have the same names and signatures the extensions expect, otherwise they won't load |
| Telemetry | None (no Firebase, no analytics) |

## Stack

Kotlin, Jetpack Compose Material 3, Haze for the glass effect, Coil 3, OkHttp 5, kotlinx.serialization,
Room, WorkManager. The app's Kotlin runtime must be at least the one the
extensions are compiled with (currently Kotlin 2.4 and OkHttp 5.4 in keiyoushi/extensions-source).

## Phases

| Phase | Content | Done when |
|---|---|---|
| **0. Foundations** | Multi-module Gradle project, Hybris-style design system, shell with 4 tabs (Home, Explore, Library, Settings), hub-style settings, splash with the logo | Debug build is green, the app opens on the emulator and the 4 tabs and the settings work |
| **1. Local reader** | CBZ/ZIP/EPUB/folders; page mode (left→right, right→left, vertical), double page, long strip; tap zones; color filters; preload | A 200 MB chapter with no memory errors, smooth scrolling on a modest device |
| **2. Extensions and sources** | Extension contract, loading as private extensions, repositories added by the user (none preset), trust by signature, WebView for Cloudflare, global search, filters | The most used keiyoushi extensions install and return catalog, details, chapters and pages |
| **3. Library, updates, downloads** | Categories (also nested), filters and sorting, periodic updates, download queue with scanlator priority, history | Updating 300 series without freezes, downloads resumed after a restart |
| **4. Tracking and backup** | AniList, MyAnimeList, Kitsu, MangaUpdates, Shikimori, Bangumi, Komga, Kavita, Suwayomi; two-way tracking; backup and import of Mihon backups (`.tachibk`) | Import of a real Mihon backup with no losses |
| **5. Beyond Mihon** | Mihon's most voted requests: volumes, multiple sources for the same series, sync between devices via the user's folder, long-strip navigation, metadata editing, upscaling | Each feature with its tests |

## What sets us apart from Mihon (most voted requests on GitHub, December 2026)

1. Sync between devices (78 votes) — without a server: sync file in a user's folder.
2. Volumes (24) — in the data model from the start.
3. Multiple sources for the same series (15) and scanlator priority (14).
4. Two-way tracking (15 + 13).
5. Long-strip navigation like a web page (12).
6. Subcategories (12) and source categories (11).
7. Metadata editing (17).

## Project requests (December 2026)

| Request | How | Phase |
|---|---|---|
| Update from within the app | Reads the public GitHub Releases (tag `vX.YY-alpha`), checks the APK's size and SHA-256, installs with PackageInstaller. Done in phase 0 | 0 |
| Ko-fi in Settings | Row at the bottom of the hub, as in Hybris. Done in phase 0 | 0 |
| History in Home | Horizontal row of covers like Hybris's "recently listened"; a button opens the full vertical list | 3 (data from the phase 1 reader) |
| Reading time | For each series and chapter: total time read and last read ("read 2 h 14 min · yesterday"); the reader only measures time while the page is in the foreground | 1 (measuring) and 3 (display) |
| Library news | Button at the top right of the Library: checks the followed series and shows which chapters came out and when (the source's date, if there is one, and the date Sumika found them) | 3 |
| Recommended in Home | No servers of our own, everything on the phone: (a) genres and tags of the series read, weighted by reading time, compared with the "Popular" and "Latest" lists of the installed sources; (b) if a tracker is connected, its public recommendations (for example AniList). No data leaves the phone beyond the normal requests to the sources | 3 (a), 4 (b) |
| Translations | The app starts out in English only; other languages in a dedicated step (the translated strings already written are in the git history) | after phase 2 |
| Colors from covers | Not on the whole app: the global accent stays the chosen color (Crimson by default). The cover color applies only on the series page and on the "Continue reading" card in Home; vivid color (not dominant), corrected for black, gradient, saved per series. "Adaptive" becomes the "Colors from covers" switch, on by default | with the series page |
| "Popular" in Home | The user picks their favorite extension (changeable at any time); Home shows scrollable rows with the "Popular" and "Latest" works of that source, like the "Trending" rows in Hybris. Uses the functions every extension already offers (`getPopularManga`, `getLatestUpdates` if `supportsLatest`). "Popular" is the order decided by the site, not a count of ours. Without extensions, Home invites the user to add one | 2 |
