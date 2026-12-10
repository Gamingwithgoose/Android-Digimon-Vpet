# Digimon V-Pet for Android and Wear OS

A native virtual pet emulator with color LCD artwork, background pet care and nearby Bluetooth battles. Three variants retain their own roster; V1/V2 use adapted V3 game logic, while V3 retains its original roster. Phone cases are orange, blue and yellow respectively. Watch layouts retain the round design.

## NOTICE 
I do not own all phones and all watches. Your mileage may vary. I have a Galaxy Watch7 that I have the app working on as well as a OnePlus 8T and RedMagic phones the apps work on. I do not know how long I will manage this source for more devices but you are free to fork and work on your own device if it is not working. iPhones and Apple watches are currently not support and I don't know if I will make them supported. 



## Build on Windows
1. Obtain your own original firmware dumps. Follow [Firmware/README.md](Firmware/README.md) and place the three correctly named files in Firmware. No ROMs are provided.
2. Double-click **Build.bat**. Select Version 1, 2 or 3, then Android Phone, WearOS/Android Watch, or Both.
3. The builder verifies the input hashes, applies the patches, checks the resulting hashes and stages the chosen source and artwork. All three original files are required for cross-version battles.
4. On first use, the builder reuses a configured Android SDK/JDK where possible; otherwise downloads JDK 17, Android SDK command-line tools and platform/build tools, plus Gradle 9.1.0. Accept the Android SDK licenses when prompted. Allow internet access and several GB of disk space. Windows x64 is the automatic bootstrap target. Dependencies are cached under Tools by default.
5. Find the resulting APK(s) in **Release/Phone APK** or **Release/Watch APK**.

No Python, Android Studio or system-wide Gradle install is required. Advanced users can set JAVA_HOME, ANDROID_HOME, GRADLE_USER_HOME and VPET_GRADLE to existing installations. Build.ps1 supports -Version 1..3, -Target 1..3, -FirmwareDir, -VerifyOnly and -Offline (requires dependencies already available).

### Dependency download troubleshooting
The builder retries downloads, falls back from PowerShell to curl, and uses alternate official JDK and Gradle endpoints. Existing JDK 17 and complete Android SDK installations are detected automatically. In restricted networks, download official ZIPs manually into Tools: `jdk17.zip` (Microsoft or Eclipse Adoptium JDK 17 x64), `android-commandline-tools.zip` (Google Windows command-line tools), `gradle-9.1.0-bin.zip` (Gradle), and `platform-tools.zip` (Google Windows platform tools for Install.bat). The archives are checked for expected contents before use. Google SDK packages and Gradle/Maven dependencies still require network access on a fresh setup; alternatively install SDK platform 36, build-tools 36.0.0 and platform-tools using Android Studio, and populate the Gradle cache on a connected machine. `-Offline` prevents automatic ZIP downloads and SDK installation and passes offline mode to Gradle. Do not disable certificate validation or firewall protections.

## Install
Run **Install.bat**. The console gives steps to enable Developer options and Wireless debugging. Pair the target with its displayed pairing IP/port and code if necessary, then connect to the separate debugging IP/port. The installer discovers authorized ADB devices and identifies watches versus phones. Select the device, select a compatible APK and type YES to confirm. It installs in place with adb install -r; it never uninstalls or clears saves.

Android 11+ is required for the apps; nearby Bluetooth battles require Android 12+ and supported BLE radio roles. Use the same build signing key for upgrades. A different machine's debug key will not update an APK signed by another key. Back up pets privately before changing signing identity; the installer does not bypass signing checks.

## Controls
Phone: three physical case buttons, from top to bottom A/B/C; hold the keyhole for five seconds and confirm to reset. All watch versions: hold the top of the border on the clock screen in game for five seconds, then confirm. For battles enter the native battle menu on both devices, grant Nearby Devices permission and bring the devices close together. You only need to grant nearby devices once per device. 

## Layout
- Firmware/ — private original inputs (ignored by Git)
- Patches/ — versioned, hash-checked firmware transformations
- Artwork/Phone/, Artwork/Watch/, Artwork/Shared/ — device-specific and shared visual resources
- Source/V1..V3/ — Android projects, source and resource metadata
- Scripts/ — bootstrap, patch/build and device installer
- Tools/, Work/ — generated local dependencies and staging (ignored)
- Release/Phone APK/, Release/Watch APK/ — locally generated APKs (ignored)


## Attribution and limitations
### Upstream credits

A special thank you to **[uzugu](https://github.com/uzugu)**, developer of **[V-pet-Glyph-Matrix](https://github.com/uzugu/V-pet-Glyph-Matrix)**, for the Android/Kotlin emulator foundation that made this project possible. This project is an independently maintained adaptation of that work, rather than a GitHub-created fork. It builds on the upstream E0C6200 CPU emulation, ROM and emulator-state handling, LCD/VRAM rendering infrastructure and Digimon data support. The upstream project's work on the original V-pet battle protocol is also gratefully acknowledged.

Credit also goes to **[azya52](https://github.com/azya52)** and the contributors to **[BrickEmuPy](https://github.com/azya52/BrickEmuPy)**, whose emulator architecture is the basis of uzugu's Kotlin port.

**Gamingwithgoose / Android-Digimon-Vpet** adapts this foundation for full-screen Android phone and Wear OS virtual pets, including the device shells and watch layouts, touch controls, background service integration, firmware modifications, nearby Bluetooth battle integration, and Windows build and installation scripts.

The original upstream MIT license, including `Copyright (c) 2024 uzugu`, is preserved in [V1](Source/V1/LICENSE-upstream.txt), [V2](Source/V2/LICENSE-upstream.txt) and [V3](Source/V3/LICENSE-upstream.txt), and in [LICENSE-upstream.txt](LICENSE-upstream.txt) at the repository root.

Digimon names, graphics and firmware belong to their respective rights holders. Source availability is not a grant of rights to those assets. This is an unofficial fan project.

Cross-version native simulation was previously tested across all nine ordered version pairs; physical cross-version battles and V2/V3 phone overlay testing remain unverified. Intermittent battle audio skipping is a known issue. The APKs use the Android debug build configuration.

### V1-V3 watch audio compatibility
Android 11 audio compatibility: guard API 31 playback threshold getter, use legacy buffer capacity, recover playback after ordinary audio exceptions. V3 v1.1.3 audible playback confirmed by the user on Fossil Gen 6 (Android 11). The identical audio fix is included in all three builder source templates (V1 v1.1.14, V2/V3 v1.1.3). Android 12+ retains the existing playback threshold. V1/V2 Fossil and post-fix Galaxy hardware testing are pending. Standalone watch faces and Bluetooth compatibility on Android 11 are separate issues.
