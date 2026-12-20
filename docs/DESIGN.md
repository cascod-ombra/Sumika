# Sumika – visual language

Sumika adopts the visual language of Hybris Android (Material 3 Expressive structure, a character
halfway between Spotify and Apple Music). The code is rewritten: Hybris is GPL-3.0, Sumika Apache-2.0.

## Structure

- **Four tabs** in a floating glass bar (pill, blur behind, thin light
  border). Outline icon, filled when the tab is open; dark pill behind the open one;
  slight shrink on touch.
  - **Home** – continue reading, latest library updates, shortcuts.
  - **Explore** – sources, global search, extensions.
  - **Library** – your series, pill filters, categories, downloads, history.
  - **Settings** – hub-style list.
- **Tab header**: large title on the left (26 sp, ExtraBold, spacing -0.5),
  actions and logo at the top right. In Home the logo is on the left and the filters are in the center.
- **Hub-style settings**: app card at the top (logo, name, version, theme), then groups with
  a bold title; each row has a white outline icon, title, gray subtitle and arrow, and
  opens its page. A category can contain other pages. Back returns to the category.
- **Inner pages**: back arrow and title; sections with a title and a short gray explanation.
- **Glass windows and panels**: dark semi-transparent background, system blur behind
  (Android 12+), almost opaque where blur isn't available.
- **Splash**: the logo for about a second on opening (slight zoom, then fade),
  only on a real start.

## Colors

- Solid black background `#000000` (OLED); surfaces `#0D0D0D`, `#161616`, `#242424` with a hint of
  the theme color (2–5 %); secondary text `#B3B3B3`; borders `#3E3E3E`.
- Each theme comes from a single color: solid accent only on small elements (buttons, active
  icons, bars), light and dark versions derived.
- **Adaptive** theme (default): the accent follows the cover of the series you're reading, with
  a smooth transition (1.2 s). Without a cover: Crimson `#EE2A4A`.
- Other themes: Green `#1DB954`, Emerald `#10B981`, Indigo `#6366F1`, Cyan `#06B6D4`,
  Amber `#F59E0B`, Coral `#FF7A59`, Lavender `#A78BFA`, Crimson `#EE2A4A`.

## Shapes and text

- Corners: 12, 14, 18, 24, 28 dp (smallest to largest); covers 12 dp; pills 50 %.
- Section title 22 sp ExtraBold; rows 16 sp Medium with 13 sp subtitle; filters 13 sp SemiBold.
- System Roboto font.
