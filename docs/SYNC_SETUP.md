# Sync setup

Sign-in and the PC app run on one Firebase project. Without one, both still build: the phone app
offers no sign-in and stays local-only, and the PC app says that sync isn't set up.

This guide is done once per project. It takes about fifteen minutes.

## How it fits together

```
 Phone (signed in with Google)            Firestore                         PC (anonymous)
 ─────────────────────────────            ─────────                         ──────────────
 lists live in the local file  ──sync──▶  users/{uid}/lists/{id}  ◀──live──  hub window
 widgets read the local file              users/{uid}/devices/{pc}           desktop widgets
                                          pairCodes/{code}  ◀── offers a code
 "Connect a PC" claims the code ────────────────▲
```

- **The phone** keeps its own file as the source of truth, so widgets never wait on the network.
  Sync runs shortly after each edit, every 15 minutes in the background, and live while the app is
  open. Every task carries a "last changed" time. When the phone and the PC disagree, the later
  change wins, task by task. Deletes are remembered for 30 days so they reach the other device.
- **The PC** never signs in to Google. It signs in anonymously and shows an 8-character code. You
  type that code on the signed-in phone, and the phone writes a `devices/{pc}` entry. The security
  rules treat that entry as the PC's permission to use the account. Removing the PC on the phone
  shuts it out straight away, and the PC wipes its cached copy of the lists.

## 1. Create the project

In the [Firebase console](https://console.firebase.google.com), add a project (Analytics not
needed), or use the CLI:

```bash
firebase projects:create todowidget-sync     # pick any free id
```

## 2. Turn on sign-in

**Build → Authentication → Sign-in method**, and enable:

- **Google**, the phone's sign-in. Set a support email.
- **Anonymous**, the PC's sign-in.

## 3. Create the database and deploy the rules

**Build → Firestore Database → Create database.** Choose production mode and a region near your
users. Then deploy the rules from the repository root:

```bash
firebase deploy --only firestore:rules --project <project-id>
```

The rules are in [`firebase/firestore.rules`](../firebase/firestore.rules). Without them the
database refuses everything.

Optional: clean up abandoned pairing codes automatically with a TTL policy:

```bash
gcloud firestore fields ttls update expiresAt --collection-group=pairCodes --enable-ttl --project <project-id>
```

## 4. Register the Android app

```bash
firebase apps:create ANDROID "TodoWidget" --package-name com.auvro.todowidget --project <project-id>
# Optional, for debug builds (they use the .debug package):
firebase apps:create ANDROID "TodoWidget debug" --package-name com.auvro.todowidget.debug --project <project-id>
```

Google sign-in only works for signing keys whose **SHA-1** is registered. Add every key the app is
signed with:

| Key | Where to find its SHA-1 |
| --- | --- |
| Debug key | `./gradlew signingReport` (variant `debug`) |
| Your upload key | `./gradlew signingReport` (variant `release`), or `keytool -list -v -keystore <file>` |
| **Play App Signing key** | Play Console → your app → Test and release → App integrity → App signing |

```bash
firebase apps:android:sha:create <android-app-id> <SHA-1> --project <project-id>
```

The Play App Signing key is the one people forget. Without it, sign-in works in your own builds
and fails for everyone who installed from Play.

Then download the config **after step 2**, so that it contains the Google sign-in client:

```bash
firebase apps:sdkconfig ANDROID <android-app-id> --project <project-id> -o app/google-services.json
```

No Gradle plugin is needed; `app/build.gradle.kts` reads the file itself. Check it is picked up:
`app/build/generated/source/buildConfig/release/com/simpletodo/BuildConfig.java` should have a
non-empty `GOOGLE_WEB_CLIENT_ID`. If that is empty, Google sign-in wasn't enabled when you
downloaded the file. Enable it and download again.

## 5. Register the PC app

```bash
firebase apps:create WEB "TodoWidget desktop" --project <project-id>
firebase apps:sdkconfig WEB <web-app-id> --project <project-id>
```

Copy `desktop/.env.example` to `desktop/.env` and fill in `apiKey`, `projectId` and `appId` from
the output.

## 6. Build

```bash
./gradlew bundleRelease                       # phone
cd desktop && npm install && npm run tauri build   # PC
```

The PC installer is written to `desktop/src-tauri/target/release/bundle/nsis/`. Attach it to the
GitHub release next to the APK. The phone's "Get the PC app" button opens the latest release.

Both `app/google-services.json` and `desktop/.env` are git-ignored. Firebase web and Android keys
aren't secrets (the security rules are what protect the data), but keeping your project's
identifiers out of a public repository costs nothing.

## Before the Play release

- Update the **Data safety** form. With sign-in, the app collects: email address and name
  (account management), and user-generated content (tasks, for app functionality). The data is
  encrypted in transit, and users can delete it in the app (Sync & devices → Delete account).
- The privacy policy (`docs/PRIVACY_POLICY.md`) already describes the optional account.

## Costs

On the free Spark plan, Firestore allows 50,000 reads and 20,000 writes a day. A signed-in phone
uses roughly one read per list per sync, plus one read and one write per edit. A PC uses one read
per changed list. A few hundred active users fit in the free tier comfortably.

## Testing it

1. Install the phone app built with `google-services.json`. Open ⋮ → **Sync & devices** →
   **Continue with Google**.
2. Run the PC app (`cd desktop && npm run tauri dev`). It shows a code.
3. On the phone, type the code under **Connect a PC**. Within a couple of seconds the PC lists your
   lists. Switch one on, and it appears on the desktop.
4. Tick a task on the PC. The phone app shows it ticked within seconds while it is open, or within
   15 minutes in the background. Edit on the phone, and the PC widget updates almost at once.
5. On the phone, remove the PC under **Your PCs**. The PC closes its widgets and shows a new code.
