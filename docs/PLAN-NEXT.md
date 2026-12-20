# Sumika — next block: anime downloads and premium-style features

Planned and reviewed by Claude; each step is implemented by an Antigravity agent, then
reviewed (diff, build, unit tests, lint, emulator check) before the next one starts.
One writer at a time: no two steps touch the repo together.

## Rules for every step

- English UI text, new strings only in `app/src/main/res/values/strings.xml`.
- No "Mihon", "Aniyomi" or "Tachiyomi" in user-visible text.
- UI in the existing Sumika style (Hybris Android): reuse `core/designsystem` components
  (`SettingsSwitch`, `NavigationRow`, `GlassDialog`, `GlassMenu`, `PillChip`, `SubPage`…).
- Every download control uses `Icons.Rounded.Download` (done: `Icons.Rounded.DownloadDone`),
  the same icon as the Downloads row in Settings.
- The anime engine sleeps in Manga mode: nothing anime (extensions, players, download
  manager) may be created unless `ContentMode.ANIME` is active or a job explicitly wakes it.
- Incognito mode: nothing new may record reading or watching activity while it is on.
- Database changes only through a Room migration with the schema exported in `app/schemas`.
- Build with JDK 17:
  `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` must pass.
- Do not commit, push or publish; do not touch signing files or `local.properties`.

## Architecture decisions

- **Per-title data (database 7 → 8, step A)**: new nullable columns, one migration:
  `manga.note`, `manga.custom_cover`, `manga.reader_orientation`, `manga.reader_background`,
  `anime.note`, `anime.custom_cover`, `category.hidden`, `anime_category.hidden`,
  plus table `scanlator_priority(manga_id, scanlator, rank)`. Backup carries the new fields.
- **Anime downloads (steps B, C)**: Media3 `DownloadManager` + a `DownloadService`
  (foreground, dataSync), created lazily by `AnimeEngine` and released with it. A separate
  `SimpleCache` in `filesDir/anime-downloads` with `NoOpCacheEvictor` (never evicted, unlike
  the streaming cache). Download id = episode id. Headers come from the extension's `Video`
  through a `ResolvingDataSource`; the video is chosen by the preferred quality setting.
  HLS and progressive both supported; DRM is not. Playback: if an episode is downloaded the
  player reads it from the download cache (works offline), else it streams as today.
  Settings: quality, Wi-Fi only, delete after watching, parallel downloads.
- **Manga parallel downloads (step D)**: 1–5 chapters at a time (setting, default 2), pages
  of one chapter still in order; queue and resume unchanged.
- **Scanlator priority (step G)**: ranked list per series; chapters with the same number keep
  only the best-ranked group when "Skip duplicates" is on.
- **Scheduled backups (step H)**: WorkManager periodic job writing to the backup folder the user
  picked; keeps the last N files.
- **App lock (step I)**: `androidx.biometric` BiometricPrompt with device credential fallback;
  lock on start and after N minutes in background; hidden categories need the unlock.

## Steps

| Step | Content |
|---|---|
| A | Database 8, DAO methods, backup fields, migration test |
| B | Anime download engine (manager, service, cache, quality choice, offline playback) |
| C | Anime download UI: episode buttons, "download unwatched", Downloads page, settings; download icon unified |
| D | Manga parallel downloads setting |
| E | Notes and custom cover (manga and anime): series page UI |
| F | Reader per title: rotation lock and background; hold-to-scroll in long strip |
| G | Scanlator priority and skip duplicates |
| H | Scheduled backups; clearing history can mark chapters unread |
| I | App lock and hidden categories |
| J | Saved source filters (manga and anime Explore) |
