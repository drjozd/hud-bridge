HUD Bridge 1.1.0 is the first public version. Until now I called it OBD Bridge, and the testers had it under that name.

HUD Bridge reads your car through a cheap ELM327 Bluetooth adapter and passes speed, revs, fuel and temperatures to OBD HUD, my mini app for RayNeo iO glasses. The glasses can't use Bluetooth adapters themselves, so this app does it for them on your phone.

## What you need

- An Android phone with Android 12 or later
- RayNeo iO glasses with the OBD HUD mini app, which runs inside the RayNeo AI App on the same phone
- An ELM327-compatible Bluetooth adapter, classic or Low Energy
- A car with an OBD-II port

No car nearby? The demo drive shows made-up numbers, so you can try everything at home.

## Install

1. If you have an earlier test build (OBD Bridge 1.0.x), uninstall it first. It was signed with a different key, so Android won't install this one over it. You'll set up your adapter and car again.
2. Download `HUD-Bridge-1.1.0.apk` below on your phone and open it. Android asks whether your browser may install apps: allow it for this install.
3. Open HUD Bridge, pick your adapter and tap Start. On OBD HUD's phone page, choose OBD as the speed source.

## Check the download

`HUD-Bridge-1.1.0.apk.sha256` holds the file's SHA-256. On Windows, in PowerShell:

```powershell
Get-FileHash .\HUD-Bridge-1.1.0.apk -Algorithm SHA256
```

On Linux or macOS, with both files in one folder: `sha256sum -c HUD-Bridge-1.1.0.apk.sha256`

The two numbers must match. If they don't, delete the file and download it again.

## What's new

- New name: OBD Bridge is now HUD Bridge.
- Update check. Once a day at most, and never while it is reading your car, the app asks GitHub for the number of the latest release. The request carries `HUD-Bridge/1.1.0` and nothing about you or your car. If a newer version is out, the app shows what's new and a button that opens this page in your browser. It never downloads or installs anything by itself. Switch the daily check off in Settings, under Updates; the Check for updates button there still works when you tap it.
- Open source under the Apache License 2.0. Settings, About, Open source licence.
- Privacy policy in English and Chinese: https://drjozd.github.io/obd-hud/obd-bridge/privacy.html

## Help

Questions and bug reports: hello@usucap.io. An adapter log helps: turn on Settings, Keep adapter logs, drive, then tap Share the latest log.

If this usucapio saved you some trouble (and some money), consider supporting a cause: https://usucap.io/give/obd. The page lists registered charities, and the money goes to them, not to me.
