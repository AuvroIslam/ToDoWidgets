---
title: TodoWidget — Privacy Policy
---

<p align="center">
  <img src="app_logo.png" alt="TodoWidget logo" width="96">
</p>

# TodoWidget — Privacy Policy

**Effective date:** December 7, 2026

TodoWidget ("the app") is a home-screen to-do list widget for Android, with an optional companion app for Windows. This policy explains what data the app handles.

The short version: **without an account, nothing leaves your device.** Signing in is optional. You only need it to sync your lists with the TodoWidget app on your PC, and if you do sign in, your lists are stored in the cloud only to do that.

## If you don't sign in

- **Your to-do items** are stored only on your device, in the app's private storage. They never leave it.
- **App settings** (such as the theme) are stored only on your device.
- The app makes no network connections.

## If you sign in (optional)

Signing in with Google turns on sync. Then:

- **Account details.** Your Google account's email address, name and a user ID are used to identify your account. The app does not receive your Google password.
- **Your lists and tasks** (names, task text, links you saved, completion state and the times they changed) are stored in Google Firebase (Cloud Firestore), so that your phone and your connected PCs show the same lists.
- **Connected PCs.** When you connect a PC, its computer name is stored so you can recognise it in your list of connected devices. The PC app signs in anonymously; it is given access to your lists only by your approval on your phone, and loses it as soon as you remove it.

This data is used only to provide sync. It is never sold, never used for advertising, and never shared with anyone other than Google, which stores it as Firebase's service provider. Data is encrypted in transit.

## What the app does NOT do

- No analytics, no advertising, no tracking.
- No contacts, location, camera or microphone access.

## Permissions

- **RECEIVE_BOOT_COMPLETED** — refreshes your widgets after the device restarts.
- **INTERNET** — used only for the optional sign-in and sync. The app makes no connections unless you sign in.

## Deleting your data

- **Cloud data:** in the app, open ⋮ → Sync & devices → **Delete account**. This permanently deletes your lists from the cloud, disconnects every PC and deletes your account. The lists on your phone stay.
- **Signing out** stops sync and keeps the lists on your phone.
- **Removing a PC** (Sync & devices → Your PCs) cuts its access immediately, and the PC app deletes its copy of your lists.
- **Uninstalling** the app deletes everything stored on your device.

## Changes

If this policy ever changes, the updated version will be published on this page with a new effective date.

## Contact

Questions about this policy? Open an issue on the [GitHub repository](https://github.com/AuvroIslam/TodoListWidget) or contact: **auvroislam@gmail.com**
