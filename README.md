# AetherShield

A minimal Android front-end for the [Aether](https://github.com/CluvexStudio/Aether) censorship-circumvention
core. AetherShield runs the official Aether binary as a local SOCKS5 proxy, routes the whole device
through it with a real `VpnService` TUN, and keeps the interface simple enough to use without
understanding any of that.

<p align="center">
  <b>Android 10+ (API 29) · arm64-v8a, armeabi-v7a · Kotlin + Jetpack Compose</b>
</p>

---

## Features

- **Real VPN, not a proxy switcher** — traffic is routed through a `VpnService` TUN and forwarded to
  the core's SOCKS5 listener by `hev-socks5-tunnel`.
- **13 tunnel modes** — Smart, MASQUE, WireGuard, gool/WIW, MIM, gool classic, Tor-only, and the
  Tor/Psiphon layered variants of MASQUE, WireGuard and gool.
- **Resilient connection** — a watchdog checks the core process and pushes a real SOCKS5 `CONNECT`
  through the tunnel; a dropped tunnel is reported as *Reconnecting* and retried with exponential
  backoff instead of leaving a stale "Connected" on screen.
- **Live traffic** — upload/download speed and totals come from the forwarder's own byte counters
  (`TProxyGetStats`), not from an estimate.
- **Real latency, on demand** — tap the ping indicator and AetherShield opens three new SOCKS5
  connections *through* the live tunnel, then reports the median connect time. This is TCP
  connect latency, not ICMP: a TCP tunnel cannot carry ICMP, so the app does not pretend to ping.
- **Tuned data path** — the Android TUN and hev both use an 8500-byte MTU, and hev's
  download-side splice buffer is raised to 131072 bytes (131056 after MSS rounding), so the
  relay can move roughly a full lwIP window per pass instead of stalling at 64 KiB. The old
  1500-byte MTU forced roughly six times more packets, and the old buffer stalled single
  download streams at about 57 KiB in flight. hev automatically grows each session's task
  stack to fit the larger buffer (~148 KiB per active session), so watch memory on low-end
  devices.
- **Exit information** — the exit IP and country are read from Cloudflare's `/cdn-cgi/trace` through
  the tunnel, so the app never reports your home address.
- **Psiphon country selection** — for the three `+ Psiphon` modes only, limited to the 26 regions
  Psiphon actually serves (see below).
- **Foreign HTTP/3 handshake** — on MASQUE, gool and MIM over HTTP/3, the handshake can run through
  Psiphon in another country. The QUIC connection then moves to your own line: the exit stays
  abroad while the traffic goes direct. Requires IPv4 and one of the same Psiphon regions.
- **gool exit country** — `--nat64` puts gool's inner WireGuard hop through the public NAT64 of the
  Netherlands, Britain, Finland or the United States; **Automatic** lets the core rotate them.
- **Custom MASQUE SNI** — one name or a comma-separated list for the TLS ClientHello of both
  MASQUE carriers, or the core's automatic rotation.
- **Cloudflare Zero Trust** — join an organization with a service token or an enrolment token,
  optionally route HTTP/HTTPS through its Gateway, and keep the core's certificate pinning on.
- **VPN sharing** — share the tunnel with the local network: an HTTP CONNECT proxy on **8080** and a
  SOCKS5 proxy on **1080**, bound only to the phone's Wi-Fi/hotspot address. The HTTP proxy is always
  open so Android's whole-device Wi-Fi proxy (IP and port only) works; the optional password protects
  **SOCKS5 only** (`aether` plus the per-session token). Concurrent guests are capped and sharing
  stops with the tunnel. Use it on your own Wi-Fi or hotspot only.
- **System bypass** — per-app split tunneling through Android's `addDisallowedApplication`: chosen
  apps use the phone's normal connection instead of the VPN. The app itself is always excluded so
  the core's own sockets cannot loop back into the tunnel.
- **Home screen widget** — one tap connects or disconnects with the settings you already saved.
- **Quick Settings tile** — the same toggle from the notification shade, with the live state.
- **A notification that matches the app** — the session timer, the state colour, and one-tap
  disconnect, on the app's own surface colour.
- **Four themes** — follow the phone, light, dark, or pure-black AMOLED.
- **Update check and in-app install** — the app asks GitHub Releases for the latest version about
  once a day, and when you agree it downloads the correct APK, verifies GitHub's SHA-256 and the
  signing certificate, and opens Android's installer. Automatic checks can be turned off in About.

### LAN sharing

1. On the phone running AetherShield, connect the VPN and turn on **Sharing**. The screen shows
   the Wi-Fi/hotspot address to use.
2. On the guest Android phone, open **Wi-Fi → your network → Modify → Advanced → Proxy → Manual**,
   enter that address and port **8080**, and save. Apps that follow Android's Wi-Fi proxy use the
   tunnel. This proxy never asks for a password, because Android's Wi-Fi proxy settings have no
   username/password fields.
3. For a SOCKS5-capable app, use the SOCKS5 address with port **1080**. If **Protect SOCKS5 with a
   password** is on, the username is `aether` and the password is the token shown in the app. That
   switch does not affect HTTP.
4. iPhone: **Wi-Fi → network → Configure Proxy → Manual** and enter the same address and port. The
   HTTP proxy works without credentials; a SOCKS5 client asks for `aether` and the token only when
   SOCKS5 protection is on.
5. The client list is grouped by the guest's IP address, not by TCP connection. A browser's many
   parallel sockets therefore stay one row, with cumulative upload/download totals for the share.

If the first page load after setting the proxy is slow or briefly fails, reopen the browser or wait a
few seconds. A cold tunnel pays the exit's DNS lookup and TLS setup on the first request, and some
browsers keep sockets that were opened before the proxy was configured. Many parallel tabs can also
reach the deliberate **16-connection cap**; new sockets are refused until older ones close, so retry
or close a tab. If failures persist, check the exact browser error as described below.

**App support:** Android's Wi-Fi proxy is a setting, not a VPN. Apps with their own network stack can
ignore it; Telegram, for example, uses its in-app proxy settings instead. If Chrome or curl through
`http://ADDRESS:8080` works but one app still has no connectivity, that app is bypassing the system
proxy. Use its in-app SOCKS5 setting (address port **1080**) or a guest-side VPN/proxy client; an HTTP
proxy cannot capture traffic from an app that does not send it. A quick check from a computer is:

```sh
curl -x http://PHONE_IP:8080 https://www.cloudflare.com/cdn-cgi/trace
```

**Security:** HTTP is deliberately open in every mode, because Android's whole-device Wi-Fi proxy
cannot send a password. Every device on the same Wi-Fi/hotspot can use the HTTP proxy while sharing
is on; only share on a network you trust. The password switch protects only SOCKS5. Its token is
generated when protection is turned on, changes when sharing starts again, and is never written to
disk.

### System bypass (per-app split tunneling)

Open **Settings → System bypass** and choose apps that must use the phone's normal Wi-Fi/mobile
connection instead of the VPN. Selection is saved and applied with
`VpnService.Builder.addDisallowedApplication` the next time the tunnel is established.

- While the VPN is connected, press **Reconnect now** (or disconnect and reconnect) to apply a new
  list. Reconnecting rebuilds the TUN and stops sharing; turn sharing back on afterwards.
- The app itself is always excluded, in addition to your selected apps, so the core's own sockets do
  not loop back into the tunnel.
- Bypassed traffic is not protected by the VPN and does not appear in the sharing totals.
- Only apps with a launcher icon are listed. This uses a narrow `<queries>` declaration instead of
  the broad `QUERY_ALL_PACKAGES` permission.
- A bypass does not make an app work if it independently refuses to run behind a VPN; it only
  chooses the network path.

### Tunnel modes

| Mode | Flags |
|---|---|
| Smart | walks MASQUE → WireGuard → gool → MIM until one connects |
| MASQUE | `--masque` (`--h3` or `--h2`) |
| WireGuard | `--wg` |
| gool / WIW | `--gool` |
| MIM | `--mim` |
| gool classic | `--gool-classic` |
| Tor only | `--tor-only` |
| WireGuard + Tor / gool + Tor / MASQUE + Tor | `--wg\|--gool\|--masque --tor` |
| WireGuard + Psiphon / gool + Psiphon / MASQUE + Psiphon | `--wg\|--gool\|--masque --psiphon` |

Transports: **HTTP/3 (QUIC)** and **HTTP/2 (TCP)**. The TUN is dual-stack: an IPv4 address/route
and an IPv6 address/route, with DNS on both families. Traffic that cannot be carried by the
selected exit fails closed instead of leaking around the tunnel.

The forwarder is deliberately left with hev's unlimited session default and no speculative
`pipeline`/`tcp-fastopen` flags. The throughput change is limited to the two measured
bottlenecks: MTU alignment with the TUN and a download-side buffer sized to the lwIP window.
The larger per-session stack is the memory trade-off; there is no hidden connection cap.

### Supported Psiphon exit countries

AT, AU, BE, CA, CH, CZ, DE, DK, ES, FI, FR, GB, ID, IE, IN, IT, JP, LT, NL, NO, PL, RO, RS, SE, SG, US

That is the complete list; anything else is rejected before the core is started, because a region
Psiphon does not serve makes the tunnel fail and the app retry forever. The **Foreign handshake**
picker uses the same list.

### Foreign handshake, gool country and MASQUE SNI

Open **Settings → Connection → Foreign handshake** to make the HTTP/3 handshake through Psiphon in
a chosen country. It is offered only for MASQUE-carrying modes over HTTP/3 and IPv4; HTTP/2 moves
the tunnel over TCP, which cannot change its address, and an IPv6-only scan has no IPv4 gateway to
hand over. The setting is stored but shown as inactive when the current mode cannot use it, and
**Automatic** clears it.

For **gool**, **Settings → Connection → gool exit country** selects the NAT64 country used for the
inner WireGuard hop: Netherlands, Britain, Finland or the United States. **Automatic** lets the core
choose or dial directly. An explicit country also works with a foreign handshake — the handshake
moves the outer hop and the NAT64 still determines the inner exit.

**Settings → Advanced → MASQUE server name (SNI)** accepts one domain name or a comma-separated
list. It changes only the TLS server name; the HTTP authority stays `cloudflareaccess.com`. Leave
it empty (or `auto`) for the core's rotating list. Entries must be ASCII domain names: IP
addresses, empty items and `auto` inside a list are rejected before the core starts.

### Cloudflare Zero Trust

**Settings → Advanced → Zero Trust** enrols the device into an organization instead of personal
WARP. Enter the team name (`acme` or `acme.cloudflareaccess.com`) and one headless sign-in method:

| Method | What to enter | Notes |
|---|---|---|
| Service token | client ID and client secret | best for a phone; does not expire like a JWT |
| Enrolment token | the JWT from `https://<team>.cloudflareaccess.com/warp` | expires; paste a fresh one when needed |

The optional **Use the organization Gateway** switch adds `--gateway`, sending HTTP and HTTPS
through the team's Gateway proxy so its filtering and logging apply; leave it off unless your
administrator requires it. With a team, the MASQUE gateway certificate is held to Aether's pins
(`--team` behaviour); the app never sets `AETHER_TLS_VERIFY=0`.

Email one-time codes are not offered because the core asks for the code on stdin and an Android
VPN has no terminal to answer on. Secrets are stored in app-private DataStore and passed to the
core through `AETHER_ACCESS_CLIENT_ID` / `AETHER_ACCESS_CLIENT_SECRET` or `AETHER_ACCESS_TOKEN`,
never on the command line. Android backup is disabled.

---

## Requirements

- Android 10 (API 29) or newer.
- A device on one of the bundled ABIs: **arm64-v8a** or **armeabi-v7a**. There is no `x86`
  (32-bit Intel) core. `x86_64` was removed because the bundled Psiphon library in that ABI is not
  aligned for 16 KB pages and fails to load on Android 15+ devices and emulators.

## Download

APKs are attached to [GitHub Releases](https://github.com/Aliz773/aethershield/releases):

| Variant | Use |
|---|---|
| `AetherShield-v1.5.1-universal.apk` | works on every supported ABI; pick this if unsure |
| `AetherShield-v1.5.1-arm64-v8a.apk` | almost every modern phone |
| `AetherShield-v1.5.1-armeabi-v7a.apk` | older 32-bit ARM phones |

> **1.5.1 is a launch-crash hotfix for 1.5.** The 1.5 APKs crash immediately on launch because
> R8 removed a Room constructor that WorkManager needs before `Application.onCreate`; the
> in-app updater therefore cannot run. Install 1.5.1 manually over 1.5. A 1.5.1 build installs in
> place and keeps existing settings.

> **Do not install the older v1.3 assets.** They were published before production signing was
> enforced and are signed with the debug key. Only releases built by the current workflow
> (v1.4 and later) are production-signed.

Every release asset is signed with the project key (never the Android debug key), is not
debuggable, and passes the 16 KB page-alignment check. `SHA256SUMS.txt` covers exactly the APKs
in that release.

### Verify a download

```bash
sha256sum -c SHA256SUMS.txt
apksigner verify --print-certs AetherShield-v1.5.1-arm64-v8a.apk
```

The certificate shown by `apksigner` must match the SHA-256 fingerprint in the release notes.
The source commit and the workflow run that produced the files are recorded in the same notes.
If either check fails, do not install the file.

## Build

```bash
git clone https://github.com/Aliz773/aethershield.git
cd AetherShield
./gradlew assembleDebug          # debug APK
./gradlew testDebugUnitTest      # unit tests
./gradlew lintDebug              # lint gate (abortOnError)
./gradlew assembleRelease        # R8-minified, unsigned unless the key is configured
```

Requirements: JDK 21+, Android SDK with platform 37 and build-tools 36.

Release signing is all-or-nothing and read from the environment, so no key ever lives in the
repository:

```bash
export AETHER_KEYSTORE_PATH=/path/to/keystore.jks
export AETHER_KEYSTORE_PASSWORD=...
export AETHER_KEY_ALIAS=...
export AETHER_KEY_PASSWORD=...
./gradlew assembleRelease
```

If none of the four variables is set, `assembleRelease` produces an unsigned APK for local
inspection. If only some are set, the build fails instead of silently producing a half-configured
artifact. The release workflow requires all four secrets, verifies the certificate, rejects
debuggable or unsigned output, runs the 16 KB alignment check, asserts that
`UpdateCheckWorker.doWork()` survived R8, and requires the no-arg
`WorkDatabase_Impl()` constructor that WorkManager calls by reflection at startup. **Never
distribute an APK built without the project key.**

### Native core integration

The same prebuilt binaries are placed in `app/src/main/jniLibs/<abi>/` for each supported ABI
(`arm64-v8a`, `armeabi-v7a`), and are run as processes, not loaded as libraries:

| File | What it is |
|---|---|
| `libaether_cli.so` | the official Aether v2.5.0 CLI (renamed so Android extracts it) |
| `libpsiphon-tunnel-core.so` | Psiphon's companion client from the same release archive |
| `liblyrebird.so` | the Tor pluggable transport used by the `+ Tor` modes |
| `libhev-socks5-tunnel.so` | HEV's TUN → SOCKS5 forwarder, loaded through JNI |

They come from the official Aether v2.5.0 Android archives (`aether-android-arm64.tar.gz`,
`…-armv7.tar.gz`; the `aether` binary inside the arm64 archive is byte-identical to
`libaether_cli.so`), and `libhev-socks5-tunnel.so` from hev-socks5-tunnel 2.19.3's per-ABI Android
builds. Every download was checked against its published sha256. `liblyrebird.so` is found by the
core through `--native-lib-dir`; without that flag the `+ Tor` modes would look for it in a
writable directory and fail. `TProxyService` must stay in package `hev.htproxy` because the HEV JNI
looks it up by name — `app/src/main/keepRules/rules.keep` enforces that under R8.

### Aether 2.5.0 changes in this build

- The core, `psiphon-tunnel-core` and the new `lyrebird` binary were replaced with the 2.5.0
  archives; the app reports core `2.5.0` in About.
- The five scan modes are unchanged (`--turbo`, `--balanced`, `--thorough`, `--verified`,
  `--ironclad`), and the scan setting is passed through exactly as before. The core's own default
  is now `--balanced`, so a fresh install starts there; an existing install keeps its saved mode.
- 2.5.0's user-facing network controls are wired through the app: `--handshake-via` (foreign
  HTTP/3 handshake), `--nat64` (gool exit country), multi-name `--masque-sni`, and Zero Trust
  (`--team` with a service token or enrolment token, plus optional `--gateway`). `--opener` stays
  at the core's `auto` default, which is where the new STUN/QUIC-v2 opening lives; it is a
  diagnostic knob rather than an everyday choice.
- 2.5.0 treats `--protocol warp` as WireGuard; the app continues to pass `--wg`, which the 2.5.0
  binary still accepts.
- The arm64 core is 16 KB-page aligned. `libpsiphon-tunnel-core.so` and `liblyrebird.so` in the
  upstream archive are still 4 KB aligned, so Psiphon/Tor modes on 16 KB-page devices depend on the
  upstream binaries; plain modes are unaffected.

## Update system

`UpdateCheckWorker` (WorkManager, network-constrained, ~24 h) calls the GitHub Releases API, compares
the tag with the installed `versionName` using `VersionMath`, stores the result and posts a
notification. Android decides when the job actually runs, so this is a daily-ish check rather than a
guarantee. The **Automatic updates** switch in **About** controls automatic checks; a manual
"Check now" always works, with a visible checking state and a clear error if GitHub cannot be
reached.

The request is conditional (`If-None-Match` with the saved ETag), and 403/429 rate-limit answers are
retried with exponential backoff. When picking an APK, the app prefers a `universal` asset and
otherwise matches `Build.SUPPORTED_ABIS`; an asset for another ABI is never offered. GitHub's
SHA-256 digest for the asset is stored with the release.

When a newer release is found, the launch prompt or the About button can download it in-app. The
APK is written to the cache, checked against GitHub's SHA-256, checked to be the same package with
the same signing certificate and a higher `versionCode`, and only then handed to Android's
`PackageInstaller`. The system install screen still asks for confirmation; nothing installs
silently, and a missing digest is a refusal rather than a skipped check. Installing requires the
user to allow "install unknown apps" for AetherShield once, which the app offers to open.

In-app updates only work when the installed APK and the new APK are signed by the same key. A debug
build can therefore never overwrite a production-signed installation, and an unsigned local build
cannot install over a published one.

## Privacy and logs

AetherShield has no account, analytics, advertising or crash-reporting SDK, and does not record
traffic history. Diagnostic logs shown in **Settings → Logs** are in memory only, bounded, and
cleared when the process ends; copying them is a manual action and may include addresses or
domains, so review before sharing. Android backup is disabled, and the explicit backup rules exclude
every data domain. The update check contacts `api.github.com` with a conditional request; GitHub
sees the source IP like any normal web request.

The full policy is in [PRIVACY.md](PRIVACY.md).

## Supply chain and CI

`./gradlew testDebugUnitTest lintDebug` is the local gate. On every push and pull request, CI also
builds the release variant and asserts that it is not debuggable, contains no x86_64 libraries, is
16 KB-page aligned, and still contains `UpdateCheckWorker.doWork()` plus the GitHub endpoint after
R8. The release workflow refuses to run without all four signing secrets, checks the signing
certificate against the staged keystore, writes one `SHA256SUMS.txt`, attests build provenance and
records the source commit in the release notes. Dependabot keeps Gradle and Actions dependencies
current, and the resolved dependency graph is submitted to GitHub on every push.

The dependency graph is pinned twice: exact versions live in `gradle/libs.versions.toml`, and the
full resolved graph (including transitives) is locked in `app/gradle.lockfile`. Plugin ids are
resolved directly to their implementation modules in `settings.gradle.kts`, so the build does not
depend on plugin-portal marker metadata. After changing a dependency, regenerate the lock with
`./gradlew :app:dependencies --write-locks` and commit it; CI resolves against the lock, so an
unexpected version fails the build instead of being silently accepted.

## Credits

- **App (AetherShield)** — developer [@Aliz773](https://github.com/Aliz773) · Telegram
  [@TS_PETROS313](https://t.me/TS_PETROS313)
- **Aether core** — [CluvexStudio/Aether](https://github.com/CluvexStudio/Aether), licensed AGPL-3.0
- **hev-socks5-tunnel** — [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel), MIT
- **psiphon-tunnel-core** — GPL-3.0; license texts are bundled under `app/src/main/assets/licenses/`

AetherShield is an independent front-end. It is not endorsed by the Aether project.

## License

The application code is licensed under the **GNU Affero General Public License v3.0**
(AGPL-3.0). The full text is in [LICENSE](LICENSE); third-party components are listed in
[NOTICE](NOTICE). AetherShield is an independent front-end and is not endorsed by the Aether
project.

Because the app embeds and runs Aether, distribution of an APK carries the AGPL obligation to make
the corresponding source available. The source for every release is the repository at the commit
recorded in that release's notes; no additional key or private patch is required to rebuild it.
