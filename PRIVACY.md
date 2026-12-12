# AetherShield privacy policy

**Last updated: 12 December 2026**

AetherShield is a VPN client. This policy describes exactly what the app stores and what leaves
the device.

## What the app does not collect

- No account, email address, phone number, or advertising identifier.
- No analytics, crash reporting, telemetry, or advertising SDK.
- No history of the sites, domains, IP addresses, or contents of your traffic.
- No traffic logs are written to disk or uploaded anywhere.

## What stays on the device

- **Settings** (theme, tunnel mode, transport, Psiphon region) are stored in the app's private
  storage and are removed when you uninstall the app.
- **Update check metadata** (the latest version string, release page URL, its SHA-256 when
  GitHub provides one, the HTTP ETag, and your Automatic updates preference) is stored locally
  so the app can show an update without asking GitHub on every launch.
- **A downloaded update** is kept in the app's private cache until Android installs it. The app
  deletes it at the start of the next download, and uninstalling the app removes it.
- **Diagnostic logs** shown in *Settings → Logs* live in memory only, are bounded, and disappear
  when the app process ends. They can include connection status and core output. If you press
  **Copy**, the text goes to the system clipboard and is under your control from then on. Review
  it before sharing; it may contain addresses or domains.
- **Sharing token** is generated in memory only when **Protect SOCKS5 with a password** is on and
  is never written to disk.

Android's system backup is disabled for this app, so none of the above is copied to a cloud
backup or to a new device by the operating system.

## What leaves the device

- **Your tunnel traffic** goes through the Aether core and the exit server you selected. That
  server can see the traffic metadata any VPN exit can see, as described by the Aether project.
- **GitHub update check**: when **Automatic updates** is on, at app entry and about once a day, and
  whenever you press *Check now*, the app requests the latest release from `api.github.com`. That
  request contains the app version and standard HTTP headers, not your browsing history. Like any
  web request, GitHub sees the source IP address. The app sends a conditional request with an ETag
  and does not send a token.
- **Update download**, only after you confirm: the app downloads the APK GitHub lists for this
  device from the release asset URL, verifies GitHub's SHA-256 and the signing certificate, and then
  opens Android's installer. GitHub sees that download as it would any other. The app does not
  install anything without the system confirmation screen.
- **LAN sharing**, when you explicitly enable it, accepts connections from devices on your local
  network. Password protection is off by default so Android's whole-device HTTP proxy can connect;
  while sharing is on, any device on that Wi-Fi/hotspot can use the tunnel. Turn on **Protect
  SOCKS5 with a password** to require the one-time token for SOCKS5. The app shares the tunnel; it
  does not tell the Aether project or the developer who connected.
- **Opening a link** in *About* hands the URL to your browser, whose own privacy policy applies.

The app does not use the VPN permission to inspect, modify, or retain your traffic beyond
forwarding it to the local SOCKS5 listener that the tunnel uses.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET` | The tunnel, update check, and local proxy need network sockets. |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | Keep the VPN alive and show its status notification. |
| `POST_NOTIFICATIONS` | Show the ongoing VPN status notification (Android 13+). Optional; the VPN works without it. |
| `REQUEST_INSTALL_PACKAGES` | Install an update that you confirmed in the app; Android still shows its own confirmation screen. |
| VPN consent (system dialog) | Create the TUN interface that routes traffic. |

## Children

The app is not directed at children and collects no personal data from anyone.

## Changes

Changes to this policy are published in this file and in the repository history.

## Contact

Open an issue at <https://github.com/Aliz773/aethershield/issues>. For security reports, please
avoid posting exploitable details publicly; the repository's security policy applies.
