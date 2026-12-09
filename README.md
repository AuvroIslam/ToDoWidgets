<div align="center">

<img src="githubimages/logo.png" width="110" alt="TodoWidget logo" />

# TodoWidget

**A to-do list you run from your home screen.**

Add, tick, edit and delete — without ever opening the app.

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3-7F52FF?logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white)
![Glance](https://img.shields.io/badge/Glance-FCBA15)
![No ads](https://img.shields.io/badge/ads-none-success)
![Windows](https://img.shields.io/badge/Windows-desktop%20widgets-0078D4?logo=windows&logoColor=white)
![Account](https://img.shields.io/badge/account-optional-success)

<br />

<a href="https://github.com/AuvroIslam/ToDoWidgets/releases/latest">
  <img src="https://img.shields.io/badge/Download%20the%20APK-FCBA15?style=for-the-badge&logo=android&logoColor=black&labelColor=1A1A1A" alt="Download the APK" />
</a>

</div>

---

## Why I built this

I kept installing to-do apps and kept uninstalling them for the same three reasons.

![Problems with other to-do apps](githubimages/problems.png)

- **You have to go inside the app to do anything.** The widget is a read-only poster. Add something? Open the app. Cross one off? Open the app. Delete it? Open the app.
- **Ads.** A banner inside a to-do list, and an interstitial between me and the thing I was about to write down.
- **Too many features.** Projects, labels, priorities, sub-tasks, streaks, collaboration. I wanted a list. I got a project management suite.

**TodoWidget is the opposite of all three.** The widget **is** the app. No ads, no analytics, and no account unless you want one. The feature list stops where a to-do list is finished.

---

## Everything happens on the widget

![Manage your tasks right from your home screen](githubimages/sellingPoint.png)

| Action | How |
| --- | --- |
| **Add** | Tap `+`. A sheet slides up over the home screen, keyboard ready. The app never appears. |
| **Complete** | Tap the row. It stays put, struck through, for a few seconds — tap again if that was a mistake. |
| **Edit, link, copy, delete** | Tap `⋮` on the row. Same options as in the app; a delete can be undone for a few seconds. |
| **Scroll** | When a list is longer than the widget, it scrolls (Android 12+; older versions show what fits and a "+N more" link). |
| **Show / clear** completed | Shown by default. Eye hides them; broom clears them, and asks first. |
| **Switch list** | Tap the swap icon. |

![No need to open the app](githubimages/widget_from_home.png)

---

## Simple by design

![Simple. Focus on what matters.](githubimages/simple.png)

- **One screen.** Lists are chips on top, tasks are cards below.
- **Type and send.** The input sits at the bottom, always in reach.
- **Multiple lists**, each with its own colour.
- **Edit, copy or add a link** from any task's ⋮ menu.
- **Lists that reset every morning.** Switch it on for a routine — medicines, habits, a morning checklist — and its ticked tasks untick themselves overnight. Nothing is deleted.
- **Share a list as text.** One tap sends "Shopping • Milk • Eggs…" to WhatsApp, Messages or anywhere else.
- **Drag to reorder**, **undo** any delete.
- **Light / Dark / System**, in the ⋮ menu.
- No account needed. Sign in only if you want your lists on your PC too.

---

## Save posts for later

See something on YouTube, Facebook or LinkedIn you want to get back to? **Share → TodoWidget.**

- A sheet opens over the app you are in — you never leave it.
- The post's title comes in as the label; keep it, change it, or clear it and save just the link.
- The task shows a chip with the site's name. **Tap the chip to open the post** — in the YouTube
  app for a YouTube link, the browser otherwise.
- Pasting a link into the app's input does the same thing, and any task can get a link later from
  its ⋮ menu.

---

## On your PC too (optional)

Sign in on the phone (⋮ → **Sync & devices**) and your lists follow you to Windows. Pin any
list to the desktop as a widget.

- **The whole app, on the PC too.** Same screen as the phone: lists as chips, tasks as cards, an
  input at the bottom (Ctrl+N), copy, edit, delete with undo.
- **Tiny.** A tray app on the WebView2 that Windows already has, not a bundled browser.
  The installer is a few megabytes.
- **Widgets live on the desktop**, under your windows, and come back where you left them, even
  after a restart.
- **Add, tick, edit, delete** from the desktop widget. It shows on the phone in seconds.
- **Make, rename, recolour and delete lists** on the PC too, from the tray window. Same as the
  phone, including "reset every morning".
- **Connecting a PC is one code.** The PC shows eight characters, and you type them on your
  phone. The PC never asks for your Google password. Remove it from the phone and it loses
  access immediately.
- **Works offline on both sides.** Edits wait and sync when the connection is back. When the
  phone and the PC change the same list, the later change wins, task by task, so ticking on one
  and editing on the other keeps both.

Setting up the cloud project for your own build: [docs/SYNC_SETUP.md](docs/SYNC_SETUP.md).

---

## Widget sizes

Four in the picker — but the layout follows the **measured** size, so resizing genuinely upgrades a
widget instead of stretching it. **All four scroll.**

| Size | Cells | What you get |
| --- | --- | --- |
| **Small** | 2 × 2 | What's next, at a glance. |
| **Medium** | 4 × 2 | A few tasks, a ⋮ on each row. |
| **Large** | 4 × 4 | Show/hide completed, clear completed, switch list. |
| **Extra large** | 5 × 5 | Roomier rows and a progress bar. |

Each widget's header takes its list's colour, so two side by side are tellable apart before either
is read.

---

## Privacy

No analytics, no ads. **Without an account, tasks live in one JSON file in app-private storage
and never leave the device.** Firebase isn't even started until you sign in.

Sign in, and your lists are stored in Firebase so the phone and your PCs can share them. Nothing
else is sent. **Delete account** in the app removes all of it from the cloud.
[Privacy policy](docs/PRIVACY_POLICY.md).

A saved link is only stored as text; opening it hands it to your browser or the site's own app.
Permissions written by app code are `RECEIVE_BOOT_COMPLETED` (widgets survive a restart) and
`INTERNET` (only used for sync). The rest come from libraries: `WAKE_LOCK`,
`ACCESS_NETWORK_STATE` and `FOREGROUND_SERVICE` from WorkManager (pulled in by Glance), and
`READ_GSERVICES` from Google Play services, which Google sign-in runs on.

---

## Tech

**Kotlin** · **Jetpack Compose** + Material 3 · **Glance** for the widgets · **DataStore** with a
JSON codec · min SDK 26, target 36 · R8 with resource shrinking. Optional sync: **Firebase Auth +
Cloud Firestore**, Google sign-in through **Credential Manager**. PC app: **Tauri 2** (Rust +
WebView2) with a TypeScript front end and no framework.

One source of truth: the app, the quick-add sheet and every widget read the same DataStore. Writes
are atomic read-modify-write, so two widgets tapping the same list cannot lose an update.

```
app/src/main/java/com/simpletodo/
├── data/      models, JSON, DataStore, repository
├── ui/        home screen, dialogs, view model, theme
├── quickadd/  the sheets over the home screen: quick add, task options, share
├── sync/      optional account, merge, Firestore sync, linking PCs
└── widget/    Glance widgets, actions, sizing, config

desktop/       the Windows app: tray hub (src/hub.ts), desktop widgets (src/widget.ts), Rust shell
firebase/      Firestore security rules
```

---

## Build

```bash
./gradlew assembleRelease   # APK
./gradlew bundleRelease     # AAB
```

Signing is picked up from a `keystore.properties` in the project root; without one the release
build still configures and comes out unsigned. Sync is picked up from `app/google-services.json`;
without it the app builds without sign-in. See [docs/SYNC_SETUP.md](docs/SYNC_SETUP.md).

```bash
cd desktop && npm install && npm run tauri build   # Windows installer
```

> **R8 note:** Glance routes every widget render through a WorkManager job, and WorkManager
> instantiates its collaborators reflectively. `app/proguard-rules.pro` keeps the constructors it
> needs — without them the build compiles and every widget sits on a loading spinner forever.
> Test widget changes on a **minified release** build, not debug.

---

Published on Google Play as `com.auvro.todowidget`. No licence chosen yet, so default copyright
applies.
