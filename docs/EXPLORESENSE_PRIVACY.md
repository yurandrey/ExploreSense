# ExploreSense privacy and network requirements

Non-negotiable: no telemetry, analytics, tracking, advertising identifiers, usage statistics, silent diagnostic transmission, or mandatory accounts. Do not collect data beyond a feature's legitimate needs. Do not send local routes, tracks, positions, sensor data, search history, or logs to a remote service unless that data is necessary for an explicitly selected user feature. No automatic crash-report submission. Local crash reports may be copied to the clipboard on request, with a warning that their contents may be sensitive. Optional local diagnostic logging remains user-controlled.

## Network policy (agreed requirements; central enforcement not yet implemented)

- Strict offline: no application-originated internet traffic, including background jobs and retries. Local navigation and stored data continue to work.
- Downloads only (proposed default): allow explicitly requested or configured background map, imagery, terrain, weather and other reference-data downloads, including required metadata. No unrelated outgoing user content.
- Full functional networking: also allow explicitly enabled online features, e.g. submitting user-created OSM edits, requested sharing and supported network devices. Never permits telemetry or silent diagnostic transmission.
- Background transfers are allowed for authorized functionality, not as a general exception. Users must be able to cancel them; policy changes must stop disallowed work. Distinguish internet access from user-selected local BLE, USB and LAN device connections.
- Document network endpoints, payloads, and triggers; account for native HTTP, Android workers, external intents, location providers and libraries. Test cold launch, idle operation and all modes with traffic inspection before asserting compliance.
- Network providers may see necessary request metadata (IP, requested tile/region). Do not send additional position/history/identifiers.

## Implemented in this checkpoint (not yet built or runtime-tested)

- Crash screen copies only local crash reports, explicitly on request. No zip/email workflow, no attached search history or location. Report content can contain sensitive information. The restart-and-discard action removes the pending reports and returns to the normal splash path.
- Fatal startup errors can be copied locally. General bug reporting opens the project issues page without attaching logs.
- Disable Android app backup and exclude application data from legacy and Android 12+ backup/transfer rules.
- Google location services remain opt-in (default false). System/third-party provider behavior must be audited separately.
- Network mode switches and complete native/dependency/worker audit are outstanding. These changes do not constitute verified zero-traffic operation.

## V0.1: first enforcement layer

Added persisted network mode (Downloads only by default; offline before initialization), settings selector, guards in the native synchronous HTTP bridge and chunk downloader, OSM background upload and direct avatar fetch, and disconnect of registered revoked requests. Download classification covers current map files and metadata; map metaserver purpose marker is stripped before transmission. Offline/download modes request GPS only instead of fused/network providers. A-GPS is now separately controlled as described below. System GNSS assistance and third-party apps are outside app control. Explicit browser links are external actions, not controlled by the app HTTP gate. Unknown HTTP operations are full-mode only; complete inventory, redirect handling, purpose-specific authorization for full mode, direct network call audit and packet tests remain required. Mode changes are not an OS firewall and cannot retract already sent bytes. No compilation or runtime test has been done for this commit.

## Independent A-GPS preference

Enabled by default in all three network modes. Only requests Android GNSS assistance while navigation location updates are started, with precise location permission, a connected network and an enabled GPS provider. Retains the 16-hour throttle on accepted requests and does not attempt to contact assistance servers directly. This setting is an explicit exception to the application's offline HTTP policy; disabling it suppresses ExploreSense requests, not independent Android, chipset or carrier assistance. Google/fused and network-based location providers remain governed by the previously implemented network-mode rules. Vendor assistance may use mobile data and does not guarantee a fix. Android integration has not yet been compiled.

## Pre-checkpoint hardening

Search history is opt-in for fresh profiles; explicit saved choices remain respected. The Java recents entry point refuses to save or return history when disabled. Turning it off in settings clears the existing history. Android HTTP logs redact URL userinfo/path/query/fragment and map-chunk errors no longer print headers or raw request URLs. HTTP request/response streams close even on cancellation or an exception, and policy is checked during stream transfers. This does not yet certify all native logs, redirects, explicit custom server authentication, external document providers, Android services or all dependencies. Continue the network inventory and traffic tests before release.

Voice navigation requests installed, non-network Android TTS voices only. Voice selection and each queued utterance reject voices reported by the engine as network-dependent or not installed. Installing a voice is a separate explicit action through Android settings. An external system TTS engine is not sandboxed by ExploreSense; this check does not prove that the engine itself never communicates over the network. A-GPS assistance remains an independent preference: retry platform assistance when the connection becomes available or fixes stall, with a five-minute minimum retry interval and the existing 16-hour accepted-request interval.

## Android positioning consent

Downloads-only has a separate default-off Combined positioning in downloads mode switch. With consent, Android's native fused provider can use GNSS, Wi-Fi/cellular location and its system service; it does not enable other online app requests. Full mode retains the existing combined-provider behavior; strict offline never requests fused or network providers. A-GPS remains independently controlled, but Android may manage its own assistance data outside the app. No Google Play provider is enabled by the new switch. Diagnostics show actual registered providers, GNSS callback registration and start, and counts of received/accepted fixes. The 0/0 observed on the previous build means no callbacks were delivered to LocationHelper, not proof of a satellite or hardware fault. The new raw-provider handling, first-start recovery and combined positioning require device validation.

## Full access limitations and positioning cadence

Full mode permits unclassified HTTP operations as ONLINE_FEATURE, not just map downloads. Known existing online behavior includes map downloads and metadata, OSM authorization and account-related requests, and background upload of pending map edits when already authorized. System fused positioning may consult network location services; Google Play Services remains separately opt-in. The traffic manager is not currently integrated with an active traffic provider in the CoMaps framework. Normal search, routing, tracks and bookmarks are local; no automatic diagnostic upload is implemented. Full mode is not a verified allowlist or proof of zero telemetry: complete endpoint/payload audit, redirect handling and traffic inspection are still outstanding. Android services and explicitly opened external apps are outside this HTTP gate.

Native Android positioning now requests raw GPS in all modes with precise permission and, only when combined positioning is permitted, also requests fused (or network fallback if fused unavailable). The app requests zero update distance and no batching for fused. It cannot guarantee the OS will honor the desired interval; no simulated fixes are generated. Raw GPS is requested directly through the platform named-provider API. These changes do not authorize any additional application HTTP operations.

## Fixed capability policy (supersedes the three modes above)

Map downloads and marked read-only map metadata requests are permitted; generic online operations are denied, including previously allowed FULL operations. A-GPS and Android combined positioning are always permitted when the device supports them. Google Play fused remains an optional separately selected provider. Old network-mode preferences are removed; the old mode APIs are retained temporarily for source compatibility but cannot grant HTTP access. Map requests use a generic ExploreSense user agent; app build and device model are not added by these Java request paths. Credentials in URLs, headers or bodies are not authorized. Map version and region in download URLs are necessary for the map protocol. Android services, custom map servers and redirects need separate verification. No build or network capture has been run.

## Accounts and voice guidance removal

Removed the settings/profile entry, map-menu and customizable shortcut for adding OSM places, and editor entry actions. Legacy OsmOAuth Java API is inert and clears stored username, token, changeset count and cached avatar at initialization; existing pending upload workers are cancelled and their legacy class does nothing even if invoked. Native upload bridge removed. Local pending map edits are not erased automatically; they cannot be uploaded by this Android path. Removed voice settings, Android Auto voice toggle, TTS initialization and turn speech dispatch. Visual navigation and local speed-camera warning beep retained. Unreachable legacy editor/TTS source, resource and native dependencies still need a separate removal audit. No compilation or runtime test yet.

Disabled external review submission and OSM editor activities in Android manifest, stopped native edit-save/note/create entry points, removed native OSM authentication bridge and replaced TTS engine implementation with an inert compatibility surface. Old OSM edits are not silently deleted. Metadata discovery is restricted to the configured official HTTPS /servers endpoint (cdn-us-1.comaps.app); only numeric map data version is kept, not build/version or language. Metadata redirects are disabled; static CDN defaults remain the fallback. Map chunk redirects still require further audit. Other platforms are not part of this Android-only cleanup. Source changes have not been built.

Android map chunk transfers now follow up to five explicit redirects, rechecking that each target is a map resource with no URL credentials and rejecting HTTPS downgrades. The dead POST-body writer and generic HTTP body writer are removed. A map mirror requiring authorization or a redirect to a resource without the expected extension will fail rather than bypass policy; standard CoMaps mirror compatibility needs phone testing. The app permits user-selected custom map servers and the provider sees the requested resource/IP. This is not a network capture or a sandbox for the operating system.

## Android integration cleanup

Android Auto service, advertised metadata, car permissions and navigation settings entry removed. The external NavigationContentProvider is explicitly disabled and not exported; it previously provided navigation data to apps granted a custom permission. Existing car classes/dependencies remain until the remaining compile-time references are audited. Ratings/review access removed from the place card; read-only map data and local bookmarks retained. Removed storage-failure emulation preference from advanced settings; local diagnostic logging remains opt-in. The existing bookmark backup uses a user-selected document provider and may include cloud-backed destinations; a complete explicit local archive/restore will be developed separately. No unrelated saved data deleted.

Local network activity screen records only host, functional category, attempt/blocked count, payload byte count and last HTTP status in a bounded in-memory table. No full URL, query, credentials, body, location, persistent log, analytics or export other than voluntary clipboard copy. Android UID counters are shown separately since boot where supported; these are not a packet capture and exclude system location-service traffic charged to other UIDs. The app HTTP request body remains prohibited. Reset clears session rows; in-flight records created before reset are discarded from the view. Added JVM test for host-only storage and counters.

## Portable settings archive v1

Explicit local JSON export/import for a fixed subset of appearance, map controls, panel fields, coordinate format, GPS interval, auto-download and screen settings. No raw private folders, credentials, permissions, search history, positions, paths or logs. Local external-storage document provider only; bounded 64 KiB input, version and full typed schema validation, AtomicFile staging, user confirmation and cancel. Applies after native core initialization before theme setup on a cold launch. Native settings writes are not an atomic transaction; failure is reported. Existing KMZ bookmark/track backup remains separate; complete single-file archive not yet implemented. Compilation and device tests pending.

## Map request minimization follow-up

Map-file URLs (including redirects) with query strings or fragments are rejected; the standard CoMaps path-based downloader remains supported. Signed URL/custom mirror schemes using query parameters will not work under this policy. Metadata requests no longer forward conditional ETag/time or Range headers, return Set-Cookie/Set-Cookie2 headers to JNI, or log full URLs in Java. Existing native downloader logs still need review, and global OS HTTP behavior is not a packet capture. Tests added for query/fragment rejection; real server compatibility remains to be verified.

## Backup retention safety

New bookmark backups use unique ExploreSense-prefixed folders containing bookmarks.kmz and a small ownership marker created only after copying succeeds. Retention considers only folders with the exact two-file layout and verified marker content. Deletes only the two named files, never recursively deletes a directory; intentionally leaves empty directories to avoid concurrent external-write races. Older backup folders are preserved, and malformed or modified backups are excluded from retention. Supported retention values are 3 or 10. The full single-file backup remains separate future work.

## Backup export correctness

Native KMZ export now uses unique temporary output files and ordinal ASCII archive member names; a category write failure aborts the export instead of silently omitting data. Android backup requests have a separate JNI callback channel from ordinary sharing, with one active backup snapshot; results are delivered on the UI thread, not using a JNIEnv captured on a different thread. Periodic/manual backup use the dedicated API. Source-level changes not yet compiled.

## Portable user data archive v1

Settings > Data management > User data archive: manual local ZIP export/import of version marker, supported settings JSON, optional KMZ of nonempty saved bookmark/track categories. No maps, unsaved active tracks, empty collections, logs or credentials. Outer size limit 256 MiB, nested KML 512 MiB total/128 MiB per entry, 2048 entries. Validate exact outer entries, version, settings schema, CRC and bounded decompression; repack nested KML with fixed names before passing to the existing importer. Validation concerns archive structure, not full semantic correctness of every KML record. Import stages settings for next cold launch and submits bookmarks/tracks to existing asynchronous importer; it is additive, not a transactional replacement. Duplicates/partial semantic imports are possible; UI reports queued, not completed. User is explicitly warned. Android compile and device validation pending.
