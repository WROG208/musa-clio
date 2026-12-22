<p align="center">
  <img src="windows/dist/assets/emblem.png" alt="Musa Clio" width="820">
</p>

<h1 align="center">Musa Clio</h1>

<p align="center"><em>She remembers everyone.</em></p>

<p align="center">
A keeper for up to <strong>six web-session profiles</strong>, each sealed in its own data folder.
Sign in once per profile — they all stay signed in, side by side, and never mix.
</p>

---

## What she does

- **Up to 6 profiles**, each with its own name, photo, and start page (default: [muse.ai](https://muse.ai))
- **Preset cards** — start a new profile from a ready-made card (ChatGPT, Claude, Gemini, Grok, DeepSeek, Copilot, WhatsApp, Telegram, Instagram, Facebook, TikTok, YouTube), then edit the name and address as you like
- **A hard seal between profiles** — separate cookies, storage, and sessions; on Android each profile also runs in **its own process** with its own data store. One profile can sign out without touching the others
- **The disk** — your profiles live as orbs on a half-dial over a living circuit ring. Gold marks the active one; silver is structure
- **Light and dark themes**, on both platforms
- **Bring your own update source** — point the built-in updater at any base URL serving a `version.json` (Android) or a Tauri `latest.json` (Windows). Empty by default; she phones nowhere

Built for keeping several accounts of the same site open at once — but a profile can point at any URL, so she keeps whatever you ask her to remember.

## Screenshots

| The disk (dark) | The disk (light) |
| --- | --- |
| ![Disk, dark theme](docs/screenshots/disk-dark.png) | ![Disk, light theme](docs/screenshots/disk-light.png) |

| Settings | Inside a profile |
| --- | --- |
| ![Settings](docs/screenshots/settings.png) | ![Inside a profile](docs/screenshots/chat-blurred.png) |

## Download

Grab the latest build from the [Releases](https://github.com/WROG208/musa-clio/releases) page:

- **Android** — `musa-clio.apk` (v1.3). Sideload it; Android will ask you to allow installs from your browser or files app
- **Windows** — `musa-clio_1.2.1_x64-setup.exe` (v1.2.1). A portable `musa-clio.exe` is in the source tree's build output if you prefer no installer

## Build it yourself

**Windows** (Tauri 2 / Rust, no Node required)
See `windows/build-kit/TOOLCHAIN.md` for the exact toolchain, and `windows/build-kit/build.ps1` for the one-script build. The updater signing key is generated locally by the build kit and is never in this repo.

**Android** (Kotlin / WebView)
Open `android/` in Android Studio, or build with Gradle 8.13 + JDK 17:

```text
gradle assembleDebug
```

(The project does not ship a Gradle wrapper yet — a standalone Gradle 8.13 install is the current path.)

## Privacy

Musa Clio collects nothing. Profiles live entirely on your device, in the app's own folders. There is no account, no analytics, and no server — she remembers everyone *for you*, and tells no one.

## License

[MIT](LICENSE) © 2026 Alex D. N4ASS/WROG208
