# OneUI Bar 📱

A lightweight, dedicated **LSPosed (Xposed)** module for Samsung Galaxy devices running **One UI** (Android 15+ / One UI 7.x & One UI 8.5+).

Focused exclusively on **one single feature**: **modifying the maximum number of notification icons displayed in the status bar** without any extra bloat, unwanted toggles, or unnecessary background services.

---

## ✨ Features

* **Dedicated Icon Cap Customization**: Override Samsung's default restriction (which forces "+N" overflow dots after only 3 or 4 notifications) to display anywhere from **1 to 20 notification icons**.
* **One UI Architecture Support**:
  * **One UI 7.x**: Intercepts `NotificationIconContainer.shouldForceOverflow(int, int, float, int)` and clears `mMaxStaticIcons` cap in `initResources()`.
  * **One UI 8.5+**: Intercepts `NotificationIconContainer.shouldForceOverflow(int, float, int)`, removes the cap in `NotificationIconContainerStatusBarViewModel`, and synchronizes Lockscreen FaceWidget notification icons.
* **Modern LibXposed v102**: Uses high-performance inter-process remote file channels (`openRemoteFile`) rather than deprecated world-readable files or bulky ContentProviders.
* **Pure & Minimal**: Only injects into `com.android.systemui` (`scope.list`), ensuring zero memory overhead on other applications and zero battery drain.
* **Modern Material 3 / One UI Inspired Interface**: Clean Jetpack Compose UI with dynamic color support, module status indicator, numeric stepper buttons, and interactive slider.

---

## 🛠️ Project Structure

```
OneUI Bar/
├── app/       # Settings UI in Jetpack Compose, DataStore, and XposedService bridge
├── common/    # Shared Preference model, One UI version detectors, and JSON serializers
├── hook/      # LibXposed entry point, NotificationIconContainer hooks, and reflection engine
└── stub/      # Android internal SystemProperties stub
```

---

## 🚀 Building the Project

### Prerequisites
* JDK 17 or higher (JDK 17–25 supported)
* Android SDK with API 36 / 37 installed (`platforms/android-36` or `platforms/android-37.0`)
* Set your `ANDROID_HOME` or ensure `local.properties` contains `sdk.dir`:
  ```properties
  sdk.dir=/home/faisal/Android/Sdk
  ```

### Build Commands
To build the debug APK:
```bash
./gradlew assembleDebug
```

The compiled APK will be located at:
```
app/build/outputs/apk/debug/app-debug.apk
```

---

## 📲 Installation & Setup

1. **Prerequisites**: A rooted Samsung Galaxy device with **Magisk / KernelSU / APatch** and **Zygisk-LSPosed** installed.
2. **Install**: Transfer and install `app-debug.apk` or `app-release.apk` on your device.
3. **Activate in LSPosed**:
   * Open the **LSPosed** manager application.
   * Tap the **Modules** tab and locate **OneUI Bar**.
   * Toggle the module switch to **Enable**.
   * Confirm that **System UI** (`com.android.systemui`) is checked in the scope list.
4. **Apply Hooks**:
   * Restart SystemUI (you can tap **Restart SystemUI** inside the app if root is granted, or reboot your phone).
5. **Configure**: Open **OneUI Bar**, enable the toggle, and adjust the slider to your preferred number of status bar icons.
