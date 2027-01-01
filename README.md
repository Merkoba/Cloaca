# Cloaca

An Android app for chatting on [deek.chat](https://deek.chat), made because the website is awkward to use on a phone.

It is a native app with its own design, not the website in a frame. Only the login, register and CAPTCHA pages come from the site.

This is an early version. It was built by studying how the web client talks to the server, so some things may not work yet.

## Features

### Chat

- Live messages, including other people's text **as they type it**
- Older messages load as you scroll up, and missed messages load when you come back
- **Replies**: tap the arrow to answer a message, or tap a `>>123` link to jump to it
- **Mentions**: type `@` for suggestions, or tap a name. Messages that mention you are highlighted
- Greentext, links and the site's own emojis
- The back button closes whatever is open but never leaves the chat
- Messages from people you blocked on the site stay hidden

### Writing

- **Dictation**: tap the microphone and your words appear in the message box. You check them and send them yourself
- **Camera**: take a photo without leaving the chat
- Preview pictures and add a caption before sending
- Photos taken in the app are made smaller, and their location is removed

Dictation uses the speech service of your phone, which may process your voice online.

### Rooms

- Room list with unread counts
- Find, join and leave public rooms
- Continue private chats, and accept or decline requests
- See who is online

### Files

- Send up to 10 files at a time
- View pictures full screen, with pinch to zoom
- Play video and audio inside the app

### Data use

- Video and audio download only when you play them, and recent ones are kept (up to 300 MB) so replays are free
- Pictures load as small thumbnails until you open them
- GIFs load by themselves always, only on Wi-Fi (the default) or only when tapped
- **Data saver** stops all pictures from loading by themselves on mobile data. Ones already on the phone still show
- Nothing is downloaded while the app is in the background

### Not there yet

- Notifications. The app disconnects when you leave it
- Starting a new private chat
- Showing your own text to others while you type
- Profile and account settings

## Login

You log in on deek.chat's own page, shown inside the app. The app doesn't read or store your password. It keeps the session cookie the site sets, like a browser does, and deletes it when you log out.

Registering works from the same page.

## Requirements

Android 8.0 or newer.

## Build

You need JDK 17 or newer and the Android SDK with platform 35. The Gradle wrapper is included.

1. Create `local.properties` in the project root with the path to your SDK:

   ```properties
   sdk.dir=/path/to/android-sdk
   ```

2. Build and install a debug version on a connected phone:

   ```sh
   ./gradlew :app:installDebug
   ```

Run the tests with:

```sh
./gradlew :app:testDebugUnitTest
```

They run the real screens against a small fake server, so they need no phone and no account.

### Release builds

```sh
./gradlew :app:assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`.

If `sideload.keystore` is in the project root, the build is signed with it. Otherwise it uses your computer's standard debug key. Git ignores the file. Back it up, because Android only installs an update signed with the same key as the installed app.

### Emulator

Don't test on an Android emulator or virtual machine. It isn't necessary and it is too slow, especially in cloud sessions, so skip it: build the APK and try it on a real phone instead. The tests above don't need an emulator, so still run them.

## How it's made

Cloaca is written in Kotlin with Jetpack Compose. It uses OkHttp for networking, Coil for pictures and Media3 for video and audio.

| File | What it does |
|---|---|
| `Net.kt` | API client, cookies and the WebSocket connection |
| `Model.kt` | Users, rooms and messages, and how they are read from the server |
| `RichText.kt` | Turns message markup into text, links, replies, mentions and emojis |
| `ChatViewModel.kt` | Session, live events and everything the screens can do |
| `ChatScreen.kt` | The chat, and room list |
| `Composer.kt` | The message box: files, camera, emojis, dictation and sending |
| `Dictation.kt`, `Camera.kt` | Voice to text, and preparing photos |
| `Viewer.kt` | Full-screen pictures, video and audio |
| `Media.kt` | What may be downloaded, and the cache for played media |
| `Settings.kt` | Settings and their screen |
| `MainActivity.kt` | Startup, theme and the login page |

### How deek.chat works

The site has no public API documentation. This is what the app relies on:

- The `session_id` cookie identifies you everywhere.
- History, rooms, users and uploads are plain HTTP requests, such as `/message/fetch/{room}` and `/rooms/fetch/subscribed`.
- Live events go through a WebSocket at `/ws`, as JSON messages shaped like `{"type": "message", "data": "hello", "roomId": 1}`.
- Text being typed arrives as `messageStart` and `messageChange`, and becomes final with `messageEnd`.
- The client sends a `ping` every 20 seconds.

A change on the site can break the app.

## Disclaimer

Cloaca is an unofficial app and is not affiliated with deek.chat. Everything it shows is posted by the site's users and belongs to its respective owners.

## License

Cloaca is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License, version 3, as published by the Free Software Foundation. It comes with no warranty. See [LICENSE](LICENSE) for the full text.
