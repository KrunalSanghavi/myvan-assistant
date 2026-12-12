# Privacy: MyVan Assistant

MyVan reads your van through an OBD-II adapter and keeps what it learns **on your own devices**. There are no accounts with us, no ads, no analytics and no tracking. The developer collects nothing.

This page covers the web app (the installable page) and the Android app for the van phone.

## What stays on your device

- Drives, readings, trouble codes, self-test results, maintenance and service records, notes and settings.
- In the web app: the browser's storage for this site. On the Android app: the app's private storage.
- Nothing is sent anywhere unless you take one of the steps below.

## What leaves your device, and only when you ask

| What | Sent to | When | What is sent |
| --- | --- | --- | --- |
| Recall check | NHTSA (`vpic.nhtsa.dot.gov`, `api.nhtsa.gov`) | You tap **Check recalls** | Only the VIN |
| Cloud sync | Your own Google Drive (`www.googleapis.com`), in a hidden folder only MyVan can open | Only after you sign in with Google | Your drives, service records, maintenance, notes and car profiles. With a sync passphrase, it is scrambled first, so Google stores only unreadable data. |
| Sign-out | Google (`oauth2.googleapis.com`) | You tap **Sign out** | The sign-in token, so Google forgets it |
| AI answers | The provider you picked: Gemini, Claude, ChatGPT or Grok | You ask a question the app can't answer itself (typed in Ask, or spoken to the hands-free assistant), with your own key | Your question and a summary of the van's health and recent drives. **Never the VIN.** |
| Voice input (web app) | Your browser's speech service (on Android Chrome, Google) | Only while the mic button is listening | Your voice |

"Search Google" is a plain link that you tap; the app sends nothing itself.

## The Android app

- **Permissions:** Nearby devices (to reach the adapter), notifications (to show that recording is on, and alerts), and internet (only for the rows above). The microphone only if you turn on the hands-free assistant. It doesn't ask for location, contacts or the camera.
- **Starting by itself:** only if you turn it on, and only when your paired adapter, the van's Bluetooth or the charger says the van is on.
- **Sign-in:** handled by Google Play services. The app stores no Google password or token.
- **Your sync passphrase** is encrypted with a key kept in the phone's secure hardware (Android Keystore).
- **Spoken alerts** use the phone's own voice and need no internet.
- **The hands-free assistant** ("Leo" unless you rename it) is off until you turn it on. Then it listens only while a drive is being recorded, and the notification says so. Speech is turned into words on the phone itself, by an offline speech model built into the app. No audio or words are saved or sent anywhere. It ignores everything that doesn't start with one of its names. Questions about live readings are answered on the phone. Others go to the Garage's Ask: built-in answers from your saved data first, then your AI provider only if you've added your own key (see AI answers above).
- **The Garage's mic button** opens the phone's own speech-to-text window (on most phones, Google's). Your voice goes to that service only while the window is listening, as in the web app.
- **The Garage tab** is the same web app, built into the Android app. It talks to the adapter only through the app, and only with the read-only commands the app allows.

## The adapter

MyVan reads from the van. The one exception is **Clear codes** in the web app, which asks you to confirm first. The Android app can't clear codes at all: it blocks every command that could change something in the van's computers.

## Deleting your data

- **Web app:** More → Backup has the data; clearing the site's data in your browser deletes it.
- **Android app:** Android Settings → Apps → MyVan → Storage → Clear storage, or uninstall the app.
- **Cloud copy:** In Google Drive on the web, go to Settings → Manage apps → MyVan → **Delete hidden app data**.

## Questions

Open an issue at https://github.com/KrunalSanghavi/myvan-assistant/issues.

*Readings and health advice are guidance, not a guarantee.*
