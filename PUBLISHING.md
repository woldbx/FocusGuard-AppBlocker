# Publish FocusGuard on Google Play

## 1. Make the upload key (one time only)

Run this command in the root folder of the project. `keytool` is part of the JDK and of Android Studio.

```bash
keytool -genkeypair -v -keystore focusguard-upload.jks -alias focusguard -keyalg RSA -keysize 4096 -validity 10000
```

Then make the file `keystore.properties` in the same folder:

```properties
storeFile=focusguard-upload.jks
storePassword=YOUR_PASSWORD
keyAlias=focusguard
keyPassword=YOUR_PASSWORD
```

Git ignores both files. Do not commit them, because this repository is public. Keep a copy of the key and the password in a safe place.

## 2. Build the bundle

```bash
./gradlew :app:testDebugUnitTest :app:bundleRelease
```

The bundle is `app/build/outputs/bundle/release/app-release.aab`. For each new upload, increase `versionCode` in `app/build.gradle.kts`.

## 3. Test on a phone

Do all the steps in [ON_DEVICE_TEST_CHECKLIST.md](ON_DEVICE_TEST_CHECKLIST.md).

## 4. Fill in the Play Console

| Item | Value |
| --- | --- |
| Texts | [store/listing.md](store/listing.md) |
| Icon, feature graphic, screenshots | `store/*.png` |
| Privacy policy | `https://github.com/woldbx/FocusGuard-AppBlocker/blob/main/PRIVACY.md` (the file must be on `main`) |
| Data safety | No data collected and no data shared |
| Advertisements | No |
| App access | All functions are available without an account |
| Category (suggestion) | Productivity |

### Accessibility declaration

- **Is it an accessibility tool?** No. The primary purpose is not to help people with a disability.
- **Why is the API necessary?** "FocusGuard is an app blocker. It uses the AccessibilityService API to receive the package name of the app that opens. If the user's own rules block that app, it returns the user to the home screen. Android has no other API that lets a normal app do this immediately."
- **Personal or sensitive data:** the package name of the open app is processed only on the device. It is not stored or shared.
- **Video:** if Google asks for one, record these steps: open FocusGuard, tap **Enable in Settings**, show the notice, tap **Agree**, turn on the service, then open a blocked app.

## 5. Closed test

A personal developer account made after 13 November 2023 must first do a closed test: at least 12 testers for 14 continuous days. Then apply for production access in the Play Console.
