# Sumika – visual language

Sumika started from the visual language of Hybris Android and has its own look since 0.06. The code is
rewritten: Hybris is GPL-3.0, Sumika Apache-2.0. Everything below lives in `core/designsystem`.

## Structure

- **Four tabs** in a floating glass bar: Home, Explore, Library, Settings. Filled icon and a tinted pill
  on the open one. Lists end above the bar and the system navigation (`LocalBarInset`).
- **One header.** Tabs: title 28 sp on the left, actions on the right, no logo (`ScreenHeader`).
  Inner pages: back arrow, title 22 sp, actions (`PageHeader`). Both 56 dp high, always in the same place.
  In Home: logo, the Manga/Anime switch in the exact centre, search (opens Explore ready to type) and
  incognito (accent only while on).
  Settings › Home can replace the switch with a plain title, and choose and order the rows of each side.
- **Home and Library keep their header** (`UnderHeader`): the page scrolls under it. The logo and the title fade away as
  it does, so only the glass floats over the covers; a light veil softens the top edge, also on a series page (`StatusVeil`). Search, incognito, filter, ⋮ and the Manga | Anime switch are glass; incognito is
  solid accent while on. A list leaves the header's height free at its top, so at rest nothing is behind it, and
  the pull-to-refresh wheel comes out below it.
- **Continue** is the largest thing in Home: the whole cover, how far along it is, and a button that says what a
  tap does. A finished chapter or episode is never opened again from there: it leads to the series page.
- **What is new** has one cover per series, with how many are waiting, and leaves out what was read or watched.
- **Library**: the covers come first. Search is an icon that opens the field and forgets the words when closed; how many
  series there are is on the category chips; a line at the foot of a cover says how much of it is done, and there is
  none before the first chapter. What is new is a dot beside ⋮, never a number over it.
- **Explore**: one card per source, all its languages together, the starred ones first. With more than one language a
  tap asks which; the star belongs to one language, as Home shows one row for each.
- **The first visit to a side** takes a few tenths of a second: the logo beats over the page meanwhile
  (`BeatVeil`, on the render thread, so it moves even while the page is being built).
- **Tags** take two lines at most, then "+N"; a tap shows the rest.
- **Settings**: three groups of cards (Reading, Library and data, App). Every choice is a row with its
  current value; tapping it opens a glass sheet (`SettingRows.kt`). No rows of chips cut at the edge.
- **Series page**: the blurred cover stays behind the header, under a veil in the page colour. One wide
  button names the chapter or episode it opens; next to it the library heart and tracking. Once it has scrolled
  out of sight a glass pill with the same words and action floats above the tab bar (`FloatingOpen`); never
  during a selection, and the list ends above it.
- **Destructive actions** use the danger colour, stay away from harmless ones and ask first.
- **Reader and player** are always dark (`SumikaDarkTheme`), whatever the theme.
- **Sharper picture** (player) is off by default. When it does less than asked it says why under the choice, and
  comes back by itself; it never interrupts the video with a message.
- **A site that asks "are you human?"** is never a dead end: wherever the error shows (source, series, page,
  episode, downloads) the button is *Verify*. It opens the site inside Sumika (`SiteDoor`), closes by itself
  once the site lets us in, and what had failed starts again. Sumika never answers the check for the reader.
- **Holding a finger**: on a page it opens *Save / Share*, on a video it plays at 2x until the finger lifts.
  The player has no vertical drags: volume is a line in its bottom row (the television's while one plays), Fit/Fill is one tap there and on a television alike, and
  brightness is the system's. A hold is never the only way: Share is also above the page bar, speed is also in the player's own sheet.
- **Bookmarks**: a small solid mark on the row. The filter in the chapters' header is there only when the
  series has a bookmark, and everything in that header acts on the chapters it shows.

## Things that work by themselves

- Off until asked for, and the switch is where the thing is: automatic downloads in the ⋮ menu of the series,
  progress from an account under that account, Coming soon among the rows of Home. A page in Settings lists
  what is on and can turn it off.
- They use what is already running (the library check, the opening of the app) and add no background work of their own.
- They only add: automatic downloads never delete to make room, progress never goes back to unread, and what the
  user undid by hand (a deleted download, a chapter put back to unread) is not done again.
- Nothing unasked names a series of a hidden category: not in a notification, not in a list.
- Dates are shown only where they are known. Manga have no reliable ones, so they have no calendar.

## Themes

Six, in `ThemeChoice`: Dark (`#18181A`), Indigo, Plum; White, Pink, Green. A theme is a complete palette,
not an accent over black. With "Follow the system" one dark and one light theme are used in turn.
"Cover colours" gives each series page the colour of its cover, corrected to stay readable.

`ThemeTest` checks every palette: text and danger at least 4.5:1, open tab readable on glass over pure white
and pure black. Never write a fixed white or black in a screen: use `SumikaColors`, or `pagePalette` in
components that are also used by the reader.

## Glass

`Modifier.sumikaGlass`: real blur of what is behind in its own colours, a dense veil in the card colour, a light
from the top and a thin bright rim. Same recipe as Hybris Android. Controls on the page itself (the open button of a series page, the
heart and tracking next to it, the Continue card of Home) use `tintedGlass`: same light and rim, see-through
colour (on the Continue card the cover's main colour, never the picture), nothing to blur. Blur is used only for what floats: tab bar, menus, sheets, dialogs, round
buttons over a cover, the buttons and switch of a pinned header, the floating open button, reader bars, selection
bar. Never for cards or rows.

- A glass element must never sample a source that contains itself: the page is captured by one
  `hazeSource`, the glass is drawn outside it. Header buttons blur what is under them, the header picture of a
  series or the page of Home and Library (`LocalButtonGlass`).
- Dialogs and sheets are separate windows: the system blurs behind them (Android 12+).
- Without blur (older phones, battery saver) the pane is almost solid, so text stays readable.

## Glass on Windows

A seventh theme, and the one a new installation starts with; whoever picked another keeps it (`theme.slint`, `glass.rs`).
The software renderer has no live blur, so what is behind is one still picture:

- **Backdrop**: the cover of the open series, however grey. With no series open, the first cover with some colour
  among "Continue" and the last ones added; without any, a quiet blue of ours, which is also the whole of **Dusk**,
  the eighth theme. The picture is made from the colours, never the blurred cover: two soft lights in the two main colours over a dark ground,
  or, if picked in Appearance, a gradient around the main one. It is darkened until white at 85% on the clearest pane is at
  least 4.5:1 (`words_can_be_read_on_any_cover`). It is made again only when the cover, the window or the theme changes.
- **Accent**: the hue with most room in that cover, as a light tint with dark words on it.
- **Panes** (`Pane`): a veil of white, a thin rim and a line of light at the top. Nothing is clipped or blurred.
- What floats (menus, sheets, toasts) is opaque, `Theme.menu` and `Theme.sheet`: covers may be under it.
- Reader and player stay dark. With other themes the backdrop does not exist.

Pages of the Windows app have the Manga/Anime switch in the middle of the header and round buttons on the right. A cover's
badge says only what is new; the line at its foot, how much of the series was read or watched.

## Shapes and text

- Corners: 12 covers, 14 fields and options, 18 main button, 20 cards, 26 menus and dialogs, 28 sheets; pills 50 %.
- 28 tab title, 22 page and section title, 20 heading, 16 row, 14 group title and value, 13 hint, 12 smallest.
- System Roboto font. Everything that can be tapped is at least 44 dp.

## Logo

"Panels": a page of comic panels (`SumikaMarkPath.kt`, `logo_path.xml`). It takes the theme accent
inside the app; the launcher icon has eight colour variants chosen in Settings.

All the other icons are our own set, `SumikaIcons`: a rounded 1.8 line on a 24 grid. Solid versions only mark
what is active (open tab, favourite) and the playback controls. Do not mix in Material icons;
the only one kept, by choice, is the compass of the Explore tab.

## Motion

- **Tabs and Manga | Anime** change in one frame: only the pill slides. **Pages** opened from a screen (series, See all, settings, reader) slide in over it and slide out on Back; the bar stays where it is.
- A page is built out of sight first, then moves. Nothing heavy starts during the movement.
- What changes the whole window (rotation, system bars) waits until the page covers the screen: `LocalPageShown`.
- A sleeping page never shows what is no longer true: incognito, hidden categories and starred sources are followed also while asleep.
- Never draw a list before it is known what must stay hidden, and never show a hint card before the rows above it have settled.
- **Pull down** refreshes only where something new can come from the network (Home, Library, Updates, series, catalogues, extensions with a repository). Settings, History, Downloads, Categories and the readers have no gesture. The bottom of a catalogue loads more by itself.
- What counts time (next episode) follows the clock frame by frame, drawn and not laid out again; it also works with "remove animations".
- Motion that nobody sees costs nothing: no clock, collector or request runs for a covered or sleeping page.
