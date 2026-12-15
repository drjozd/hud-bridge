# OBD Bridge

OBD Bridge is a small Android app. It reads your car through a cheap ELM327 Bluetooth adapter and passes speed, revs,
fuel and temperatures to [OBD HUD](https://usucap.io), my mini app for RayNeo iO glasses, on the same phone. The glasses
can't talk to Bluetooth adapters themselves, so this app does it for them.

It works without the glasses too: the phone shows the same readings, and a demo drive shows made-up numbers when no
car is nearby.

## What you need

- An Android phone with Android 12 or later
- An ELM327-compatible Bluetooth adapter, classic or Low Energy (the 10-dollar kind is fine)
- A car with an OBD-II port, which almost every car built in the last 20 years has
- For the glasses: RayNeo iO glasses and the OBD HUD mini app in the RayNeo AI App

## Install

1. On your phone, open the [latest release](https://github.com/drjozd/obd-bridge/releases/latest) and download
   `OBD-Bridge-<version>.apk`.
2. Open the file. Android asks whether your browser may install apps: allow it for this one install, then switch it
   off again if you like.
3. Open OBD Bridge, pick your adapter and tap Start.

A newer version installs over the old one and keeps your settings. If you have a copy of OBD Bridge from somewhere else,
signed with a different key, Android refuses the update: uninstall that copy first.

## Check the download

Each release has a `.sha256` file next to the APK. To compare it with your download:

On Windows, in PowerShell:

```powershell
Get-FileHash .\OBD-Bridge-1.1.0.apk -Algorithm SHA256
```

On Linux or macOS, with both files in one folder:

```sh
sha256sum -c OBD-Bridge-1.1.0.apk.sha256
```

The two numbers must match. If they don't, delete the file and download it again from the release page.

## Updates

Once a day at most, OBD Bridge asks GitHub for the number of its latest release. It only does this while it isn't
reading your car, and the request carries the app's name and version (`OBD-Bridge/1.1.0`) and nothing else. If a newer
version is out, the app shows what's new and a button that opens the release page in your browser. It never downloads
or installs anything by itself.

Switch the daily check off in Settings, under Updates. The Check for updates button there still works when you tap it.

## Privacy

No account, no ads, no analytics. Car readings stay on your phone. The update check above is the app's only trip to
the internet. The full policy is in [docs/privacy.html](docs/privacy.html) ([中文](docs/privacy.zh.html)) and inside the
app under Settings, Privacy policy.

## Build it yourself

You need JDK 17 or later and the Android SDK (platform 36).

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

The APK lands in `app\build\outputs\apk\debug\`. Gradle signs it with your own debug key, so it won't install over a
release build.

`make-release.ps1` builds the signed release APK and its `.sha256` file. It asks for the release key's password. I keep
the key outside this repository.

## How the glasses get the data

While it runs, OBD Bridge listens on `127.0.0.1:35100`, inside the phone only, and sends one line of JSON per reading,
for example `{"spd":87,"rpm":2450,"hz":7.9,"st":"OBD: OBDII · multi"}`. OBD HUD connects there. `BridgeProtocol.kt` has
the details.

The ELM327 code in `app/src/main/java/app/obdhud/obd` copes with the usual clone quirks: echo that won't switch off,
missing multi-PID support, slow resets and adapters that go quiet for a few seconds.

## Support

Questions and bug reports: hello@usucap.io. An adapter log helps: Settings, Keep adapter logs, then Share the latest
log after a drive.

If this usucapio saved you some trouble (and some money), consider [supporting a cause](https://usucap.io/give/obd).
The page lists registered charities, and the money goes to them, not to me.

> *Usucapio*: in Roman law, owning a thing because you have used it long enough. Here: a 10-dollar adapter
> doing a job it was never sold for.

## Licence

Copyright 2026 UsuCap.io. Licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for the
libraries inside the APK.

OBD Bridge is not made or endorsed by RayNeo, Elm Electronics or any car maker.
