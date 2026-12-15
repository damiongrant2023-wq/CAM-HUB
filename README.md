# CAM HUB

A local-network camera discovery prototype for Android.

## Features

- Native Jetpack Compose dashboard
- ONVIF WS-Discovery (UDP multicast, port 3702)
- SSDP discovery (UDP multicast, port 1900)
- Automatic ONVIF stream URI lookup and playback when the camera permits it
- Live playback for camera-provided RTSP, HLS, DASH, and HTTP video stream URLs
- Minimum Android 8.0 (API 26)
- Compile SDK 35

The app scans the local Wi-Fi network on launch. ONVIF cameras that allow access
without authentication are connected automatically; protected ONVIF cameras
require the camera's username and password, which are used for ONVIF and the
camera's RTSP stream. After a successful login, the app can remember credentials
encrypted with Android Keystore and automatically reuse them on later scans.
Saved logins can be forgotten from the app. Other cameras may be discoverable
but need a compatible stream URL. The app does not guess credentials, bypass
camera authorization, or connect to proprietary cloud services. Cloud-only
cameras need an authorized vendor integration.

## Build on GitHub

1. Create a public repository named `CAM-HUB`.
2. Upload the contents of this folder, including `.github`, to the repository's `main` branch.
3. Open **Actions** and run **Build CAM HUB APK**.
4. Download `CAM-HUB-debug-apk`, extract it, and install `app-debug.apk`.

## Important limits

Discovery does not provide camera video or bypass account authorization. Cloud-only cameras, hidden protocols, and password-protected feeds require their manufacturer integrations and secure one-time authorization.
