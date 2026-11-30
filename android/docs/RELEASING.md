# Releasing Atlas RF

Release builds are minified with R8 and signed with APK Signature Scheme v2 and v3. Signing
credentials come only from environment variables, so no secret is stored in the repository or
in `gradle.properties`. Without them, `assembleRelease` produces an unsigned APK.

## One-time: create the release key

Keep the keystore and its passwords outside the repository, and back them up. If the key is
lost, installed copies can no longer be updated with a new release.

```powershell
keytool -genkeypair -v -keystore $HOME\.atlas\atlas-release.jks -alias atlas-release `
  -keyalg RSA -keysize 4096 -validity 9125 -dname "CN=Atlas RF, O=PaulinoTech"
```

`.gitignore` already excludes `*.jks`, `*.keystore` and `keystore.properties`.

## Build a signed release

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
$env:ATLAS_KEYSTORE_PATH = "$HOME\.atlas\atlas-release.jks"
$env:ATLAS_KEY_ALIAS = 'atlas-release'
$env:ATLAS_KEYSTORE_PASSWORD = '<store password>'
$env:ATLAS_KEY_PASSWORD = '<key password>'
cd android
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:detekt :app:assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`.

## Verify before publishing

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs --verbose app\build\outputs\apk\release\app-release.apk
Get-FileHash app\build\outputs\apk\release\app-release.apk -Algorithm SHA256
```

Check that v2 and v3 signatures are verified and that the certificate digest matches the
release key, not the debug key. Install it on a test device and run
`../run-device-tests.ps1 -SkipBuild` against a debug build of the same commit.

## Publish

Attach the APK, its SHA-256, the SBOM (`docs/sbom.cdx.json`) and the provenance record
(`docs/release-provenance.json`) to a GitHub release. Regenerate the SBOM and provenance when
dependencies change, and label the release as a preview until the device checks in
[the investigation notes](investigations/2026-11-30-lock-bytes-and-repeat-save.md) are complete.

```powershell
gh release create v0.7.0-preview app\build\outputs\apk\release\app-release.apk `
  docs\sbom.cdx.json docs\release-provenance.json --prerelease --title "Atlas RF 0.7.0-preview"
```
