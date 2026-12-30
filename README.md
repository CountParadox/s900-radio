# S900 Radio

An Android app for the UHF radio built into two Boxchip handsets, the **S900A+** and the **A3 Pro**. It does FM and DMR, UHF CB receive, nearby repeaters and SSTV sending. One APK covers both: the app works out which radio it is on and leaves out what that radio cannot do.

Transmitting needs an amateur licence and is your responsibility. Neither radio is type approved for UHF CB.

## What works on each radio

| | S900A+ | A3 Pro |
|---|---|---|
| FM receive and transmit | Yes | Yes |
| FM width, 12.5 or 25 kHz | Yes | Cannot be set |
| CTCSS tones | Yes | Yes, not checked on air |
| DMR simplex | Yes | Yes, colour code 1 only |
| DMR repeaters | Yes | Receive only, not tested |
| Colour code and time slot | Yes | Cannot be set |
| Choosing which talkgroups to hear | Yes | Cannot be set |
| Scanning and DMR finder | Yes | No |
| UHF CB | Receive. Transmit is a last resort | Receive only |
| Nearby repeaters and callsign lists | Yes | Yes |
| SSTV sending | Yes | Through the loudspeaker, not tested |

On both radios, amateur transmit is limited to 430 to 450 MHz and to 3 minutes at a time. DMR transmit needs your callsign, your DMR ID and one talkgroup.

## Install

Download `S900-Radio.apk` from the [latest release](https://github.com/CountParadox/s900-radio/releases/latest), then:

    adb install -r S900-Radio.apk

**Coming from 2.7 or earlier:** those versions were signed with a different key, so Android refuses the update. You have to uninstall the old app first, which deletes its saved channels and settings. Write them down before you do. Later versions update normally.

This app and Boxchip's BiMR share one radio, so only run one at a time.

## Set up

1. In More, enter your callsign and DMR ID, then tap Save station.
2. In Channels, tap Add to make a channel, or save some from Nearby.
3. Tap a channel to listen. Hold the on-screen button or the PTT key to talk.

Notes for each radio:

- **S900A+**: the big side key is off until you turn it on in More, under Keys.
- **A3 Pro**: the PTT button works straight away. Volume starts at 2 because this radio is very loud.
- **A3 Pro**: the app overwrites two of the module's own stored channels, 2 for DMR and 4 for FM. It also stores your DMR ID in the module. BiMR may show the changed channels.

Other keys can be taught in More, under Keys.

## Data

No repeater or callsign lists are included. The app downloads them when asked:

- Repeaters: hearham.com and BrandMeister
- Callsigns: RadioID.net

## Build

Both scripts use the Android SDK and NDK directly, without Gradle.

- `build-windows.sh` runs in Git Bash. Set `W` to a folder holding the tools listed at the top of the script.
- `build.sh` is for Linux. Its paths are from the original build machine, so edit them first.

Each makes a signing key if it does not find one. An APK signed with a new key will not install over the released one.

`run-tests.sh` tests both drivers against simulated modules. It needs the same `W`, and no radio.

## How it is put together

| File | Job |
|---|---|
| `Model.java` | What each radio can do, and what it may not transmit on |
| `Radio.java`, `Packet.java` | Driver for the S900A+ (BXC200 module) |
| `A3.java` | Driver for the A3 Pro (DM181S module) |
| `RadioService.java` | Keeps the radio running, and handles PTT, scanning and keys |
| `MainActivity.java` | The screens |

The A3 Pro's module has little public documentation. What testing showed is in [docs/dm181s.md](docs/dm181s.md).
