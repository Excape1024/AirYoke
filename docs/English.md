# AirYoke

[中文首页](../README.md) · [Download](#download) · [Connect](#connect) · [Flight recordings](#flight-recordings) · [Report an issue](https://github.com/Excape1024/AirYoke/issues/new/choose)

Tilt your Android phone to fly in **Microsoft Flight Simulator 2020**. Roll the phone left or right to bank, and tilt it forward or back to pitch. Use your thumbs for throttle, rudder, flaps and brakes. The Windows bridge sends commands through SimConnect and returns instrument readings to the phone.

![AirYoke 3.0 running the FlyByWire A32NX panel with simulated readings](images/v3.0/01-a32nx.png)

## Download

Use Android 13 or later and Windows 10 or 11 x64. Choose both downloads from the same row.

| Release | Android | Windows x64 | SHA-256 |
| --- | --- | --- | --- |
| [**3.0 stable**](https://github.com/Excape1024/AirYoke/releases/tag/v3.0) | [3.0 APK](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v3.0.apk) | [2.3.5 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v3.0/AirYoke-v2.3.5-preview-Windows-x64.zip) | [Checksums](https://github.com/Excape1024/AirYoke/releases/download/v3.0/SHA256SUMS.txt) |
| [**4.0 RC2 preview**](https://github.com/Excape1024/AirYoke/releases/tag/v4.0.0-rc.2) | [RC2 APK](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/AirYoke-v4.0.0-rc.2-Android-preview.apk) | [RC2 ZIP](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/AirYoke-v4.0.0-rc.2-Windows-x64.zip) | [Checksums](https://github.com/Excape1024/AirYoke/releases/download/v4.0.0-rc.2/SHA256SUMS.txt) |

**Start with 3.0.** It uses the 2.3.5 bridge, which retains `preview` in its filename. The RC2 app can coexist with 3.0 and requires the RC2 bridge. Keep the 3.0 pair for rollback. Both APKs use debug signing, and the Windows binaries are unsigned. Verify the source and checksums before installing.

1. Quit any running bridge from the system tray. Extract the full Windows ZIP to a new folder and launch `AirYoke.Bridge.exe`.
2. Install the matching APK on the phone. Run only one app and one bridge at a time.
3. Choose one connection method below. The Chinese labels match the controls in the app.

## Connect

| Method | Steps |
| --- | --- |
| Bluetooth | Pair the phone and PC in system settings. Enable Bluetooth on the bridge. On the phone, open settings **设置 → 连接**, tap **选择蓝牙电脑** and select the PC. Allow nearby device access. |
| USB tethering | Connect a data cable and enable USB tethering in Android. Keep wired fallback enabled in the bridge. Select **仅使用有线连接** on the phone. |
| ADB over USB | Enable USB debugging and authorize the trusted PC. Select **仅使用有线连接**. |
| Wireless ADB | Use a trusted LAN and the steps below. **仅使用有线连接** also covers wireless ADB. Bluetooth is optional. |

For wireless ADB, open Wireless debugging in Android Developer options. In the bridge's `platform-tools` folder, open PowerShell. Replace the placeholders with the phone's address and the ports shown by Android. The pairing dialog and the main wireless debugging screen usually show different ports.

```powershell
.\adb.exe pair IP:PAIRING_PORT
.\adb.exe connect IP:CONNECTION_PORT
.\adb.exe devices -l
```

Enter the pairing code when prompted. Skip pairing if already paired. Verify that only the intended phone appears with state `device`. Turn wireless debugging off when finished.

### Ground check

Park the aircraft and set the parking brake. Select the matching aircraft on the phone, hold it naturally in landscape and tap **校准** to calibrate. Verify roll, pitch, rudder centering and brakes. Test throttle takeover and release at low power. If the bridge sees input but the simulator does not respond, leave diagnostic dry-run mode and return to **正式桥接**.

| Aircraft | Panel behavior |
| --- | --- |
| FlyByWire A32NX stable | Reads the cockpit flap handle and parking brake. |
| iniBuilds A320neo V2 | Shows both N1 readings and throttle detents. |
| MSFS F/A-18E | Adds nosewheel steering, landing gear, trim, Mach, angle of attack and G-load. |
| Generic fixed-wing | Uses standard simulator commands. Check actual throttle position in the cockpit. |

For reverse thrust on either Airbus, enable it on the aircraft's electronic flight bag and calibrate both throttle axes.

### What's in 4.0 RC2

- **Link failover.** Pair Bluetooth with the same PC, then connect ADB or USB tethering. Enable both bridge listeners. Tap **选择蓝牙电脑** on the phone. On the ground, release all controls and wait at least five seconds for **备用 蓝牙 就绪** in connection diagnostics. Only one link can control the aircraft. Failover depends on timely confirmation.
- **F/A-18E throttle.** Lever readings and engine N1 readings expire independently. When control data expires, the bridge stops writing throttle commands. Simulator assists and other controllers may still change thrust. Release throttle control, wait for fresh readings, then take over and drag again.
- **Local records.** Run `Open-Incidents.bat` to inspect up to 30 seconds before a link event and 15 seconds after. Run `Open-Landings.bat` to see landing charts and time-aligned samples. Review logs for personal data before sharing.
- **Display fit.** The cockpit accounts for camera cutouts and makes room for the attitude indicator. System gesture cancellation or loss of focus can still release controls.

See the [sample landing report](media/rc2/landing.svg) and [layout examples](RC2.md) generated with simulated data. RC2 has undergone offline tests. End-to-end wireless testing with real Android hardware, Windows and MSFS 2020 is still pending. To roll back, close both RC2 programs and start the original 3.0 pair.

## Flight recordings

[▶ A32NX takeoff · 21 s](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/a32nx.mp4) · [▶ F/A-18E turn · 20 s](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/fa18.mp4) · [▶ Glass controls · 45 s](https://cdn.jsdelivr.net/gh/Excape1024/AirYoke@6b4ec6843b3970daf9c95b59fcd27c9306ffaa0d/docs/media/liquid-glass.mp4)

The two flight recordings show the phone in the lower right. The 3.0 glass demo uses simulated readings and has Chinese captions. The videos stream via jsDelivr. [Original MP4 files](https://github.com/Excape1024/AirYoke/tree/main/docs/media) are also available on GitHub.
