# Extensions and repositories

Sumika ships without any source. To read or watch, add an **extension repository**: a list
published by other developers, compatible with Tachiyomi/Mihon (lib 1.6) for manga and with
Aniyomi (lib 14–16) for anime.

## How to add one

1. Copy the repository link (it usually ends with `index.pb` or `index.min.json`).
2. In Sumika open **Settings › Extensions › Add repository** and paste it. If the repository is
   for anime and you are in Manga mode (or the other way round), Sumika puts it in the right
   mode by itself.
3. Sumika shows the repository name and the fingerprint of its signing key: if it matches the
   one the repository publishes, tap **Add**.
4. Install the extensions you need from the list. They stay inside Sumika: no app is installed
   in Android and the "install unknown apps" permission is not needed.

## Where do I find a repository?

### Manga: Keiyoushi

The most used community manga repository is **Keiyoushi**:

- site and instructions: https://keiyoushi.github.io
- link to paste: `https://github.com/keiyoushi/extensions/raw/repo/index.pb`
- signing key fingerprint (check that Sumika shows the same):
  `9A:DD:65:5A:78:E9:6C:4E:C7:A5:3E:F8:9D:CC:B5:57:CB:5D:76:74:89:FA:C5:E7:85:D6:71:A5:A7:5D:4D:A2`

### Anime: Yuzono

For anime we recommend **Yuzono** (many sources in many languages):

- site and instructions: https://yuzono.github.io
- link to paste: `https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json`
- signing key fingerprint (check that Sumika shows the same):
  `CB:EC:12:1A:A8:2E:BB:02:AA:A7:38:06:99:2E:03:68:A9:7D:47:B5:45:1E:D6:52:48:16:D0:30:84:C4:59:05`

Keiyoushi and Yuzono are independent projects: Sumika does not control or host them and is not
responsible for their extensions or for the sites they lead to.

## Trust and safety

- Only add repositories you trust: an extension runs code inside Sumika and sees what you browse
  on its site.
- Adding a repository means trusting its key: Sumika refuses an extension that claims to come
  from there but is signed with another key.
- An update cannot change the key or go back to an older version.
- You can also install an APK from a file: if the key is new, Sumika shows its fingerprint and
  asks for confirmation.
- Respect the copyright laws of your country and support the authors when you can.
