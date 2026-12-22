# GeoStamp Camera

An Android camera that writes the place, map, time and weather onto photos and videos. No ads, no tracking, no account.

**Install:** download the APK from [Releases](../../releases) and open it on a phone with Android 10 or newer.

## What it does

- Photos and videos with the stamp burned in, shown live in the preview
- Map picture: street, satellite, terrain or none
- Address, latitude and longitude (decimal or DMS), date and time with GMT offset
- Weather, wind, humidity, pressure, altitude, GPS accuracy, compass direction
- Label tag above the stamp (change or hide it), country flag, your own note or hashtags, your own logo
- Your own details: place name, address, person name, contact number and any extra lines
- Dark, light or text-only stamp, at the top or bottom
- Manual location by place name or coordinates
- GPS position also saved in the photo's EXIF data and the video file
- Files go to `Pictures/GeoStamp` and `Movies/GeoStamp`

## What leaves the phone

Photos and videos never do. To fill in the stamp, the app sends your position to:

| Service | Used for | Turn it off |
| --- | --- | --- |
| The phone's own geocoder (Google on most phones) | Address | Block network access |
| OpenStreetMap, Esri or OpenTopoMap | Map picture | Map: No map |
| Open-Meteo (position rounded to about 1 km) | Weather | Weather: off |

Without internet the stamp still has coordinates, time, altitude and compass.

These are free public services with fair-use limits. Before giving the app to many people or selling it, check their terms and switch to a paid map and weather plan if needed.

## Build

Needs JDK 17 or newer and Android SDK 35.

```
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release`. It is signed with your computer's debug key unless a `keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`) is present.
