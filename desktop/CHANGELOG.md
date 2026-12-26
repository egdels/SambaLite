# Changelog: SambaLite Desktop

All notable changes to the desktop app in `desktop/` (JavaFX, for Windows,
macOS and Linux) are documented in this file. The Android app has its own
changelog in the repository root, the native Mac app in `macos/`. Desktop
releases are tagged `desktop-v<version>`, e.g. `desktop-v1.0.0`.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.0.0] - 2026-12-26

First release of the desktop app. It is the same product as the Android app, without shared code, and talks to SMB 2/3 servers directly, without mounting the share. It brings its own Java runtime; nothing else has to be installed.

### Added
- **File browser**: Browse, open, upload, download, rename, move and delete files and folders on a share, with drag and drop, search, and a preview pane for pictures and PDF files. Pictures and PDF files get small pictures in the list; of a camera photo only the beginning is read for that, where the camera put a small picture there, and photos are shown the way up they were taken.
- **Connections**: Find servers in the local network, list the shares of a server, and import or export connections as a file that the Android app reads too (without passwords).
- **Passwords**: Kept by the system and never by the app in plain text: the keychain on macOS, encrypted for the logged-in user on Windows, the Secret Service (GNOME Keyring, KWallet) on Linux.
- **Transfer queue**: Transfers survive a restart of the app and go on where they stopped. They are tried again by themselves, and wait for a server that cannot be reached.
- **Folder sync**: In one direction or both, when asked or every so many minutes while the app is open, with an optional mirror mode with the Android app's safeguards.
- **Languages**: English and German.
