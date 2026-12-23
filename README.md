# GeoStamp Camera

An Android camera that writes the place, map, time and weather onto photos and videos. No ads, no tracking, no account.

**Install:** download the APK from [Releases](../../releases) and open it on a phone with Android 6 or newer.

**Already have it?** If you installed it before 24 December 2026, uninstall it once first, because the app now has its own permanent signing key. This clears the app's settings, but your photos and videos stay on your phone. Later updates install over the old version and keep your settings.

## The camera screen

![The camera screen upright, with every button explained](docs/upright.png)

![The camera screen sideways, with every button explained](docs/sideways.png)

## The modes

![What each mode is for](docs/modes.png)

These pictures show a simulated phone at a test location.

## Number the people in a group photo

![How to turn on the People button, in four steps](docs/people.png)

The People button is off and hidden when you install the app. To use it:

1. Tap **Settings** on the camera screen.
2. Scroll down to **Group photos** and turn on **Number the people**.
3. Go back. The **People** button is now on the camera screen (not in Video). Green means on, white means off. Tap it to switch.
4. Take the photo. Each person gets a number above the head: 1, 2, 3, starting with the back row.

Faces are detected only on your phone. A face that is turned away or covered can be missed.

## What it does

- Takes photos and videos with the stamp on them, and shows the stamp live on the camera screen
- Has five modes: Night, HDR, Photo, Video and Pro, plus Portrait on phones that offer it to other apps. Slide the strip, tap a mode, or swipe on the picture
- In Night (up to six shots) and HDR (three shots), combines the shots into one photo on the phone. A ring around the shutter button shows how long to hold still. If your phone lets other apps use its own Night or HDR, the app uses that instead (you can turn this off)
- Brightens dark photos and removes coloured specks (you can turn this off)
- Saves exactly what you see: full screen, 16:9 or 4:3
- Shows zoom buttons for your phone's lenses, such as 0.6x, 1x, 2x and 5x. You can also zoom with two fingers
- Focuses where you tap. Hold to lock focus and brightness. In Pro, you set ISO, shutter speed, focus and colour yourself
- Has a self-timer, grid lines and a flash (on, off or automatic). In Video the flash is a steady light; Night and HDR do not use it. The volume keys also take photos
- Adds a map to the stamp: satellite with road and place names, plain satellite, street, terrain, or no map
- Adds the address, latitude and longitude (decimal or DMS), date, time and GMT offset
- Adds the weather, wind, humidity, pressure, altitude, GPS accuracy and compass direction
- Adds a label with the app logo (you can change or hide it), the country flag, your own note or hashtags, and your own logo
- Lets you enter any detail yourself under Settings > Manual details, including a person's name, a contact number and extra lines. One switch turns them all on or off, and one tap fills in the location from GPS or a place name
- Switches between Auto and Manual with one tap on the camera screen. The Map button updates the map and address
- Numbers the people in group photos: 1, 2, 3 above each face. This is off until you [turn it on](#number-the-people-in-a-group-photo)
- Plays a shutter sound, except while recording or when the phone is on silent or vibrate
- Works in portrait and landscape. It rotates with the phone, or you can fix it with the Turn button
- Offers a dark, light or text-only stamp, at the top or bottom
- Saves everything on the stamp in the photo's EXIF and XMP data too, including details you entered. A location you entered becomes the photo's GPS position
- Saves the GPS position in videos. The other details appear only in the picture
- Saves files to `Pictures/GeoStamp` and `Movies/GeoStamp`

## What leaves the phone

Photos and videos never do. To fill in the stamp, the app sends your position to:

| Service | Used for | Turn it off |
| --- | --- | --- |
| The phone's own geocoder (Google on most phones) | Address | Block network access |
| OpenStreetMap or Esri | Map picture | Map: No map |
| Open-Meteo (position rounded to about 1 km) | Weather | Weather: off |

Without internet the stamp still has coordinates, time, altitude and compass.

These are free public services with fair-use limits. Before giving the app to many people or selling it, check their terms and switch to a paid map and weather plan if needed.

Typed details such as a name or contact number stay inside the photo file, so anyone you send the photo to can read them.

## Check it yourself

The app asks for camera, microphone, location and internet, plus storage on Android 9 and older (needed there to save photos), nothing else. It has no ad, analytics or tracking library; it uses only official AndroidX libraries and OpenCV, listed in `app/build.gradle.kts`. Each release lists the SHA-256 of its APK.

## Build

Needs JDK 17 or newer and Android SDK 35.

```
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release`. It is signed with your computer's debug key unless a `keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`) is present.

## License

MIT, see [LICENSE](LICENSE). Photos are improved and faces are found with [OpenCV](https://opencv.org) (Apache 2.0) and the [YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) model (MIT). Made by [Yasir Altaf Zargar](https://in.linkedin.com/in/yasirzargar), [Snow Stag](https://www.snowstag.com).
