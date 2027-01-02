# Changelog

All notable changes to SambaLite will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [3.5.0] - 2027-01-02

### Added
- **Stream videos directly from a share** (#57, contributed by [@dydyamotya](https://github.com/dydyamotya)): Choosing **Open** for a video now plays it straight from the SMB share in the external player instead of downloading the whole file to the phone first, so large videos start faster and do not fill the phone's storage. Seeking works while the video stays on the server. SambaLite reads a few megabytes ahead of the player and keeps trying for up to 30 seconds when the server is out of reach, so a short hiccup of the WiFi or a change of the access point does not stop the film. While a player holds the video, a notification shows that SambaLite is streaming: without it, Android would put the app to sleep once the player is on the screen, and the film would stop after about a minute. **Download** still saves an offline copy, other file types are opened as before, and only one video is streamed at a time. Codec support depends on the external player and device; embedded subtitles are handled by the external player.

### Fixed
- **Scheduled syncs of large folders could be ended by Android on Android 15 and later**: Android lets a sync service run for six hours a day in the background. Syncs with many files and a short interval used that up. The sync then went on without the service, did not notice when Android told it to stop, slowed down and was ended in the middle of a run. A scheduled sync now runs as an ordinary background job there: Android stops it in an orderly way after ten minutes at the earliest, and the next run goes on where it stopped. A sync started in the app is unchanged, as are scheduled syncs up to Android 14.

## [3.4.2] - 2026-12-28

### Fixed
- **A sync that failed held back all other scheduled syncs for up to five hours**: All scheduled syncs share one periodic run. When one of them failed, for example because its server was switched off at night, the whole run asked Android to try again, and Android waited longer each time: 5, 10, 20, 40, 80, 160 minutes and then five hours. In that time no other sync ran either, so a sync set to every 15 minutes could stay idle for hours although its own server could be reached. Now a sync that failed waits on its own: it is tried again after 15 minutes, then after 30, 60 and so on, but never later than its own interval, and the next success, scheduled or by hand, ends the wait. The other syncs keep their times. "Sync now" is retried as before.
- **Stopping a mirror sync could delete files on the target**: When a sync with "Mirror" was stopped while it was still listing the source folder, the unfinished list counted as complete. Files missing from it were then removed on the other side or moved to the trash, as long as they were less than half of all synced files. A stopped sync now deletes nothing more.
- **A failed or cancelled folder download deleted older local copies**: A folder download writes over local files of the same name. If it failed before writing, for example because the connection dropped, or was cancelled or removed from the queue while still waiting, the cleanup deleted those local files because their size differed from the server's. Files that were already on the device are now kept until the download actually starts to overwrite them. Queued transfers survive the update.
- **An interrupted sync upload could pass for the newer version**: A sync upload that broke off left a cut-off file on the server under the real name, with the current time. A one-way sync then skipped the file for good as "newer on the server"; a two-way sync could download the cut-off file over the complete one on the device. A failed upload now removes its cut-off file. If that is not possible because the connection is gone, the sync remembers it, uploads the file again at the next run and does not download it meanwhile.
- **Folders with non-Latin names could show each other's content**: For up to five minutes, a folder could show the list of a neighbouring folder whose name has the same length in another script, for example 照片 and 文档 or Фото and Кино; the same for names that differ only in a special character, such as "My Docs" and "My_Docs". Each folder now has its own list.
- **A slow folder could appear under the wrong name**: Whoever opened a folder that took long to load and went back before it was there could see its files listed under the folder they had gone to. A list that arrives late is now shown only if the folder is still open.
- **Two-way sync could upload a cut-off download**: If Android ended the app in the middle of a sync download, the incomplete local file carried the time of that moment and went up over the complete file on the server at the next run. Such a file is now marked before writing begins and fetched again.
- **Files the server spells differently were uploaded on every run**: A local `report.pdf` did not find `Report.pdf` on the server (or a name written by a Mac in another Unicode form), counted as missing there and was uploaded again each time, also over a newer server version. Names are now matched the way the server matches them.
- **A server folder that could not be listed counted as empty**: All its files were then uploaded again. The folder is now skipped for that run and reported.
- **Mirror sync: deletions that did not happen were not reported**: When the deletions of a mirror sync were skipped, refused because too many files were affected, or failed, the run still counted as completed. It now ends "with errors" and says why.
- **Two syncs on the same local folder interfered**: They shared one record of transferred files. A mirror sync could delete files the other sync had put there, and removing one sync reset the other. Each sync now keeps its own record.
- **Mirror sync after restoring a backup could delete files on the server**: The record of transferred files was part of Android's backup. On a new device, files not yet copied there looked deleted, and up to 100 were removed from the server. The record and the transfer queue are no longer backed up.
- **A sync could reappear after being removed**: The app and a running sync changed the list of syncs at the same time, so one change could overwrite the other.
- **One damaged entry could empty the list of connections or syncs**, and the next change saved the empty list.
- **Uploads that failed for good left an incomplete file on the server** under the real name. It is now removed, as after a cancelled upload.
- **Transfers could disturb each other after an interruption**: A new transfer run could start while the previous one was still stuck in a network call; the old one then marked the file as failed and deleted what the new one was writing.
- **Deleting a folder on a Windows server followed links**: A junction or symbolic link inside the folder was emptied like a normal folder, which deleted the content of the folder it points to. Only the link is removed now.
- **Outdated folder lists**: After renaming or deleting a folder and after editing a connection, old lists could be shown for up to five minutes. A file changed on the server without a change to its folder kept its old size and time in the list, and opening it could show the previous copy.
- **Leaving the WiFi made the whole transfer queue fail**: Every attempt to reach the server counted against each waiting file, so that after a few minutes all of them had failed for good. Waiting files now stay queued until the server can be reached again.
- **Transfers never finished on slow connections**: Below about 1 Mbit/s (2 Mbit/s for large downloads), for example over a mobile VPN, each block ran into a time limit and the transfer started again from the beginning. Reading and writing now get three minutes per block.
- **Crash when rotating the screen while a picture or PDF was being opened.**
- **Crash after "Select all" in folders with several thousand files.**
- **Files and folders whose name begins with a space** were not found in a folder download; the sync addressed a file of the same name without the space instead.
- **A full device held back syncs that only upload**, just when the files should get to the server.
- **Questions at the start**: Declining notifications was followed at once by a second dialog about the same thing. A notice about connections that have to be set up again now comes first instead of underneath the other dialogs.
- **Thumbnails loaded every photo completely**: With "Show thumbnails" switched on, each picture was transferred whole, up to 20 MB, just to draw its small preview; a folder of 500 photos meant gigabytes of traffic, and several large files at once could use up the app's memory. For JPEG photos only the beginning of the file is read now, where cameras store a small preview. Pictures without one are still loaded whole, but no longer many large ones at the same time. TIFF files get no thumbnail any more, since Android cannot show them.
- **Wrong or missing thumbnails while scrolling**: A thumbnail that arrived late could appear on another file or on a folder, and a row could keep its placeholder although the thumbnail had been loaded.

### Security
- **Passwords could be stored unencrypted after restoring a backup**: The saved connections are encrypted with a key that never leaves the device. They were nevertheless part of Android's backup. On a new or reset device the restored file could not be read; SambaLite then showed an empty list and stored every connection added afterwards without encryption, and that file went into the backup again. Connections are now left out of the backup and of device transfers. If saved connections cannot be decrypted, they are removed and SambaLite asks to set them up again or to import a connection file. If the device's key storage does not work at all, connections are kept only until the app is closed, and SambaLite says so. An unencrypted list from an earlier version is encrypted at the first start.
- **The list of shares was fetched with a half-typed password**: In the connection dialog, SambaLite logged in to the server 1.5 seconds after every pause in typing to show the shares. Typing a password with pauses caused several failed logins in a row, which can make a NAS block the device or lock a domain account. The shares are now fetched when you leave the user name, password or domain field, not while you type in it.
- **Editing and deleting a connection ask for authentication**: With "Protect access" on, opening a connection asked for the screen lock, but the edit dialog with the saved password and deleting a connection did not.
- **Sharing to SambaLite accepts only content of other apps**: Another app could hand SambaLite a path to SambaLite's own files for upload, or a file name containing a path, so that the upload landed outside the chosen folder. Shared items are now limited to content provided by other apps, and file names are reduced to the plain name.
- **Less in the system log**: Release builds wrote file names, server names and local paths to Android's system log, which becomes part of bug reports. They now log warnings and errors only.

## [3.4.1] - 2026-12-24

### Fixed
- **Uploaded photos and videos lost their location** (#55, reported by [@cedbouchet](https://github.com/cedbouchet)): Since Android 10, Android removes the GPS data from photos, and the location from videos, that an app reads without the permission to access media locations. The file keeps its size, so uploads by hand and folder syncs looked complete, but the photos on the server had no location any more. SambaLite now asks for this permission once, with a short explanation first: after photos or videos are picked for upload, before a folder is uploaded, before an uploading folder sync is saved, and on the start screen for uploading syncs set up before this version; sharing photos or videos to SambaLite asks before the confirmation. Android then shows its own question about access to photos; on Android 14 and newer the explanation asks for "Allow all", because "Limited" does not include the location. The permission only lets SambaLite read the location in the files it uploads; it does not give access to other photos. "Not now" uploads as before, without the location; the question comes again only if the permission is revoked later. A new device asks again, the answer is not restored from a backup. Photos that another app shares to SambaLite already kept their location and still do. Translations in all 7 languages.
- **Folder syncs uploaded photos from Android's trash** (#56, reported by [@cedbouchet](https://github.com/cedbouchet)): A photo that is deleted in the gallery stays in its folder for 30 days as `.trashed-<time>-<name>`, but Android may list it under its original name. A folder sync then uploaded it as a normal photo. Photos and videos in Android's trash or still being written (`.pending-…`) are now left out of uploads and syncs. While the copy on the device is in the trash, a two-way sync does not download the photo again; once Android empties the trash, it does, as a two-way sync does not pass deletions on. A sync from the server does not download files with such names.
- **Crash when a connection with "Asynchronous transport" broke while in use** (Play Console, 3.4.0): If sending to the server failed, for example because the connection was reset or timed out while the app was closing it, the SMB library tried to send again and threw an error in the background (`IllegalStateException: Transport is not connected`), which ended the app. A failed send now ends the connection, and the operation fails with a connection error as with the default transport.
- **"Scan" for servers could make the app stop responding on slow devices** (Play Console, 3.4.0): The list of found servers sits in a scroll view and was meant to be at most 300 dp high, but the limit had no effect, so the list laid out every server again whenever the dialog changed. The progress of the scan changed it for every one of 254 addresses, and on a slow phone that kept the app busy until Android reported it as not responding. The list now keeps to its height and scrolls, and the progress is shown at most ten times a second. The same limit now also works for the list of shares in the connection dialog.
- **A two-way sync could overwrite a newer version from another device with an older one**: Android often cannot give a downloaded file the time it has on the server, so the copy carries the time of the download. When another device changed the file before that download but uploaded the change only afterwards, the copy looked newer, and the next sync uploaded it over the change. A file that changed only on the server since the last sync is now downloaded, whatever the times say. The same holds the other way round: a file changed only on the device is uploaded, even if it carries an older time than the server copy (a file restored from a backup, say); before, the server copy was put over it. When a file changed on both sides, the later time still wins.
- **"Enable notifications" can be turned off** (issue #58): Without the permission for notifications, SambaLite asked again at every start. The dialog now has a **Do not show again** button; notifications can still be turned on in Android's settings for the app.
- **A WiFi-only sync that found no WiFi waited a whole interval** (issue #54): A daily sync whose turn came while the phone was on mobile data was skipped until the next day, which could find no WiFi again. It now runs as soon as the phone is on WiFi again, and counts as run at its usual time, so that it is due again the next day.

## [3.4.0] - 2026-12-13

### Added
- **"Support SambaLite" and a way to rate the app**: The app had no place that told users how they can support the project. The menu of the start screen now has "Support SambaLite", which opens a sheet with the project website, the issue tracker and, depending on where the app was installed from, "Rate on Google Play" or "Star the project on GitHub". Installations from Google Play also have "Rate SambaLite" in the menu and see a hint on the start screen once, after at least a week and ten transfers or syncs that went through; "Not now" removes it for good. The app itself links to no donations, so the same build fits Google Play and F-Droid. No new libraries and no new permissions; the app only reads which store installed it. Translations in all 7 languages.

### Fixed
- **Access protection could be bypassed through the share target** (#53, reported by [@bo-x-oq](https://github.com/bo-x-oq)): With "require authentication to open a share" turned on, only the start screen asked for the fingerprint or the device PIN. Sharing a file from another app to SambaLite opened the file browser without asking, and so did tapping the notification of a transfer or a search; all files of the protected share could then be seen, opened, downloaded and changed. The file browser now asks for authentication itself, whichever way it is opened, and shows nothing until access is granted; cancelling closes it. From the start screen there is still only one prompt. A file browser that Android restores after the app was ended asks again.

## [3.3.0] - 2026-11-27

### Added
- **Start screen shows when a folder sync does not work** (#40): The card of a sync only showed its last successful sync, so a sync that failed looked like one that had never run ("Never synced"). The card now names the problem in front of it, for example "Failed · Last sync: 2 hours ago", in the color of the problem, for failed syncs, syncs with file errors and overdue ones. The menu of a card has "Show status", which opens the details of that sync in the System Monitor. Translations in all 7 languages.
- **One notification when several folder syncs have the same problem** (#40): Every sync notified on its own, so a server that could not be reached produced one notification per sync, up to 25 within seconds. Several syncs of one run now share one notification, for example "25 folder syncs have problems" with the common cause and the first names; tapping it opens the System Monitor. The same holds when they work again or become overdue. A single sync still notifies as before, with "Mute for this sync". The notification about problems is removed once all syncs work again.

### Fixed
- **Sync from the server created copies like "file (1)" of existing files** (3.3.0-rc1): If Android could not list a local folder during a run, the sync took it for empty, downloaded every file of that folder again and Android stored them as "name (1)", "name (2)", … next to the existing ones, in every such run again; whole music folders were downloaded several times until the storage was full. A local folder that cannot be listed completely is now skipped in that run and shown as an error. A file or folder that Android would store under a changed name because the name is already taken is no longer created.
- **Folder syncs restored from an Android backup could only be deleted and created again** (#40, reported by [@LuCarhub](https://github.com/LuCarhub)): An Android backup brings back the list of folder syncs, but not the saved connections, which are encrypted with a key that stays on the old device. Such a sync was shown and could be edited, but it never ran, and neither the start screen nor the System Monitor said why; the same happened to a sync whose connection was gone for another reason. It now shows "Connection no longer exists", and "Edit Sync" offers the saved connections to choose from. The sync keeps its folders and settings and starts afresh on the chosen connection. A "Sync Now" of such a sync no longer reports "completed".
- **Crash when creating a folder, renaming or deleting failed after the file browser was closed**: The result of these operations arrives in the background. If one of them failed, for example because the connection was lost, and the file browser had been closed in the meantime, the app crashed while showing the error (`BadTokenException`). The error is now shown only while the file browser is still open.
- **Crash when closing the app while the network scan finished**: If the start screen was closed at the moment the "Scan" for SMB servers in the connection dialog ended, the app crashed (`NullPointerException`). Closing the start screen now stops a running scan at once instead of waiting up to two seconds for it.

### Changed
- **Up to 25 folder syncs instead of 5** (#40, tested by [@LuCarhub](https://github.com/LuCarhub)): The limit of 5 sync configurations was too low for users who back up many separate folders. Up to 25 folders can now be set up for sync. They are still synced one after the other, each at its own interval.
- **Folder syncs with many files or deeply nested folders run much faster** (#40): A run in which nothing changed asked the Android storage four times per file (name, type, size, date) and asked the server for every subfolder whether each level of its path exists, so the number of server requests grew with the square of the nesting depth. The sync now reads the data of all files of a folder with one request and takes the existing subfolders from the server listing it already has. A sync from the server also takes the size of each file from that listing instead of asking the server for it file by file. Measured on the emulator with nothing to transfer: 3,000 files in one folder 3 s instead of 57 s, 100 nested folders over a connection with 5 ms delay 5.5 s instead of 110 s, a tree of 3,279 files in 1,093 folders 34 s instead of 154 s, the same tree from the server at 5 ms delay 76 s instead of 219 s.
- **System Monitor stays readable with many folder syncs** (#40): The line on the state of all syncs named every sync with a problem, so one unreachable server filled a third of the screen with up to 24 of them. It now names up to three further syncs, or two and the number of the rest ("17 more"). The cards of syncs that do not work come first, then those that need a look, paused syncs last; before, a single failing sync could be several screens down.

## [3.2.0] - 2026-11-08

### Added
- **Transfer speed in the transfer queue** (#7): A running transfer shows its current speed next to its progress, e.g. "Transferring · 120 MB / 400 MB · 12.5 MB/s", measured over the last three seconds and updated every second. If a transfer moves no data for 10 seconds, "stalled" replaces the speed, so a hanging transfer can be told apart from a slow one. Translations in all 7 languages.
- **System Monitor shows whether each folder sync works** (#50, proposed and tested by [@myxmaster](https://github.com/myxmaster)): The System Monitor starts with one line on the state of all syncs ("Documents does not sync", "All syncs are up to date") and a card per sync with its state, the result of its last run (uploaded, downloaded, skipped, errors, always all four), a row of dots for the last 20 runs and, while it runs, the files checked so far, the current file and the counters of the running run (the counters of the previous run are not shown next to the progress). Each run of a sync is now stored with its result, also when it failed, was stopped or was skipped for "WiFi only", so an error early in a run of thousands of files no longer disappears behind "100 skipped, 0 errors". A sync that has not run for clearly longer than its interval is shown as overdue, with the reason (waiting for WiFi, battery optimization). Tapping a card shows the errors grouped by cause (access denied, invalid file name, server not reachable, …) with what to do and the files concerned, marks files that failed several runs in a row, and offers a fix where there is one ("Edit Sync" for a missing local folder, "Sync once over mobile data" for a sync waiting for WiFi). "Why was a file not synced?" searches the log of the last run of every sync by name or path, including the reason a file was skipped. "Share diagnostics" writes a text report for bug reports without usernames or passwords. The former technical details are kept, collapsed at the bottom; their "Total" line, which looked like a run total but counted the last 100 log entries of all syncs, was removed.
- **Folder syncs no longer send file names that SMB does not allow** (#50, found by [@myxmaster](https://github.com/myxmaster) while testing): A local file or folder whose name contains one of `\ / : * ? " < > |` cannot exist on an SMB server, and some servers take a `:` for the name of a data stream. Such a file is no longer uploaded; every run lists it as an invalid file name, with the character. Before, the upload was tried and failed, and an unrelated error on such a file, for example a read error, was also shown as an invalid name. A name ending with a dot or a space is allowed by SMB but often rejected by Windows servers; an error without a clear reason on such a name is shown as "Name probably rejected by the server".
- **Notifications when a folder sync stops or starts working again** (#50): A sync notifies when it starts to fail or to have errors, when it works again, and once when it is overdue while waiting for WiFi. A sync that fails the same way run after run does not notify again. Notifications can be turned off per sync in its details or with "Mute for this sync".

### Fixed
- **Choosing a local folder that another sync already uses closed the sync dialog** (#50, found by [@myxmaster](https://github.com/myxmaster) while testing): In "Set Up Sync" and "Edit Sync", the check whether another sync already covers the chosen local folder, a folder above it or one inside it ran only on "Save". The error closed the dialog, and all other settings in it were lost. The check now runs right after the folder is picked; the dialog stays open with the previous folder.
- **"Sync Now" wrapped and was cut off in the sync details**: In languages with a long label, such as German "Jetzt synchronisieren", the button next to "Show log" broke onto two lines, became taller than its neighbour and lost its lower edge. The two buttons now sit one below the other at full width.
- **A long run history pushed the actions of the sync details far down**: The history of a sync keeps up to 20 runs and showed all of them, so with an hourly sync "Notify me about problems", "Sync Now" and "Show log" ended up about two screens below the summary. The history now shows the last 5 runs, with "Show all" to expand it.
- **A full device during a folder sync counted as a successful sync**: When the device ran out of space while a sync downloaded files, the abort was taken for an error in one folder and the sync went on with the next folders, then reported success and moved its "Last sync" time forward. It now stops at once and is recorded as aborted for low disk space.
- **Folders that could not be listed went unnoticed**: If the server refused to list a folder during a "Remote → Local" or bidirectional sync, nothing in it was synced and the run still counted as complete. Such a folder is now counted as an error of the run and shown as "Folder skipped".

## [3.1.0] - 2026-11-06

### Added
- **Import and export connections** (#48): The menu of the start screen has "Import connections" and "Export connections". An export writes the selected connections to a JSON file, without passwords and, unless chosen, without usernames, so the same file can set up SambaLite on several phones and each user enters their own credentials. The import shows the connections of a file to select from, marks those already saved, lists entries it skips with the reason, and warns if the file contains passwords. Imported connections without username or password are marked "Credentials needed"; tapping one opens it for editing instead of logging in anonymously. The format is documented in `docs/connection_file.md`, so files can also be written by hand.

### Fixed
- **"Discover shares" missed shares with custom names** (#47): Share discovery in the connection dialog tried about 200 common share names, so a share with any other name was never found. It now asks the server for its share list, as Windows Explorer and `smbclient -L` do, and finds every share the server publishes to the user. Shares the server keeps out of its list (`browseable = no`, access-based share enumeration, names ending in `$`) are not shown and can still be typed in. Servers that do not answer the request are probed for the common names as before.
- **Crash after leaving the file browser during an upload check**: Before an upload, SambaLite checks in the background whether the files are already queued or already exist on the server. If the file browser was closed or recreated before that check finished, the app crashed while showing its result (`BadTokenException`). The notices and questions of the upload check are now shown only while the file browser is still open. Uploads that the server could not check are then not started, so nothing is overwritten without the user's confirmation.
- **Crash when closing the file browser while a folder was loading**: If the file browser was closed within a moment of opening a folder, the delayed clearing of the old list still ran and crashed (`RejectedExecutionException`). Closing the file browser now cancels it, and the file list ignores updates that arrive after the screen is gone.

### Changed
- **Credentials before the share in the connection dialog**: The connection dialog asks for username, password and domain right after the server and port, and only then for the share. Share discovery starts as soon as the server is entered and runs again with the credentials, so the list of shares now appears below the fields just filled in, already with the user's permissions. Before, the share field came first, and servers that do not list their shares anonymously showed "Could not connect to server. Check credentials." there before the credentials could be entered. A discovery that finishes late, such as the anonymous one, no longer replaces the result of a newer one.

## [3.0.0] - 2026-11-04

### Added
- **Pause and resume a folder sync**: A sync can be paused from its menu on the main screen and resumed there or from the folder menu in the file browser. A paused sync keeps its settings and sync state, is shown dimmed with "Paused", and does not run until it is resumed. Tapping a sync card now opens its menu; before, the tap did nothing.
- **Stop a running folder sync** (#41, requested by [@myxmaster](https://github.com/myxmaster)): While a folder sync is running, its menu on the main screen and the menu of the synced folder in the file browser offer "Stop Sync" instead of "Sync Now". The sync stops after the file it is transferring; its "Last sync" time stays unchanged, and a scheduled sync keeps its schedule and runs again after the next interval.

### Fixed
- **Rotating closed the rename and create-folder dialogs**: Rotating the device while renaming an item or naming a new folder closed the dialog, and the name typed so far was lost. Both dialogs now reopen after the rotation with the typed text.
- **Saved folder lists looked current while the server was down**: Opening a folder that SambaLite had listed before shows the saved list at once and checks it against the server in the background. If the server could not be reached, the saved list stayed without any hint, so deleted or renamed files still appeared. A message now says that the server could not be reached and the list may be out of date, with "Retry".
- **Waiting minutes for a server that does not answer**: When a server stopped answering (sleeping NAS, Wi-Fi lost without a clean disconnect), opening or refreshing a folder showed its error only after about four minutes, the check before an upload took about a minute, and the connection test and default-folder check waited as long. These now give up after 20 seconds with "Connection to the server failed"; file transfers keep the longer timeout, so slow but working transfers are not cut off.
- **"Quit" did not mention running transfers**: Queued uploads and downloads continue in the background after "Quit", which the app did not say. With transfers in the queue, "Quit" now asks: "Quit" leaves them running in the background, "Cancel transfers and quit" cancels them first.
- **One-way sync from the server ignored older server versions**: In a "Remote → Local" sync, a file replaced on the server by a version with an older date (restored from a backup, or copied with its original date) was skipped as "local is newer", because the copy on the device carries the time of its download. The server is the source of such a sync: a server file that changed since the last sync is now downloaded when the copy on the device is unchanged, whatever the dates say. Files that already existed on both sides when the sync was set up are now recorded, so later changes and Mirror mode cover them too.
- **Replacing a local file with a smaller version could delete it**: When a folder sync, a download or a copy overwrote an existing file on the device with a shorter version, the old end of the file stayed behind, because Android's storage provider does not shorten files opened for writing. The folder sync then noticed the wrong size, discarded the download and deleted the local file. Files are now shortened to their new size when they are overwritten.
- **More messages in English only**: The errors when connections cannot be loaded, saved or deleted, the message that network scanning is unavailable, the suggested name "Server <address>" of a found server, and the notification title while a file is being opened ("Processing…") were English in every language. They now follow the app language. The messages "No connection specified" and "Connection not found" of the file browser were never visible because the screen closed right away; it now shows "This connection no longer exists." before closing.
- **A second share into SambaLite could be ignored**: After sharing something into SambaLite and uploading it, sharing again from an app that opens SambaLite in a new task only brought back the file browser of the previous share, without the share dialog, and nothing was uploaded. The share dialog now runs in its own short-lived task and hands the upload to the app's task, so every share shows its dialog.
- **Tapping the search notification did nothing**: While a search with subfolders runs, SambaLite shows a notification. Tapping it now opens the file browser with the search and its results.
- **Downloads could fill the device**: Before a download, SambaLite only checked that 10 MB were free, whatever the size of the file. A download could therefore leave almost no space, and a large file started and broke off part way. A download now fails before it starts, with "Not enough free storage on this device", if it would leave less than 10 MB free; smaller downloads in the queue still run.
- **Sync retried forever when its local folder was gone**: If the local folder of a folder sync was deleted or the app lost access to it, "Sync Now" was retried again and again with "Sync was interrupted and will be retried". It now stops and says "The local folder of the sync … no longer exists or cannot be accessed. Edit the sync to choose another folder." The scheduled sync keeps its schedule. Messages at the bottom of the screen show up to four lines, so such hints are no longer cut off.
- **Uploads could overwrite files when the server could not be checked**: Before an upload SambaLite checks whether files of the same name exist on the server. If that check failed (connection lost, server not answering, listing not allowed), the files counted as new and were uploaded without the overwrite question, replacing existing files. Now a notice says that the check failed and why; "Upload anyway" continues, "Cancel" uploads nothing. A target folder that does not exist yet still counts as empty.
- **Messages covered the "New" and "Add Connection" buttons**: Snackbar messages (e.g. "Upload complete", "Connection successful") appeared at the bottom edge on top of the floating button, which hid part of the message. They now appear above the button.
- **Cancel did nothing after rotating while a file was opening**: When the device was rotated while a file was being downloaded for opening, the progress dialog came back as "Transfer in progress …", but its Cancel button did not stop the download, which then opened the file anyway. Cancel now stops it.
- **Search results replaced by the folder after rotation**: Rotating the device while search results were shown kept "3 results found" in the toolbar but listed the current folder's content instead of the results. The results now stay.
- **Back during multi-select left the folder**: With items selected in the file browser, the Back button discarded the selection and went to the parent folder (or closed the browser at the share root). Back now first ends the selection.
- **Connection dialogs showed two titles**: "Add New Connection" appeared above the "Add SMB Connection" header, and the Edit dialog showed "Edit Connection" above "Add SMB Connection". Each dialog now has one title, and the Edit dialog's header says "Edit Connection".
- **"1 files, 2 folders selected"**: The selection count in the file browser always used the plural ("1 files", "1 folders"; German "1 Dateien"). It now uses the singular and plural forms of each language.
- **Background service notification and progress headline in English only**: The permanent notification ("SMB Service ready", "Processing…", "2 operations active", "Operation cancelled", timeouts), its notification channel and the headline of progress dialogs ("Downloading…") were English in every language. They are now translated.
- **Share dialog's upload button said "Select"**: The button that starts the upload of shared items was labelled "Select" (German "Auswählen"), and the German message read "Freigabe 1 Element nach …". The button now says "Upload" in every language, and the German, French and Dutch messages were reworded.
- **Shared files lost when the last target's connection was deleted, and other share target slips**: If the connection of the last browsed folder had been deleted, the share dialog offered a folder without share name and "Select" silently dropped the shared files. It now asks for a target folder and lets you pick one right away, keeping the shared items. Leaving the folder picker with Back no longer changes the target to the folders passed on the way out, and cancelling the connection list shows the target as "share/folder" again.
- **Share dialog reopened on rotation and left text files behind**: Rotating the device while the "Share items" dialog was open closed and rebuilt it (with a "leaked window" error) and wrote the shared text to a second temporary file; cancelling a text share also left its file in the cache. The dialog now stays open on rotation and an unused text file is deleted.
- **Crash after rotating the device**: Rotating the file browser stopped and immediately restarted SambaLite's background service. When the stop arrived after the restart had already been requested (e.g. with the share dialog open), Android closed the app with "Context.startForegroundService() did not then call Service.startForeground()". Rotation no longer stops the service, and a stop request no longer cancels a newer start.
- **System Monitor always reported "Tracked files: 0"**: The "Timestamp Preservation Status" section said "No sync state data available" even after many synced files, because the database refused to be read on the main thread. The numbers are now read in the background and shown correctly.
- **Removed syncs kept retrying**: When a "Sync Now" had failed (e.g. server not reachable) and the sync was then removed, its retry stayed queued and later ran and reported "Sync completed successfully" for a sync that no longer existed. Removing a sync, or the connection it belongs to, now also cancels its pending Sync Now.
- **"Sync Now" in the file browser answered with "Sync Now"**: After choosing Sync Now in a folder's options, the confirmation repeated the menu label in green. It now says "Sync running…", as on the main screen.
- **Sync dialog title shown twice**: "Set Up Folder Sync" appeared twice one above the other, and the "Edit Sync" dialog also showed the "Set Up Folder Sync" header. Each dialog now has one title that matches it. Screen readers announce the WiFi only, Mirror mode and trash switches by name instead of only "switch, off".
- **Edited syncs moved to the end of the list**: Saving "Edit Sync" moved the sync's card to the bottom of "Your Folder Syncs". An edited sync now keeps its place.
- **"Edit Sync" in the file browser reset the sync**: Saving the edit dialog deleted the sync and created a new one, so the card showed "Never synced" again and the record of synced files was deleted even when the local folder stayed the same (Mirror mode relies on it). The sync is now changed in place; only choosing another local folder starts it afresh.
- **Old "Sync completed" messages and "completed" for skipped syncs**: The main screen repeated "Sync completed successfully" for earlier sync runs every time it was opened and whenever another sync started or a sync was removed, sometimes right after a sync that had actually failed. A manual sync of a "WiFi only" folder without WiFi also reported "Sync completed successfully" although nothing was synced. Each sync run is now announced once, and a skipped sync says "Sync skipped: WiFi only is on and the device is not connected to WiFi".
- **Folder sync from search results used the wrong folder**: For a folder found by a search in a sub-folder, "Set Up Sync" proposed the current folder plus the name (e.g. "QA4/sub" instead of "QA4/Down/sub"), skipped the check for an already synced parent folder and would have synced a new, empty folder. Synced folders found by a search also did not offer Sync Now, Edit Sync and Remove Sync. The sync options now use the folder's real path.
- **Folder sync setup reused an old folder or replaced another sync**: A local folder picked in a cancelled "Set Up Folder Sync" dialog was saved with the next setup for another folder, although that dialog showed "No folder selected". After an "Edit Sync" in the file browser was rejected (e.g. the folder was already synced), the next new setup silently replaced the sync that had been edited and ignored the limit of 5 syncs. Each sync dialog now starts empty and forgets its state when it is closed.
- **Sync messages ended in ": null"**: The folder sync checks in the file browser showed messages such as "Please select a local folder first: null" or "A parent folder is already being synced. …: null". The messages now end with the sentence itself.
- **Crash when a shared file came without read permission**: If the sharing app did not grant SambaLite access to the shared file, tapping "Select" in the share dialog crashed the app. It now shows "Upload failed" with a hint to share the files again or to upload them with "Upload files". Errors at this step were also closed before they could be read; the message now stays until OK is tapped.
- **Screen readers in the transfer queue**: Each transfer's icon was announced as "File type icon" and its status badge as "Connection Status". The icon now says whether it is an upload or a download, and the badge is no longer announced, since the status is part of the spoken text. Folder downloads showed an upload arrow while they were being prepared; they now show the download arrow.
- **Completed transfers in random order**: Sorted by status, the queue listed completed transfers in the order of their batch and position, so the transfer that had just finished could appear anywhere, and with more than 500 entries the list dropped arbitrary recent ones. Completed transfers are now listed newest first, and only the oldest fall beyond the 500-entry limit.
- **Blank transfer queue with "Hide completed"**: When every transfer in the queue was completed and "Hide completed" was on, the screen showed only the counters above an empty area. It now says that all transfers are completed and hidden, and how to show them.
- **Cancelled uploads left a truncated file on the server**: Cancelling a running upload in the queue stopped it, but the partly written file stayed on the server under the real name (e.g. 88 MB of a 210 MB file) and looked like a finished upload. The incomplete server file is now deleted when the upload is cancelled.
- **Cancelled downloads left broken files behind**: Cancelling or removing a running download in the queue left the partly written file in the download folder (e.g. 28 MB of a 210 MB file) under the real name, and a download that had not started yet left an empty file. Such incomplete files are now deleted when the download is cancelled or removed; completed downloads are never touched.
- **"Checking 4 files in 1 folders"**: The notice shown while an upload is compared with the server used the plural for one folder (and for one file). An upload into a single folder now says "Checking 4 files on the server…" with proper singular and plural forms in all languages.
- **Queue counters broke words at random places**: In portrait, longer labels of the transfer queue's counters were split anywhere inside the word, e.g. "Abgeschlos / sen" and "Fehlgeschla / gen" in German or "Niepowodze / nie" in Polish. Labels that need two lines are now hyphenated properly ("Abgeschlos- / sen").
- **Transfer notification in German and without a tap action**: The transfer notification started with the German title "Transfer-Queue wird verarbeitet…" in every language, its channel was always called "Transfer Queue", and tapping the notification did nothing. Title and channel now follow the app language, and a tap opens the transfer queue.
- **Completed transfers never left the open queue screen**: Completed transfers are shown for one hour, but the hour was counted from when the screen was opened, so they stayed in the list (and in the "Completed" counter) as long as the screen remained open or was rotated. The window now moves every minute and whenever the screen is shown again.
- **Transfers stayed "Pending" forever when the device ran out of storage**: When free storage fell below 10 MB, the transfer queue stopped, but its transfers kept showing "Pending" without any reason, and nothing started them again after space was freed. They are now marked as failed with "Not enough free storage on this device. Free up space, then tap Retry.", and Retry in the queue starts them again.
- **A second download of a file lost its extension**: Downloading a file into a folder that already had a file of that name created `readme.txt (1)`, which other apps no longer recognised as a text file. The "Save as" dialog now gets the file's type, so the copy is named `readme (1).txt`.
- **Upload conflicts: case, same names in subfolders, one existing file**: Uploading `photo.jpg` into a folder with `Photo.JPG` was not reported as a conflict, so the server file was overwritten even after "Skip all". In a folder upload, the "Files already exist" list showed only file names: two `readme.txt` from different subfolders could not be told apart, and skipping one skipped every file of that name, including new ones that did not exist on the server. When exactly one file of a larger upload existed, the simple "File already exists" dialog appeared and its Cancel dropped the whole upload. Names are now compared without regard to case, the list shows the path below the current folder (`a/readme.txt`) and skips exactly the unchecked files, one existing file among others gets the list dialog with "Skip all", and its summary counts all files of the upload ("1 of 40 files already exist").
- **"Upload already queued" for a file on another server**: Before queuing an upload, the app compared the target path with all open transfers, regardless of connection and direction. An open upload of `photo.jpg` to one server, or a download of a file with that path, blocked uploading `photo.jpg` to another server with the notice "Upload already queued", and the file was not uploaded. Only open uploads to the same connection count now.
- **Queue actions did not depend on the transfer's state**: Every queue entry offered Retry, Cancel and Remove. Retry on a completed upload transferred it again without asking and overwrote the file on the server, Retry on a running transfer queued it a second time, and Cancel on a completed transfer simply hid it. The actions now match the state: Retry only for failed transfers, Cancel only for pending, running and failed ones, Remove always. The same rules apply to a multi-selection.
- **Cancelling selected transfers stopped the whole queue**: Cancelling some transfers in the queue's multi-selection also stopped the transfer worker, so all other pending transfers stayed "Pending" until a new transfer was added or the app was restarted. Only the selected transfers are cancelled now, and the rest of the queue continues.
- **Cancelled or removed transfers were uploaded anyway**: The transfer worker reads the transfers of a connection before it starts the first one. Cancelling a pending transfer of that batch in the queue did not stop it: it was uploaded anyway and shown as completed. Removing one left an empty file on the server, and on an upload that overwrote a file this emptied the server file. A transfer is now only started while it is still queued. A transfer that the worker paused because it was stopped is also no longer marked completed with an incomplete file.
- **Removing the screen lock silently turned off the access protection**: With "Authentication before share access" on, removing the device's screen lock made connections open without any prompt, the password could be revealed, and the security options showed both switches on but disabled, so they could not even be turned off. Without a screen lock, a protected connection and the password reveal are now refused with a notice that offers to set up a screen lock or to open the security options, where switches that are on can be turned off (but not on again until a screen lock exists).
- **Photos from current phones got a generic file icon**: HEIC/HEIF photos (the iPhone and many Android cameras' default), AVIF, TIFF, SVG and DNG files were shown with the generic file icon when thumbnails were off, as were WebM, 3GP and MPEG videos and AAC, Opus, WMA and AIFF audio. They now get the image, video and audio icons.
- **Search and sort dialogs had to be scrolled in landscape**: On a phone in landscape, part of the search types and the sort options were cut off and only reachable by scrolling. Both dialogs are more compact in landscape now, with the options of a group side by side, and fit without scrolling in all languages.
- **A file could be renamed or deleted while it was being uploaded**: Long press and the ⋮ button were blocked during an upload or download of the file, but a plain tap still opened its actions with Rename and Delete. A tap on a file that is being transferred now shows "This file is currently being uploaded" (or downloaded) as well; folders still open.
- **Deleting a large folder showed no progress**: Deleting a single folder with thousands of files gave no sign of progress, and after 30 seconds the notification claimed "Operation timed out" although the delete went on. The notification now counts the deleted items while the folder is removed ("2880 items deleted"), which also keeps the stall detection quiet. Verified with a folder of 3007 entries on a throttled server.
- **A folder that was still loading showed the previous folder's files**: On a slow or unreachable server, opening a folder kept the previous folder's entries and item count under the new breadcrumbs until the server answered, which could take a minute; tapping one acted on a file of the other folder. If the listing takes longer than 0.4 s, the list and the count are now cleared while it loads. A folder that could not be loaded no longer shows "0 items".
- **Folders were called files in messages**: Renaming or deleting a folder reported "File renamed/deleted successfully", errors said "Error renaming file", and deleting a selection with folders asked "Delete 2 files?" under the title "Delete files". These messages now use neutral wording ("Renamed successfully", "Delete 2 items?") in all languages, and the summary after a multi-delete picks the plural form for the total ("Deleted 1 of 5 items").
- **Search results did not show where a file lies**: Two results named `report.pdf` from different folders looked the same. Each search result now shows its folder below its date and size.
- **A file could be queued twice for the same upload target**: The check for uploads already in the queue counted pending and running transfers only. A transfer that had failed and was waiting for its automatic retry was missed, so uploading the same folder again queued every file a second time, and both uploads then wrote the same remote files. In a test with 40 files, the retries of the duplicates left the files that the first uploads had already completed truncated on the server, while the queue still showed those uploads as completed. Failed transfers with retries left now count as queued as well. A file whose target is still in the queue is no longer queued again, neither from a folder nor as a single file: the dialog that offered "Upload again" is now a notice, and the rest of the folder is uploaded as usual. The queued upload reads the local file only when it runs, so nothing is lost. In addition, the uploads are checked against the queue right before they are stored, so two uploads started at the same time cannot queue the same target twice either.
- **Connection dialog listed the forbidden characters incompletely**: The messages for an invalid share name or default folder dropped the characters `\` and `"` in every language, because they were not escaped in the string resources. The default folder message also named `\` as forbidden, although backslashes are allowed there and converted to `/`.
- **Connection test showed no reason and was always in English**: A failed test said only "Connection failed: Failed to execute share operation after 1 attempts", because the real cause (e.g. a wrong password) was hidden in the wrapped exception. The test now names the reason, such as "Login to the server failed" or "Connection to the server failed", and its results as well as the "Edit / Test Connection / Delete" menu of a connection are translated into all app languages.
- **Untranslated hints in the connection dialog**: The hints below Server, Share name, Username and Domain and the title of the System Monitor were fixed English texts in the layout and are now translated into all app languages.
- **Doubled labels in the System Monitor**: The performance section showed "Memory: Memory: …" and "Performance: Performance: …"; each label now appears once.
- **Passwords with leading or trailing spaces did not work**: The connection dialog trimmed the password like the other fields, so a password such as " pw x " was sent as "pw x" and the login failed. The password is now saved and tested exactly as typed; username, domain and the other fields are still trimmed.
- **"Loading files…" while testing a connection**: Testing a connection or checking the default folder when saving showed "Loading files…"; it now says "Connecting to server…".
- **Edited connection jumped to the end of the list**: Saving an edited connection removed it and appended it again, so it moved to the bottom of "Your connections". It now keeps its position.
- **Sync card stayed after deleting its connection**: Deleting a connection removed its folder syncs, but the main screen kept showing their cards (with the server missing from the remote path) until the app was reopened. The list of folder syncs is now refreshed right away.
- **Quotation marks in delete confirmations**: The questions before deleting a connection, a file or a folder sync put the name between two closing apostrophes (’Smoke’). They now use the quotation marks of each language, e.g. “Smoke” or „Smoke“.
- **Folders that could not be loaded looked empty**: When the server was unreachable or refused access, the file browser showed "This directory is empty". It now says that the folder could not be loaded, names the reason (e.g. "Connection to the server failed") and suggests pulling down to try again.
- **"Open" could show another file with the same name**: Opened files were cached by name only, so opening `Other/report.pdf` after `Docs/report.pdf` of the same size showed the first document. Each remote file now has its own cache entry per connection and folder.
- **A failed search reported "0 results"**: When the server could not be reached, the search ended with "✓ 0 results found". It now says "Search failed" with the reason. A search without matches says "No matches found" instead of "This directory is empty", and the result count uses proper singular and plural forms ("1 result found").
- **Search showed hidden files**: With "Show hidden files/folders" off, a search still listed entries such as `.hidden.txt` and files inside hidden folders like `.config/`. Search results now follow the option, also when it is changed while the results are shown.
- **Search notification was always in German**: The notification of a running search ("Suche: …", "Treffer gefunden…") and its channel name "Dateisuche" did not follow the app language; they are now translated.
- **Thumbnails did not change with the file**: A thumbnail was cached by the file path only, so after an image was replaced on the server the old picture stayed, and the same path on another connection showed the first connection's picture. Thumbnails are now cached per connection, size and modification date.
- **Opening a file again always downloaded it again**: The cached copy of an opened file kept the date of the file on the server, and the cleanup of copies older than an hour deleted it as soon as you returned to the app. Copies now count from the time they were downloaded, so opening the same file again within the hour is instant.
- **Progress dialog showed an upload arrow for everything**: Opening a file and deleting several items showed the upload icon, which screen readers announced as "Uploading…". The icon now matches the operation (download for opening) and is no longer read out, since the title already says what is happening.
- **Delete, rename and create folder errors gave no reason**: A failed operation said only "Failed to execute share operation after 1 attempts" (rename and create folder in English in every language). The messages now name the reason, e.g. "Rename failed: A file or folder with this name already exists" or "Could not create folder: No permission on the server".
- **Renaming to a path moved the file**: Rename and "Create folder" accepted any text, so renaming `notes.txt` to `../moved.txt` silently moved the file to the parent folder, and names with `:` or `*` failed with an unclear server error. Names with `/ \ : * ? " < > |`, `.` and `..` are now rejected in the dialog, and an empty name says "Enter a name" instead of "Connection name is required".
- **Rename and "Create folder" dialogs could get stuck**: After an invalid or empty name the error appeared as a popup over the Cancel and OK buttons, which then did not react until the text was changed. The error is now shown below the field.
- **"Rename File" shown twice**: The rename dialog had a dialog title above its own header with the same text; the duplicate title is gone.
- **Changing only the case of a name failed**: Renaming `Photo.JPG` to `photo.jpg` was refused with "already exists", because servers that ignore case find the file itself. A change of case only is now passed to the server.
- **Deleting a folder looked like deleting a file**: The confirmation for a folder said "Delete File" and did not mention that everything inside is deleted too. It now says "Delete Folder" and asks whether to delete the folder and everything in it.
- **Rotating the device cleared the multi-selection**: Turning the device while files were selected ended the selection. The selected items now stay selected; moving to another folder still ends the selection.
- **File list froze after deleting several items**: After a multi-select delete the list kept showing the deleted entries, ignored taps and did not follow folder changes until it was scrolled, because the end of the delete updated the toolbar from a background thread. It is now handled on the main thread, and the list updates right away.
- **Opening a folder from the search results kept showing the results**: Tapping a folder in the results changed the path row but left the result list and the search title on screen. The search now ends and the folder opens; back goes to its parent folder.
- **Result count disappeared after a selection in search results**: Selecting results and then clearing the selection left the toolbar without its "✓ n results found" line; it is shown again.
- **Second server on the same host could not be opened**: With two connections to one host on different ports (e.g. `10.0.2.2` and `10.0.2.2:4450`), whichever was opened second failed with "Different server found for same hostname" until the app was restarted. Each port now gets its own SMB client.
- **Deleting many items: Cancel did not stop it, and the summary was wrong**: The progress of a multi-select delete stayed at 0 % until the end, Cancel only closed the dialog while the deletion went on, and on a slow server the operation was aborted after 30 seconds with "Deleted 0 of N; N failed" although many items were gone. The progress now advances per item, Cancel stops the remaining items, and the summary counts what was really deleted.

### Changed
- **Transfer queue during large transfers**: The queue is sorted by status by default: the running transfer first, with a progress bar, then the pending ones in the order they will run, then failed and completed ones. Before, it was sorted by date, so the files that had just completed were on top and the running transfer somewhere in between. The list stays at the top while transfers move through it instead of following an entry down. Each transfer shows its status, size and remote folder on one line, so files of the same name from different folders can be told apart, and sizes are shown as in the file browser (10.49 MB instead of 10.0 MB for the same file). A failed transfer shows a readable reason such as "No permission on the server" instead of the SMB status code; the full error is under "Error details" in the transfer's actions. Sorting and "Hide completed" are in the toolbar, the number of transfers is its subtitle. The file browser shows one message when the queue has run empty, such as "40 transfers completed", instead of one message per file. The progress of a running transfer is saved at least once per second instead of only every 2 MiB, so the queue and the notification keep moving on slow connections, and the running entry updates without flickering. In landscape, the statistics card is more compact and leaves room for the list. The actions of a transfer close with "Close" instead of a second "Cancel" next to the "Cancel" action.
- **"Files already exist" dialog with many files**: The list of files scrolls in its own box, so the "Skip all" and "Overwrite selected" buttons stay visible; before, they were only reachable by scrolling the whole dialog.
- **Refreshed Material 3 look**: The app uses a full Material 3 colour scheme generated from the blue of its launcher icon, on every Android version and in light and dark mode: the icon colour itself is on icon tiles and buttons, while text, icons and buttons on light backgrounds use a darker shade of it that is easier to read. Dialogs no longer show the purple surface of the Material 3 default palette. The top bars use the surface colour instead of a solid blue bar, and cards are flat with a thin outline instead of a shadow. All icons are now Material icons that look the same on every device, replacing the old Android system icons. Folders show a folder icon, and files show an icon for their type (document, PDF, image, video, audio, archive, spreadsheet, presentation, installer). The six copies of the theme are merged into one, and light and dark colours come from one set of colour resources.
- **Tidier file browser**: The toolbar shows the connection name with the number of entries below it, and the path below the toolbar is a row of breadcrumbs (`Data › Photos › 2026`): tapping one jumps straight to that folder, also out of a search. Search, sort and the transfer queue sit in the toolbar. The second bar with up, refresh, search and sort is gone: the back gesture goes up a folder and pulling the list down refreshes it. The statistics card with the file and folder counts is gone as well. Security settings, the system monitor and "Quit" are app-wide and are only on the start screen now. The two buttons for upload and new folder are one "New" button that offers creating a folder, uploading files and uploading folder contents. File dates follow the device's language and date format (e.g. "31.10.2026" instead of "Oct 31, 2026"), and the dot between date and size no longer dangles after folders, which have no size. The search icon was black in dark mode and is now visible.
- **Back to where you left a folder**: Going back up to a folder, with the back gesture or a breadcrumb, shows it at the scroll position it had when you opened the subfolder, so in a long list you land on the folder you came from instead of at the top. If there is no remembered position, for instance after a connection opened directly in its default folder, the list scrolls to the subfolder you came from. Opening a folder always starts at the top; before, it sometimes kept an arbitrary scroll position from the previous folder. Rotating the device keeps the position too; before, the file list jumped back to the top.
- **Landscape**: The toolbars and the breadcrumb row are indented by the camera cutout and the navigation bar like the content below them, instead of reaching under the cutout. The "empty folder" and "empty transfer queue" notices sit below the top bar instead of overlapping it, and the sort bar of the transfer queue is indented like the rest.

## [2.5.7] - 2026-10-30

### Added
- **AES-256 encryption for SMB 3.1.1 (issue #45)**: SMBJ only offered the AES-128-GCM and AES-128-CCM ciphers, so with "Require encryption (SMB3)" SambaLite could not connect to servers that allow only 256-bit ciphers, e.g. Samba with `server smb3 encryption algorithms = aes-256-gcm` or Windows with the cipher suite order restricted to AES-256. SambaLite now also offers AES-256-GCM and AES-256-CCM. The order follows Windows 11 (AES-128 first), so a server that requires AES-256 gets it while all other servers keep AES-128, which is about 20 % faster with the pure Java crypto SMBJ uses. The connection test shows the negotiated protocol and cipher, e.g. "Connection successful (SMB 3.1.1, AES-256-GCM)". SMBJ has no release with AES-256 yet, so the new `smbj-patch` module repackages the official SMBJ jar from Maven Central with eight patched classes; the same patch is proposed upstream. This also moves SMBJ from 0.14.0 to 0.15.0, whose new directory leases are switched off (`SmbClientConfigs`) so the app behaves as before. Verified against Samba 4.23.8 restricted to each of AES-256-GCM, AES-256-CCM and AES-128-GCM, and in the R8 release build on an emulator.
- **Ascending and descending sort order (issue #36)**: The sort direction used to be fixed per criterion (name A–Z, date newest first, size largest first). The sort dialog now has an "Order" choice labelled for the selected criterion: A–Z or Z–A, oldest or newest first, smallest or largest first. Choosing another criterion starts with its usual direction, and users who never chose a direction keep the order they had. The direction is saved with the sort option, survives app restarts, applies to search results as well, and leaves "Directories first" alone: directories stay on top in both directions, files without a date stay last, and equal values are ordered by name. The sort dialog scrolls now, so it fits in landscape.
- **Server search via mDNS/Avahi**: "Scan" in the connection dialog now also finds SMB servers that announce the `_smb._tcp` service via mDNS/DNS-SD, e.g. with Avahi or by many NAS systems, using Android's `NsdManager` without an extra library. It runs alongside the port scan of ports 445 and 139, and both feed one list in which a server found both ways appears once, matched by its IP address. An announced server shows its name, mDNS host name, address and port. Because the announcement includes the port, servers on a port other than 445 are found too, and selecting one fills in the port as well. The mDNS host name (e.g. `nas.local`) is filled in only if the device resolves it, which not every Android device does; otherwise the IP address is used. The mDNS search stops after 15 seconds and with the dialog. Based on the discovery from a private branch, extended by the combined list and the host name check. The "Scan" button in the edit dialog had no function and now opens the search as well. Translations in all 7 languages, a README section with the Avahi setup, and an instrumented test that announces an `_smb._tcp` service on the device and expects the discovery to resolve it with its port.

### Fixed
- **Custom SMB port could not be set (issue #46)**: Version 2.4.0 added a port to the connection model, but the connection dialog had no field for it, the port was not saved, and share discovery, the search and the transfer, sync and search workers always connected on port 445. The add and edit connection dialogs now have a "Port" field below the server (default 445, validated to 1–65535). The port is stored with the connection, so existing connections keep 445. Every SMB connection, share discovery and test connection included, uses it. A non-default port is shown in the connection list and the sync overview as `server:port`. Editing a connection also takes effect right away now. The SMB session cache was keyed by the connection ID only, so after a change of server, port, share, credentials or security settings the session opened with the old settings stayed in use until it timed out. Each cached session now remembers the settings it was opened with. When they differ, it is closed once running operations have finished, and the next operation connects with the new settings.
- **Sorting by date hid the newest files above the visible area (issue #37)**: The list was sorted correctly, but RecyclerView keeps the previously first entry in place when the order changes. After switching from name to date order, the newest files were sorted in front of it and ended up above the visible area, so the list appeared to start with an older file and nothing hinted at the entries above. The same happened to new files sorted in at the top on a refresh. The file list now returns to its first entry after the sort order or "Directories first" changes, and stays at the top when it was already there. Files with the same date or size are additionally ordered by name, so photos copied with identical timestamps no longer keep the arbitrary order of the server listing. Verified on an emulator with a photo folder whose name and date order differ.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.6] - 2026-10-11

### Fixed
- **Downloads to a full SD card left empty and truncated files behind, and the disk space check never noticed**: The free space checks of the transfer queue and the folder sync looked at the internal storage and the primary external storage only, never at the storage volume the download actually writes to. A folder sync onto a removable SD card therefore ran on after the card was full: every file "downloaded" into a zero-byte document, a large file was cut off at 16 MiB, and nothing reported a full disk. Found on a device with a 119 GB SD card filled to the last byte, where one audiobook consisted of 158 empty files. The checks now resolve the volume behind the SAF target (`EnhancedFileUtils.hasEnoughDiskSpaceForTarget`), so a full SD card stops the sync and the queue with the existing "insufficient disk space" handling. A full volume skips only the syncs onto it; previously the first full target ended the whole sync run, so syncs onto the internal storage stopped as well. In addition, a download that does not complete no longer leaves its target behind: the folder sync deletes the empty or truncated file together with its stored sync state once writing to it has begun, so the next run downloads it afresh while an intact older copy survives a download that fails before writing. The transfer queue deletes it on failure and recreates it in the same folder on the next attempt (`SafDocumentUris.parentDocumentUri`); a target outside a granted folder, such as a file picked via "save as", cannot be recreated and is therefore kept until the last automatic retry has failed. If the folder is gone as well, the transfer fails for good with a message instead of retrying into the void. A connection error no longer marks transfers of the batch as failed that had already completed. Finally, downloading a folder whose files already exist locally used to create a second copy per file because SAF silently renames a new document to "name (1)" when the name is taken; the directory download now lists the local folder once and overwrites existing files by name, as the folder sync already did.
- **Large multi-file uploads failed with "Permission Denial" after a reboot**: Android keeps at most 512 persisted SAF grants per app (`UriGrantsManagerService.MAX_PERSISTED_URI_GRANTS`) and silently evicts the oldest beyond that. Selecting, say, 2000 files in the file picker took 2000 persistable grants, of which only the last 512 survived; after a reboot every other upload failed with `Permission Denial: opening provider ... requires that you obtain access using ACTION_OPEN_DOCUMENT`, and the eviction also hit the grants of sync folders and download folders. Per-file grants are now taken only while they fit into the remaining budget (`PersistedGrantBudget`: 512 minus a reserve of 64 minus the grants already held), at the picker result, at the share handoff and when enqueueing. A selection beyond the budget whose files lie under one folder offers a single folder grant instead: the folder picker opens at the common parent folder and the files are enqueued as children of the granted tree, exactly like a folder upload, so one grant covers all of them and survives reboots. "Continue anyway" enqueues them on their temporary grants, which last only while the app process lives. When the queue has drained, the worker also releases read-only grants that no unfinished upload refers to any more (leftovers of app versions that never released grants). Verified on an emulator with 2143 files across two reboots; note that Android writes persisted grants to disk only ten seconds after they are taken, so a reboot within that window still loses them.
- **Lost access to an upload source is reported instead of retried**: A `SecurityException` on the local file (a lost SAF grant) used to be retried three times with WorkManager backoff and left the queue entry with no explanation. It is now a permanent failure with the message "Access to the local file was lost. Please select the file again." shown on the queue entry; the queue shows the failure reason for other failed transfers as well. A manual retry from the queue stays possible, and if a folder grant has been given in the meantime it succeeds. The worker no longer asks WorkManager for a retry run when only permanently failed transfers are left.
- **Shared files: hint to keep the app open**: Share intents carry no persistable grants, so uploads of shared files depend on the temporary grants of the current process. The share confirmation dialog now says so when no permanent access could be taken, instead of enqueueing silently.
- **Persisted grants leaked by single-file downloads**: Every file saved via the system file dialog left a persisted read/write grant that was never released and counted against the same 512-grant budget. The grant of a single-file download target is now released once the download has completed, been cancelled or been removed from the queue. Tree grants of download folders and sync folders are never touched.
- **Opening or downloading a large file failed after about a minute with "DiskShare has already been closed"**: The SMB session cache closes sessions that were not used for 30 seconds, but "used" only meant fetching the share at the start of an operation. A download that streamed a file for longer than that had its session closed underneath it every 60 seconds, exactly in the cleanup's rhythm; the retry re-connected and started the file from the beginning, was cut off again, and gave up after three attempts. Every repository operation longer than about a minute failed this way (opening large videos, downloading folders through the repository), while the transfer queue was unaffected because it uses its own connection. A share now counts its running operations and the idle cleanup leaves busy shares alone; the idle time starts when the last operation finishes. In addition, a download that is retried after the share was re-established resumes the partial local file instead of starting over, as the inner retry already did. Verified on an emulator: a 912 MB video that previously was cut off three times and failed now downloads in one go in about two and a half minutes.
- **A rejected request closed the SMB session under other running operations**: Every failed repository operation closed the cached session of its connection, whatever the error and whoever else was using the session. Opening a folder that contains an unreadable subfolder (for example the `#recycle` folder of a NAS, answered with `STATUS_ACCESS_DENIED` while the browser prefetches subfolders) therefore cut off whatever ran in parallel with "DiskShare has already been closed", including a large download, which then had to reconnect and resume. The session is now kept when the server merely rejected the request itself (access denied, not found, sharing violation and similar answers), and a session that is dropped after a real failure is closed only once the last operation still running on it has finished. A failing operation also no longer drops a newer session that another operation established in the meantime. Found on a device while testing 2.5.6.
- **"Retry all failed" reset the wrong transfers**: `TransferQueueViewModel.retryAllFailed()` reset ACTIVE transfers instead of FAILED ones. It now revives every failed transfer, including those whose automatic retries are exhausted, with a fresh retry count. The method had no caller in the UI, so no user-visible behavior changes yet.
- **Uploading a folder with tens of thousands of files no longer stalls for minutes (issue #43)**: After the folder picker returned, the app scanned the folder with `DocumentFile` (four to five content provider queries per file), asked the server once per file whether it already exists, then enqueued each file with its own database insert and its own worker start. For a folder with 30,000 files that took many minutes with nothing visible on screen. The scan now issues one projected `DocumentsContract` query per directory, the server is listed once per remote directory instead of once per file, and the files are enqueued as one batch with a single worker start. Short progress hints are shown while scanning and checking. Note that the freeze of the system folder picker itself on very large folders happens in Android's DocumentsUI before SambaLite is involved.
- **Persisted upload permissions are released again**: Since 2.5.5 the upload pickers take persistable SAF read grants so queued uploads survive an app restart, but the grants were never given back and Android limits their number per app. A grant is now released once no unfinished upload depends on it: after the upload completes, when uploads are cancelled (single, multi-select and "cancel all") and when they are removed from the queue. Only read-only grants are touched; read/write grants of download targets and sync folders are never released. For folder uploads the tree grant is kept until the last child upload from that tree is done, including failed ones that can still be retried. Enqueueing and releasing are serialized by a process-wide lock and the enqueue path re-takes the grant after inserting the queue rows, so a completing upload can no longer release a grant that was just taken for a large folder whose rows were still being scanned.
- **Uploads stalled as "Pending" for up to 5 hours when certain failed uploads exist (issue #34)**: A permanently failing transfer (e.g. a lost SAF URI permission after process death) was revived with `retry_count = 0` on every app start, so it failed on every worker run and ratcheted up WorkManager's exponential retry backoff to its 5-hour maximum. Because all enqueue call sites used `ExistingWorkPolicy.KEEP`, newly enqueued transfers silently waited behind that backoff timer. `resetFailedToRetry()` now only revives failed transfers that still have retries left and preserves their retry count, so exhausted transfers stay FAILED (manual retry still works). Enqueueing is centralized in the new `TransferWorker.enqueueQueueProcessing()`, which REPLACEs the unique work (a fresh request carries no backoff) unless the worker is currently RUNNING, in which case it is KEPT since the running worker picks up new transfers from the DB anyway. The method must be called from a background thread and rejects main-thread calls. Contributed by @mattbasta.

### Changed
- **System Monitor shows every storage volume and logs low disk space aborts**: The "Disk Space" section listed the internal app storage and the primary external storage only, so a full SD card looked fine there while syncs onto it had stopped. It now lists every mounted volume, SD cards and USB drives included, with the sync targets that write to it, marks volumes below the 10 MB limit and lists sync targets on other document providers whose space cannot be checked (`StorageStatusReport`). Syncs and transfer queues stopped for low disk space, and incomplete downloads that were discarded, used to show up in logcat only; they are now entries in the sync and transfer activity logs with the volume and its free space, e.g. "⛔ Aborted, low disk space: Musik - sync not started – /storage/427D-0786: 3.0 MB free, app storage: 1.2 GB free", and are counted in the log summaries. A folder sync that fails as a whole (server unreachable, local folder no longer accessible) is logged as an error entry as well.
- **Deleting folders on the server is about ten times faster**: Deleting went through SMBJ's recursive `rmdir`, which walks a folder strictly one entry after another and spends three network round trips per file (open, mark for deletion, close); a multi-selection additionally probed and re-checked every entry. Over Wi-Fi the round trips add up, so an audiobook of a few hundred chapters took many seconds. The new `SmbTreeDeleter` opens each entry with "delete on close", which removes it in two round trips, lists the whole tree first and then deletes up to eight files at a time over the same SMB session, and removes the folders afterwards from the deepest level upwards. Answers the fast path cannot handle (read-only files, access denied) fall back to the previous calls, so errors are reported as before; a failing entry no longer stops the rest of the folder from being deleted. Measured against a Samba container behind a proxy with 6 ms round-trip time: a folder with 200 files in 8 sub folders now takes 0.5 s instead of 5.9 s, a selection of 60 single files 0.2 s instead of 3.2 s. New integration tests pin down what gets deleted and reported (nested trees, special and hidden names, siblings with a shared name prefix, missing and undeletable entries) and compare the speed with the previous implementation.
- **Release builds are obfuscated by R8**: Google Play reported the DEX code optimization of the app as below its threshold (obfuscation 0 %), which affects visibility and publishing on the store from February 2027 on. The ProGuard configuration no longer disables obfuscation and no longer keeps every class of the app; only the classes that are looked up by name at runtime stay kept (WorkManager workers, the Room database, SMBJ and BouncyCastle, which instantiates its algorithm implementations via reflection). Line numbers are preserved and the R8 `mapping.txt` is attached to every GitHub release and CI build, so crash stack traces from an obfuscated build can be mapped back to the source. R8 renaming is deterministic, so reproducible F-Droid builds are not affected.
- **Thumbnail cache files are decoded with downsampling**: Google Play flagged a `BitmapFactory.decodeFile` call without downsampling. Thumbnails read back from the disk cache are now decoded through the same bounds check, `inSampleSize` and RGB_565 path as freshly downloaded images, so a cache file from an older version or a corrupt file can never allocate a full-size bitmap. Thumbnails decoded from a local file also use RGB_565 now, halving their memory footprint.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.5] - 2026-09-26

### Fixed
- **Folder sync skips same-size local file replacements (issue #39)**: The database fast path only compared the stored remote metadata and checked that the local size matched the remote size. Replacing a local file with different content of the same size was therefore treated as unchanged and the remote copy stayed stale. The sync state now records size and modification time of both the local and the remote side, and the fast path is used only when both sides still match the last successful sync. Same-size local updates are uploaded, while the "Newer Wins" rule is preserved: a local file that became older than the remote (e.g. restored from a backup) is never uploaded over the newer remote version, and the 3-second timestamp tolerance is applied to the local side as well to avoid spurious re-uploads caused by SAF timestamp jitter. The sync database is migrated from schema version 1 to 2 without discarding existing state. Contributed by @RubenSDev10 (PR #38).
- **Queued uploads fail with "Permission Denial" after app restart**: The upload file and folder pickers did not request persistable URI permissions, unlike the download paths. If the app process was stopped before a queued upload started, `TransferWorker` could no longer open the content URI and the transfer failed permanently. Both upload picker intents now request persistable read access, and the result handlers take the permission. Contributed by @mattbasta (PR #35).

### Changed
- **Tests**: `GuestLoginIntegrationTest` is pinned to the `dockurr/samba:4.23.8` image because the mutable `latest` tag no longer exposes the expected guest share.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.4] - 2026-07-10

### Fixed
- **Guest login fails (issue #32)**: Connections without username and password previously used `AuthenticationContext.guest()`, which sends the username `Guest`. Samba servers with a guest-accessible share but without `map to guest = Bad User` (the Samba default is `map to guest = Never`) reject this login with `NT_STATUS_NO_SUCH_USER` / `NT_STATUS_LOGON_FAILURE`. SambaLite now performs a true anonymous login (empty username and password), matching the behavior of `mount.cifs -o guest`.
- **SMB3 crash on anonymous sessions**: Anonymous/guest connections are now restricted to SMB2 dialects (SMB 2.1 / 2.0.2). SMBJ 0.14.0 crashes with a `NullPointerException` when deriving SMB3 signing keys for anonymous sessions if the server does not set the IS_NULL/IS_GUEST session flags (hierynomus/smbj#792); SMB3 signing/encryption offers no protection for anonymous sessions anyway.

### Added
- **Tests**: New `GuestLoginIntegrationTest` reproducing the reporter's setup (Samba 4.23.x, guest-accessible share, no `map to guest` mapping) against a real Samba container, verifying that anonymous login succeeds where the old `guest()` login fails, and that the documented `map to guest = Bad User` workaround still works.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.3] - 2026-07-07

### Added
- **Default folder per connection**: Connections can now define an optional default folder inside the share (e.g. `Photos/2024`) that is opened automatically when connecting. The add/edit connection dialog validates the path (rejecting `\ : * ? " < > |`) and verifies on save that the folder actually exists on the server; if the existence check itself fails (e.g. server unreachable), the connection is still saved. The file browser navigates to the default folder only on a normal fresh start — not when opened from a notification or a Share handoff — and falls back to the share root with a hint if the folder no longer exists.
- **Timestamp preservation on downloads**: Downloaded files now keep the remote file's last-modified timestamp where possible. The new `MediaStorePathResolver` resolves `content://` URIs (MediaStore, external storage documents, `file://`) to real filesystem paths on which `File.setLastModified()` works, complementing the existing `utimensat()`-based SAF strategy in `TimestampUtils`. Authorities where both strategies fail are remembered per session to avoid repeated syscalls and warning spam during large syncs.
- Translations for the new default folder strings in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- **Faster SMB transfers**: SMB read/write/transact buffers are now requested at 8 MB (capped by server negotiation), copy buffers were increased from 64 KB to 256 KB (transfers) and 1 MB (`TransferWorker`), and large files (≥ 16 MB) are downloaded with multiple concurrently outstanding, pipelined SMB READ requests (6 readers, 4 MB chunks) with a dedicated writer thread. Progress updates during folder uploads are throttled using the same scheme as regular transfers. New `SmbRepository` methods `folderExists(...)` and `readFileBytes(...)` support the default folder check and single-handle thumbnail downloads.
- **Thumbnail loading rework**: Thumbnails are now downloaded once via a single SMB file handle (`readFileBytes`) and decoded from memory instead of streaming through the removed `SmbInputStream`. The disk cache is compressed (JPEG quality 85), trimmed at most once per minute on a dedicated executor, negative "no cover" markers expire after 7 days, and dropped queue tasks clear their pending marker so thumbnails can be requested again. View references are checked in a short-lived stack frame to avoid leaking Activity contexts from background threads.

### Fixed
- **Duplicate "B (1)" folders during sync**: Two sync workers could run concurrently for the same configuration (manual per-config sync vs. periodic/"sync all" worker) because WorkManager's unique work names differ. Sync runs are now serialized per configuration via process-wide locks. Additionally, directory creation guards against SAF providers silently deduplicating names: if a duplicate like `B (1)` is created, it is removed and the existing directory is reused.
- **Sync misses files with accented or differently-cased names**: Local file lookups during sync now normalize names to Unicode NFC (SMB servers often deliver NFD) and fall back to a case-insensitive match (SMB is case-insensitive, HashMap lookups are not), preventing unnecessary re-downloads and duplicate entries.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.2] - 2026-06-24

### Changed
- **Faster folder sync on high-latency connections** (#21, suggested by [@myxmaster](https://github.com/myxmaster)): When syncing local files to a remote share, SambaLite now fetches all remote file metadata for a directory in a single `share.list()` call instead of opening every remote file multiple times (existence check + timestamp read + size read). This mirrors the approach already used for remote-to-local sync and dramatically reduces the number of SMB round-trips, which dominate sync time over Wi-Fi or slow networks. Idle syncs (many files, few or no changes) that previously took minutes or hours now complete in seconds. The per-uploaded-file overhead is also reduced by avoiding redundant post-upload metadata reads.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.1] - 2026-05-20

### Added
- **Battery Optimization Reminder Controls**: The battery optimization reminder now offers a dedicated "Do not show again" action and snoozes the prompt for 14 days when users choose "Later". These choices are persisted so the reminder no longer appears on every launch when the app is still subject to Android battery optimization.
- **Modern Battery Optimization Dialog**: Added a Material Design 3 custom dialog layout with a battery icon, subtitle, explanatory card, and full-width action buttons for better readability and touch handling.
- Translations for the updated battery optimization reminder in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- **Battery Optimization Messaging**: The reminder text now explicitly covers background uploads, downloads, and scheduled syncs, while clarifying that users who mostly run manual sync can postpone or hide the reminder.

### Fixed
- **Invalid SMB share names**: The add/edit connection dialogs now reject share names containing path separators or characters that are invalid for SMB shares (`/ \ : * ? " < > |`). Existing saved connections with invalid share names are blocked from opening and guide users to edit the connection instead of failing later in the file browser.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.5.0] - 2026-05-03

### Added
- **Mirror Sync Mode**: One-way folder sync configurations (Local → Remote, Remote → Local) can now be run in mirror mode. After a successful sync, files and directories that previously existed on the source (tracked in the local sync state DB) but are no longer present in the source's current listing are removed on the target side as well. Mirror mode is implemented by the new `MirrorSweeper` class and is ignored for bidirectional sync.
- **Mirror Trash Safeguard**: When mirror mode is enabled, removed entries are by default moved into a hidden, per-run trash folder (`.sambalite-trash/<timestamp>/<relPath>`) at the target root instead of being permanently deleted. If the storage provider does not support move, the entry is deleted as a fallback. The behavior can be toggled via the new "Move to trash folder" option.
- **Mirror Sweep Sanity Limits**: To prevent catastrophic data loss from misconfigured shares or temporarily empty source listings, mirror sweeps abort automatically when the source listing is empty, or when the planned number of deletions exceeds 50% of the previously tracked entries AND more than 100 entries.
- **Mirror Action Logging**: New action types in `SyncActionLog` (`MIRROR_DELETED` 🪞, `MIRROR_TRASHED` 🪞, `MIRROR_ABORTED` 🪞) and corresponding counters in the sync run summary.
- **UI for Mirror Mode**: The sync setup and edit dialogs (`dialog_sync_setup.xml`) now offer a "Mirror mode" switch, a nested "Move to trash folder" switch, and a clear warning text explaining the destructive nature of the option. The sync configuration list (`item_sync_config.xml`) shows a "Mirror" indicator for configurations with mirror mode enabled.
- **Trash Exclusion**: The sync engine now skips the `.sambalite-trash` folder during scans so that mirror trash from previous runs is never re-uploaded, re-downloaded, or counted against the sweep sanity limits.
- **Tests**: New `MirrorIntegrationTest` (end-to-end mirror behavior against a Samba container) and `TrashExclusionTest`. `SyncStateStore` now exposes a public DAO-injection constructor to make mirror logic testable without the Android runtime.
- Translations for all new mirror-mode strings in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- **`FolderSyncWorker` rework**: Significantly extended (~700 added lines) to integrate `MirrorSweeper`, track per-run state, log mirror actions, and exclude the trash folder from scans on both local and remote sides.
- **`SyncManager.addSyncConfig` signature**: Extended with `mirror` and `mirrorUseTrash` parameters. The legacy 6-argument overload is preserved and now defaults mirror to `false` and `mirrorUseTrash` to `true`. Mirror is automatically disabled when the direction is `BIDIRECTIONAL`.
- **`SyncRepository` persistence**: `SyncConfig` JSON serialization now persists `mirror` and `mirrorUseTrash` (default: mirror off, trash on).
- **Documentation**: `docs/sync_user_guide.md` updated with a dedicated section on mirror mode, the trash safeguard, and the sanity limits.

### Fixed
- **Docker API compatibility for integration tests**: Testcontainers-based SMB tests previously failed against Docker Engine 29+ / OrbStack, which reject the default Docker Java client API version (1.32). The Docker API version is now pinned to 1.44 via `app/src/test/resources/docker-java.properties`, restoring CI and local integration test runs.
- **Unnecessary File List Refresh on Unrelated Uploads**: `FileBrowserActivity` previously refreshed the currently displayed directory after every completed upload, even when the upload target was an entirely different folder (e.g. background sync or share uploads to another path). The refresh now only triggers when the upload's parent directory matches the directory currently shown in the browser. The new helper `isUploadInDirectory(...)` normalizes the broadcast `remotePath`, strips the share-name prefix, and compares it against the share-relative current path. The `TransferWorker` upload-success broadcast carries the `EXTRA_REMOTE_PATH` extra used for this comparison.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.4.1] - 2026-05-01

### Fixed
- **Share upload to share root and duplicated path segments (Issue #27)**: When sharing files to SambaLite via the Android "Share" menu, uploads could fail or land at the wrong target if the share root or a subfolder with the same name as the share was selected. The share receiver incorrectly interpreted the first path segment as the connection name, producing paths such as `share/share/...` (e.g. `AA/AA`). The connection is now unambiguously referenced via the persisted connection ID, and the stored path is treated as a share-relative internal path (empty for the share root).
- **Wrong target for subfolders with the same name as the share in `SmbRepositoryImpl`**: `getPathWithoutShare()` stripped the first path segment when it matched the active share name. For a subfolder with the same name as the share (e.g. share `music` containing a subfolder `music`), this caused `delete`, `rename`, and `create` operations to silently act on the share root instead of the subfolder. The method now only normalizes leading slashes and leaves the path otherwise unchanged.
- **Consistent persistence of the current folder in `FileBrowserActivity`**: When changing the remote folder, the internal path (without the share prefix) is now stored together with the connection ID, so subsequent share handoffs can reconstruct the correct upload target.

### Changed
- **Simplified share receiver flow**: Heuristics for deriving the connection from the target path (`getConnectionFromTargetPath`, `getConnectionNameFromTargetFolder`, `getPathFromTargetFolder`) have been removed. The confirmation dialog still shows a readable "share/sub/path" label, composed from the connection ID and the internal path.
- **Tests**: Extended and stabilized unit tests for `ShareReceiverActivity`, `FileBrowserActivity` (new path normalization and upload target helpers), and `PathProcessingTest`.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.4.0] - 2026-04-12

### Added
- **Directory Multi-Select Operations**: Directories can now be selected in multi-select mode. Multi-select delete supports directories with a confirmation warning, and multi-select download supports recursive directory downloads.
- **WiFi-Only Folder Sync**: New `wifiOnly` option for folder sync configurations. When enabled, `FolderSyncWorker` checks the WiFi constraint before syncing, and `SyncManager` sets `NetworkType.UNMETERED`. A MaterialSwitch is available in the sync setup and edit dialogs, and the WiFi-Only status is displayed in the sync configuration overview.
- **SMB Port Support**: Custom SMB port can now be configured per connection in the connection model and repository.
- **Connection Cleanup**: New `closeConnections()` method in `SmbRepository` for explicit connection lifecycle management.
- **Testcontainers Integration**: Added Testcontainers support with a Samba container for realistic SMB integration testing in CI.
- **Comprehensive Test Suite**: New integration and unit tests for WiFi constraints, end-to-end sync workflows, transfer queue integration, error recovery, search functionality, and notification handling.
- Translations for directory selection and WiFi-Only strings in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- **Selection Subtitle**: Toolbar subtitle now shows the count of selected files and directories separately during multi-select mode.
- **Disk Space Check Refactoring**: Moved disk space check logic to `EnhancedFileUtils` for better separation of concerns.
- **Directory Download moved to TransferWorker**: Recursive directory download logic moved from `FileOperationsViewModel` into `TransferWorker`. A single `DOWNLOAD_DIRECTORY` placeholder is enqueued, and the worker resolves directory contents using its own SMB connection — avoiding dependency on the (possibly closed) UI-layer SMB session.
- **TransferWorker Work Policy**: Changed `ExistingWorkPolicy` from `REPLACE` to `KEEP` to prevent restarting an already running transfer worker when new transfers are enqueued.
- **Transfer Queue Scalability**: Transfer list query now uses `LIMIT 500` to prevent `CursorWindow` overflow on large queues. Status counts (Pending, Active, Completed, Failed, Total) are observed via separate lightweight `COUNT` queries for accurate stats display independent of the list limit.
- **Transfer Badge Performance**: `FileListController` now uses lightweight path-only DAO queries (`getActiveUploadPathsForConnection`, `getActiveDownloadPathsForConnection`) instead of loading full `PendingTransfer` objects for UI badge indicators.
- **TransferItemAdapter Cleanup**: Removed verbose `Log.v` debug logging from `DiffUtil` callbacks.
- **Test Infrastructure Overhaul**: Reworked `SmbTestHelper` and `SambaContainer`, updated and stabilized existing repository tests, and updated test documentation with the new test structure.

### Fixed
- **Disk Space Protection in TransferWorker**: Added comprehensive disk space checks before, during, and after transfers. The worker now stops immediately when disk space is insufficient instead of retrying endlessly, and returns `Result.failure()` when disk is full.
- **Disk Space Protection in FolderSyncWorker**: Added disk space checks before each sync config, before each file download, and periodically during downloads (every 10 MB). Sync aborts gracefully via `InsufficientDiskSpaceException` when disk space runs low.
- **SQLiteFullException Crash Prevention**: `SmartErrorHandler` now catches `SQLiteFullException` on WorkManager threads (caused by WorkManager internal DB operations when disk is full) and swallows them to prevent app crashes.
- **Robust DB Error Handling in TransferWorker**: Wrapped transfer status updates in try-catch to prevent secondary crashes when the database is full.
- **System Monitor Disk Info**: `SystemMonitorActivity` now displays internal and external storage usage with free/total space and a low disk space warning.
- **Sort Dialog Crash in Landscape Mode**: Fixed a `NullPointerException` crash when opening the sort dialog in landscape orientation. The landscape layout (`dialog_sort.xml`) was missing the `show_thumbnails_checkbox`, and `getDirectoriesFirst().getValue()` could return `null` causing an unboxing crash.
- **Upload Crash After ViewModel Cleared**: Fixed a `RejectedExecutionException` crash in `FileOperationsViewModel` when tasks were submitted to the background executor after the ViewModel had been cleared. All executor submissions now use a safe wrapper that catches rejected tasks gracefully.
- **Battery Dialog Crash**: Fixed a `BadTokenException` crash when showing the battery optimization dialog after the activity was already finishing or destroyed. Added lifecycle checks before displaying the dialog.
- **Unnecessary Refresh on Download**: Removed redundant file list refreshes after each completed download. Since downloads don't modify the remote directory, the per-file refresh was wasting resources — especially during batch downloads with many small files. Refreshes now only occur after uploads.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.3.0] - 2026-04-06

### Added
- **Thumbnail Support (NEW)**: Introduced a "Show thumbnails" option in the sort dialog. Thumbnails are managed by a new `ThumbnailManager` for efficient loading and display in the file list. To ensure best performance, this feature is disabled by default.
- **Improved Data Streaming**: Introduced `SmbInputStream` for more robust and efficient data reading from SMB shares.
- **Enhanced Share Discovery**: Significantly expanded list of common share names (now includes localized names for media, documents, and technical folders) and implemented parallel share discovery with 8 threads for faster results.
- **Dynamic Connection Feedback**: Share discovery in the "Add Connection" dialog now automatically triggers when updating username, password, or domain, providing immediate feedback.
- Translations for the new thumbnail option in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- **Folder Sync Optimization**: Improved performance and reliability of folder synchronization by implementing local file caching. This avoids expensive and potentially error-prone `findFile()` calls in the Storage Access Framework (SAF), which could previously cause duplicate file creations.
- **Performance Optimization**: `IntelligentCacheManager` now uses a pool of 4 threads (increased from 1) for concurrent operations.
- **Cache Reliability**: Added a mechanism to `IntelligentCacheManager` to prevent redundant disk writes for the same cache key in quick succession.
- **UI FAB Refactoring**: Reorganized the Floating Action Buttons (FAB) in the file browser for "Select All" and "Clear Selection" for better consistency.

### Fixed
- **Foreground Service Compliance**: `SmbBackgroundService` now calls `startForeground()` more reliably at every start to satisfy Android's strict 5-second contract for foreground services, preventing potential crashes.
- **File List Consistency**: Implemented an update ID mechanism in `FileAdapter` to prevent stale search or directory results from overwriting newer content during rapid navigation or searching.
- **Lifecycle Handling**: Improved lifecycle handling in `FileListViewModel` and `FileAdapter` to prevent potential memory leaks or inconsistent states during view updates.
- **UI Interaction**: Added missing "Cancel" buttons to sort and filter dialogs for better navigation control.
- **Layout Adjustments**: Fixed visibility and ordering of share discovery results in the connection dialog.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.2.0] - 2026-04-03

### Added
- **Sync Configuration Management on Main Screen**: Folder sync configurations are now displayed directly on the main screen with a dedicated list. Each configuration shows connection details, sync interval, and last sync time. A popup menu provides quick access to "Sync Now", "Edit", and "Remove" actions.
- **Live Sync Status**: The main screen observes WorkManager to display real-time sync running/idle status for each configuration, with automatic UI refresh when sync completes.
- **Sync Completion Feedback**: Snackbar notifications now inform the user whether a sync completed successfully, failed, or was interrupted and will be retried.
- **Multi-Select in Transfer Queue**: The Transfer Queue now supports multi-selection with "Select All", "Deselect All", and batch action FABs for managing multiple transfers at once.
- **Multi-Select in File Browser**: The File Browser gains a "Select All" FAB for quickly selecting all visible files during multi-selection mode.
- **Sync Configuration Editing**: Existing sync configurations can be updated in-place via the new edit option in the popup menu.
- **Persistent Transfer Queue Preferences**: Sort mode and "Hide completed" filter in the Transfer Queue are now persisted across sessions via SharedPreferences.
- New icons: `ic_menu_selectall`, `ic_menu_unselectall`, `ic_menu_more` for selection and overflow actions.
- Translations for all new strings in all 7 languages (EN, DE, ES, FR, NL, PL, ZH), including sync status messages (completed, failed, cancelled).

### Changed
- **Transfer Queue multi-select toggle**: Tapping a transfer item in multi-select mode now toggles its selection on and off, and multi-select mode exits automatically when the last item is deselected.
- **Shared text cache cleanup moved to TransferWorker**: Temporary files created by `ShareReceiverActivity` for text shares are now cleaned up after successful upload inside `TransferWorker`, instead of immediately at enqueue time in `FileOperationsController`. This ensures the source file remains available for retry if the upload fails.
- `SyncConfigAdapter` now resolves and displays human-readable local paths (from content URIs) and full server paths (e.g. `//server/share/path`) instead of raw URIs and relative remote paths.
- Sync action callbacks (`onSyncNowClick`, `onEditClick`, `onRemoveClick`) moved from `MainActivity` into `SyncConfigAdapter` for better separation of concerns.
- `SyncConfigAdapter` receives the list of `SmbConnection`s to build full server paths for display.
- Sync configuration item layout (`item_sync_config.xml`) redesigned to show local path and improved visual structure.
- `SyncConfig` model extended with transient `isRunning` flag for live UI status tracking.
- `SyncManager` now supports updating existing sync configurations via `updateSyncConfig()`.
- `PendingTransferDao` extended with additional query methods for batch operations.
- Transfer item layout updated with overflow "more options" button.
- Main activity layout updated to include sync configuration list section.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [2.1.0] - 2026-04-02

_First public release after 1.8.3. Versions 2.0.0–2.0.6 were internal development builds and were not published to Play Store or F-Droid._

### Added
- **Persistent Transfer Queue**: Uploads and downloads are now queued persistently and processed in the background via WorkManager. Transfers survive app kills and device restarts, with automatic resume from the last byte offset. Includes foreground notification with live progress, connection reuse, direct SAF→SMB streaming, and disk space checks.
- **Transfer Queue Activity**: New dedicated screen to view, sort, retry, cancel, and remove queued transfers. Supports batch actions, status filtering, sorting by name/date/status, and a "Hide completed" filter.
- **Individual transfer cancellation**: Users can cancel individual transfers without stopping the entire queue.
- **Background transfer progress**: Accurate byte-level progress display in notifications for uploads and downloads.
- **Background Search**: File search now runs in the background via WorkManager with live results appearing as they are found. Survives activity recreation.
- **Batch file deletion**: Multiple files can be deleted in a single SMB session, improving performance and avoiding oplock issues.
- **Multi-file overwrite dialog**: When uploading files that already exist, users can individually select which files to overwrite.
- **Async transport option**: New per-connection toggle for faster SMB transfers using async direct TCP transport.
- **Transfer status badges**: Files with active uploads or downloads display a transfer badge in the file browser.
- **Blocked actions during transfer**: Files currently being transferred cannot be edited or multi-selected, preventing conflicts.
- **Authentication before security settings**: Biometric/device authentication is now required before opening security settings if any auth setting is enabled.
- **Connection failure tracking**: The transfer worker skips unreachable connections for the remainder of a run, avoiding tight retry loops.
- Translations for all new strings in all 7 languages (EN, DE, ES, FR, NL, PL, ZH).

### Changed
- Uploads and downloads no longer block the UI with progress dialogs — they are enqueued and processed in the background.
- File search rewritten from blocking in-process execution to WorkManager-backed background search with Room persistence.
- Batch file deletion replaces one-by-one deletion for multi-file operations, with single directory refresh after completion.
- Unified user feedback: All messages now use Snackbar exclusively (Toast removed). Consistent color semantics: green = success, red = error, blue = informational.
- File-exists dialogs refactored to custom in-layout button views for better consistency.
- Layout improvements for long file names in file list and transfer queue items.

### Fixed
- **Database migration crash**: Databases now use `fallbackToDestructiveMigration` to prevent crashes on schema changes.
- **Cancelled transfer status**: Cancelled transfers are no longer overwritten with FAILED status.
- **Single-file delete verification**: Deletion is verified and retried if the file still exists due to SMB oplock delays.
- **Transfer integrity check**: File size comparisons now use actual file sizes instead of potentially stale database values.
- **Keyboard not dismissed on dialog close**: Fixed on devices where the keyboard reappeared after dismissing the rename dialog.
- **Folder upload overwrite selection**: Folder uploads now respect individual per-file overwrite selections.
- **Thread-safe date formatting** and **locale-independent sorting** in the transfer queue.

### Removed
- `FileUploadTask` class — upload logic is now handled by `TransferWorker`.
- `AdvancedNetworkOptimizer` class — network optimization is handled by the system `ConnectivityManager`.
- Toast-based user feedback — replaced entirely by Snackbar.
- Blocking progress dialogs for uploads and downloads.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

<details>
<summary>Internal development builds (2.0.0–2.0.6) — not published to Play Store or F-Droid</summary>

### [2.0.6] - 2026-04-02
- Added: Authentication before security settings, individual transfer cancellation, background transfer progress reporting.
- Fixed: Database migration crash, cancelled transfer status overwrite.

### [2.0.5] - 2026-04-01
- Added: Batch file deletion, "Hide completed" filter in Transfer Queue, connection failure tracking.
- Changed: Batch delete performance, layout improvements for long file names.
- Fixed: Single-file delete verification with retry.

### [2.0.4] - 2026-04-01
- Added: Transfer status badges in file browser, blocked actions during transfer.
- Changed: Unified Snackbar feedback, consistent color strategy.
- Removed: Toast completely removed.

### [2.0.3] - 2026-03-31
- Added: Async transport option, transfer throughput logging.
- Fixed: Keyboard not dismissed on dialog close, folder upload overwrite selection.
- Changed: File-exists dialogs refactored, AdvancedNetworkOptimizer removed.

### [2.0.2] - 2026-03-31
- Added: Multi-file overwrite dialog.
- Fixed: Transfer integrity check, thread-safe date formatting, locale-independent sorting.

### [2.0.1] - 2026-03-30
- Fixed: Polish locale lint error (MissingQuantity).

### [2.0.0] - 2026-03-30
- Added: Persistent Transfer Queue, Transfer Queue Activity, Background Search, transfer completion broadcast, duplicate upload detection.
- Changed: Uploads/downloads no longer block UI, SearchViewModel rewritten, FileOperationsController refactored.
- Removed: FileUploadTask, blocking progress dialogs, in-memory search.

</details>



## [1.8.3] - 2026-03-28
### Improved
- Transfer performance: Increased I/O buffer size from 8 KB to 64 KB for uploads and downloads.
- Upload progress reporting: Throttled progress updates to reduce UI overhead during large file transfers.

### Fixed
- Keyboard remains visible after renaming: On some devices (e.g., Amazon Fire Tablet), the soft keyboard reappeared after dismissing the rename dialog due to a race condition with pending focus events. Fixed by clearing focus on the edit text and adding a delayed secondary `hideKeyboard()` call (100ms) in the dialog's `OnDismissListener`.
- FAB buttons stuck in multi-selection state: After starting a batch download or delete via the floating action buttons, the selection UI (FAB icons, selection count) was not cleared. Added `clearSelection()` calls to both FAB click handlers to match the existing toolbar menu behavior.
- SAF folder picker missing "Use this folder" option: When reopening the folder picker for downloads, the previously used folder was shown but the "Use this folder" button was absent. Fixed by storing the last used download folder URI and setting `EXTRA_INITIAL_URI` on the picker intent. The stored URI is converted from a tree URI to a document URI via `DocumentsContract.buildDocumentUriUsingTree()`, which is required for the SAF picker to recognize the folder and offer the selection button.
- Duplicate progress dialogs: Prevented duplicate progress dialog creation when multiple operations start in quick succession by introducing a `dialogShowPending` guard flag.
- Upload/download state race condition: Fixed a race condition where the uploading/downloading LiveData could reflect a stale count by reading the AtomicInteger inside the posted Runnable instead of capturing a local snapshot.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.8.2] - 2026-03-28
### Added
- Timestamp preservation on download: Remote file timestamps are now preserved when downloading files, both for manual downloads and folder sync. New `TimestampUtils` utility class with `setLastModified()` for `java.io.File` and `trySetLastModified()` as SAF best-effort via `Files.setLastModifiedTime()` over `/proc/self/fd/`.
- Robust sync comparison logic: New `SyncComparator` class compares files using size + timestamp with configurable tolerance (default: 3 seconds), replacing strict timestamp comparison that caused unnecessary re-transfers.
- Sync metadata database: New Room database (`SyncDatabase`) with `FileSyncState` entity and `SyncStateStore` wrapper for tracking remote file metadata (size, timestamp, sync time). Enables reliable sync decisions independent of unreliable SAF filesystem timestamps.
- Storage capability detection: New `StorageCapabilityResolver` and `TimestampCapability` enum classify storage targets as `PRESERVE_SUPPORTED`, `BEST_EFFORT`, or `UNRELIABLE` based on URI scheme.
- Timestamp statistics in System Monitor: New section showing tracked files count, timestamp preservation success rate, and SAF file percentage.
- Sync action logging for timestamp operations: `SyncActionLog` and `TransferActionLog` extended with `TIMESTAMP_SET`, `TIMESTAMP_FAILED`, and `DELETED` actions with summary counting.
- Comprehensive `[TIMESTAMP]`-prefixed logging across all download and sync paths for diagnostics via Logcat filtering.
- DB cleanup: Sync state entries are automatically deleted when sync configurations are removed or when remote files no longer exist.

### Changed
- `FolderSyncWorker`: Both sync directions (`syncLocalToRemote`, `syncRemoteToLocal`) now use `SyncComparator` and `SyncStateStore` for comparison instead of direct timestamp comparison. DB state is checked first as a fast path before falling back to filesystem comparison.
- `FileOperations`: All three copy methods (`copySingleFileWithProgress`, `copyFileToUriAsync`, `copyFileToUri`) now attempt to preserve the source file's timestamp on the destination URI after copying.
- `SmbRepositoryImpl`: All download methods (`downloadFileWithRetry`, `downloadFileDirectly`, `downloadFileWithProgressCallback`) now read the remote timestamp and set it on the local file via `TimestampUtils.setLastModified()`.

### Fixed
- Timestamp lost during file copy: Downloaded files had the correct timestamp on the temp file but lost it when copied to the final destination URI. Now `trySetLastModified()` is called after every copy operation.
- Unnecessary re-uploads in bidirectional sync with SAF: When SAF couldn't preserve timestamps, the local file's timestamp differed from the remote, causing re-uploads on every sync. Fixed by using DB-stored metadata as the primary comparison source.
- Main thread database access crash: `SyncStateStore.deleteAllForRoot()` was called on the main thread when deleting sync configurations, causing `IllegalStateException`. Moved to background thread via `Executors.newSingleThreadExecutor()`.

### Known Limitations
- Setting the file timestamp on the device is not reliably possible for SAF (Storage Access Framework) destinations. Android's SAF API does not provide a `setLastModified()` method, and the best-effort workaround via `Files.setLastModifiedTime()` over `/proc/self/fd/` is blocked by `AccessDeniedException` on most devices (confirmed on GrapheneOS and stock Android). This is a platform limitation, not a bug. The app compensates by storing remote timestamps in a local metadata database (`SyncStateStore`), ensuring correct sync behavior regardless of the local file's timestamp.

### Dependencies
- Updated `androidx.room` from 2.7.1 to 2.8.4 (`room-runtime`, `room-compiler`, `room-testing`).

### Developer Notes
- `TimestampUtils`: New utility class in `util/` with `setLastModified(File, long)` for direct file timestamps and `trySetLastModified(Context, Uri, long)` for SAF best-effort via `/proc/self/fd/`. Includes `SmartErrorHandler` integration for repeated failures.
- `SyncComparator`: New class in `sync/` with `isSame()`, `isRemoteNewer()`, `isLocalNewer()` methods using configurable timestamp tolerance.
- `SyncStateStore`: High-level wrapper around `FileSyncStateDao` with logging and exception handling. Uses `SyncDatabase` Room singleton.
- `FileSyncState`: Room entity with `UNIQUE(root_uri, relative_path)` constraint. Fields: `remote_size`, `remote_last_modified`, `synced_at`, `timestamp_preserved`.
- `StorageCapabilityResolver`: Classifies URIs by storage type (file → SUPPORTED, external storage → BEST_EFFORT, other SAF → UNRELIABLE).
- `SystemMonitorActivity.getTimestampStatus()`: Queries `SyncDatabase` for timestamp statistics displayed in the monitor.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.8.1] - 2026-03-28
### Added
- "Manual only" sync interval option: Users can now disable periodic synchronization and trigger sync exclusively via "Sync now". New string resource `sync_interval_manual` added in all 7 supported languages (EN, DE, ES, FR, NL, PL, ZH).

### Fixed
- SMB timestamp preservation on upload: Original file timestamps are now correctly transferred to the remote file after both single-file and folder uploads. Previously, uploaded files showed the upload time instead of the original modification date.
- `STATUS_ACCESS_DENIED` when setting remote file timestamps: Changed AccessMask from `GENERIC_WRITE` to `FILE_READ_ATTRIBUTES + FILE_WRITE_ATTRIBUTES` in both `SmbRepositoryImpl` and `FolderSyncWorker`, resolving the `QueryInfo failed` error on NAS systems that don't grant `FILE_READ_ATTRIBUTES` via `GENERIC_WRITE`.
- SMB client configuration in `FolderSyncWorker`: The sync worker now uses the connection's encryption, signing, and dialect settings (via new `createSmbClient()` method) instead of an unconfigured default `SMBClient`.
- Temporary file timestamp loss during upload: When copying a file from a content URI to a temp file for upload, the original `lastModified` timestamp from `DocumentFile` is now preserved on the temp file, ensuring the correct timestamp is passed to `setRemoteFileLastModified()`.
- Manual sync swipe-kill resilience: "Sync now" operations now use Expedited Work with a Foreground Service notification, preventing Android from killing the sync when the app is swiped away. Added `foregroundServiceType="dataSync"` declaration for WorkManager's `SystemForegroundService` in `AndroidManifest.xml` to fix a `FATAL EXCEPTION` crash (`foregroundServiceType 0x00000001 is not a subset of 0x00000000`).

### Developer Notes
- `FolderSyncWorker.createSmbClient(SmbConnection)`: New method that mirrors `SmbRepositoryImpl.getClientFor()` to apply encryption, signing, and SMB dialect settings from the connection configuration.
- `SmbRepositoryImpl.setRemoteFileLastModified()`: New private method for setting remote file timestamps after upload, using `FILE_READ_ATTRIBUTES + FILE_WRITE_ATTRIBUTES` AccessMask.
- `FileOperations.getLastModifiedFromUri()`: New private method to extract the original last-modified timestamp from content URIs via `DocumentFile` or `DocumentsContract`.
- `SyncManager.addSyncConfig()` now accepts interval 0 (manual); `schedulePeriodicSync()` cancels periodic sync when all configs are manual.
- `FolderSyncWorker`: Skips configs with `intervalMinutes ≤ 0` during periodic sync execution.
- `FolderSyncWorker.getForegroundInfo()`: New method providing a `ForegroundInfo` with notification channel `FOLDER_SYNC_OPERATIONS` and `FOREGROUND_SERVICE_TYPE_DATA_SYNC`. Worker calls `setForegroundAsync()` at start of `doWork()` for both manual and periodic syncs.
- `SyncManager.triggerImmediateSync()`: Both overloads now use `setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)` for swipe-kill protection.
- `FolderSyncWorker.isStopped()` handling: Manual syncs return `Result.retry()` (job resumes after kill), periodic syncs return `Result.success()` (next scheduled run catches up).

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.8.0] - 2026-03-27
### Added
- Biometric and device credential authentication: New `BiometricAuthHelper` enables optional biometric or PIN/pattern authentication before accessing shares and revealing saved passwords. Configurable via a new Security Settings dialog (`dialog_security_settings.xml`) accessible from the main menu.
- Transfer Action Log (`TransferActionLog`): Persistent log of file transfer actions (cache hits, cache misses, downloads, uploads) stored in SharedPreferences for diagnostics and debugging.
- Swipe-kill recovery: Active file operations are now persisted to SharedPreferences before process termination. On next launch, a Snackbar informs the user that a previous operation was cancelled.
- Stale cache temp file cleanup: `SmbBackgroundService` automatically removes orphaned `download*.tmp` files older than 1 hour from the cache directory on startup.
- Smart cache validation: Downloads now check for existing cache files with matching size and timestamp, skipping redundant re-downloads (cache hit/miss logging via `TransferActionLog`).
- Remote file existence check before upload: Uploads now verify whether the file already exists on the server before starting the transfer, allowing the user to confirm or cancel.
- `getRemoteFileSize()` method in `SmbRepository` for querying remote file sizes.
- Staging progress callback (`StagingProgressCallback`) for URI-to-file copy operations with byte-level progress reporting.
- New unit tests: `FileOperationsViewModelCacheTest`, `TransferActionLogTest`, `TimestampPreservationTest`, `SwipeKillBehaviorTest`.
- Translations for all new security, swipe-kill recovery, and progress strings in all supported languages (DE, ES, FR, NL, PL, ZH).

### Changed
- Progress dialog is now deferred until the activity reaches RESUMED state, preventing crashes when the activity is not yet fully visible. Pending dialog requests are cancelled to avoid duplicates.
- Upload flow redesigned: Progress dialog is shown only after the remote existence check completes and the user confirms (or the file is new), providing clearer feedback.
- Byte-level progress formatting for both download and upload operations using `ProgressFormat`.
- "Finalizing" state added to `FileOperationsViewModel` to indicate post-transfer copy-to-destination phase in the UI.
- Gradle: `versionCode` bumped to 10800, `versionName` updated to 1.8.0.

### Fixed
- `ProgressFormat.Op.DOWNLOAD` label corrected.
- `BatteryOptimizationUtils` annotation fix.
- `DialogHelper` minor layout adjustment.
- Notification feature test updated for compatibility with new service behavior.

### Developer Notes
- `BiometricAuthHelper`: Wraps AndroidX Biometric API; checks availability via `BiometricManager` and triggers `BiometricPrompt` with `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`.
- `TransferActionLog`: SharedPreferences-backed circular log (max 200 entries) with timestamped action records and JSON serialization.
- `PreferencesManager`: New preference keys for security settings (`auth_required_for_access`, `auth_required_for_password_reveal`).
- `SmbBackgroundService.onCreate()`: Added `cleanupStaleCacheTempFiles()` call for orphaned temp file removal.
- `ProgressController`: Lifecycle-aware dialog deferral via `LifecycleEventObserver` to avoid `IllegalStateException` on early dialog show.
- `FileOperationsController`: Refactored upload and download flows with pre-checks, staging progress, and cancel support.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.7.0] - 2026-03-14

### Added
- Modernized all dialogs (Rename, Search, Sort, Progress, Sync Setup, Loading, Share) with Material Design 3 styling matching the Connection dialog: header with icon card, title and subtitle, MaterialCardView sections, and consistent 24dp padding.
- New custom layouts for Share dialogs (`dialog_share_upload.xml`, `dialog_share_needs_target.xml`, `dialog_upload_complete.xml`, `dialog_file_exists.xml`) with Material Design 3 header and card sections.
- New "Change folder" dialog (`dialog_change_folder.xml`) for Share workflow, displaying available connections as clickable Material cards (matching the Shares section in the Connection dialog).
- Night theme variant for `Theme.SambaLite.Dialog` to ensure correct text colors in Dark Mode.
- Translations for all new dialog subtitles and labels in all supported languages (DE, ES, FR, NL, PL, ZH).
- Automatic service shutdown: The background SMB service now stops automatically when all activities are closed and no file transfers are active, eliminating the need to manually stop the service.

### Changed
- Replaced CheckBox with MaterialSwitch in Search and Sort dialogs for a more modern appearance.
- Replaced ProgressBar with LinearProgressIndicator (Material Design 3) in the Progress dialog.

### Fixed
- Memory leak: `SmbBackgroundService$LocalBinder` (non-static inner class) held an implicit strong reference to the destroyed service, preventing garbage collection. Converted to a static class with `WeakReference`.

### Developer Notes
- `BackgroundSmbManager`: New `visibleActivityCount` (AtomicInteger) tracks visible activities. New `onActivityStarted()`/`onActivityStopped()` methods auto-stop the service when count reaches zero and no operations are active. Auto-stop check also added in `finishOperation()`.
- `MainActivity` and `FileBrowserActivity`: Added `onStart()`/`onStop()` lifecycle overrides to call the new activity tracking methods.
- `SmbBackgroundService.LocalBinder`: Converted from non-static inner class to `static` class with `WeakReference<SmbBackgroundService>`. Added `clearService()` called in `onDestroy()`.
- `BackgroundSmbManager.onServiceConnected()`: Updated to handle nullable return from `getService()`.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.6.0] - 2026-03-14

### Added
- Adaptive launcher icons for improved visual consistency across Android devices and launchers.
- `SharesDiffCallback` for efficient RecyclerView list updates when browsing SMB shares.
- GitHub Actions workflow for automated code quality checks (CI).
- New unit tests for caching, file utilities, diff callbacks, and progress formatting.
- Open files directly from SMB shares: New utility classes for file opening (`FileOpenHelper`), MIME type resolution (`MimeTypeUtils`), cache management (`OpenFileCacheManager`), and a custom `FileProvider` with `_data` column support for broad app compatibility.
- `downloadToCache` method in `FileOperationsViewModel` for managing open-file downloads and cache handling.
- Leave confirmation dialog when navigating away from the file browser during active file transfers.
- New unit tests for `MimeTypeUtils` and `OpenFileCacheManager` covering MIME type resolution, cache cleanup, and size-based eviction logic.
- Translations for leave confirmation and file open strings in all supported languages.
- FileProvider configuration (`file_paths.xml`) for external file sharing via content URIs.

### Changed
- Comprehensive `@NonNull` and `@Nullable` annotations added across the entire codebase (~40 classes) for improved null safety, API clarity, and `NullPointerException` prevention. Affected areas include ViewModels, controllers, adapters, repositories, utilities, cache classes, sync classes, Dagger components, and more.
- Enabled stricter lint checks with a new lint baseline for better code quality enforcement.
- Updated WorkManager dependencies to version 2.11.1.
- Removed unused resources, plurals, and obsolete strings; simplified layout attributes for dialogs.
- Refactored `SambaLiteApp` and utility classes for enhanced readability and formatting consistency.
- Removed redundant API-level checks in `BatteryOptimizationUtils`.
- Replaced `getMimeType` implementation in `FolderSyncWorker` with shared utility method from `MimeTypeUtils`.
- Prevented potential memory leaks in `DialogController` by replacing strong `Context` references with `WeakReference` and adding null checks.
- Made `instance` field volatile in `IntelligentCacheManager` to ensure thread-safe singleton access.
- Improved keyboard handling: New utility method for hiding keyboard in dialogs; dialogs now resize correctly with keyboard visibility.
- Added file transfer activity checks before finishing `FileBrowserActivity` and streamlined FAB visibility logic.
- Added default case handling in `SmartErrorHandler` switch statements for improved code clarity.
- Used UTF-8 charset explicitly in `hashString` method and simplified fallback hash calculation logic.
- Removed redundant code: unused `Locale` import and `getSubnetFromIp` method in `NetworkScanner`, unused `lastByteCount` field in `BandwidthMonitor`, redundant `if` checks in `DiscoveredServerAdapter` and `SharesAdapter`, unused `isLifecycleAtLeastStarted` method in `ProgressController`, redundant fallback cache key logic in `SearchViewModel`, unnecessary type checks in `SerializationValidator`.
- Suppressed lint warnings in `FileListCacheOperations`, `CacheMaintenanceManager`, `SmbBackgroundService`, `SmbRepositoryImpl`, `SearchCacheOperations`, and `ShareReceiverActivity` for future-use variables and non-API types.
- Open-file cache cleanup now runs on app start in `SambaLiteApp` initialization.
- Updated `AndroidManifest.xml`: Added FileProvider for external file sharing and handle configuration changes in `MainActivity`.

### Fixed
- `FileDiffCallback.areContentsTheSame` now compares timestamps correctly.
- Keyboard dismissal logic fixed in `MainActivity` dialogs.

### Developer Notes
- Lint baseline file added to track and gradually resolve pre-existing lint issues.
- `SharesDiffCallback`: New `DiffUtil.ItemCallback` implementation for `SmbFileItem` lists, enabling efficient partial RecyclerView updates.
- Null safety annotations applied systematically to: `FileBrowserUIState`, `FileListController`, `FileListViewModel`, `ConnectionAdapter`, `FileOperationCallbacks`, `FileSkippedException`, `FileUploadTask`, `InputController`, `LogUtils`, `PreferenceUtils`, `ProgressController`, `ProgressFormat`, `UIHelper`, `UserFeedbackProvider`, `ActivityResultController`, `DialogController`, `MemoryCacheStrategy`, `DiscoveredServerAdapter`, `SmbFileItem`, `LoadingIndicator`, `SearchCacheOperations`, `ShareReceiverViewModel`, `ShareReceiverActivity`, `SimplePerformanceMonitor`, `BatteryOptimizationUtils`, `SmartErrorHandler`, `CacheKeyGenerator`, `CacheExceptionHandler`, `SambaLiteApp`, Dagger components, `ViewModelFactory`, `ConnectionRepository`, `SmbRepository`, and related test classes.
- CI workflow: GitHub Actions pipeline for lint, unit tests, and build verification.
- `MimeTypeUtils`: Extracted shared MIME type resolution utility, used by both `FolderSyncWorker` and the new file open feature.
- `OpenFileCacheManager`: Size-based eviction cache for temporarily stored files opened from SMB shares.
- `DialogController`: Refactored to use `WeakReference<Context>` to prevent activity leak on configuration changes.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.5.2] - 2026-03-09

### Added
- Sync Activity Log: All sync actions (uploads, downloads, skips, errors, directory creations) are now recorded with timestamps and displayed in the System Monitor. Shows the 25 most recent entries (newest first) with a summary of total actions.

### Changed
- Improved MIME type detection for folder sync: Replaced hardcoded MIME type mapping (only 7 file types) with Android's `MimeTypeMap`, supporting all file types known to the platform. This prevents file extension corruption when downloading files with uncommon extensions (e.g. `.docx`, `.xlsx`, `.webp`, `.flac`) via the Storage Access Framework.

### Fixed
- System Monitor: Bottom content was partially obscured by the navigation bar. Added dynamic WindowInsets handling to ensure full scrollability.

### Developer Notes
- `FolderSyncWorker.getMimeType()`: Replaced manual if-chain with `MimeTypeMap.getSingleton().getMimeTypeFromExtension()`. Unknown extensions still fall back to `application/octet-stream`.
- New test class `FolderSyncWorkerGetMimeTypeTest` with 22 unit tests covering null, no extension, known types, uppercase, multiple dots, and unknown extensions (`.tqd`).
- Updated `docs/sync_user_guide.md` with new "Supported File Types" section and limitation note for uncommon file extensions.
- New class `SyncActionLog`: Persistent sync action log using SharedPreferences (FIFO, max 100 entries). Supports UPLOADED, DOWNLOADED, SKIPPED, CREATED_DIR, and ERROR actions with timestamps.
- `FolderSyncWorker`: Integrated `SyncActionLog` calls at all upload, download, skip, error, and directory creation points.
- `SystemMonitorActivity`: New `getSyncActivityLog()` section displaying the 25 most recent sync actions with summary counts. Added `ViewCompat.setOnApplyWindowInsetsListener` for dynamic bottom padding based on navigation bar height.
- `activity_system_monitor.xml`: Added `id` and `clipToPadding="false"` to `NestedScrollView` for proper WindowInsets handling.
- New test class `SyncActionLogTest` with 15 unit tests covering all action types, ordering, formatting, clear, and timestamp format.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.5.1] - 2026-03-08

### Added
- Hide hidden files/folders: New "Show hidden files/folders" toggle in the sort dialog. Files and folders starting with a dot (e.g. `.config`, `.cache`) are now hidden by default, reducing clutter when browsing Linux home directories or other locations with many dotfiles.
- The setting is persisted across app restarts and applies to both normal browsing and search results.
- Translations for the new option in all 7 languages (EN, DE, ES, FR, NL, PL, ZH).

### Fixed
- Sync icon was incorrectly shown on parent folders (e.g. "Podcasts") when only a deeper subfolder (e.g. "Podcasts/BundB") was configured for sync. Now only the actual sync-configured folder displays the sync icon.
- Local folder collision check for sync configurations: Prevents setting up sync on a local folder that is already synced, or is a parent/child of an already-synced folder. Supports Android Content-URIs with encoded path separators (`%2F`). Translations in all 7 languages.
- Memory leak: `FileBrowserUIState` (Dagger singleton) retained a reference to a destroyed `FileBrowserActivity` via `syncFolderDisplay` (TextView), causing a ~2 MB leak on every activity recreation (e.g. rotation).
- Navigation state lost on device rotation: Browsing a subfolder and rotating the device would reset the file browser to the root directory, because `FileBrowserState.setConnection()` cleared the current path on every activity restart.

### Developer Notes
- `PreferencesManager`: New `saveShowHiddenFiles()`/`getShowHiddenFiles()` methods with `show_hidden_files` SharedPreferences key (default: `false`).
- `FileBrowserState`: New `showHiddenFiles` field and `showHiddenFilesLiveData`, loaded from preferences on initialization.
- `FileListViewModel`: New `filterHiddenFiles()` method applied after sorting in all `loadFiles` paths (cache, server, force-refresh) and in search results. New `setShowHiddenFiles()` triggers cache invalidation and reload.
- `DialogController.showSortDialog()`: Wired `show_hidden_files_checkbox` to `FileListViewModel`.
- `dialog_sort.xml` (portrait + landscape): Added CheckBox for the new option.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.5.0] - 2026-03-07

### Added
- Continuous folder synchronization: Automatically sync a local folder with a remote SMB folder in the background using WorkManager.
- Sync directions: Local → Remote, Remote → Local, or Bidirectional with configurable intervals (15 min to 24 hours).
- Sync setup dialog accessible from the file browser menu, with folder picker, direction, interval, and remote path configuration.
- Manage sync configurations dialog: view, enable/disable, and delete sync configs.
- "Sync Now" button for triggering immediate one-time sync.
- "Newer Wins" conflict resolution strategy for bidirectional sync.
- Automatic cleanup of sync configurations when a connection is deleted.
- Translations for all sync strings in all 7 languages (EN, DE, ES, FR, NL, PL, ZH).
- Share text from other apps: When sharing text (ACTION_SEND with EXTRA_TEXT) from apps like Notes or Chrome, SambaLite now creates a temporary `.txt` file and uploads it to the last opened SMB folder. The filename is derived from EXTRA_SUBJECT (if available) with a timestamp suffix.
- Automatic cleanup of temporary shared-text files after successful upload staging.
- Quit button: Users can now stop the background service and close the app via a power icon in the toolbar or a "Stop" action in the foreground notification.
- Confirmation dialog when quitting with active operations: Shows the number of running transfers and lets the user choose to cancel them or continue.

### Changed
- Upgraded to JDK 21 (source/target compatibility, GitHub CI workflows).
- Updated Android Gradle Plugin from 8.10.1 to 8.12.0 and Gradle from 8.12 to 8.13.
- Updated dependencies: Kotlin 2.1.0 → 2.3.10, Activity 1.9.2 → 1.12.4, Core-KTX 1.16.0 → 1.17.0, Lifecycle 2.9.4 → 2.10.0, SwipeRefreshLayout 1.1.0 → 1.2.0, Dagger 2.57.2 → 2.59.2, BouncyCastle 1.79 → 1.83, Timber 4.7.1 → 5.0.1, Robolectric 4.16 → 4.16.1, Mockito 5.20.0 → 5.22.0.
- Raised compileSdk and targetSdk from 35 to 36.
- Streamlined welcome screen text: Removed redundant "tap the + button" hint from the welcome subtitle in all 7 languages (EN, DE, ES, FR, NL, PL, ZH). The FAB is self-explanatory.

### Fixed
- Fixed System Monitor button not working when inside a folder (FileBrowserActivity). The menu handler was missing; tapping the button had no effect outside the main screen.
- Fixed `BackgroundSmbManager.ensureServiceStartedAndBound()`: `bindService` now executes even when `startForegroundService` fails (fallback behavior).
- Fixed `BackgroundSmbManager.requestCancelAllOperations()`: Falls back to `bindService` with `ACTION_CANCEL` when `startForegroundService` fails.
- Fixed `SmartErrorHandler.setupGlobalErrorHandler()`: Resolved recursion bug where the previous `UncaughtExceptionHandler` was queried at runtime instead of being captured before replacement, causing a StackOverflow.
- Eliminated Mockito dynamic agent loading warning by attaching `byte-buddy-agent` as a `-javaagent` JVM argument.
- Resolved SLF4J "No providers found" warning by adding `slf4j-simple` test dependency.
- Suppressed Robolectric SDK 36 warning by pinning tests to SDK 34.
- Removed deprecated `Notification.priority` usage in tests; replaced with `NotificationChannel.getImportance()`.
- Suppressed unchecked cast warning in `LiveDataTestUtil`.
- Network scan dialog no longer dismisses when touching outside the dialog, preventing accidental scan resets during scanning or when viewing results.
- Add/Edit connection dialogs no longer dismiss when touching outside the dialog, preventing accidental data loss.
- Users must now explicitly use the Cancel button to dismiss dialogs, matching expected behavior.
- Quit/Stop button in the foreground notification now works correctly. Previously, the background service was automatically restarted after being stopped.
- Downloads and uploads after quit and reopen now work correctly. Previously, operations would queue indefinitely because the service binding was not properly restored.
- Foreground notification ("SMB Service Ready") is now consistently restored whenever any SMB operation is performed (download, upload, rename, delete, create folder, browse files). Previously, the notification would not reappear after being stopped until the app was fully restarted.
- Foreground notification now shows the current operation status (e.g. "Renaming: folder", "Downloading: file.txt", "Uploading: photo.jpg") during all file operations. Previously, the notification text remained static ("SMB Service Ready") while operations were running.

### Developer Notes
- New package `sync`: `SyncConfig`, `SyncDirection`, `SyncRepository` (SharedPreferences/JSON), `SyncManager` (WorkManager scheduling), `FolderSyncWorker` (recursive sync logic).
- DI: `AppModule` provides `SyncRepository` and `SyncManager`; `SyncManager` injected into `FileBrowserActivity` and `MainViewModel`.
- `MainViewModel.deleteConnection()` now calls `syncManager.removeConfigsForConnection()`.
- UI: `dialog_sync_setup.xml`, new menu entry `action_sync`, `DialogController` with `SyncSetupCallback`, `ActivityResultController` with sync folder picker.
- WorkManager: unique periodic work `sambalite_folder_sync`, `NetworkType.CONNECTED` constraint, exponential backoff.
- Tests: `SyncRepositoryTest` (16 tests), `SyncManagerTest` (14 tests).
- `ShareReceiverActivity`: Added `createTempTextFile()` for EXTRA_TEXT handling; files stored in `<cache>/shared_text/` with sanitized filenames.
- `FileOperationsController`: Added `cleanupSharedTextSourceFile()` to delete temp files after staging.
- Tests: `ShareReceiverActivityTest` (16 tests), `FileOperationsControllerCleanupTest` (4 tests).
- `robolectric.properties` created with `sdk=34` to avoid SDK 36/Java 21 mismatch warnings.
- Mockito agent is now attached statically via `doFirst` block in `unitTests.all` (Gradle).
- `SmbBackgroundService`: Added `ACTION_STOP` handling (cancels operations, stops foreground, stops self). Stop action shown in notification when idle. Added `stopRequested` flag to prevent service restart after explicit stop. `ACTION_STOP` now explicitly cancels all running futures, stops the watchdog, and calls `notificationManager.cancel()` to ensure the notification is removed.
- `BackgroundSmbManager`: Exposed `hasActiveOperations()`, `getActiveOperationCount()`, and `requestStopService()`. Added `stopRequested` flag; `onServiceDisconnected` no longer auto-restarts the service when a stop was requested. `requestStopService()` now unbinds the service before sending `ACTION_STOP`, so `stopSelf()` can take effect. Added `ensureServiceRunning()` to allow restoring the service after quit and reopen. The `stopRequested` flag is reset when the service is intentionally restarted via `ensureServiceStartedAndBound()`. On reconnect, the manager mirrors the service's `stopRequested` state. `requestStopService()` now also resets `bindingInProgress` to prevent the next `ensureServiceStartedAndBound()` from being blocked (since `unbindService()` does not trigger `onServiceDisconnected`). `ensureServiceRunning()` now handles the case where the service is still bound but was stopped via the notification: it sends a `startForegroundService` intent without re-binding, avoiding `bindingInProgress` deadlock.
- `FileListViewModel` and `FileOperationsViewModel`: Now receive `BackgroundSmbManager` via dependency injection. All SMB operations (loadFiles, downloadFile, downloadFolder, uploadFile, uploadFolderContents, createFolder, deleteFile, renameFile) call `ensureServiceRunning()` before execution, ensuring the foreground service and notification are always active during operations. All file operations in `FileOperationsViewModel` now call `startOperation()`/`finishOperation()` to update the foreground notification with the current operation status (e.g. "Renaming: folder", "Downloading: file.txt").
- `ShareReceiverViewModel`: Updated constructor to pass `BackgroundSmbManager` through to parent `FileOperationsViewModel`.
- `MainActivity`: Added `handleQuit()` with `MaterialAlertDialog` for active operations, `performQuit()` with `requestStopService()` + `finishAffinity()`. Quit icon (`ic_lock_power_off`) shown directly in toolbar. Calls `ensureServiceRunning()` in `onCreate()` to restore the foreground notification after quit and reopen.
- `menu_main.xml`: New `action_quit` menu item with `showAsAction="ifRoom"`.
- `MainActivity.java`: Added `setCanceledOnTouchOutside(false)` and `setCancelable(false)` to the network scan, add connection, and edit connection dialogs.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.3.2] - 2026-01-14

### Changed
- Improved button visibility in Scan and Connection dialogs for large font settings: buttons now use full-width vertical layout.
- Increased minimum height of Scan and Connection dialogs (400dp) for better usability on various display configurations.
- Streamlined welcome screen by removing redundant "Add Connection" button (FAB remains available).

### Fixed
- Buttons in Network Scan dialog were not visible with certain display and font settings.
- Buttons in Add/Edit Connection dialog were not visible with large font configurations.

### Developer Notes
- `dialog_network_scan.xml`: Wrapped in `NestedScrollView` with `fillViewport="true"` and `minHeight="400dp"`; button bar changed to vertical orientation with full-width buttons.
- `dialog_add_connection.xml`: Added `minHeight="400dp"` and `fillViewport="true"`; added custom vertical button bar with Save/Cancel buttons.
- `MainActivity.java`: Updated Add and Edit connection dialogs to use custom buttons instead of AlertDialog default buttons.
- `activity_main.xml`: Removed `welcome_add_button` from welcome card.

## [1.3.1] - 2025-10-19

### Added
- Multi-select for files with batch Download and Delete actions.

### Changed
- Reused existing progress UI and Cancel flow; hardened dialog lifecycle (reliable open/close on success, error, or cancel).
- Unified wording and internationalization: replaced hardcoded strings in controllers/viewmodels with resources; consistent labels and summaries.
- Cleanup of temporary files/folders across success, error, and cancel paths.
- Selection UX: long-press to enter selection mode, tap toggles items, toolbar shows selected count; contextual FAB icons in multi-select mode (Download, Delete).

### Developer Notes
- Controller-driven iteration without repository API changes; improved cancel propagation and progress reporting.
- Key components: FileOperationsController, FileOperationsViewModel, ProgressController, and string resources.

If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels

## [1.3.0] - 2025-10-08

### Added
- Per-connection security options in Add/Edit Connection: toggles to "Require encryption (SMB3)" and "Require signing".
- Translations for the new security options: de, es, fr, nl, pl, zh.

### Changed
- Use a per-connection SMB client configuration (encryption/signing) when needed instead of relying solely on a single global client.

### Fixed
- Connection failures to Samba shares with `smb encrypt = required` or signing requirements. The app now negotiates encrypted/signed sessions when configured per connection.

### Developer Notes
- SmbConnection: added boolean fields `encryptData` and `signingRequired` (persisted via ConnectionRepositoryImpl; defaults to false for existing entries).
- SmbRepositoryImpl: new `getClientFor(SmbConnection)` builds an `SmbConfig` with `withEncryptData(...)` and `withSigningRequired(...)` (fallback to `withSigningEnabled(...)` if needed) and uses it across search/list/withShare.
- UI: `dialog_add_connection.xml` adds security switches; MainActivity wires them for Add/Edit and Test Connection.

## [1.2.10] - 2025-10-06

### Added
- Chinese translation (zh).

## [1.2.9] - 2025-10-01

### Developer Notes

Code cleanup, no functional changes

## [1.2.8] - 2025-09-17

### Improvements
- Share intent: More reliable multi-file uploads. The previous absolute 60-second timeout for entire batches has been removed. Instead, a per-file inactivity watchdog (reset by progress) is used. Long uploads will no longer be aborted prematurely.
- Google Photos (Share): More robust URI handling. For URIs with the authority `com.google.android.apps.photos` we no longer call `takePersistableUriPermission()`; we rely on the temporary read grant from the intent and still perform best-effort self grants. This reduces log warnings and makes starting uploads more reliable.

### Fixed
- Premature cancellation after ~60s when the first shared file is large in the share workflow.

### Developer Notes
- `SmbBackgroundService.executeSmbOperation`: removed absolute batch timeout; only the inactivity watchdog remains.
- `FileBrowserActivity.checkAndHandleShareUpload`: skip persistable permissions for Google Photos URIs.

## [1.2.7] - 2025-09-13

### Added
- Share handoff to FileBrowserActivity: Share uploads are now executed in the main file browser, showing the regular consolidated transfer dialog with a working Cancel action.
- Batch upload for multiple shared files: New FileOperationsController.handleMultipleFileUploads(...) processes shared URIs sequentially inside one background operation, providing a single, smooth progress surface.
- URI permission handover: Self‑grant and persistable read permissions for shared URIs, and ClipData propagation with FLAG_GRANT_READ_URI_PERMISSION during the handoff to ensure reliable staging.

### Changed
- ShareReceiverActivity simplified: No in‑activity uploads or progress UI. It now only parses the share intent, asks for confirmation, hands off to FileBrowserActivity, and finishes.
- Unified progress lifecycle: ProgressController lazily opens the transfer dialog only when the activity is RESUMED, and FileOperationsViewModel emits a single TransferProgress stream for both uploads and downloads.
- FileBrowserActivity notification deep‑links: Opening from upload notifications now immediately shows the regular transfer dialog and navigates to the target path.

### Fixed
- Background continuity: Share uploads are no longer canceled when the Share activity goes to background/destroys; onDestroy no longer aborts transfers.
- Window leaks prevented: Added robust lifecycle gating (RESUMED checks and re‑checks on the UI thread) to avoid android.view.WindowLeaked when activities background during dialog creation.
- Recents duplication: FileBrowserActivity launchMode set to singleTask and ShareReceiverActivity excluded from Recents; prevents multiple app cards when sharing.
- Multi‑file reliability: All shared items are now uploaded; replaced parallel fire‑and‑forget starts with sequenced batch processing guarded by latches.
- Permission Denial during staging: Mitigated by proactively granting/taking persistable URI permissions and passing ClipData across the handoff.

### Developer Notes
- BackgroundSmbManager/SmbBackgroundService continues uploads in the background; UI dialogs are restored when the app returns to foreground.
- ProgressController auto‑opens the transfer dialog upon receiving progress while the activity is RESUMED; otherwise it defers UI until safe.


## [1.2.6] - 2025-09-05

### Fixed
- **Foreground-Service Timeout (API 35/36):** Implemented `onTimeout(...)` to cleanly stop the foreground service on system timeout (releases wakelock, cancels running jobs, calls `stopForeground(STOP_FOREGROUND_REMOVE)` and `stopSelf()`), preventing `RemoteServiceException$ForegroundServiceDidNotStopInTimeException`.
- **Start Not Allowed (API 31+):** Guarded `startForeground(...)` with runtime-safe handling for `ForegroundServiceStartNotAllowedException` (detected by class name on API ≥ 31). The service now exits with `START_NOT_STICKY` instead of crashing when the `dataSync` budget is exhausted.

### Changed
- **Startup Robustness:** If `startForeground(...)` fails for any reason, the service no longer continues running without foreground state; it stops itself deterministically.
- **Cancellation Path:** `cancelAllOperations(...)` now reliably tears down background work and watchdogs so the service can shut down promptly when idle or on timeout.

### Developer Notes
- No change to `minSdk`. All new behaviors are gated by SDK checks (API 31+, API 35+).

## [1.2.5] - 2025-08-30

### Added
- Unified transfer pipeline (upload/download) with `isUploading`, `isDownloading`, `isAnyOperationActive`, and replayable `TransferProgress`.
- Cancel actions wired to UI (`cancelUpload()`, `cancelDownload()`).
- Search flow runs in background with cancellable progress dialog.
- Folder upload (SAF): recursive scan, structure creation, overwrite prompts, multi-file progress, cleanup.
- Edge-to-edge display via `androidx.activity` **EdgeToEdge** helper: borderless layout under system bars, backward-compatible, no deprecated flags.

### Changed
- Transfer dialog lifecycle now driven by `FileOperationsViewModel` (`isAnyOperationActive` + `getTransferProgress()`).
- Kept `fileOperationsController.setProgressCallback(progressController)` for user feedback (info/success/error & overwrite dialog), not for dialog lifecycle.
- Smoother progress: throttled updates, monotonic percentages, accurate byte-based calc, and a “finalizing” phase for local SAF copy.

### Fixed
- Prevented window leaks by closing dialogs in `onDestroy()`.
- Safe UI access checks in `ProgressController`.
- In empty folders, **Upload** and **Create Folder** FABs are shown again (explicitly visible when a directory has no items).

### Removed
- `ServiceController` (responsibilities moved into `BackgroundSmbManager`).

## [1.2.4] - 2025-08-18

The ServiceController was successfully removed in favor of direct usage of BackgroundSmbManager in FileBrowserActivity, maintaining all necessary functionality such as setting the search context and executing background operations. All changes were implemented, built, and tests verified successfully. The solution has been submitted.
The connection resolution for uploads was improved by storing and using a stable connection ID alongside the folder path, instead of relying on the connection name, which can change. This change resolved the issue of uploads failing when the connection name was changed, and the project now builds successfully without errors. The implementation was finalized and is ready for submission.
The Back functionality in the file browser was updated to navigate up one folder level instead of immediately returning to the Connections view, only leading to Connections when at the topmost folder. The implementation was validated with a successful build. No errors were encountered during the modification process.
Fix: Upload path normalization no longer duplicates the share name. A thread-local active share name is set during SMB operations and getPathWithoutShare strips it reliably (case-insensitive), preventing paths like \\server\share\share\file and fixing STATUS_OBJECT_PATH_NOT_FOUND during uploads. Built successfully.
Search caching was improved to handle server-side file changes by removing cache entries only when necessary and managing search state upon connection changes. A generation token was introduced to prevent stale updates after cancellations. All changes were verified, and there were no errors reported during testing.

### Added
- File browser: Floating action buttons now automatically hide when scrolling down and reappear when scrolling up or at the top of the list, providing more screen space while browsing files.
- Back from search results: Pressing BACK while viewing search results exits search mode and returns to the exact folder where the search was started. Works for both toolbar back and system back; also cancels any in-flight search safely.

### Changed
- Search caching: Introduced stale-while-revalidate with throttled background revalidation (per key, ≥2 min interval). Cached results show immediately; a background refresh updates the cache/UI if the server-side content changed.
- Search robustness: Added a generation token to prevent stale UI updates after cancellations or context switches; isolated searches by connection to avoid cross-connection leakage of results.
- Removed deprecated Android APIs and suppressions across the app:
  - Replaced legacy system UI flags (SYSTEM_UI_FLAG_*) with WindowCompat edge-to-edge configuration.
  - Migrated deprecated network APIs (NetworkInfo, WifiManager.getConnectionInfo) to ConnectivityManager with LinkProperties/NetworkCapabilities in NetworkScanner.
  - Updated parcelable retrieval to type-safe getParcelableExtra(key, Class) on Android 13+ with IntentCompat fallbacks for older versions.
- Modernized Gradle configuration for AGP 8.10.x:
  - Switched from deprecated lintOptions { } to lint { } DSL and consolidated disabled checks.
  - Switched from minSdkVersion to minSdk in defaultConfig.
- General deprecation cleanup: removed remaining @SuppressWarnings("deprecation") and aligned code with current Android SDK recommendations.
- Notifications: Operation notifications for Search, Upload, and Download remain tappable but no longer show a Cancel action button.

### Fixed
- Tapping an operation notification (Search/Upload/Download) now opens the correct screen and dialog, even if the file browser is already running (added proper PendingIntent and onNewIntent handling). Additionally set FileBrowserActivity launchMode to singleTop and added CLEAR_TOP | SINGLE_TOP flags to notification intents to prevent activity recreation that previously canceled running searches.
- Immediate notification refresh on operation context changes prevents stale tap targets (e.g., after a search followed by a large download, tapping now opens the Download dialog instead of the Search dialog).
- After cancelling a search and starting a download, tapping the notification no longer opens the Search dialog. The service now derives and updates the notification deep-link context at operation start (Search/Upload/Download), ensuring the tap target is always correct immediately.
- Tapping a download/upload/search notification no longer cancels the running operation: the generic fallback intent now brings FileBrowserActivity to front instead of launching MainActivity, avoiding Activity finish and unintended cancellation.
- Search robustness during transfers: If a search refresh times out because another operation (upload/download) is running, existing search results are preserved and the UI is not cleared to 0 items.
- Back from cached search results: Pressing BACK now exits search mode and returns to the starting folder even when results came from cache (previously the UI could stay on search results and required repeated presses).
- Prevented stale or post-cancel search results from overwriting the UI by guarding updates with the generation token.
- Ensured cached search results are only applied if still current; background revalidation updates them when server-side changes are detected.

> Developer note: These changes eliminate deprecation warnings on current toolchains (Java 17, AGP 8.10.1) and improve forward compatibility without altering app behavior.

## [1.2.3] - 2025-08-13

### Added
- **Finalization service bridge:** Status updates during the local SAF finalization step (e.g., “Finalizing…”, “scanning files”, “copying …”, “done”) are now mirrored to the foreground service notification.
- **Multi-file progress to service:** The controller propagates per-file and byte progress to the service via `MultiFileProgressCallback` where available (single file upload staging and folder-contents upload).
- **Upload staging feedback:** During single-file uploads, the “staging/preparing” step (URI → temp file) now reports progress both in the UI and in the service notification.

### Changed
- **BackgroundSmbManager API:** Simplified `executeMultiFileOperation(String id, String name, MultiFileOperation<T> op)` (removed the `totalFiles` parameter). All controller call sites updated accordingly.
- **Controller → Notification mirroring:** The controller now forwards progress text from finalization phases to the foreground service (e.g., via `cb.updateProgress(...)` in wrapped callbacks), keeping notifications live while local copies run.
- **Callback wrapping with latches:** The controller wraps operation callbacks with a `CountDownLatch` to keep the service operation alive until the real completion callback fires (prevents premature notification completion).
- **Single-file upload staging:** Improved error and resource handling during temp-file staging; temp files are reliably cleaned up and the service is informed on failure/success.
- **Progress UX smoothing:** SMB phase is clamped to `100 - FINALIZE_WINDOW_PCT`, with the finalization phase using the remaining window for steadier overall percentages across UI and notification.
- **FileOperations throughput & accuracy:** Increased I/O buffer to 64 KB, added a pre-scan (file/byte totals) and consolidated status lines (`"Copying X/Y – name • n% (bytes)"`) for more realistic overall percentages.
- **FileOperationsController:** Moved finalization steps for downloads (both folders and single files) to asynchronous execution.
- **FileOperations:** Introduced `copyFolderAsync(...)` and enhanced `copyFileToUri(...)` with buffered streams; local SAF copies now run non-blocking and report progress.

### Fixed
- **ANR During Large Folder Copies:** Resolved an issue where synchronous copying of folders/files on the main thread could cause the app to freeze.
- **Folder Download Finalization:** The final copy step into the selected SAF destination folder now runs fully in the background, even with deeply nested directory structures.
- **Large File Download Finalization:** Copying of large single files into SAF destinations no longer blocks the user interface.
- **UI Responsiveness:** Significantly improved app responsiveness during and after long-running file operations.
- **Build & API mismatches:** Updated all controller invocations to the new `executeMultiFileOperation` signature.
- **Inner-class captures:** Resolved “local variables must be final or effectively final” issues (e.g., by capturing `finalTempFile` in wrapped callbacks).
- **Robust error propagation:** Staging errors (e.g., `copyUriToFile`) are surfaced to the service and close the operation cleanly with a failure notification.

> **Note:** Local SAF copies now have a cancellation hook in `FileOperations.Callback#isCancelled()`. Wiring a cancel token from the UI into these callbacks (to abort mid-copy) is prepared and can be completed in a follow-up release.

## [1.2.2] - 2025-08-09

### Fixed
- **Folder Download Freeze at 100%**: Resolved an issue where downloading a folder could cause the app to freeze at 100% progress, leaving an empty folder.
- **Upload/Download Finalization**: Ensured proper cleanup and finalization of background file operations to prevent incomplete transfers.
- **Service Binding Reliability**: Improved lifecycle-aware binding/unbinding of the background service to avoid stale connections and missed progress updates.
- **Thread Safety & Callbacks**: Guaranteed main-thread execution for UI callbacks and improved cancellation handling for long-running operations.
- **Notification Permission Flow**: Fixed incorrect ordering of runtime permission checks and settings redirection to ensure proper display of system permission prompts and rationale before opening app settings.

### Changed
- **SmbBackgroundService**: Enhanced operation lifecycle handling with safe cancellation and reliable finalization of transfers.
- **FileOperationsController**: Decoupled from direct service dependencies, improved thread-safety, and ensured completion callbacks for all operations.
- **ServiceController**: Strengthened service connection handling with lifecycle awareness to maintain stability.
- **FileOperationsViewModel**: Improved UI update safety and executor shutdown during cleanup.
- **FileBrowserActivity**: Adjusted integration with `ServiceController` to maintain correct service binding and progress updates.
- **Permission Request Logic**: Reworked notification permission request flow to prioritize system prompts, show rationale on repeated denials, and only offer settings navigation when necessary.

## [1.2.1] - 2025-08-03

### Added
- **Multi-language Support**: Added localization for Polish, Spanish, Dutch, and French
- **Enhanced Sharing**: Improved sharing functionality for devices with Android 11 (API 30) and higher

### Changed
- **Internationalization**: Optimized app resources for international users
- **Sharing Mechanism**: Updated sharing implementation for better compatibility with newer Android versions

## [1.2.0] - 2025-07-20

### Added
- **Enhanced Folder Operations**: Improved handling of folder uploads and downloads with better progress tracking
- **Background Service Integration**: New dedicated service for handling long-running operations
- **Lifecycle-Aware Components**: Better handling of Android lifecycle events to prevent memory leaks
- **Improved Progress Reporting**: More detailed progress information for all file operations

### Changed
- **Major Architecture Refactoring**: Completely restructured codebase following MVVM best practices
  - Split monolithic ViewModels into specialized components (FileListViewModel, FileOperationsViewModel)
  - Extracted UI logic into dedicated controllers (FileOperationsController, ServiceController, ProgressController)
  - Reduced class complexity and improved separation of concerns
- **Enhanced Error Handling**: More robust error recovery mechanisms for network operations
- **Improved Thread Safety**: Better handling of concurrent operations and background tasks
- **UI Responsiveness**: Smoother UI experience during long-running operations

### Fixed
- **Memory Leaks**: Resolved issues with resource management during file operations
- **Cancellation Handling**: Improved cleanup when operations are cancelled
- **Error Reporting**: More descriptive error messages for troubleshooting
- **Edge Cases**: Better handling of special characters in filenames and large folder structures

## [1.1.1] - 2025-07-17

### Fixed
- **Search Hanging**: App no longer hangs when moved to background during search operations
- **Background Operations**: Search operations now automatically cancel when app goes to background
- **Thread Safety**: Added timeout protection to prevent infinite waiting during SMB operations

### Changed
- **Build System**: Centralized version management
- **F-Droid Compatibility**: Maintained compatibility with F-Droid automated builds
- **Developer Experience**: Version updates now require changes in only one file

## [1.1.0] - 2025-07-16

### Added
- **Folder Upload/Download**: Transfer entire folders using ZIP compression
- **Network Discovery**: Automatic scanning for SMB servers on your local network
- **Multi-file Operations**: Select and transfer multiple files with progress tracking
- **Background Transfers**: Large file operations continue in the background
- **Enhanced Search**: Improved search with progress indicator and cancel option

### Changed
- **New Design**: Complete Material Design 3 update with app logo colors
- **Simplified UI**: Removed long-press actions - all options now accessible via menu buttons
- **Better Performance**: Smaller app size and faster file operations
- **Improved Stability**: Better error handling and connection reliability

### Fixed
- Fixed duplicate error messages during network scanning
- Improved keyboard handling in dialogs
- Better progress indication for long-running operations
- Enhanced connection timeout handling

## [1.0.2] - 2025-07-05

### Added
- Support for guest authentication when connecting with empty credentials

## [1.0.1] - 2025-07-04

### Added

Improved reproducibility for F-Droid

## [1.0.0] - 2025-07-02

### Added
- Initial project setup
- Basic MVVM architecture with Dagger 2 for dependency injection
- SMB connection management with secure credential storage
- File browsing functionality
- File operations (download, upload, delete, rename)
- Connection testing
- Wildcard search support (using * and ? characters)
- Ability to cancel ongoing searches

## [0.1.0] - 2025-06-28

### Added
- Initial project structure
- Core architecture and dependencies
- Basic UI components
- SMB client implementation using SMBJ
- Secure credential storage using EncryptedSharedPreferences



---
Note for releases: Please append a short support line at the end of each release entry:
If you like this update, support SambaLite here: https://ko-fi.com/egdels • https://www.paypal.com/paypalme/egdels
