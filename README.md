# UVC Camera App

A React Native app for connecting and streaming video from UVC (USB Video Class) cameras on Android devices using custom native implementation.

## 🚀 Quick Start

### Prerequisites
- Node.js (>=20)
- Android SDK
- React Native development environment
- Android device with USB OTG support

### Running the App

1. **Install dependencies:**
   ```bash
   npm install
   ```

2. **Connect your Android device:**
   ```bash
   # Via USB
   adb devices
   
   # Or via WiFi (after USB connection)
   adb tcpip 5555
   adb connect <DEVICE_IP>:5555
   ```

3. **Run the app:**
   ```bash
   # USB connection
   npx react-native run-android
   
   # WiFi connection
   npx react-native run-android --device "<DEVICE_IP>:5555"
   ```

## 📹 Adding UVC Camera Devices

### Hardware Setup
1. Connect UVC camera to Android device using **USB-C to USB-A OTG adapter**
2. Ensure your Android device supports USB OTG (most modern devices do)

### Supported Cameras
This app uses **custom UVC implementation** and should work with most UVC-compatible cameras:

- **Tested:** FaceCam 1000X (VID: 1112, PID: 28815)
- **Formats:** MJPEG, YUY2 (uncompressed)
- **Resolutions:** 640x480, 1280x720, and others
- **Frame rates:** 30fps, 25fps, 15fps

### App Usage
1. **Launch the app** - Should auto-detect connected UVC cameras
2. **Grant USB permissions** when prompted
3. **Select camera** from dropdown (if multiple devices)
4. **Tap "Start Streaming"** to begin video capture
5. **Tap "Stop Streaming"** to end session

### Troubleshooting

**Camera not detected:**
- Check USB OTG adapter connection
- Try different USB port/adapter
- Restart app after connecting camera
- Check Android USB Host support

**Permission denied:**
- Grant USB device permissions in system dialog
- Check app has camera permissions
- Try disconnecting/reconnecting camera

**No video stream:**
- Check camera format compatibility (MJPEG recommended)
- Verify camera works with other apps
- Check device logs: `adb logcat -s UvcCameraModule`

## 🔧 Technical Details

### Architecture
- **React Native 0.81.1** - Main framework
- **Custom Native Modules** - Direct Android USB Host API integration
- **No external UVC libraries** - Pure Android implementation

### Key Files
- `UvcCameraModule.java` - Core UVC camera logic
- `UvcCameraView.java` - Video display component
- `App.tsx` - Main React Native interface

## 📱 Building APK

```bash
cd android
./gradlew assembleDebug
```

APK location: `android/app/build/outputs/apk/debug/app-debug.apk`

## 🐛 Debug Logging

Monitor real-time logs:
```bash
adb logcat -s UvcCameraModule:D ReactNativeJS:D
```

---

This is a new [**React Native**](https://reactnative.dev) project, bootstrapped using [`@react-native-community/cli`](https://github.com/react-native-community/cli).

# Getting Started

> **Note**: Make sure you have completed the [Set Up Your Environment](https://reactnative.dev/docs/set-up-your-environment) guide before proceeding.

## Step 1: Start Metro

First, you will need to run **Metro**, the JavaScript build tool for React Native.

To start the Metro dev server, run the following command from the root of your React Native project:

```sh
# Using npm
npm start

# OR using Yarn
yarn start
```

## Step 2: Build and run your app

With Metro running, open a new terminal window/pane from the root of your React Native project, and use one of the following commands to build and run your Android or iOS app:

### Android

```sh
# Using npm
npm run android

# OR using Yarn
yarn android
```

### iOS

For iOS, remember to install CocoaPods dependencies (this only needs to be run on first clone or after updating native deps).

The first time you create a new project, run the Ruby bundler to install CocoaPods itself:

```sh
bundle install
```

Then, and every time you update your native dependencies, run:

```sh
bundle exec pod install
```

For more information, please visit [CocoaPods Getting Started guide](https://guides.cocoapods.org/using/getting-started.html).

```sh
# Using npm
npm run ios

# OR using Yarn
yarn ios
```

If everything is set up correctly, you should see your new app running in the Android Emulator, iOS Simulator, or your connected device.

This is one way to run your app — you can also build it directly from Android Studio or Xcode.

## Step 3: Modify your app

Now that you have successfully run the app, let's make changes!

Open `App.tsx` in your text editor of choice and make some changes. When you save, your app will automatically update and reflect these changes — this is powered by [Fast Refresh](https://reactnative.dev/docs/fast-refresh).

When you want to forcefully reload, for example to reset the state of your app, you can perform a full reload:

- **Android**: Press the <kbd>R</kbd> key twice or select **"Reload"** from the **Dev Menu**, accessed via <kbd>Ctrl</kbd> + <kbd>M</kbd> (Windows/Linux) or <kbd>Cmd ⌘</kbd> + <kbd>M</kbd> (macOS).
- **iOS**: Press <kbd>R</kbd> in iOS Simulator.

## Congratulations! :tada:

You've successfully run and modified your React Native App. :partying_face:

### Now what?

- If you want to add this new React Native code to an existing application, check out the [Integration guide](https://reactnative.dev/docs/integration-with-existing-apps).
- If you're curious to learn more about React Native, check out the [docs](https://reactnative.dev/docs/getting-started).

# Troubleshooting

If you're having issues getting the above steps to work, see the [Troubleshooting](https://reactnative.dev/docs/troubleshooting) page.

# Learn More

To learn more about React Native, take a look at the following resources:

- [React Native Website](https://reactnative.dev) - learn more about React Native.
- [Getting Started](https://reactnative.dev/docs/environment-setup) - an **overview** of React Native and how setup your environment.
- [Learn the Basics](https://reactnative.dev/docs/getting-started) - a **guided tour** of the React Native **basics**.
- [Blog](https://reactnative.dev/blog) - read the latest official React Native **Blog** posts.
- [`@facebook/react-native`](https://github.com/facebook/react-native) - the Open Source; GitHub **repository** for React Native.
