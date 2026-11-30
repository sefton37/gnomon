# Gnomon privacy

Status: draft. This is the privacy text for the first phase (P1). It is not a legal document and it will be revised before the Play listing.

## The short version

Gnomon reads your notifications on your device to decide which ones need you. It does not send them or share them, and nothing is stored about them; one setting is stored, your era (the look of the home screen). The release app has no INTERNET permission, so it cannot send anything off the phone even if it wanted to.

## What Gnomon reads

- **Notifications.** Only after you turn on Notification access for Gnomon. Gnomon reads the app, title, text and type of each active notification, on your device, to rank them. It does not dismiss, change or reply to them.
- **Your app list.** To fill the app drawer, using Android's launcher query. Gnomon does not request permission to see every installed package.

## What Gnomon keeps

Nothing is stored about your notifications or your apps. Notification text lives in memory while the app is running and is gone when it stops. Gnomon keeps no database and no history, and writes no logs. The one setting Gnomon stores is your era, the look you picked for the home screen (for example "90s 16-BIT"), in a private settings file on the phone that is not backed up. Whether Gnomon is your home app, and whether Notification access is on, are read from Android each time and are not remembered by Gnomon.

## Your language and clock settings

Your language is held by Android, not by Gnomon: on Android 13 and later you pick it under Settings, System, Languages, App languages, and on older versions Gnomon follows the system language. Gnomon also reads your phone's 12 or 24 hour setting and text size when it draws the screen. It does not store any of these, and reading them needs no permission.

## What Gnomon sends

Nothing. The release build declares no permissions, including no INTERNET permission. There is no analytics, no crash reporting, no advertising and no third-party service in the app.

## Later phases

If a later phase adds an optional connection to a model you choose, it will be off until you turn it on, it will say plainly what is sent and where, and this document will be updated before that build ships.

## How to revoke access

- **Notification access:** Settings, Notifications, Notification access, then switch Gnomon off.
- **Home app:** Settings, Apps, Default apps, Home app, then choose another launcher.
- **Everything:** uninstall Gnomon. Because the only thing stored is one setting, your era, uninstalling removes it and there is nothing left behind.

## Questions

Open an issue at <https://github.com/sefton37/gnomon>.
