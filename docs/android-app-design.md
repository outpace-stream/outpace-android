# Android companion app: design

Status: proposed. Issue: [#1](https://github.com/outpace-stream/outpace-android/issues/1).

Migrated from the engine Android draft PR #454 with the maintainer-approved repository split.

## Intent

Today, running Outpace on Android means Termux, a manual download, `termux-wake-lock` and a
terminal. That works for people who already live in Termux and is a wall for everyone else,
especially on Android TV, where there is no comfortable terminal at all.

The app is a thin, installable wrapper that makes Outpace a normal Android citizen: install an
APK, press start, and the engine runs in the background on `127.0.0.1:6878`. Its second job is
to turn a content id, `acestream://` link or `tvbus://` link into playback in whatever player the user already
has (VLC, MX Player, Just Player, Kodi), without the user ever seeing or copying a URL.

It must work equally well on a phone and on an Android TV box.

## Goals

1. Start, stop and supervise the Outpace engine on the device, without root and without Termux.
2. Keep the engine alive in the background reliably (foreground service).
3. Show whether the engine is healthy and which streams are active.
4. Accept a content id, `acestream://` link or `tvbus://` link from link taps, the system share sheet, a paste
   box, or a recent-streams list, and hand the stream to an external player.
5. Expose a small set of engine settings through a UI, mapped to existing `OUTPACE_*`
   environment variables.
6. Let the user pick which engine release to run, downloaded from GitHub releases, and always
   see which version is running and which is the latest.
7. One APK for phones and Android TV, covering 64-bit and 32-bit ARM devices.

## Non-goals

- No built-in player, ever. Playback is always delegated to another app.
- No bundled catalogue or EPG. Channel lists and public search are independent engine features.
- No broadcasting UI (RTMP, SRT, `outpace broadcast`).
- No self-update of the app itself in v1 (a newer APK is installed by hand). Engine versions are
  managed in-app, see feature 7.
- No automatic engine upgrades: the app tells the user a newer release exists; the user decides.
- No engine bundled in the APK.
- No root features.
- No Play Store listing in v1 (sideloaded from GitHub releases). Do not design anything that
  rules a store listing out later, but do not do the store-specific work now.
- No app-to-app link sending (Outpace on one device handing a link to Outpace on another,
  [#26](https://github.com/outpace-stream/outpace-android/issues/26)). Casting to DLNA renderers
  through the engine's own API is a feature (feature 12), amended at the maintainer's request in
  [#41](https://github.com/outpace-stream/outpace-android/issues/41).
- No changes to the engine's behavior to suit the app. If the app needs something the engine
  lacks, file it as a separate engine issue.

## Anti-goals (would make this a failure even if it works)

- The app drains a phone's battery: background polling, wake locks held with no streams, or the
  engine left running for hours unused on a phone.
- The app adds measurable cost to the engine (CPU, memory, startup). The engine binary is the
  same one shipped in releases; the app adds nothing to its hot paths.
- A TV user cannot do everything with a D-pad remote.
- The engine's HTTP API is exposed to the LAN without the user explicitly turning that on. (The
  P2P peer listener, `OUTPACE_PEER_LISTEN`, keeps its engine default of `0.0.0.0:8621` like every
  other platform; that is the peer-to-peer port, not the API.)
- The app or its docs contain a real content id, infohash or stream name (see the repository's
  identifier hygiene rules). Examples use `0123456789abcdef0123456789abcdef01234567`.

## Constraints

- **Engine as a child process, not a library.** The app downloads the unmodified `outpace`
  release binary for the device from GitHub releases and runs `outpace serve` with
  `ProcessBuilder` from a foreground service. No JNI, no Rust changes, no engine in the APK. A
  crash in the engine kills only the engine process; the app reports it.
- **Where the binary lives and how it runs (decided, verified).** Downloaded engines live in
  `filesDir/engines/<version>/outpace`. Since Android 10, apps targeting API 29+ cannot `exec()`
  files in their own storage. The app therefore runs the engine through the system loader:
  `/system/bin/linker64 <path> serve` for a 64-bit engine, `/system/bin/linker <path> serve` for a
  32-bit one (picked from the engine's ELF class, not the app's bitness). The loader only accepts
  a program argument from Android 10, the same release that introduced the block, so on Android 5
  to 9 the app executes the file directly. The launch command depends only on the device's API
  level, never on where the engine came from. Verified with targetSdk 36 and locally built
  engines on emulators:

  | Image | Direct exec | Through the loader | `/healthz` | `destroy()` |
  | --- | --- | --- | --- | --- |
  | API 35, x86_64 (64-bit only) | `error=13, Permission denied` | `linker64` runs the engine | `ok` in 500 ms | exit 0 (SIGTERM) |
  | API 30, x86 (32-bit) | `error=13, Permission denied` | `linker` runs the engine | `ok` in 500 ms | exit 0 (SIGTERM) |
  | API 28, x86_64 and x86 | runs (64 and 32-bit) | prints its help text and exits **0** | `ok` in 500 ms | exit 0 (SIGTERM) |

  So the cutoff is exactly API 29, and it must be chosen by API level: on API 28 the loader
  "succeeds" without running anything, so a failed launch cannot be detected from its exit code.
  A 64-bit-only device has no `/system/bin/linker`, so the engine choice must follow
  `SUPPORTED_ABIS` (never offer a 32-bit engine there). API 21 to 27 were not tested; older
  libcore may implement `destroy()` as SIGKILL, so below API 24 the app sends SIGTERM itself via
  `android.os.Process.sendSignal` and the child's pid. The thread reading the engine's output gets
  an `IOException` when the engine exits and must treat that as end of stream. This relies on release binaries being
  dynamically linked PIEs with the bionic interpreter, which they are today (NDK builds); the
  Android CI jobs must keep it that way.
- **ABIs.** `arm64-v8a` (existing `aarch64-linux-android` release asset) and `armeabi-v7a` (new
  `armv7-linux-androideabi` asset). Many TV devices run a 32-bit userland on 64-bit chips, so
  32-bit is required, not optional. The app maps `Build.SUPPORTED_ABIS[0]` to a release target:
  `arm64-v8a` to `aarch64-linux-android`, `armeabi-v7a` to `armv7-linux-androideabi`, `x86_64` to
  `x86_64-linux-android`. `x86_64` releases are optional (emulator use); the mapping exists so a
  release that adds them just works. The 32-bit engine build must be added to CI; the engine
  already keeps the system allocator on Android and on 32-bit targets, so no allocator work is
  expected, but this is unverified until CI builds and smoke-tests it.
- **Play Store.** Downloading executable code is against Play policy, so a store build would need
  a different engine source. Out of scope for v1 (sideload only); nothing here prevents adding one.
- **Minimum Android version.** Match the engine: API 21 (Android 5). Target the current SDK
  required for sideloaded installs to not warn.
- **Stopping.** The engine handles SIGTERM with a graceful shutdown. The app sends SIGTERM, waits
  a few seconds, then force-kills. Caveat: on API 21 to 25, `Process.destroy()` sends SIGKILL and
  `destroyForcibly()`/timed `waitFor` do not exist, so the builder sends SIGTERM explicitly
  (`android.os.Process.sendSignal` with the child's pid) and implements the timed wait.
- **Foreground service type.** Android 14+ requires a declared type. Because the engine may run
  for hours and may start from `BOOT_COMPLETED`, use `specialUse` (not `dataSync`, which Android 15
  caps at about 6 hours a day and blocks from boot). This is fine for sideloading; a future store
  listing would need the `specialUse` justification.
- **Engine configuration** is passed only as environment variables at process start. A settings
  change takes effect on the next engine start; the UI says so and offers a restart.
- **Data directories.** `OUTPACE_DATA_DIR` points into the app's private files dir;
  `OUTPACE_CACHE_DIR` into its cache dir. Uninstalling the app removes both.
- **Plain HTTP.** The engine serves `http://`. The app's own status requests to `127.0.0.1` need
  cleartext allowed for localhost only (network security config). Players fetch the stream
  themselves, so their own settings apply.
- **Efficiency.** UI status polling (every couple of seconds) happens only while an app screen is
  visible. While the engine runs with no screen visible, the service does one slow poll of
  `GET /streams` (suggested every 30 s) to drive the notification, the wake lock and idle
  auto-stop; the engine has no push signal, and a localhost request every 30 s is negligible.
  One bounded exception: after a hand-off to a player, the service follows that stream's start
  with one `GET /streams/<network>/<id>/status` a second (each with a 1 s deadline) until `playing`,
  `failed` or 90 s, even with no screen visible, so the notification can say why a start failed.
  A second bounded exception: while a DLNA cast is active (feature 12), the service polls that
  cast's `/cast/targets/<id>/status` every 30 s, or every 3 s while the cast screen is visible.
  Nothing polls while the engine is stopped. The engine's stderr goes into a bounded in-memory
  ring buffer (a few hundred lines); the app never parses it.
- **Kotlin**, minimal dependencies (AndroidX core, the leanback launcher bits for TV). No
  cross-platform UI frameworks. With no engine bundled, the APK should stay well under 5 MB.
- **Location:** the standalone `outpace-stream/outpace-android` repository, with the Gradle build
  at its root. Engine builds live in `outpace-stream/outpace-engine`.
- Repository rules apply as usual: app documentation updated in the same PR as user-visible changes, branch
  prefixes, no em dashes in docs, identifier hygiene.

## Decisions taken in conversation

These were agreed with the maintainer:

- Barebones engine manager, no built-in player.
- Feature set below, including `acestream://` link handling.
- Share/hand-off of a content id to an external player (VLC and others).
- Phones and Android TV are equally important.
- Phone auto-stop on idle, start-on-boot for TV, both as defaults the user can change.
- Download-only engine: no engine in the APK; the user picks a release; one launch mechanism
  (per Android version), chosen over a bundled engine or a bundled-plus-download hybrid to keep
  one way of running and debugging the engine.

## Features

### 1. Engine service

- A foreground service owns the engine process. Its persistent notification shows "running",
  the number of active streams, and an **Exit** action that stops the engine (or remote
  connection) and closes the app. Back from Home asks before exiting while something runs, with
  a "keep in background" choice; Home or the app switcher leave it running.
- States: stopped, starting, running, stopping, crashed. "Running" means `GET /healthz` returned
  `ok`. Starting times out (suggested 15 s) into "crashed" with the last log lines visible.
- If the engine exits unexpectedly, the app shows "crashed" and offers restart. Automatic restart
  is limited (suggested: once, then stay crashed) so a broken binary does not loop.
- A partial wake lock is held only while at least one stream is active, not merely while the
  engine runs.
- "Active stream" means `GET /streams` lists at least one session, regardless of its `clients`
  count. TS sessions linger for a grace period after the last viewer, and HLS sessions are kept
  alive by playlist fetches rather than connections, so `clients` is not a reliable viewer
  signal. VOD sessions do not appear in `/streams` at all; see the VOD note in feature 4.

### 2. Main screen and navigation

The main screen has three tabs: **Home**, **Search** and **Settings**. Portrait phones show them
as a bottom bar, landscape screens and TV as a side rail. Back from Search or Settings returns to
Home. Engine versions, Logs and the play hand-off are separate screens opened from there.

Settings starts with the engine, then the app's own settings:

- **Engine connection** lists the engines the app can use. This device's engine is always the
  first entry and the default, selected even before any version is installed; its row points to
  the Local engine section for setup. Remote engines follow, each with a health dot.
- **Local engine** holds this device's engine: **Manage versions**, **Start/Stop engine**,
  **Reinstall** and **View logs**, one full-width button per row, then the engine settings. The
  whole section is disabled while a remote engine is selected, since none of it applies then.

Home holds:

- Big start/stop control and current state.
- Active streams from `GET /streams`, which returns `network`, `id` (`cid:<hex>` or `ih:<hex>`
  for Ace Stream, bare base58 for TVBus), `clients` and `metadata` (`title`, `bitrate`, `categories`). Show title, bitrate
  and clients. Peers come only from `GET /streams/<network>/<id>/status`, one request per stream; fetch
  it only for a stream the user opens, not on every poll.
- The base URL players should use (`http://127.0.0.1:6878`, or the LAN address when LAN access
  is on).
- The paste box and the recent-streams list (feature 4) live here too, so the main screen is
  also the "play something" screen. Every stream row has its own **Play** button.
- A banner with **Restart** when the saved settings differ from the ones the running engine
  started with.

Rows that refresh with the poll are rebound in place rather than rebuilt, so D-pad focus does not
jump while a stream is playing.

### 3. Settings

Each maps to an existing variable; see `docs/wiki/Environment-Variables.md` for exact semantics.

| Setting | Variable | App default |
| --- | --- | --- |
| Allow LAN access | `OUTPACE_BIND` (`0.0.0.0:<port>` vs `127.0.0.1:<port>`) | off |
| HTTP port | port part of `OUTPACE_BIND` | 6878 |
| Seeding | `OUTPACE_ENABLE_SEEDING` | engine default (on) |
| Accept inbound peers | `OUTPACE_ENABLE_INBOUND` | engine default (on) |
| Router port mapping | `OUTPACE_ENABLE_PORT_MAPPING` | engine default (off) |
| SOCKS5 proxy (engine 1.2.0+) | `OUTPACE_PROXY_MODE` (`on`, `fallback`) and `OUTPACE_PROXY`, only when not off | off |
| Descriptor relay (engine 1.5.0+) | `OUTPACE_RESOLVERS` with an optional bearer token via `token-env` | off |
| AceStream-compatible API | `OUTPACE_ACE_COMPAT` | on (stored as `ace_compat_v2`, so the old stored default does not carry over) |
| Channel lists | `OUTPACE_ENABLE_LISTS=1` | off |
| Stream search | `OUTPACE_COMPAT_ACESTREAM_SERVICES` | off |
| Enable TVBus (experimental) | `OUTPACE_ENABLE_TVBUS=1` on supported local versions | off |
| AceStream identity | `OUTPACE_ACESTREAM_IDENTITY` (engine 1.1.0 and later, hidden below) | off, variable omitted |
| Cast to TVs (DLNA) | `OUTPACE_ENABLE_CAST` (engine 1.2.0+, needs LAN access) | off |
| Start on boot | app only | on for TV, off for phone |
| Stop when idle | app only | on for phone (suggested 10 min with no active streams), off for TV |

Settings save as soon as they change; there is no Save button. Turning on LAN access shows a one-line warning to use it only on a trusted network.

The proxy ([#40](https://github.com/outpace-stream/outpace-android/issues/40)) configures only the
local engine and is hidden for engines older than 1.2.0, which also get none of its variables.
With mode `on` the engine refuses to start if inbound peers or port mapping are explicitly on, so
in that mode the app sends both as `false` and shows their rows disabled with the reason. The
proxy password lives only in app-private preferences (backups are off) and is never logged. The
Home stream rows show the `network_path` the per-stream `/status` already returns, so the proxy
adds no requests.
The descriptor relay is configured for the local engine only. Store one URL and optional token
together in app-private preferences. Validate addresses and tokens before saving, keep the token
out of logs, and reuse the existing restart banner. The engine performs all lookups.
An "advanced" free-form list of extra `KEY=value` variables is the builder's call; if added, it
only accepts `OUTPACE_*` keys.

### 4. Play a stream in an external player

Entry points, all leading to the same flow:

- **Link taps:** intent filter for the `acestream` scheme (`acestream://<id>` and
  `acestream:?content_id=<id>`) and the `tvbus` scheme. Read the raw intent data string to preserve case.
- **Compat links from other apps:** `ACTION_VIEW` for `http://127.0.0.1:<port>/ace/getstream` or
  `http://localhost:<port>/ace/getstream` (exact path, with or without a trailing slash),
  declared both untyped and with `video/*` (Android
  matches a typed intent only against a filter with a type). The app reads `id=` or `content_id=`;
  `infohash=` is refused like other explicit infohash forms. The port is ignored, and the hand-off
  uses the native route, so it works with the compat API off. The native `/streams/...` URL never
  matches these filters. On API 31+, `127.0.0.1` passes `Patterns.DOMAIN_NAME`, so an implicit
  intent for it is a domain-verification intent whatever its MIME type. When there is more than
  one candidate, Outpace (unapproved) is dropped in favour of browsers and match-all-web players.
  `localhost` fails that pattern and is not filtered, and explicit (package) intents are not filtered either.
- **Share sheet:** `ACTION_SEND` with `text/plain`. The app accepts a `tvbus://<id>` link or an Ace Stream
  content id from the text: an `acestream://<id>` or `acestream:?content_id=<id>` link, or a bare 40-hex string (the
  engine also treats bare hex as a content id).
- **Paste box** on the main screen.
- **Recent streams:** the last 12 streams the user played, stored locally with their kind
  (`cid:`, `ih:` or `tvbus://`) and the name they were shown under, one click to replay. Essential on TV,
  where typing is painful. The user can clear the list or remove one entry (long press). The
  same long-press menu copies the bare id and can copy or share the network link. Infohash
  entries offer only the id.
- **Search results** (feature 9), which pass an explicit `ih:` selector.

For Ace Stream, links, shared text and the paste box accept content ids only. A bare 40-hex string cannot be told
apart from an infohash, so it is treated as a content id, matching the engine. Explicit infohash
forms (`acestream:?infohash=`, `magnet:` links) are rejected with a short explanation. Infohashes
reach playback only as typed selectors from the app's own screens, never by guessing from hex.

Flow:

1. Validate the id (40 hex characters for Ace Stream, case-sensitive base58 for TVBus, at most
   512 characters including `tvbus://`). Local TVBus playback requires `TVBUS_MIN_VERSION`
   (1.8.0) and the setting in effect at engine start.
2. If the engine is not running, start it and wait for `/healthz` (bounded by the start timeout).
3. For TVBus playback, check `GET /networks` once with a three-second deadline. A failed
   check leaves availability unknown. Use the selected engine’s `/streams/tvbus/<id>` route
   for TVBus or `/streams/ace/cid:<id>` for Ace Stream (`ih:<infohash>` for a search result).
4. Fire `ACTION_VIEW` with that URI and MIME type `video/mp2t`, through the system chooser so the
   user can pick a player and tick "always". The chooser never offers Outpace itself:
   `EXTRA_EXCLUDE_COMPONENTS` on API 24+, and below that a chooser built from the other apps'
   activities returned by `queryIntentActivities`.

   VLC (`org.videolan.vlc`) is recommended, never required
   ([#57](https://github.com/outpace-stream/outpace-android/issues/57)): some TV stock players
   (a TCL TV's `com.tcl.ui_mediaCenter`) block in prepare on the live MPEG-TS URL until they ANR,
   while VLC plays it. When a VLC activity is among the players for the hand-off, the screen shows
   **Open in VLC (recommended)** above **Open in player** and focuses it; it sends the same intent
   with VLC's component set. The automatic first hand-off still opens the chooser, so no player is
   made the default. The chooser itself is not reordered on API 24+: how `EXTRA_INITIAL_INTENTS`
   combines with `EXTRA_EXCLUDE_COMPONENTS` differs between the AOSP chooser, the API 34+
   IntentResolver and OEM TV resolvers (VLC listed twice, or dropped). Below API 24, where the
   chooser is built from explicit targets, VLC is the first. Without VLC, a hint suggests it, with
   a `market://` store button only when something resolves that link; dismissing it is remembered.
   The decision logic is `core/RecommendedPlayer.kt`, covered by JVM tests. The manifest declares
   `<queries>` for the VLC package and the `market` scheme (API 30+ package visibility).

5. Follow the start (feature 4a below).

Secondary actions on the same screen: **Copy URL**, **Share URL** (plain text, for sending to
another device), and **Open as HLS** (`/streams/<network>/<id>.m3u8`, MIME
`application/vnd.apple.mpegurl`), for players that prefer HLS.

URL host rule: hand-offs to a player on this device always use `127.0.0.1`. "Copy URL" and
"Share URL" use the device's LAN address when LAN access is on, and `127.0.0.1` otherwise, with a
hint that other devices need LAN access enabled.

Live vs VOD: the native Ace Stream live route is `/streams/ace/<id>`; VOD content uses
`/vod/ace/cid:<id>`. The app cannot tell which a content id is before resolving it. v1 targets
live content. Whether to add VOD in v1 depends on what the live route returns for a VOD id;
see "Left to the builder".

### 4a. Start progress and failure reasons

After the hand-off ([#25](https://github.com/outpace-stream/outpace-android/issues/25)), the
service polls the stream's `/status` once a second and shows the result on the play screen and in
its notification: the engine's `phase` (`resolving`, `connecting` with the peer count,
`buffering`) while starting, and a localized message per `error.code` on `failed` (the engine's
own message is shown only as detail for `unresolvable` and `protected`). Polling stops at
`playing`, `failed`, a `404` after the stream was seen, 30 s without the stream appearing, or 90 s
overall; a newer hand-off replaces it. A failure stays in the notification for 60 s. The engine
keeps a failure on `/status` for 60 s, so a `failed` answer before anything else may belong to an
earlier attempt: it ends the watch only once it changes, or is still there after 30 s, by which
time the player's new request would have replaced it. Deadlines use `SystemClock.elapsedRealtime()`.

Engines without `phase` get a fallback: when `peers` stays `0` for 20 s, "No peers yet. This
stream may be offline." The decision logic is `core/StartStatus.kt` (`StartWatch`), covered by
JVM tests.

### 5. Logs

- A screen showing the engine's recent output (the bounded ring buffer), with **Copy** and
  **Share** for bug reports. The engine's own `alog!` lines are the content; the app does not
  parse them.

### 6. Battery and boot

- A one-time prompt (and a settings entry) to exempt the app from battery optimisation, shown
  on phones and tablets only when start-on-boot is enabled. TVs and devices without a battery get
  neither, since Doze and App Standby only apply on battery power; the entry is also hidden when
  neither the direct prompt nor the settings list resolves.
- `BOOT_COMPLETED` receiver starts the service when start-on-boot is on.

### 7. Engine versions

- **Source:** the GitHub releases of `outpace-stream/outpace-engine` (a constant in the app). The
  unauthenticated GitHub API allows 60 requests an hour per IP address, which users behind VPNs,
  carrier-grade NAT or shared networks can exhaust (observed during the design check). So:
  - "Latest" comes from `HEAD https://github.com/outpace-stream/outpace-engine/releases/latest`, which
    redirects to `/releases/tag/v<version>` and is not API rate-limited.
  - Downloads use the predictable URLs
    `https://github.com/outpace-stream/outpace-engine/releases/download/v<version>/outpace-<version>-<target>.tar.gz`
    and the same plus `.sha256`. Whether a release has an asset for the device is checked by
    fetching that small `.sha256` file.
  - Only the full list for the versions screen uses
    `GET https://api.github.com/repos/outpace-stream/outpace-engine/releases`, cached for 24 hours. If
    the API refuses (rate limit or network), the screen still shows the latest release and the
    installed ones, with a short note that the full list is temporarily unavailable.
- **Versions screen:** lists releases newest first. Each row shows the version, its date, a
  badge, and its own **Install**, **Use** or **Remove** button; nothing installs until the user
  picks a release, and no dialog sits between the user and **Cancel** during a download. Badges: *running*, *installed*, *latest*, or *not available for this device* (no asset for the
  device's target, for example releases before v1.0.0, or 32-bit before the armv7 build ships).
  Drafts are never shown; pre-releases are hidden unless a "show pre-releases" toggle is on.
- **Install:** download the archive and its `.sha256` over HTTPS into the cache dir, verify the
  SHA-256, extract only the `outpace` entry from the tar.gz into
  `filesDir/engines/<version>/outpace`, then mark it installed. A failed or cancelled download
  leaves nothing behind. Download progress is shown; the download runs only while the user waits
  on that screen (no background download service in v1).
- **Import engine from files** works without the release list or a network connection. The user
  selects an official Android archive for a supported device target and its checksum using the
  system picker or a compatible file manager. The app verifies the files and installs the engine
  in the same private store. An import uses a free version slot and preserves any installed copy.
- **Activate:** choosing an installed version makes it the active engine; if the engine is
  running, the app restarts it on the new version.
- **Storage bound:** at most 3 installed versions; installing a fourth asks which to remove.
  The active version cannot be removed while it runs.
- **First run:** with no engine installed, the main screen's start control becomes "Download
  engine", preselecting the latest release that has an asset for the device.
- **Running vs latest:** the main screen shows "Engine vX.Y.Z" and, when a newer release with an
  asset for this device exists, "vA.B.C available" linking to the versions screen. The latest
  release is fetched when the main screen opens, at most once every 24 hours, plus on a manual
  refresh. Network failures are shown quietly and never block starting an installed engine.
- **Integrity scope:** the `.sha256` comes from the same release, so it detects corruption and
  truncation; transport security comes from HTTPS to GitHub. Signature verification is out of
  scope for v1.

### 8. Phone and TV presentation

- One APK. TV: `LEANBACK_LAUNCHER` intent filter, a launcher banner, `touchscreen` declared not
  required. Phone: normal launcher icon.
- Every screen is fully navigable with a D-pad: large focusable controls, visible focus, no
  gesture-only actions. Phone layouts are the same screens with touch, not a separate UI.

### 9. Stream search

- The **Search** tab asks the engine for its search sources (`GET /search/sources`) and sends a name
  to the ticked ones (`GET /search/streams`), which return one merged page. Engines before v1.9.0
  answer `404` and get the older `GET /search` instead, shown as the single source AceStream.
  The source picker is always visible, and the sources turned off are kept per engine.
- AceStream search needs engine v1.0.0 or later and is off unless `OUTPACE_COMPAT_ACESTREAM_SERVICES` is set. The app's **Stream search** setting
  sets it; it is off by default because queries and the device's IP address go to AceStream's
  public index over plain HTTP. The tab and the setting both say so.
- Before any request the tab checks local facts and explains what blocks a search: no engine,
  search off (with a **Turn on search** button), an engine older than v1.0.0, or a running engine
  started without search (with **Restart**). A stopped engine is started for the search.
- Searches run on submit only, one at a time, on their own thread so they never queue behind an
  engine start. Pages hold 10 groups, the engine default, because a page over 200 streams fails
  with `502`. **Load more results** fetches the next one.
- Results are grouped by channel. Each stream has a **Play** button that opens the play hand-off
  with the network and id the engine returned; long press copies the id. The engine plays it only if it
  finds a verified descriptor, otherwise the player sees `422`.
- The last 8 queries are kept on the device as chips, for TV remotes.
- Each group shows its source. A source that fails is named in the status line next to the results
  of the others, and **Load more results** tries it again.
- On the older route, HTTP errors map to short messages: `429` cooling down, `503` busy, `502` index failure, `504`
  timeout, `400` invalid text, `404` search not enabled on the running engine.

### 10. App updates

- The app checks its own GitHub releases and offers to update itself, from a once-a-day dialog
  and from **Settings > App updates**. Design:
  [2026-11-14-app-updates-design.md](superpowers/specs/2026-11-14-app-updates-design.md).
- On the first launch after the version code increases, a "What's new" dialog shows the cleaned
  release notes of the versions since the last one that ran (stored in preferences). It needs one
  GitHub API request per update, never one per launch: the last 100 releases for a range, or the
  installed release by tag when only its notes are wanted. It is skipped silently on a fresh
  install, for development builds, or when the notes cannot be fetched. Settings shows the notes of
  the installed version on demand, or of every newer version once an update exists. Its App
  updates card is three rows: the status with one Check-or-Update button, those notes, and the
  notify switch.

### 11. Languages

- English is the default; Spanish, Portuguese (`values-pt`, Brazilian wording), French, Italian,
  German, Russian, Turkish and Arabic are translated in `values-xx/strings.xml`. Counts use
  `<plurals>` with each language's CLDR categories (all six for Arabic). The manifest sets
  `android:supportsRtl`, so Arabic mirrors the layout; layouts use start/end, never left/right.
- `android:localeConfig` (`res/xml/locales_config.xml`) offers the per-app language setting on
  Android 13+, with the platform attribute only, no AndroidX. Older devices follow the device
  language.
- Engine-originated text (log lines, error details) is not translated.
- `TranslationsTest` fails when a translatable string is missing from a language, a format
  argument differs, or `locales_config.xml` falls out of step, so a new string ships with all
  its translations.

### 12. Cast to DLNA TVs

[#41](https://github.com/outpace-stream/outpace-android/issues/41). Engine 1.2.0 can discover
DLNA/UPnP media renderers and tell one to play a live stream (`/cast/` routes, on only with
`OUTPACE_ENABLE_CAST`). The app is the remote control; the engine, local or remote, casts.

- **Setting:** Settings > Local engine > Network > **Cast to TVs (DLNA)**, default off, shown for engine 1.2.0 or
  newer (`CAST_MIN_VERSION`), emits `OUTPACE_ENABLE_CAST=true`. The engine answers `409
  loopback_bind` on a loopback bind, so turning casting on with LAN access off explains why and
  offers LAN access with the existing warning; the restart banner applies both. LAN access is
  never turned on silently.
- **Play on TV:** from the play screen, or a long press on a Now playing row. A non-exported
  `CastActivity` lists `GET /cast/targets` (cached 60 s by the engine; **Search again** sends
  `?refresh=1`) and sends `POST /cast/targets/<id>/play` with `{"network":"ace","id":"<selector>"}`
  or `{"network":"tvbus","id":"<id>"}`
  with an 80 s deadline (engine 1.2.0's worst case is 50 s of renderer requests after the stream
  starts). The service sends `play` and `stop` in order on one thread, so a Stop pressed after a
  pick also stops what that pick started, and an accepted cast is tracked even if the screen
  closed. A Stop the engine never answered keeps the cast, so it can be retried. A `play` is marked
  pending when it is queued, so a Stop pressed before it runs still supersedes it. A `play` whose
  outcome is unknown (no answer, a `renderer_*` error, or any error outside the allowlist of
  refusals raised before the TV is contacted, after which the TV may already play;
  engine 1.2.0 does not stop it, outpace-stream/outpace-engine#497), or that a Stop overtook, is
  tracked and stopped at once, so a stop without answer stays retryable (status misses do not end
  it until the engine answers again); after the engine session
  ended it gets one bounded `stop` instead (`CastPlay`). The app never leaves a TV playing that it
  does not track.
  For this device's engine it first checks local facts (`CastGate`): version, setting, LAN access,
  and whether the running engine started with them.
- **While casting:** one cast at a time. The engine service keeps running (it already is) and its
  notification shows "Playing on *TV*" with **Stop casting** (`POST .../stop`); Home shows the
  same. Notification permission is requested on API 33+ when a cast starts. Stopping the engine
  or disconnecting from a remote engine stops the TV first (one bounded request). The wake lock
  follows `/streams` as before: the TV is one of the stream's clients.
- **Status:** the service polls `GET .../status` on its own thread, 3 s while the cast screen
  shows and 30 s otherwise. `CastWatch` (pure, JVM-tested) maps the answers: TV stopped playback
  (`STOPPED`/`NO_MEDIA_PRESENT`), TV stopped fetching (`PLAYING` with `fetching` false), TV not
  answering (three failures in a row end the cast), and the engine no longer casting (`cast`
  null, `unknown_target`, or `404`). A settling window of 15 s after `play` hides transient
  states. Error codes from `{"error":"<code>","message":...}` map to localized messages
  (`CastFailure`); a bare `404` means casting is off on that engine.
- **Remote engines:** the same API is called on the remote engine; a `404` names the engine and
  says casting is off there (or the engine predates 1.2.0).
- Live streams only, IPv4 renderers only, matching the engine. No discovery or status requests
  unless the cast screen is open or a cast is active.

## Build, CI and release

- CI gains an `armv7-linux-androideabi` engine build next to the existing best-effort
  `aarch64-linux-android` one, with the same QEMU smoke test, and the release workflow uploads it
  the same way (its own archive and `.sha256`). These archives are what the app downloads, so
  their names and layout (`outpace-<version>-<target>/outpace` inside the tar.gz) are now an
  interface the app depends on.
- A workflow in the Android repository builds and unit-tests the APK on PRs, and publishes the APK
  to Android repository releases with its own `.sha256`. The APK contains no engine,
  so it does not depend on the engine build jobs.
- Release signing: a dedicated release keystore stored as a CI secret. Creating the key and
  adding the secrets is a maintainer task; until then CI builds an unsigned or debug-signed APK
  for testing only.
- App versions and releases are independent of engine versions (`X.Y.Z`); version code is derived
  from the app version. Engine versions remain user-selectable.

## Documentation

- App-owned guide `docs/Android-App.md` plus an engine wiki `Android-App.md` link (install, first start and engine download, choosing engine
  versions, playing a link, settings, battery advice, TV notes), linked from `_Sidebar.md` and
  `Home.md`.
- `Installation.md`: add the APK as the recommended Android route; keep Termux as the
  alternative.
- `Releases-and-Versions.md` in the engine wiki: link to independent Android app releases.

## Testing

- Unit tests for the pure parts: content-id extraction from shared text and links (only the
  synthetic placeholder id in tests), URL building, settings-to-environment mapping, release-list
  parsing and asset matching, version comparison, SHA-256 file parsing, tar.gz extraction, and
  launch-command selection per API level and ELF class.
- Instrumented or manual test checklist: start/stop, crash detection (kill the process), link
  tap with the engine stopped, share-sheet hand-off to VLC, TV D-pad navigation, boot start, idle
  auto-stop. Live playback checks use a current content id resolved at runtime, never recorded.
- At least one manual pass on a real 32-bit TV device and a real 64-bit phone before the first
  release that ships the APK.

## Left to the builder

- Screen layouts, visuals, icon and banner design.
- Whether to use Jetpack Compose (with TV support) or Views; prefer whatever keeps D-pad focus
  handling simplest and the APK small.
- Exact timeouts, recent-list length and idle period (suggested values above).
- Whether the advanced extra-variables setting exists in v1.
- Live vs VOD: `/streams/ace/<id>` currently returns a bodyless 404 for most start failures, so
  it may not give a clean "this is VOD" signal. Verify what it returns for a VOD id. If a reliable
  signal exists (or a small engine issue can add one), fall back to `/vod/ace/cid:<id>`, and make
  idle auto-stop aware of VOD hand-offs, since VOD sessions are not listed in `/streams`. If not,
  ship live-only in v1 and say so in the wiki.
- Whether to add `x86_64` engine release assets for emulator use.
- The app owns its APK workflow; engine workflows only publish engine archives.

## Engine-managed channel lists

Search opens a separate channel list screen. The selected engine owns storage, parsing,
refresh and M3U generation. The app forwards a URL, pasted text or a bounded UTF-8 document.
It keeps no subscription credentials or library database. Results use the existing typed
playback handoff. The screen creates at most 40 channel buttons per page and never polls.
