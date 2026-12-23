# ExploreSense Android signing and checkpoint builds

## Build modes

Run Android Check manually on the development branch only at checkpoints. No push-triggered builds.
- arm64-test (default): WebBeta, package org.exploresense.app.test, upstream debug key for internal tests only.
- all-test: ARM64 WebBeta and ARM32 FdroidDebug, both internal tests.
- arm64-release: WebRelease, package org.exploresense.app, requires a project-owned private key. Never falls back to the public upstream debug key.

## Create and keep the release key locally

On the maintainer's computer with a JDK installed:

```bash
umask 077
keytool -genkeypair -storetype PKCS12 -keystore exploresense-release.p12 \
  -alias ExploreSense -keyalg RSA -keysize 3072 -validity 10000 \
  -dname "CN=ExploreSense"
```

Choose a strong password when prompted. Keep the keystore and password in separate protected backups. Do not commit the keystore or disclose the password in chats or logs. Future upgrades must use the same release key.

For GitHub Actions, create two repository Actions secrets via Settings > Secrets and variables > Actions:
- EXPLORESENSE_RELEASE_KEYSTORE_BASE64: base64-encoded contents of the PKCS12 file (use `base64 -w0 exploresense-release.p12` on Linux, copy directly into the secret field).
- EXPLORESENSE_RELEASE_PASSWORD: the keystore password.

The alias is ExploreSense, and PKCS12 uses the same password for key and store. The workflow decodes the key only on the release runner, removes it after compilation, and uploads only the APK. Alternatively, set EXPLORESENSE_RELEASE_KEYSTORE to the absolute path and EXPLORESENSE_RELEASE_PASSWORD in a local shell environment and run `cd android && ./gradlew -Parm64 assembleWebRelease`. Do not put credentials in the command line or shell history.

Test APKs and release APKs have different application IDs, so installing release will not overwrite the beta or migrate its app-private data. Export bookmarks/tracks before switching. Never use the upstream debug key for public releases.
