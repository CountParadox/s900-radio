# S900 Radio

An Android app for the built-in UHF radio in the Boxchip S900A+. It does FM and DMR, UHF CB receive, scanning, nearby repeaters, a DMR finder and SSTV sending.

Transmitting needs an amateur licence and is your responsibility. The radio is not type approved for UHF CB, so the app treats CB transmit as a last resort.

## Install

Download `S900-Radio.apk` from the latest release, then:

    adb install -r S900-Radio.apk

This app and Boxchip's BiMR share one radio, so only run one at a time.

## Data

No repeater or callsign lists are included. The app downloads them when asked:

- Repeaters: hearham.com and BrandMeister
- Callsigns: RadioID.net

## Build

`build.sh` uses the Android SDK and NDK directly, without Gradle. Its paths are from the original build machine, so edit them first. If there is no `test.jks` it makes a new signing key, and an APK signed with a new key will not install over the released one.
