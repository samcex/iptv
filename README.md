# SamPlay IPTV

SamPlay is a native, bring-your-own-playlist Android application. The same APK installs on Android 7.0 and higher, including Android TV. Android TV opens a wide layout with D-pad focus and a TV launcher banner.

## Use the player

1. Open **Add playlist**. Enter an M3U URL, pick an M3U file, or enter the server address, username, and password supplied by your Xtream provider.
2. Browse Live TV, Movies, or Series. Use Categories, Search, or Sort to narrow the list. Matching channel and title names appear as you type. Movies and series show provider artwork when available. Open a movie for its details or choose a season in an Xtream series. If you upgraded from an older version, refresh your playlist to retrieve artwork.
3. Long-press a title on a phone or hold OK on a TV remote to open its options. The options include adding a favorite and locking the title’s category with a PIN. You can also save a favorite from the player.
4. On TV, enter a Live TV channel number on a remote with number keys. Wait briefly for the channel to tune. Channel Up and Channel Down step through the current playback list when those keys are available. Highlight a channel and move right to **Start preview** for muted playback. Press OK on a channel to watch it full-screen. The guide shows programme listings when your Xtream provider supplies them. The playback controls hide after about four seconds without input while video is playing. Tap the video or press OK on the remote to bring them back.
5. Use **Manage playlists** to switch, refresh, or remove playlists. The most recent successful import is cached locally, so the channel list can open while a provider is offline.

SamPlay streams M3U and Xtream playlists into an on-device catalog and loads titles in pages. Catalog size depends on available device storage. Your provider and device determine which streams it can play. Playback uses AndroidX Media3 for HLS, DASH, and supported progressive media. The app supports ordinary HTTP and HTTPS providers. An HTTPS provider encrypts the connection. Playlist URLs, provider credentials, favorites, and category selections are stored in the app’s private storage on that device.

## Cast to a TV

On a phone or tablet, open a channel, movie, or episode and tap **Cast** at the top of the player. SamPlay looks for receivers on the same Wi-Fi network and lists them by name and type:

- **Chromecast**: Chromecast, Google TV, and Android TV devices with Google Cast built in. This requires Google Play services on the phone.
- **Smart TV · DLNA**: Samsung, LG, Sony, Philips, Panasonic, and other TVs or receivers that act as a DLNA/UPnP media renderer. Turn on the TV's DLNA or screen sharing option if it does not appear.
- **AirPlay**: Apple TV and AirPlay-compatible TVs. Support is best effort (see below).

While a title plays on the TV, the player shows play/pause, 30-second skip for movies and episodes, and **Stop casting**. Previous and next and Channel Up and Down tune the TV. The phone's volume buttons control TV volume over Google Cast and DLNA. You can leave the player and browse. A banner at the top of the library and an ongoing notification let you return to the controls or stop casting. Choosing **Stop casting** continues the title on the phone.

The TV fetches the stream directly from your provider whenever it can. SamPlay relays the stream through the phone when the playlist sets a custom User-Agent or Referer, or when the TV cannot fetch it directly (for example, a Chromecast blocked by a provider that does not allow cross-origin requests). The phone and TV must then stay on the same network, and SamPlay keeps running in the background with a notification until you stop casting. Xtream live channels go to DLNA TVs as MPEG-TS and to Chromecast and AirPlay as HLS. The receiver must support the stream's format. Chromecast and Apple TV cannot play raw MPEG-TS links or most MKV files.

Apple publishes no AirPlay sender SDK for Android, so SamPlay uses the original AirPlay video protocol. On an Apple TV, open **Settings › AirPlay and HomeKit**, set **Allow Access** to **Anyone on the Same Network**, and turn off **Require Password**. Some current tvOS versions and AirPlay 2 TVs require Apple device pairing and will refuse SamPlay; use Google Cast or DLNA on those TVs.

## Appearance and app information

Open **Settings** from the phone header or the TV sidebar. Under **Appearance**, choose **AMOLED Dark** for a pure-black background or **Light** for pale glass panels. The app remembers your choice on each device. Settings also shows the installed version and build number. On TV, it shows the upload address and opens playlist pairing.

## Upload a playlist from the website

1. On the TV, open **Add playlist → Upload from website**.
2. Open [the playlist upload page](https://signalroom-playlists.samcex95.chatgpt.site) or scan the QR code.
3. Enter the MAC address and pairing code shown in SamPlay, then send an M3U link or Xtream Codes login.
4. Confirm the import on the TV.

SamPlay generates a MAC-style address for each installation. The pairing code accepts one playlist and expires after five minutes. The browser encrypts playlist details for the TV before sending them to the relay.

## Build

Use JDK 17 and install Android SDK Platform 35 and Android SDK Build Tools. Set `ANDROID_HOME` to your SDK directory or use Android Studio to open this project. On Linux or macOS:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Install it from a file manager or run `adb install -r app/build/outputs/apk/debug/app-debug.apk` with your phone or TV connected. The debug APK is suitable for sideloading. Store distribution requires a release build with your own signing key and developer account.
