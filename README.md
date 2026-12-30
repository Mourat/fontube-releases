<p align="center"><img src="_icons/icon.svg" width="112" alt=""></p>
<h1 align="center">FonTube</h1>
<p align="center">YouTube and music on your Android phone: without advertising, in the background and offline.</p>

<p align="center"><b><a href="https://github.com/Mourat/fontube-releases/releases/latest">Download the latest version</a></b></p>

<div align="center">

**English** · [Русский](README.ru.md) · [Français](README.fr.md)

</div>

<p align="center">
  <img src="docs/images/home.jpg" width="32%" alt="Home">
  <img src="docs/images/video.jpg" width="32%" alt="A video">
  <img src="docs/images/shorts.jpg" width="32%" alt="Shorts">
</p>

## What it can do

### Watching

- Home, Shorts, subscriptions, search, comments and chapters.
- The sound goes on when the screen is off. The controls are on the lock screen.
- A small window over other apps. You can switch it off and keep only the sound.
- Double tap to seek, with a step you choose. Swipe along the bar for a fine search.
- SponsorBlock skips the sponsor parts inside videos. Other viewers have marked them.
- A long press on a video prepares it in the background. It then starts at once.
- Links to YouTube can open in the app.

### Music

- A section of its own: songs, albums, artists, mixes and playlists. No subscription is needed.
- The music video can play behind the song in place of the cover.
- The app listens to the music around you and finds the song.
- Your own playlists of music are kept in your account.

### Offline

- Download videos and playlists of music on Wi-Fi and play them without the internet.
- The subtitles and the Russian voice-over are kept inside the file, as separate tracks. Other players see them too.

### On the TV

- Send a video to a TV with YouTube or with Google Cast, up to 4K.
- With Google Cast the Yandex voice-over goes to the TV too.

### Voice-over

- Yandex voice-over: a video in another language gets a voice in Russian, English or Kazakh. You choose both languages under the video. Live voices exist only in Russian. The volume of the voice and of the original can be set separately.
- If there is no translation yet, the program orders one. Signed in to Yandex, you can also get the live voices.

### Your account

- Sign in with a code: your recommendations, subscriptions, history and playlists. The program does not see your password.
- Without an account, subscriptions, history and playlists are kept on the phone.

## Screenshots

<p align="center">
  <img src="docs/images/music.jpg" width="32%" alt="Music">
  <img src="docs/images/song.jpg" width="32%" alt="The song player">
</p>

<sub>The videos, channels and songs in the pictures are made up. Photos: [Unsplash](https://unsplash.com), through [Lorem Picsum](https://picsum.photos).</sub>

## Installation

You need Android 8 or newer. Open the [latest release](https://github.com/Mourat/fontube-releases/releases/latest) on the phone, download `FonTube-*.apk` and open it. Android asks once to allow the installation from this source.

## Updates

Open “About” in the settings and press “Check for updates”. The app downloads the new version and installs it.

## One family, three screens

The three programs share the same core and look alike, so you know your way around at once.

| Program | For |
|---|---|
| [**DeskTube**](https://github.com/Mourat/desktube-releases/blob/main/README.md) | Computer: Windows, Linux, macOS |
| **FonTube** (you are here) | Android phone |
| [**TiviTube**](https://github.com/Mourat/tivitube-releases/blob/main/README.md) | TV and set-top box with Android TV or Google TV |

## Build from source

You need Node.js, pnpm and the Android SDK. The pages are shared with DeskTube, the Android app is in `android/`.

```bash
pnpm install
pnpm run pack:android
cd android
./gradlew :app:assembleDebug
```

## Licence

FonTube is based on [FreeTube](https://github.com/FreeTubeApp/FreeTube) and is distributed under the [AGPL-3.0](LICENSE) licence. The source code is in this repository. The program is not connected with YouTube, Google or Yandex.
