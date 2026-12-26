# OmniStorage for the AYN Thor

OmniHub's storage manager as a standalone Android app for a dual-screen
handheld: the map and details on the big screen, the list and buttons on the
small one. It also receives files and messages from a PC or Mac.

## Install

Copy the APK to the Thor, open it, and allow installing from that source. On
first start, allow **All files access**. The **Apps** tab also needs **Usage
access**.

## Controls

| Button | Does |
| --- | --- |
| D-pad | Move; left/right jump a page |
| A | Open |
| X | Actions for the selection |
| Y | Mark several |
| B | Back |
| L1 / R1 | Change tab |
| Start | Scan again |
| Select | Blocks or rings on the map |

## Transfer from a computer

1. Open **Transfer** and press **Start receiving**.
2. On the computer, open the address shown on the top screen and type the code.

Over a cable, either turn on USB tethering, or enable USB debugging and run
`adb forward tcp:8765 tcp:8765`, then open `http://localhost:8765`.

The connection is plain HTTP on your own network, protected by the pairing
code. Do not switch it on over public Wi-Fi.

## Limits

- Android hides `Android/data` from every app, so saves kept there cannot be
  scanned or backed up. App sizes come from the Apps tab instead.
- Without your own signing key each build is signed differently, so updating
  means uninstalling first.

## Build

```sh
ANDROID_HOME=/path/to/sdk gradle testReleaseUnitTest assembleRelease
```

Needs JDK 17+, Gradle 8.14, SDK platform 34. Set `THOR_KEYSTORE`,
`THOR_KEYSTORE_PASSWORD` and `THOR_KEY_ALIAS` to sign with your own key.
