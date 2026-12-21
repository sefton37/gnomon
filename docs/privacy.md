# Gnomon privacy

Status: draft. This is the privacy text for the first three phases (P1, P2 learned ranking, and P3a chat and memory). It is not a legal document and it will be revised before the Play listing.

## The short version

Gnomon reads your notifications on your device to decide which ones need you. It does not send them or share them, and it stores none of their text. Six things are kept on the phone: your era (the look of the home screen), your home layout (the pinned apps and folders you arranged), your place if you choose one (a city you pick so the sun and moon are drawn where you are), what Gnomon learned from your taps, as ratings and counts, your chat memory if you chat, and a small diagnostics log (event codes and numbers, and one crash record, for seven days, so a bug can be found). The learned file and the chat memory are encrypted, excluded from backup and never leave the phone. Reset learning wipes the learned file, and What Gnomon knows lets you forget any part of the chat memory or all of it. Chat runs on this phone with a small open model; it needs no network, and the release app has no INTERNET permission. The release app has no INTERNET permission, so it cannot send anything off the phone even if it wanted to, and it has no location permission.

## What Gnomon reads

- **Notifications.** Only after you turn on Notification access for Gnomon. Gnomon reads the app, the channel, the category, the importance and a few flags of each active notification, on your device, to rank them. Ranking never reads the title or the text; they are shown on your screen so you can see what each item is. Gnomon does not dismiss, change or reply to them.
- **Your app list and icons.** To fill the app drawer and show each app's own icon, using Android's launcher query and the launcher API. Neither needs a permission, and Gnomon does not request permission to see every installed package. Icons are read on the phone and held in memory only.

## What Gnomon keeps

Notification text is never stored: it lives in memory while the app is running and is gone when it stops. Gnomon keeps no history of your notifications, and no log ever holds notification, chat or memory text. Gnomon keeps six things, and a seventh only if you turn on reach (below). The first is your era, the look you picked for the home screen (for example "90s 16-BIT"), in a private settings file on the phone that is not backed up. The second is your home layout: the package names of the apps you pinned, the cell each one sits in and the folder names you typed. It is kept in the same private settings file, so it is not backed up (a new phone starts with an empty pinned page), it never leaves the phone, and it holds no notification text. The third is your place, and only if you choose one on the PLACE screen: the name of the city you picked and its coordinates rounded to 0.01 degree (about a kilometre), in the same private settings file, never logged and never sent. If you pick nothing, nothing is stored: the sun and moon are drawn for a representative point of your phone's time zone, which is read from Android when the screen is drawn and is not remembered by Gnomon. Gnomon asks for no location permission and never asks the phone where it is. The stored settings (your era, your home layout and your place) are all in that one file, and uninstalling Gnomon removes it. The fourth is what Gnomon learned from your taps: ratings and counts, keyed by the app, the notification channel and a salted hash of the sender (the salt is random and belongs to this install). It holds no title, no body, no message text and no name. The file sits in the app's no-backup folder, so it is excluded from backup, and it is encrypted with a key held in the Android Keystore. It never leaves the phone. "What Gnomon learned" in the app drawer lists what it holds, with an undo for each line, and Reset learning deletes the file. The fifth is your chat memory, described in its own section below. The sixth is the diagnostics log and the crash record, described in the Diagnostics section below. Whether Gnomon is your home app, and whether Notification access is on, are read from Android each time and are not remembered by Gnomon.

## Chat and memory

Chat is on this phone. A small open-weight language model (Qwen3, Apache-2.0) runs here, through llama.cpp, and nothing you type is sent anywhere: the release app has no INTERNET permission, so it could not send it if it tried.

Gnomon keeps two things for chat, in one encrypted file in the app's no-backup folder. The first is your chats: each message you send and each answer, with its date, so Gnomon can recall what you said on another day and show you where it came from. The second is your core profile: up to 40 short facts that you added yourself, by tapping Remember under a message or by typing one. The model never adds a fact on its own. The file is encrypted with SQLCipher, and its key is wrapped by a key that never leaves the Android Keystore. It never leaves the phone and is excluded from backup.

Notification text never enters a chat and is never stored: when you ask about held-back notifications, chat answers from the count the home screen shows. Chat does not read your calendar and says so if asked. The time and the date it tells you are read from the phone's own clock.

What Gnomon knows, opened from chat, lists every fact with where it came from, lets you edit or forget each one, lists your saved chats with a forget for each message and each chat, and has Forget everything, which erases the file and the key that opens it. After a forget, the file is rewritten so the removed text is not left behind. Chat shows no streaks and sends no notifications.

The model file comes with the app from the store (an install-time asset pack) and is copied once into the app's own storage; it asks for no permission and no download.

## Diagnostics and Report a problem

Gnomon keeps a small diagnostics log on the phone so that a bug can be found. It holds event codes and numbers, never text: a fixed list of events (the app started, the notification listener was bound or let go, an era was picked, the system recorded an exit, a crash was recorded) with up to two numbers for each. There is no field in which a string can be written, so no notification, chat or memory text can reach it, and the build checks that. The log keeps at most 300 events and 24 KB, and drops anything older than seven days.

A crash writes one crash record, replaced by the next crash and dropped after seven days: the Gnomon and Android versions, the device model, the era and sky phase on screen, and a stack trace made of class names, method names and line numbers. Every error message is removed before the record is written, because the message is where text from your screen could hide, and any frame that is not Gnomon's own code or the Android and Kotlin libraries is replaced by a marker. On Android 11 and newer, Gnomon also reads the system's own exit history for Gnomon (a crash, a not-responding stop, low memory) and logs the reason as a number; it never reads the system's description text.

Both files sit in the app's no-backup folder: they are not backed up, they are not part of a device transfer, and they never leave the phone by themselves. Clearing Gnomon's storage in Android settings or uninstalling Gnomon removes them. There is no button in Gnomon to clear them.

Gnomon health, opened from the app drawer, shows what the app is doing now (whether the listener is bound, whether Gnomon is the home app, the chat model line, how much space Gnomon uses, the last crash and the recent events in words). Report a problem, opened from there, shows the full report as plain text first. After you have read it you can choose Share, which hands that exact text to the app you pick on the system share sheet, or GitHub, which opens your browser at a prefilled new-issue page that holds a shorter copy of the report in its link; nothing is submitted until you press Submit on GitHub. Gnomon sends nothing; the app you choose sends this. The report holds no notification, chat or memory text.

## Locking, wiping and what Gnomon cannot protect

Gnomon assumes other apps on your phone may be hostile and that the phone may be lost. The Security screen, opened from the app drawer, says what it can and cannot do.

- **The chat memory sits behind your phone lock.** The key that opens it is bound to your screen lock and works for at most 30 seconds after you confirm it. The memory locks again when you press Lock now, after a minute without use, and when the screen turns off. A phone with no screen lock cannot hold such a key; Security says so.
- **Lock now** closes the chat memory at once and forgets the key it was opened with.
- **Wipe everything** deletes what Gnomon learned, the chat memory and its keys, your home layout, your era and place, the diagnostics files and every key Gnomon made in the Android Keystore, then restarts Gnomon. It asks you to confirm on screen and then asks for your phone lock before it does anything, so a stray or covered tap cannot do it.
- **Screens that show private things** (Security, Learned, the chat, What Gnomon knows and Health) block screenshots, screen recording and the recent-apps preview, and ignore a tap made while another app's window covers them. The home screen shows what the notification shade already shows, so it is not blocked.
- **A saved-contact label is earned, not claimed.** A notification can name any contact link it likes, so Gnomon trusts one only when your own contacts confirm it. Gnomon asks for no contacts permission, so today no sender is labelled a saved contact.
- **Nothing is copied.** Gnomon never uses the clipboard.

What Gnomon cannot stop: on a phone that is rooted or already taken over, other software can read Gnomon while it runs, capture the screen and tap for you. An accessibility service, which you may have switched on for a good reason, can read every screen; Security lists the ones that are on. A keyboard you installed sees what you type. Encryption protects a stolen copy of the files or a backup, not a phone that is already compromised. Without the internet Gnomon cannot ask Google whether the phone is trustworthy; the posture lines on Security are hints and never stop Gnomon from working.

## The phone button

The PHONE button opens the phone's own system dialer with no number. Gnomon never places a call, and it asks for no permission to open the dialer. It does not read your contacts or your call log, does not know who you call, and stores nothing about it: the dialer keeps its own favourites and recents, and Gnomon does not see them.

## Your language and clock settings

Your language is held by Android, not by Gnomon: on Android 13 and later you pick it under Settings, System, Languages, App languages, and on older versions Gnomon follows the system language. Gnomon also reads your phone's 12 or 24 hour setting and text size when it draws the screen. It does not store any of these, and reading them needs no permission.

## Reach (usage access, opt-in)

Reach is off until you turn it on. It needs two separate yeses: you grant usage access to Gnomon in Android's own settings (the PACKAGE_USAGE_STATS permission, which Android only lets you give there), and you turn reach on in Gnomon. With either one missing, or revoked later, Gnomon reads nothing; it checks again every time.

When it is on, Gnomon counts for each app and each day how many times you opened it and for how many minutes it was in front. Those two numbers and the app's package name are all that is kept, for the last 28 days only (older days are deleted at the next sync): no time of day, no title, no screen content, and nothing from before you turned it on. The counts are encrypted, excluded from backup and never leave the phone. Gnomon shows them back, for the latest day with any, as plain counts and durations in the Reach section of the Security screen, without judgement, goals or streaks, and sends no notification and shows no badge about them. Gnomon reads usage events when you open it, so nothing runs in the background. Android reports one open and one close per window, so a visit spanning several windows of one app is counted once and may be a little short. Quiet suggestions (a contact you open often, an event that recurs weekly) are claims only, kept in their own encrypted file and dropped after seven days. They are written only by THE PLAY's own sources and shown only in THE PLAY's staging banner, never in the Security screen, never as a notification or a badge. Neither the banner (THE PLAY) nor a contact or calendar source is part of this build, so Gnomon makes and shows no suggestions yet; Android's usage access cannot say which contact was opened. This is a recorded scope waiver of the spec's discovery surface, to be closed when THE PLAY lands.

Turning reach off, or Forget, deletes the counts and any pending suggestions. Wipe everything removes them too. To take back the permission itself, switch it off in Android's settings under Special app access, Usage access.

## What Gnomon sends

Nothing. The release build declares one permission, PACKAGE_USAGE_STATS (usage access, off until you turn it on, described under "Reach" below), and no INTERNET permission. There is no analytics, no automatic crash reporting, no advertising and no third-party service in the app. Android itself may send crash reports to Google if usage and diagnostics is switched on in your phone's system settings (and Google Play shows developers crash and not-responding rates from phones that did); that is the phone's own choice, made outside Gnomon, and Gnomon neither sees nor controls it.

## Later phases

If a later phase adds an optional connection to a model you choose, it will be off until you turn it on, it will say plainly what is sent and where, and this document will be updated before that build ships.

## How to revoke access

- **Notification access:** Settings, Notifications, Notification access, then switch Gnomon off.
- **Home app:** Settings, Apps, Default apps, Home app, then choose another launcher.
- **What Gnomon learned:** open the app drawer, choose Learned, then Reset learning.
- **Everything now, without uninstalling:** open the app drawer, choose Security, then Wipe everything.
- **Everything:** uninstall Gnomon, which removes your chats too. Uninstalling removes the era setting, the home layout, your place, the learned file, your chat memory and the diagnostics files, and there is nothing left behind. **The diagnostics files:** Settings, Apps, Gnomon, Storage, Clear storage (this also clears everything else Gnomon keeps). **Your chat memory:** open chat, choose What Gnomon knows, then Forget everything. **Your place:** open the drawer, ERA, then PLACE, and choose USE MY TIME ZONE to forget the city you picked.

## Questions

Open an issue at <https://github.com/sefton37/gnomon>.
