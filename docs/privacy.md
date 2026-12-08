# Gnomon privacy

Status: draft. This is the privacy text for the first three phases (P1, P2 learned ranking, and P3a chat and memory). It is not a legal document and it will be revised before the Play listing.

## The short version

Gnomon reads your notifications on your device to decide which ones need you. It does not send them or share them, and it stores none of their text. Five things are kept on the phone: your era (the look of the home screen), your home layout (the pinned apps and folders you arranged), your place if you choose one (a city you pick so the sun and moon are drawn where you are), what Gnomon learned from your taps, as ratings and counts, and, if you chat, your chat memory. The learned file and the chat memory are encrypted, excluded from backup and never leave the phone. Reset learning wipes the learned file, and What Gnomon knows lets you forget any part of the chat memory or all of it. Chat runs on this phone with a small open model; it needs no network, and the release app has no INTERNET permission. The release app has no INTERNET permission, so it cannot send anything off the phone even if it wanted to, and it has no location permission.

## What Gnomon reads

- **Notifications.** Only after you turn on Notification access for Gnomon. Gnomon reads the app, the channel, the category, the importance and a few flags of each active notification, on your device, to rank them. Ranking never reads the title or the text; they are shown on your screen so you can see what each item is. Gnomon does not dismiss, change or reply to them.
- **Your app list and icons.** To fill the app drawer and show each app's own icon, using Android's launcher query and the launcher API. Neither needs a permission, and Gnomon does not request permission to see every installed package. Icons are read on the phone and held in memory only.

## What Gnomon keeps

Notification text is never stored: it lives in memory while the app is running and is gone when it stops. Gnomon keeps no history of your notifications and writes no logs. Gnomon keeps five things. The first is your era, the look you picked for the home screen (for example "90s 16-BIT"), in a private settings file on the phone that is not backed up. The second is your home layout: the package names of the apps you pinned, the cell each one sits in and the folder names you typed. It is kept in the same private settings file, so it is not backed up (a new phone starts with an empty pinned page), it never leaves the phone, and it holds no notification text. The third is your place, and only if you choose one on the PLACE screen: the name of the city you picked and its coordinates rounded to 0.01 degree (about a kilometre), in the same private settings file, never logged and never sent. If you pick nothing, nothing is stored: the sun and moon are drawn for a representative point of your phone's time zone, which is read from Android when the screen is drawn and is not remembered by Gnomon. Gnomon asks for no location permission and never asks the phone where it is. The stored settings (your era, your home layout and your place) are all in that one file, and uninstalling Gnomon removes it. The fourth is what Gnomon learned from your taps: ratings and counts, keyed by the app, the notification channel and a salted hash of the sender (the salt is random and belongs to this install). It holds no title, no body, no message text and no name. The file sits in the app's no-backup folder, so it is excluded from backup, and it is encrypted with a key held in the Android Keystore. It never leaves the phone. "What Gnomon learned" in the app drawer lists what it holds, with an undo for each line, and Reset learning deletes the file. The fifth is your chat memory, described in its own section below. Whether Gnomon is your home app, and whether Notification access is on, are read from Android each time and are not remembered by Gnomon.

## Chat and memory

Chat is on this phone. A small open-weight language model (Qwen3, Apache-2.0) runs here, through llama.cpp, and nothing you type is sent anywhere: the release app has no INTERNET permission, so it could not send it if it tried.

Gnomon keeps two things for chat, in one encrypted file in the app's no-backup folder. The first is your chats: each message you send and each answer, with its date, so Gnomon can recall what you said on another day and show you where it came from. The second is your core profile: up to 40 short facts that you added yourself, by tapping Remember under a message or by typing one. The model never adds a fact on its own. The file is encrypted with SQLCipher, and its key is wrapped by a key that never leaves the Android Keystore. It never leaves the phone and is excluded from backup.

Notification text never enters a chat and is never stored: when you ask about held-back notifications, chat answers from the count the home screen shows. Chat does not read your calendar and says so if asked. The time and the date it tells you are read from the phone's own clock.

What Gnomon knows, opened from chat, lists every fact with where it came from, lets you edit or forget each one, lists your saved chats with a forget for each message and each chat, and has Forget everything, which erases the file and the key that opens it. After a forget, the file is rewritten so the removed text is not left behind. Chat shows no streaks and sends no notifications.

The model file comes with the app from the store (an install-time asset pack) and is copied once into the app's own storage; it asks for no permission and no download.

## The phone button

The PHONE button opens the phone's own system dialer with no number. Gnomon never places a call, and it asks for no permission to open the dialer. It does not read your contacts or your call log, does not know who you call, and stores nothing about it: the dialer keeps its own favourites and recents, and Gnomon does not see them.

## Your language and clock settings

Your language is held by Android, not by Gnomon: on Android 13 and later you pick it under Settings, System, Languages, App languages, and on older versions Gnomon follows the system language. Gnomon also reads your phone's 12 or 24 hour setting and text size when it draws the screen. It does not store any of these, and reading them needs no permission.

## What Gnomon sends

Nothing. The release build declares no permissions, including no INTERNET permission. There is no analytics, no crash reporting, no advertising and no third-party service in the app.

## Later phases

If a later phase adds an optional connection to a model you choose, it will be off until you turn it on, it will say plainly what is sent and where, and this document will be updated before that build ships.

## How to revoke access

- **Notification access:** Settings, Notifications, Notification access, then switch Gnomon off.
- **Home app:** Settings, Apps, Default apps, Home app, then choose another launcher.
- **What Gnomon learned:** open the app drawer, choose Learned, then Reset learning.
- **Everything:** uninstall Gnomon, which removes your chats too. Uninstalling removes the era setting, the home layout, your place, the learned file and your chat memory, and there is nothing left behind. **Your chat memory:** open chat, choose What Gnomon knows, then Forget everything. **Your place:** open the drawer, ERA, then PLACE, and choose USE MY TIME ZONE to forget the city you picked.

## Questions

Open an issue at <https://github.com/sefton37/gnomon>.
