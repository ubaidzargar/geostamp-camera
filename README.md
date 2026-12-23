# GeoStamp Camera

An Android camera that writes the place, map, time and weather onto photos and videos. No ads, no tracking, no account.

**Install:** download the APK from [Releases](../../releases) and open it on a phone with Android 6 or newer.

## What it does

- Photos and videos with the stamp burned in, shown live in the preview
- Modes: Night, HDR, Photo, Video, Pro, and Portrait where the phone maker offers it to other apps
- Night takes up to six shots and HDR three (normal, dark, light) and makes one photo of them on the phone; somebody who moves does not leave a ghost. Where the phone maker's own Night or HDR is open to apps, that is used (can be switched off)
- Clearer photos: lifts dark rooms and leaves windows alone, removes coloured specks (can be switched off)
- Zoom buttons for what the lens can do, such as 0.6x, 1x, 2x, 5x, or two fingers
- Tap to focus, hold to lock focus and light, brightness slider; Pro sets ISO, speed, focus and white by hand
- Self-timer, flash on, off or automatic, grid lines, 4:3 or 16:9 photos, volume keys as shutter
- Map picture: satellite with road and place names, plain satellite, street, terrain or none
- Address, latitude and longitude (decimal or DMS), date and time with GMT offset
- Weather, wind, humidity, pressure, altitude, GPS accuracy, compass direction
- Label tag with the app logo on the stamp (change or hide it), country flag, your own note or hashtags, your own logo
- Type any detail by hand under Settings, Manual details: latitude and longitude, place, address, date and time, altitude, weather, person name, contact number and extra lines. One switch turns them all on or off, and one tap fills the location fields from GPS or a place name
- Auto or Manual with one tap on the camera screen, and a map button that fetches map and address again
- Number people in group photos (switch it on in settings, then use the people button): 1, 2, 3 above each face, live in the preview and on the photo, back row first, also in low light (off by default; faces are found on the phone; a face that is turned away or covered can be missed)
- Shutter sound when a photo is taken; quiet when the phone is on silent or vibrate, and while recording
- Portrait and landscape: turns with the phone, or fixed with the turn button
- Dark, light or text-only stamp, at the top or bottom
- Everything on the stamp, typed details included, is also saved in the photo's EXIF and XMP data; a manual location becomes the photo's GPS position
- Videos carry the GPS position in the file; the other details are only on the picture
- Files go to `Pictures/GeoStamp` and `Movies/GeoStamp`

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
