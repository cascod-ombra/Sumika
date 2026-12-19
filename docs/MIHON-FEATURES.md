# Mihon: user-facing feature inventory

Source: Mihon (https://github.com/mihonapp/mihon, Apache-2.0) at commit e432937, 2026-12-16. Reference list only: Sumika does not copy Mihon code.
Evidence paths are relative to the repo root. `plurals.xml` does not exist in this clone; the base strings file is the only plural-free source used.

## Library

- Grid, list and cover-only display modes — `i18n/src/commonMain/moko-resources/base/strings.xml:121`
- Display badges for downloaded, unread, local and language — `i18n/src/commonMain/moko-resources/base/strings.xml:125`
- Show category tabs in library — `i18n/src/commonMain/moko-resources/base/strings.xml:129`
- Show number of items per category — `i18n/src/commonMain/moko-resources/base/strings.xml:130`
- Continue reading button in library — `i18n/src/commonMain/moko-resources/base/strings.xml:131`
- Items per row (grid columns) setting — `i18n/src/commonMain/moko-resources/base/strings.xml:289`
- Filter by unread entries — `i18n/src/commonMain/moko-resources/base/strings.xml:58`
- Filter by bookmarked entries — `i18n/src/commonMain/moko-resources/base/strings.xml:56`
- Filter by tracked entries — `i18n/src/commonMain/moko-resources/base/strings.xml:57`
- Filter by customized update frequency — `i18n/src/commonMain/moko-resources/base/strings.xml:59`
- Downloaded-only filter for library entries — `i18n/src/commonMain/moko-resources/base/strings.xml:721`
- Sort alphabetically — `i18n/src/commonMain/moko-resources/base/strings.xml:61`
- Sort by total entries and total chapters — `i18n/src/commonMain/moko-resources/base/strings.xml:62`
- Sort by last read and last update check — `i18n/src/commonMain/moko-resources/base/strings.xml:64`
- Sort by unread count and latest chapter — `i18n/src/commonMain/moko-resources/base/strings.xml:66`
- Sort by chapter fetch date and date added — `i18n/src/commonMain/moko-resources/base/strings.xml:68`
- Sort by tracker score — `i18n/src/commonMain/moko-resources/base/strings.xml:70`
- Sort randomly — `i18n/src/commonMain/moko-resources/base/strings.xml:71`
- Per-category sort and display settings — `i18n/src/commonMain/moko-resources/base/strings.xml:319`
- Add category — `i18n/src/commonMain/moko-resources/base/strings.xml:92`
- Rename category — `i18n/src/commonMain/moko-resources/base/strings.xml:94`
- Delete category — `i18n/src/commonMain/moko-resources/base/strings.xml:97`
- Set categories for an entry — `i18n/src/commonMain/moko-resources/base/strings.xml:95`
- Default category setting, or always ask — `i18n/src/commonMain/moko-resources/base/strings.xml:317`
- Open a random library entry — `i18n/src/commonMain/moko-resources/base/strings.xml:91`
- Hide missing-chapter indicators — `i18n/src/commonMain/moko-resources/base/strings.xml:335`
- Mark duplicate read chapter as read after reading — `i18n/src/commonMain/moko-resources/base/strings.xml:332`
- Mark duplicate read chapter as read after fetching new chapter — `i18n/src/commonMain/moko-resources/base/strings.xml:333`
- Possible-duplicates warning for similar library titles — `i18n/src/commonMain/moko-resources/base/strings.xml:785`
- Migrate entries to another source — `i18n/src/commonMain/moko-resources/base/strings.xml:118`
- Select all and select inverse for bulk actions — `i18n/src/commonMain/moko-resources/base/strings.xml:76`
- Library list export — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:387`
- Global update of library entries — `i18n/src/commonMain/moko-resources/base/strings.xml:85`

## Updates

- Recent updates tab — `i18n/src/commonMain/moko-resources/base/strings.xml:28`
- Automatic library update interval setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsLibraryScreen.kt:156`
- Update interval options: 6h, 12h, daily, 2 days, 3 days, weekly — `i18n/src/commonMain/moko-resources/base/strings.xml:295`
- Update restriction: only on Wi-Fi — `i18n/src/commonMain/moko-resources/base/strings.xml:302`
- Update restriction: only on unmetered network — `i18n/src/commonMain/moko-resources/base/strings.xml:303`
- Update restriction: only when charging — `i18n/src/commonMain/moko-resources/base/strings.xml:304`
- Skip entries with unread chapters during update — `i18n/src/commonMain/moko-resources/base/strings.xml:308`
- Skip entries with "Completed" status during update — `i18n/src/commonMain/moko-resources/base/strings.xml:309`
- Skip unstarted entries during update — `i18n/src/commonMain/moko-resources/base/strings.xml:310`
- Predict next release time (smart update) — `i18n/src/commonMain/moko-resources/base/strings.xml:311`
- Unread count badge on Updates icon — `i18n/src/commonMain/moko-resources/base/strings.xml:312`
- Refresh cover and details when updating library — `i18n/src/commonMain/moko-resources/base/strings.xml:314`
- Filter updates by unread — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:78`
- Filter updates by downloaded — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:71`
- Filter updates by started — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:85`
- Filter updates by bookmarked — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:92`
- Filter updates by category — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:49`
- Filter updates by excluded scanlators — `app/src/main/java/eu/kanade/presentation/updates/UpdatesFilterDialog.kt:112`
- Update library manga titles to match source (advanced) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:317`

## History

- Reading history tab — `i18n/src/commonMain/moko-resources/base/strings.xml:20`
- Clear reading history — `i18n/src/commonMain/moko-resources/base/strings.xml:923`
- Clear database of entries not saved in library — `i18n/src/commonMain/moko-resources/base/strings.xml:679`
- Keep entries with read chapters when clearing database — `i18n/src/commonMain/moko-resources/base/strings.xml:683`
- Incognito mode pauses reading history — `i18n/src/commonMain/moko-resources/base/strings.xml:722`
- Incognito mode for extensions (pause history per extension) — `i18n/src/commonMain/moko-resources/base/strings.xml:724`
- Incognito notification with action to disable incognito — `i18n/src/commonMain/moko-resources/base/strings.xml:725`
- Empty-state message when no recent manga — `app/src/main/java/eu/kanade/presentation/history/HistoryScreen.kt:81`

## Browse & Sources

- Latest source browsing tab — `i18n/src/commonMain/moko-resources/base/strings.xml:759`
- Popular source browsing tab — `i18n/src/commonMain/moko-resources/base/strings.xml:760`
- Pin a source — `i18n/src/commonMain/moko-resources/base/strings.xml:133`
- Disable a source — `i18n/src/commonMain/moko-resources/base/strings.xml:132`
- Hide entries already in library from browse results — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt:46`
- Global search across installed sources — `i18n/src/commonMain/moko-resources/base/strings.xml:75`
- Local source for reading your own files — `i18n/src/commonMain/moko-resources/base/strings.xml:753`
- Local source help guide — `i18n/src/commonMain/moko-resources/base/strings.xml:763`
- Local source "order by" option — `i18n/src/commonMain/moko-resources/base/strings.xml:766`
- Open source page in WebView — `i18n/src/commonMain/moko-resources/base/strings.xml:116`
- Source groups: last used, pinned, other — `i18n/src/commonMain/moko-resources/base/strings.xml:754`
- Retry a failed source page load — `i18n/src/commonMain/moko-resources/base/strings.xml:106`
- Add extension store by index URL — `i18n/src/commonMain/moko-resources/base/strings.xml:402`
- Deep-link prompt to add an extension store — `i18n/src/commonMain/moko-resources/base/strings.xml:403`
- Remove extension store — `i18n/src/commonMain/moko-resources/base/strings.xml:404`
- Extension stores settings entry — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt:49`
- Allowed content warnings filter (Safe, Mixed, 18+) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt:67`
- Highest content rating for extensions — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt:94`
- Apply content warnings to already-installed extensions — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsBrowseScreen.kt:107`

## Extensions

- Install extensions — `i18n/src/commonMain/moko-resources/base/strings.xml:347`
- Update a single extension — `i18n/src/commonMain/moko-resources/base/strings.xml:344`
- Update all extensions — `i18n/src/commonMain/moko-resources/base/strings.xml:345`
- Extension status labels: pending, downloading, installing, installed — `i18n/src/commonMain/moko-resources/base/strings.xml:348`
- Orphaned extension notice (no longer in any store) — `i18n/src/commonMain/moko-resources/base/strings.xml:346`
- Trust an unknown extension — `i18n/src/commonMain/moko-resources/base/strings.xml:352`
- Revoke trust for all unknown extensions — `i18n/src/commonMain/moko-resources/base/strings.xml:390`
- Uninstall extension — `i18n/src/commonMain/moko-resources/base/strings.xml:366`
- Extension info screen (version, language, warning) — `i18n/src/commonMain/moko-resources/base/strings.xml:373`
- Content warning labels: Safe, Mixed, 18+ — `i18n/src/commonMain/moko-resources/base/strings.xml:376`
- Filtered extension state when its content warning is not selected — `i18n/src/commonMain/moko-resources/base/strings.xml:354`
- Not-loaded extension details — `i18n/src/commonMain/moko-resources/base/strings.xml:356`
- Copy extension stack trace — `i18n/src/commonMain/moko-resources/base/strings.xml:358`
- Unsupported extension message — `i18n/src/commonMain/moko-resources/base/strings.xml:361`
- Installer choice: Legacy, PackageInstaller, Shizuku, Private — `i18n/src/commonMain/moko-resources/base/strings.xml:383`
- Shizuku not-running guidance — `i18n/src/commonMain/moko-resources/base/strings.xml:388`
- Permission warning for installing extensions — `i18n/src/commonMain/moko-resources/base/strings.xml:381`
- Extension install progress notification — `i18n/src/commonMain/moko-resources/base/strings.xml:382`
- Error message when available extensions fail to load — `i18n/src/commonMain/moko-resources/base/strings.xml:372`

## Manga details

- Add entry to library and "in library" state — `i18n/src/commonMain/moko-resources/base/strings.xml:781`
- Status labels: ongoing, completed, licensed, hiatus, upcoming — `i18n/src/commonMain/moko-resources/base/strings.xml:770`
- Expand and collapse manga info header — `app/src/main/java/eu/kanade/presentation/manga/components/MangaInfoHeader.kt:687`
- Edit custom cover — `app/src/main/java/eu/kanade/presentation/manga/components/MangaCoverDialog.kt:142`
- Delete custom cover — `app/src/main/java/eu/kanade/presentation/manga/components/MangaCoverDialog.kt:158`
- Share cover image — `app/src/main/java/eu/kanade/presentation/manga/components/MangaCoverDialog.kt:115`
- View chapters list — `i18n/src/commonMain/moko-resources/base/strings.xml:99`
- Chapter filter by unread — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:147`
- Chapter filter by bookmarked — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:152`
- Chapter filter by downloaded — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:142`
- Chapter sort by source order — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:198`
- Chapter sort by chapter number — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:199`
- Chapter sort by upload date — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:200`
- Chapter display: show title, chapter number, thumbnail — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:219`
- Set chapter settings as default for library — `app/src/main/java/eu/kanade/presentation/manga/ChapterSettingsDialog.kt:76`
- Mark chapter as read or unread — `i18n/src/commonMain/moko-resources/base/strings.xml:78`
- Mark previous chapters as read — `i18n/src/commonMain/moko-resources/base/strings.xml:80`
- Bookmark and unbookmark chapters — `i18n/src/commonMain/moko-resources/base/strings.xml:82`
- Download chapters — `i18n/src/commonMain/moko-resources/base/strings.xml:81`
- Delete downloaded chapters — `i18n/src/commonMain/moko-resources/base/strings.xml:19`
- Cancel all downloads for a series — `i18n/src/commonMain/moko-resources/base/strings.xml:139`
- Share entry — `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt:138`
- Copy link to clipboard — `i18n/src/commonMain/moko-resources/base/strings.xml:114`
- Open entry in browser — `i18n/src/commonMain/moko-resources/base/strings.xml:111`
- Open entry in WebView — `app/src/main/java/eu/kanade/presentation/manga/components/MangaInfoHeader.kt:243`
- Notes per entry — `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt:145`
- Edit entry categories from entry screen — `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt:122`
- Migrate entry from entry screen — `app/src/main/java/eu/kanade/presentation/manga/components/MangaToolbar.kt:130`
- Tracking tab on entry screen — `app/src/main/java/eu/kanade/presentation/manga/components/MangaInfoHeader.kt:233`
- Expected next update display — `app/src/main/java/eu/kanade/presentation/manga/components/MangaInfoHeader.kt:220`
- Edit cover action — `i18n/src/commonMain/moko-resources/base/strings.xml:98`

## Reader

- Default reading mode setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:39`
- Reading mode: Default (follow setting) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:31`
- Reading mode: Paged left to right — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:32`
- Reading mode: Paged right to left — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:39`
- Reading mode: Paged vertical — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:46`
- Reading mode: Long strip (webtoon) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:53`
- Reading mode: Long strip with gaps (continuous vertical) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:60`
- WebGPU viewer path for paged and strip modes — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReadingMode.kt:82`
- Default rotation setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:90`
- Orientation options: free, portrait, landscape, reverse portrait — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderOrientation.kt:14`
- Locked portrait orientation option — `i18n/src/commonMain/moko-resources/base/strings.xml:517`
- Tap zone layout: L-shaped — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/navigation/LNavigation.kt:17`
- Tap zone layout: Kindle-ish — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/navigation/KindlishNavigation.kt:17`
- Tap zone layout: Edge — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/navigation/EdgeNavigation.kt:17`
- Tap zone layout: Right and Left — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/navigation/RightAndLeftNavigation.kt:17`
- Tap zone layout: Disabled — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/navigation/DisabledNavigation.kt:16`
- Tap regions: menu, previous, next, left, right — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/viewer/ViewerNavigation.kt:21`
- Tap zones overlay shown briefly when reader opens — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:57`
- Invert tap zones: none, horizontal, vertical, both — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:278`
- Volume keys turn pages or scroll — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:406`
- Invert volume keys — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:411`
- Show actions on long tap — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:443`
- Background color: white, gray, black, automatic — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:298`
- Fullscreen reading — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:104`
- Show content in display cutout area — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:108`
- Display cutout mode: ignore, avoid, shift — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:391`
- Keep screen on — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:113`
- Show page number — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:117`
- Show current reading mode briefly when reader opens — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:52`
- Scale type: fit screen, stretch, fit width, fit height, original, smart fit — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:245`
- Zoom start position: automatic, left, right, center — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:252`
- Crop borders for paged mode — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:256`
- Crop borders for long strip — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:353`
- Crop instead of zoom — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:233`
- Automatically zoom into wide images — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:260`
- Pan wide images — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:265`
- Double tap to zoom — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:384`
- Disable double tap gestures — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:235`
- Double tap animation speed: none, normal, fast — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:48`
- Animate page transitions — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:62`
- Transition animations: basic, page flip, stack, sphere, cube, fade — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:366`
- Separate transition animation for dual-page view — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:218`
- Always show chapter transition page — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:185`
- Split wide pages into two pages — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:270`
- Invert split page placement — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:278`
- Rotate wide pages to fit — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:284`
- Flip orientation of rotated wide pages — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:292`
- Dual page view: never, always, when wide — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:397`
- Long strip side padding — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:338`
- Sensitivity for hiding menu on scroll — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:349`
- Disable zoom out in long strip — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:388`
- Vertical chapter navigator for long strip — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:418`
- Place vertical navigator on left side — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:422`
- Vertical navigator height — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:429`
- Auto scroll (scroll or turn pages on its own) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:194`
- Auto scroll controls shown in reader menu — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:198`
- Auto scroll interval setting — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:209`
- Skip chapters marked read — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:173`
- Skip filtered chapters — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:177`
- Skip duplicate chapters — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:181`
- Load pages ahead only on Wi-Fi — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:66`
- Flash screen on page change for e-ink — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:134`
- Flash duration in milliseconds — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:140`
- Flash every N pages — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:147`
- Flash colour: black, white, white and black — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:272`
- Disable image tiles during rendering — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:229`
- Show all tiles together before display — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:231`
- High-quality renderer (advanced setting) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:344`
- Custom brightness — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:156`
- Grayscale filter — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:166`
- Inverted colors filter — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:168`
- Custom color filter — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:160`
- Color filter values: red, green, blue, alpha — `i18n/src/commonMain/moko-resources/base/strings.xml:519`
- Color filter blend modes: overlay, multiply, screen — `i18n/src/commonMain/moko-resources/base/strings.xml:450`
- Color filter blend modes: dodge/lighten, burn/darken — `i18n/src/commonMain/moko-resources/base/strings.xml:453`
- Upscaler shader setting (WebGPU) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:255`
- Downscaler shader setting (WebGPU) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:263`
- Tile filters (WebGPU) — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/setting/ReaderPreferences.kt:247`
- Choose and add custom shaders — `i18n/src/commonMain/moko-resources/base/strings.xml:565`
- Adjustable shader parameters — `i18n/src/commonMain/moko-resources/base/strings.xml:569`
- Save pages into separate folders per entry — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsReaderScreen.kt:447`
- Set current page as entry cover — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/ReaderViewModel.kt:1047`
- Chapter transition page between chapters — `app/src/main/java/eu/kanade/tachiyomi/ui/reader/model/ChapterTransition.kt:3`
- Previous and next chapter actions — `i18n/src/commonMain/moko-resources/base/strings.xml:101`
- Reset per-series reader settings — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:301`

## Downloads

- Download new chapters automatically — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:157`
- Skip downloading duplicate read chapters — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:161`
- Auto-download excluded categories — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:165`
- Download ahead of reading position — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:183`
- Auto download while reading — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:195`
- Download ahead works only when current and next chapter are downloaded — `i18n/src/commonMain/moko-resources/base/strings.xml:595`
- Download only on Wi-Fi — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:42`
- Save chapters as CBZ archive — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:46`
- Concurrent source downloads — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:51`
- Concurrent page downloads per source — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:56`
- Delete chapters after manually marking as read — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:81`
- Delete chapters after reading (last read, or Nth-to-last) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:93`
- Allow deleting bookmarked chapters — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:97`
- Excluded categories for chapter deletion — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDownloadScreen.kt:116`
- Download queue: move entry or series to top — `app/src/main/java/eu/kanade/presentation/download/DownloadQueueList.kt:410`
- Download queue: move entry or series to bottom — `app/src/main/java/eu/kanade/presentation/download/DownloadQueueList.kt:426`
- Download queue: cancel one download — `app/src/main/java/eu/kanade/presentation/download/DownloadQueueList.kt:441`
- Download queue: cancel all for a series — `app/src/main/java/eu/kanade/presentation/download/DownloadQueueList.kt:448`
- Disallow non-ASCII characters in filenames — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:322`
- Chapter name hash suffix to avoid naming conflicts — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:327`
- Reindex downloads — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:181`
- Storage location for downloads and backups — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:171`

## Tracking

- MyAnimeList tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/myanimelist/MyAnimeList.kt:20`
- AniList tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/anilist/Anilist.kt:21`
- Kitsu tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/kitsu/Kitsu.kt:23`
- Shikimori tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/shikimori/Shikimori.kt:22`
- Bangumi tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/bangumi/Bangumi.kt:19`
- MangaUpdates tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/mangaupdates/MangaUpdates.kt:21`
- MangaBaka tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/mangabaka/MangaBaka.kt:22`
- Hikka tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/hikka/Hikka.kt:22`
- Comick tracker — `app/src/main/java/eu/kanade/tachiyomi/data/track/comick/Comick.kt:21`
- Komga enhanced tracker (self-hosted) — `app/src/main/java/eu/kanade/tachiyomi/data/track/komga/Komga.kt:24`
- Kavita enhanced tracker (self-hosted) — `app/src/main/java/eu/kanade/tachiyomi/data/track/kavita/Kavita.kt:26`
- Suwayomi enhanced tracker (self-hosted) — `app/src/main/java/eu/kanade/tachiyomi/data/track/suwayomi/Suwayomi.kt:21`
- Tracker registration list (12 services) — `app/src/main/java/eu/kanade/tachiyomi/data/track/TrackerManager.kt:37`
- Enhanced trackers auto-match entries for specific sources — `i18n/src/commonMain/moko-resources/base/strings.xml:609`
- Tracker login and logout — `i18n/src/commonMain/moko-resources/base/strings.xml:610`
- Refresh tracker profile — `i18n/src/commonMain/moko-resources/base/strings.xml:611`
- One-way progress sync after reading — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTrackingScreen.kt:133`
- Update tracker progress when a chapter is marked read — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsTrackingScreen.kt:139`
- Remove entry from tracker service (deletable trackers) — `app/src/main/java/eu/kanade/tachiyomi/data/track/DeletableTracker.kt:8`
- Per-tracker score scale — `app/src/main/java/eu/kanade/tachiyomi/data/track/anilist/Anilist.kt:86`
- Tracker status and score interface — `app/src/main/java/eu/kanade/tachiyomi/data/track/Tracker.kt:14`
- Tracked filter in library — `i18n/src/commonMain/moko-resources/base/strings.xml:57`

## Backup & Restore

- Create backup action — `i18n/src/commonMain/moko-resources/base/strings.xml:621`
- Restore backup action — `i18n/src/commonMain/moko-resources/base/strings.xml:622`
- Automatic backup frequency setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:263`
- Last automatically backed up timestamp shown — `i18n/src/commonMain/moko-resources/base/strings.xml:651`
- Backup file named `.tachibk` — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt:171`
- Backup is gzip-compressed — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt:96`
- Backup serialized with protobuf — `app/src/main/java/eu/kanade/tachiyomi/data/backup/BackupStream.kt:7`
- Reject JSON-format backups with explicit message — `app/src/main/java/eu/kanade/tachiyomi/data/backup/BackupDecoder.kt:78`
- Scheduled backups run in background worker — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreateWorker.kt:37`
- Restore runs in background worker — `app/src/main/java/eu/kanade/tachiyomi/data/backup/restore/BackupRestoreWorker.kt:31`
- Backup includes library entries with chapters — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:41`
- Backup includes categories per entry — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:42`
- Backup includes tracking data per entry — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:43`
- Backup includes reading history — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:49`
- Backup includes entry notes — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:56`
- Backup includes per-entry reading mode — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupManga.kt:65`
- Backup stores chapter read, bookmark and last page read — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupChapter.kt:24`
- Backup includes categories — `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/BackupCategory.kt:9`
- Backup includes extension stores — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/ExtensionStoresBackupCreator.kt:9`
- Backup includes source settings — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/SourcesBackupCreator.kt:9`
- Backup includes app settings — `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/creators/PreferenceBackupCreator.kt:20`
- Backup option: include all read entries — `i18n/src/commonMain/moko-resources/base/strings.xml:639`
- Backup option: include sensitive settings such as tracker tokens — `i18n/src/commonMain/moko-resources/base/strings.xml:638`
- Restore options: library, categories, app settings, extension stores, source settings — `app/src/main/java/eu/kanade/tachiyomi/data/backup/restore/RestoreOptions.kt:7`
- Restore report lists missing sources — `i18n/src/commonMain/moko-resources/base/strings.xml:630`
- Restore report lists trackers not logged in — `i18n/src/commonMain/moko-resources/base/strings.xml:631`
- Restore duration summary — `i18n/src/commonMain/moko-resources/base/strings.xml:634`
- Backup and restore progress notification channels — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:55`
- Backup schema viewer (debug screen) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/BackupSchemaScreen.kt:42`

## Data & Storage

- Storage usage with available and total disk space — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:293`
- Clear chapter cache — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:305`
- Clear chapter cache on app launch — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:325`
- Export library list — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsDataScreen.kt:387`
- Clear cookies — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:212`
- Clear WebView data — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:219`
- Clear database of non-library history — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:189`
- Reset per-series reader settings — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:301`
- Disable battery optimization for background work — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:143`
- Background activity section — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:140`

## Security & Privacy

- Require unlock with biometrics — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:56`
- Lock app when idle — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:74`
- Lock options: always, never — `i18n/src/commonMain/moko-resources/base/strings.xml:267`
- Hide notification content — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:85`
- Secure screen: hides app contents in app switcher and blocks screenshots — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:91`
- Send anonymized crash logs (opt-in) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:107`
- Send anonymized usage analytics (opt-in) — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsSecurityScreen.kt:112`
- Redact sensitive headers in logs — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:102`
- Clear cookies and WebView data — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:212`

## Appearance

- Theme: system, light, dark — `i18n/src/commonMain/moko-resources/base/strings.xml:227`
- Dynamic (Material You) theme — `i18n/src/commonMain/moko-resources/base/strings.xml:230`
- Named color theme: Catppuccin — `i18n/src/commonMain/moko-resources/base/strings.xml:231`
- Named color themes: Tokyo Night, Green Apple, Lavender, Midnight Dusk — `i18n/src/commonMain/moko-resources/base/strings.xml:232`
- Named color themes: Monochrome, Nord, Strawberry Daiquiri — `i18n/src/commonMain/moko-resources/base/strings.xml:236`
- Named color themes: Tako, Teal & Turquoise, Yin & Yang — `i18n/src/commonMain/moko-resources/base/strings.xml:239`
- Named color themes: Yotsuba, Tidal Wave — `i18n/src/commonMain/moko-resources/base/strings.xml:242`
- Pure black dark mode — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:83`
- App language selection — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:110`
- Tablet UI mode setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:117`
- Date format setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:130`
- Time format: 12-hour or 24-hour — `i18n/src/commonMain/moko-resources/base/strings.xml:254`
- Relative timestamps such as "Today" — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:147`
- Render images in manga descriptions — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAppearanceScreen.kt:156`

## Notifications & Widgets

- Common notification channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:21`
- Library update progress channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:28`
- Library update error channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:31`
- Downloader progress channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:38`
- Downloader error channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:41`
- New chapters notification channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:47`
- Backup completion notification channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:58`
- Incognito mode notification channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:65`
- Extension update notification channel — `app/src/main/java/eu/kanade/tachiyomi/data/notification/Notifications.kt:72`
- Manage notifications shortcut to system settings — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:117`
- Notification permission onboarding step — `i18n/src/commonMain/moko-resources/base/strings.xml:191`
- Home-screen widget: grid of latest updated covers (Glance) — `presentation-widget/src/main/java/tachiyomi/presentation/widget/UpdatesGridGlanceWidget.kt`
- Cover-screen (external display) variant of the updates widget — `presentation-widget/src/main/java/tachiyomi/presentation/widget/UpdatesGridCoverScreenGlanceWidget.kt`

## Advanced/Debug

- Share crash logs as a file — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:82`
- Verbose logging to system log — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:92`
- Debug info screen — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:109`
- Debug info: app and device details — `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/DebugInfoScreen.kt:39`
- Debug info: profile verifier entry — `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/DebugInfoScreen.kt:118`
- Worker info screen with copy to clipboard — `app/src/main/java/eu/kanade/presentation/more/settings/screen/debug/WorkerInfoScreen.kt:81`
- DNS over HTTPS provider setting — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:257`
- Custom default user agent string — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:265`
- Reset default user agent string — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:279`
- Onboarding guide entry — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:113`
- Extension installer choice — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:398`
- Revoke trust for unknown extensions — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:411`
- Reindex downloads and clear database — `app/src/main/java/eu/kanade/presentation/more/settings/screen/SettingsAdvancedScreen.kt:181`

## Other

- First-run onboarding wizard — `i18n/src/commonMain/moko-resources/base/strings.xml:179`
- Onboarding storage folder selection — `i18n/src/commonMain/moko-resources/base/strings.xml:184`
- Onboarding permissions: install apps — `i18n/src/commonMain/moko-resources/base/strings.xml:189`
- Onboarding background battery usage step — `i18n/src/commonMain/moko-resources/base/strings.xml:193`
- Finishing-the-update migration screen — `i18n/src/commonMain/moko-resources/base/strings.xml:187`
- About: version — `i18n/src/commonMain/moko-resources/base/strings.xml:711`
- About: website — `i18n/src/commonMain/moko-resources/base/strings.xml:710`
- About: what's new — `i18n/src/commonMain/moko-resources/base/strings.xml:712`
- About: open source licenses — `i18n/src/commonMain/moko-resources/base/strings.xml:713`
- About: privacy policy — `i18n/src/commonMain/moko-resources/base/strings.xml:714`
- Check for updates — `i18n/src/commonMain/moko-resources/base/strings.xml:715`
- Support Us entry — `i18n/src/commonMain/moko-resources/base/strings.xml:39`
- Help entry — `i18n/src/commonMain/moko-resources/base/strings.xml:38`
- Statistics screen — `i18n/src/commonMain/moko-resources/base/strings.xml:34`
- Statistics: overview section — `app/src/main/java/eu/kanade/presentation/more/stats/StatsScreenContent.kt:66`
- Statistics: titles section and titles in global update — `app/src/main/java/eu/kanade/presentation/more/stats/StatsScreenContent.kt:97`
- Statistics: read chapters and read duration — `app/src/main/java/eu/kanade/presentation/more/stats/StatsScreenContent.kt:123`
- Statistics: mean score — `app/src/main/java/eu/kanade/presentation/more/stats/StatsScreenContent.kt:154`
- Statistics: tracker section — `app/src/main/java/eu/kanade/presentation/more/stats/StatsScreenContent.kt:146`
- Migrate entries between sources (menu) — `i18n/src/commonMain/moko-resources/base/strings.xml:35`
- Global search entry point — `i18n/src/commonMain/moko-resources/base/strings.xml:75`
- Search within settings — `i18n/src/commonMain/moko-resources/base/strings.xml:74`
- Extension info screen entry — `i18n/src/commonMain/moko-resources/base/strings.xml:37`
- Relative time label "Today" — `i18n/src/commonMain/moko-resources/base/strings.xml:285`
