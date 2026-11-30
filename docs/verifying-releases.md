# Verifying a Sovervox release

Releases are built on the author's machine, signed with the Sovervox release key, and published with a SHA-256 checksum. Nothing else is a Sovervox build.

## 1. Signed by the right key

The signing certificate must have this SHA-256 fingerprint:

```
10:1D:D0:12:6A:FC:CE:E7:2E:B1:D2:B1:73:D5:11:AA:61:E3:B3:C7:A7:E7:E2:9C:13:B5:00:11:C1:B7:CC:A0
```

On a desktop with `apksigner`:

```bash
apksigner verify --print-certs Sovervox-x.y.z-arm64-v8a.apk
```

On the phone itself, `apksigner` is not available, so compare what the installer shows — or check with `adb`:

```bash
adb shell pm dump app.sovervox.assistant | grep -A2 "signatures"
```

If you upgrade from a build signed by a different key, Android refuses the install; uninstall loses your settings (API key, voiceprint, models must be redownloaded).

## 2. The checksum matches

Each release lists the SHA-256 of the APK next to it. Verify before installing:

```bash
sha256sum Sovervox-x.y.z-arm64-v8a.apk
```

## 3. F-Droid

F-Droid builds Sovervox from source and signs it with F-Droid's key, not the release key, so the fingerprints differ there. Once the app is listed, the F-Droid build is the easier path — F-Droid also runs its own reproducible-build comparison against the published APK.

## Release key custody

`keystore.properties` (store path + passwords) and the `.jks` file stay offline on the build machine and are never committed. Only the public certificate fingerprint above is published. Losing the key means every future release needs a new install (new signature), so it is backed up.
