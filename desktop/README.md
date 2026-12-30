# Sumika for Windows

The desktop version of Sumika: a manga reader and anime player written in Rust with [Slint](https://slint.dev), using the same
extensions as the Android app. It has repositories, extensions, catalogues with their filters, search in every source,
library with categories, updates and history, reader, player, playback on a TV, downloads, backups and tracking with
AniList and MyAnimeList.

## Install and update

On Windows 10 or 11 (x64), run the [Windows installer](https://github.com/cascod-ombra/Sumika/releases) ending in
`-setup.exe`. It installs for your account and opens Sumika. Use the Start menu or desktop shortcut.
If you used the 0.01 ZIP, your library stays in place. Setup removes a loose `Sumika.exe` from the desktop
only if it matches the public 0.01 file.

Sumika checks GitHub for updates every 12 hours while open. Choose **Later** to keep the update in Settings
or use **Settings → About → Check for updates**. Sumika checks the file size and SHA-256 before starting setup.
Uninstalling leaves your library, settings and downloads in place.

## How it is made

- `app/`: the application. The window is in `ui/`, everything else in `src/`.
  - `app.rs` is what happens on screen, `reader.rs` and `layout.rs` the reader, `grid.rs` the cover lists.
  - `db.rs` is the library (SQLite), `repo.rs` reads extension repositories, `pictures.rs` decodes images.
  - `home.rs` makes the rows of Home and `discover.rs` asks AniList for its suggestions; `icons.rs` has the logos of the
    extensions, `langs.rs` the languages that Explore shows.
  - `follow.rs` looks for new chapters and keeps updates and history, `find.rs` searches every source, `filters.rs` shows
    the filters of one, `categories.rs` the shelves of the library, `autobackup.rs` the backups made by themselves.
  - `reader/` has the options of the reader and what they do to a page, `watch.rs` those of the player.
  - `tv/` plays on a TV, see below.
  - `player.rs` is the player, `mpv.rs` the engine under it.
  - `downloads.rs` is the queue, `save.rs` brings one chapter or episode to the disk, `hls.rs` reads the playlists of videos.
  - `tracking.rs` and `tracking/` are the accounts: `store.rs` in the library, `api.rs` the requests, `signin.rs` the sign-in window.
  - `local.rs` stands in for the video servers of the extensions, see below.
  - `host.rs` talks to the process below, `confine.rs` keeps it apart, `sitecheck.rs` is the check window.
- `host/`: a small Java process that runs the extensions, which are Android code. It starts when a source is
  needed and leaves after a minute without work. The two speak JSON, one message a line.
  - `host/shim` holds the Android classes extensions expect, `Settings.kt` turns the settings of a source into a list.
- `native/`: a small library the Java process loads when an extension needs WebP pictures or JavaScript (QuickJS).

Slow work never runs on the window's thread: it goes to a pool and comes back with `post`.

## Building

Needs Rust, JDK 17 (`JAVA_HOME`) and, with the GNU toolchain, the MinGW tools on
the `PATH`.

The video engine is not in the repository. Before packing, put in `video/`:

- `libmpv-2.dll`, an **LGPL** build (`-Dgpl=false`) of mpv 0.41 or later for x86-64, and its licence as `LICENSE.mpv.txt`;
- in `shaders/`, from [Anime4K](https://github.com/bloc97/Anime4K): `Clamp_Highlights`, `Restore_CNN_M` and `_S`,
  `Upscale_CNN_x2_M` and `_S`, and its licence as `LICENSE.txt`.

    sh pack.sh                      # dist/Sumika and, with Inno Setup, the installer
    cd app && cargo test            # unit tests

For a single installer, put Inno Setup 7.1's `ISCC.exe` on PATH or set `ISCC` to its full path.
The installer goes in `dist/`. The version comes from `VERSION` in `app/src/main.rs`.

While developing, `SUMIKA_JAVA`, `SUMIKA_HOST_LIB`, `SUMIKA_VIDEO` and `SUMIKA_DATA` say where Java, the host's
jars, the video engine and the data folder are; `sumika_native.dll` goes beside the jars. `cargo build --features testkit` adds commands on stdin that click, type and take screenshots.

Data lives in `%APPDATA%\Sumika`. Only in a `testkit` build, `SUMIKA_UPDATE_FEED` can point to a test feed.
Test assets must be under the same URL directory as that feed.

## Extensions are kept apart

Extensions are code from strangers. Their process runs in a Windows AppContainer (`confine.rs`): it reads only Java,
its own jars and the extensions, writes only in folders of `host/`, cannot start programs nor reach other programs on
the computer, and ends with the app. Inside it, a Java SecurityManager (`Sandbox.kt`) also refuses the local network
and keeps extensions away from the host's own work: each writes only in its folders of `host/cache` and `host/files`,
and the process ends if they grow too much. PDF pages are read in there too, by Windows' own reader. If the container cannot be made, the process does not start.

Windows lets every container open the clipboard of the person, and the limits of a job do not stop it from seeing what
kind of thing is there. So the process runs on another window station (`confine::station`), and the person's is closed
to this one container, until they sign out of Windows.

    cd app && cargo test -- --ignored hostile clipboard    # hostile programs in the container: see confine.rs

## The browser of the extensions

Some extensions open web pages that nobody sees (Android's WebView). The extension process cannot start programs, so
it asks the app (`browser.rs`), which starts `Sumika.exe --pages` (`pages.rs`, WebView2) at the first page and ends it
20 seconds after the last. Two pages are open at once, for 150 seconds at most, with limits on memory, traffic and
messages. The windows are on a desktop of their own, without sound. Each extension has an empty profile, deleted after.

Pages reach only the internet, through a proxy in the same process (`proxy.rs`) that resolves names by itself and
refuses this computer and the devices on its network, whichever it is on: private addresses, and those in the same
network as ours when a school or an office gives out addresses of the internet. The build with `testkit` lets through one local port, for the tests.
A page that asks "are you human?" is closed, and the person is asked as below.

Not there: values that a Java object returns to the page, `shouldOverrideUrlLoading`, messages of the console.
All extensions share the cookies, those of their pages too, as on Android.

## Videos that an extension serves by itself

Some extensions give their videos through a small server of their own (`createHttpServer`), which on a phone listens on
the phone itself. Here nobody can reach the extension process, and it stays so: the app listens in its place (`local.rs`),
on 127.0.0.1 and ::1 only, and hands each request to the process over the same channel as everything else. There
`LocalServers.kt` gives it to the server of the extension as if it came from a connection, made only of memory.

The way is narrow: GET and HEAD only, one request for each connection, limits on how many and how much, and Windows is
asked which program is at the other end: only this one passes, not a browser nor another program. The port is there
from the first of these videos until the process of the extensions leaves, a minute after nobody needs it.

## Home

The rows of Android in the same order; they exist only while Home is open, and a cover is asked for when it comes into
view. Lists from the network are kept for half an hour. The suggestions come from the public lists of AniList: what is
sent are the numbers of a few series the person linked to an account, never titles or who is asking, and in
incognito only the list of what is trending is asked for.

Not there yet: "Coming soon", and choosing the rows in Settings.

## Videos

mpv draws in a window of its own over ours. The controls are Slint's, drawn underneath: a picture of them is handed to
mpv, which puts it over the video, and only while something is to be seen. The engine is loaded with the first video.

Addresses come from strangers: the engine opens only the web, reads no settings, scripts or local files.
The one exception are the videos Sumika saved itself, see below.

Neither the engine nor the downloads go to this computer or to the network at home, whatever a list, a redirect or a
certificate says. The engine goes out through the proxy of `proxy.rs`, inside the app and for the app alone, and does
not start if that cannot be set; the downloads look at each address themselves, and check certificates without Windows
(`roots` in `save.rs`), which would ask for a missing one wherever the site says. Of this computer they reach only the
servers of extensions, through `local.rs`. A proxy set in the environment (`http_proxy`) is not used for videos. The
address that the router has on the internet is not known, so it is not refused: a router that answers there from inside
the house can be reached.

**Upscaling**, only when a video is smaller than what is wanted, which is the window or a size chosen in the player ("Upscale to"): RTX Video Super Resolution on NVIDIA cards and Intel's
own on theirs, through Direct3D; Anime4K on the others. Asking the card never fails, even when it does nothing, so
`mpv::card_works` enlarges a picture with and without it and compares: the same picture means that it is off.

### How to see that RTX is working

1. In Sumika: Settings, Video player, **Check now**.
2. In the NVIDIA app: System, Video, **Super Resolution** on. The same page says whether it is active while a video plays.
3. While watching, the gear of the player says what is in use. "Not needed" means that the video is not smaller than the
   window: try full screen, a lower quality from the globe, or a larger size in "Upscale to".

## On a TV

Choose a DLNA or Google Cast TV on the same home network. Press Back or Escape to browse Sumika while the TV keeps
playing. Use the bar at the bottom to pause, resume, stop or reopen the player. Opening another episode sends it to
the same TV. Stop playback before removing the extension or deleting the downloaded episode in use.

Keep Sumika open and the PC awake. The TV reads the video, audio and subtitles from a temporary server on the PC
(`tv/server.rs`). It accepts only the chosen TV at an address with a random path. Allow Sumika through Windows
Firewall on the home network so the TV can reach it.

If the connection drops, Sumika looks for the same TV, even if its address changes. It waits up to ten minutes
for an answer and uses the last confirmed position when it needs to send the episode again. A pause stays paused.
Stopping with the remote or starting something else on the TV ends the session.

On DLNA TVs that support time seeking, the remote's arrows jump to the nearest video segment. During the first
ten seconds after resuming, the left arrow can jump before the resume point. If the TV repeats its request for the start
more than three seconds after a cut, Sumika resumes the interrupted stream. If the TV refuses time seeking,
Sumika tries again without it. Support varies by TV.

The tests use pretend TVs on this computer. They need a certificate made on each PC and kept out of the repository:
`tv()` in `tv/cast_tests.rs` says how.

## Library

A check looks for new chapters three series at a time, and leaves alone a source that keeps failing. It runs only while
the app is open. In incognito nothing read or watched is remembered or sent; what is marked by hand still is.

Automatic backups have names of their own, `sumika_auto_pc_`: only those are ever deleted, so a folder shared with the
phone is safe. With an empty library none is made. Categories hidden on Android are kept in backups but shown here.

## Moving a series to another source

`migrate/rules.rs` says what is carried over, `migrate/mod.rs` looks for the series and moves it, one or many. Chapters are
matched by number: up to the highest one read all count as read, and one whose number is not stated is never guessed.
What was read there already never goes back. It is one transaction, made only after the new chapters have arrived; a
source that answers without chapters changes nothing. Links to the accounts follow the progress. In the search for many
series the titles must be nearly the same and their numbers equal, or "Black Clover" would become "Black Clover 2".

## Downloads

The queue is a table of the library, so it survives a restart; with nothing to save there is no thread and no timer.
Each chapter or episode has a folder of its own, in `downloads` of the data folder unless another one is chosen:

- a chapter is its pages, `0001.jpg` and on. Each is written under another name first, and checked to be a picture;
- an episode is one video file, with its voices and subtitles beside it when the site keeps them apart. Playlists (HLS)
  are read here and their pieces joined, decrypted when they use plain AES-128. Protected and live videos are refused.

What came before a cut or a restart is kept: pages, bytes of a file (`video.part`) and pieces (`video.journal`). A file
whose server gives no mark to recognise it goes on only if its last 64 KB are still the same.
While saving, `sumika-files.txt` lists the files made there. Only files listed there or in the library are ever deleted:
others in the same folder stay, also with names like ours.
At least 500 MB of the disk stay free. A full disk, a missing folder or no network pause the queue and say so.

Names in a folder are made safe for Windows and never lead outside it. Only http and https are followed, also in
playlists and after a redirect. `Authorization` and `Cookie` go only to the site of the video, here and in the player;
the other headers of an extension go to all its servers. A saved video is still a file from a stranger: before it is opened its first bytes must
be those of a video, never of a playlist, and the engine may then open that file and nothing else.

## "Are you human?" checks

When a site asks, the person passes the check by hand in a small window (`sitecheck.rs`, WebView2). It is a separate
process, open only for that. The cookies it returns stay in the library file and are given to the extension host.

## Tracking

What the person finishes is marked on AniList and MyAnimeList, for the series they linked from the series page. Progress
only goes up. What cannot be sent waits in the library (`track`), for that account only, and is tried again later.
The other way round is off until asked for in Settings. Without an account or with nothing to send there is no thread, timer or request.

The person signs in on the service's own page, in a separate process with an empty browser profile, deleted after.
It reads nothing but the address the service comes back to, which reaches the app through a pipe. An address without the
`state` of this sign-in is ignored, and so is a window that a page opens by itself. Tokens are encrypted
by Windows for the current user (`secret.rs`) and are not in backups, like the links. Two requests to a service are at least 2.1 seconds apart.

With `testkit`, `SUMIKA_TRACK` puts another address in place of both services, for the tests; the normal build does not
have it. Never test with a real account.

## Before a release

- `notices.py`, at the end of `pack.sh`, writes `THIRD-PARTY.txt` and stops when a library has no licence or one that is
  not in its list: read it, then add it. `licences/video.txt` is by hand: look at it again with a new `libmpv-2.dll`.
- mpv, FFmpeg and Java ask that their source goes with the program. The notices say where it is; a copy of that source
  beside the download is safer, because those pages can change.
- Keep Slint's licence box in Settings → About → Licences.
- The Android classes in `host/shim` were written for Sumika from what 300 extensions refer to. An extension that needs
  another one fails alone, with a message. Not there yet: seasons of anime.
- Some extensions published only as APK do not work: their converted code is refused by Java.
