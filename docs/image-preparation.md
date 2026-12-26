# iOS image preparation and IPSW cache

Hyper iOS does not ship Apple files. The in-app IPSW download workflow is implemented (v0.2.3); building `image/root` from the cached IPSW is the next milestone. Both follow this contract.

## Pinned IPSW

[`profiles/ipsw-iphone14-7-27.2.1.toml`](../profiles/ipsw-iphone14-7-27.2.1.toml) pins the iDroid v0.12.0 default firmware:

| Field | Value |
| --- | --- |
| Device | `iPhone14,7` (iPhone 14) |
| System / build | iOS `27.2.1` (`24B156`) |
| File | `iPhone14,7_27.2.1_24B156_Restore.ipsw` |
| Size | 11,435,790,353 bytes (10.65 GiB) |
| SHA-256 | `ebff2c5b5f11cf3d77fae9e1e3d245548e46b741cfc39d121ba1f1e87f56f854` |
| Source | Apple CDN (`updates.cdn-apple.com/2026FallFCS/...`) |

## IPSW download cache: the phone's normal Download folder

- **Download the IPSW once, into the shared Download folder** on the device: `/storage/emulated/0/Download/` — the ordinary **Downloads** folder visible in Files, the browser and the system picker (`Download/iPhone14,7_27.2.1_24B156_Restore.ipsw`).
- **Keep the IPSW there.** Do not move it into app-private storage and do not delete it after building or after a boot. It is the reusable source for reinstalling/resetting the iOS install.
- **Reuse before re-downloading.** Before any download, image rebuild or reset, look for a matching IPSW in the Download folder. If its size and SHA-256 match the pinned image profile, use it directly with no network access. Download again only when no valid cached file exists and the user confirms (Wi-Fi/charging/space checks first).
- **Verify before use.** Check the file size and SHA-256 against the pinned image profile (e.g. `iPhone18,2` iOS 27.x profile). On a mismatch, refuse to use it: show the expected/actual hash and let the user choose another file in Download. Never silently overwrite or delete a user's Download file; deletion is the user's action.
- **Scoped storage.** On Android 10+ the app has no storage permission. It can save to the shared Download collection through `MediaStore.Downloads` (user-initiated), and can read an existing downloaded IPSW through the system document picker (`ACTION_OPEN_DOCUMENT`) or `MediaStore` read access. Termux paths under `~/storage/downloads/` map to the same shared Download folder after `termux-setup-storage`.
- **Reset flow.** Reset deletes/rebuilds only `image/root` and `image/manifest.json` inside `/data/local/tmp/hyperios` (stage-only). The IPSW in Download and the staged iKernel runtime stay intact, so the image can be rebuilt from the cached IPSW without downloading it again.
- **No Apple files in git or releases.** The Download-folder cache exists only on the device. IPSWs, cryptexes, kernelcaches and prepared roots are never committed, uploaded as artifacts or bundled in an APK.

## User flow

1. **Download IPSW (implemented):** user taps **Download IPSW** in the app's iOS tab. After a confirmation showing the 10.6 GiB size and free space, the app checks the shared Downloads collection first:
   - matching file with expected size + SHA-256 already in Downloads → `IPSW ready`, reused without network;
   - different-sized file present → status explains it is incomplete/corrupt; the user deletes/renames it in Downloads and taps **Check again** (the app never silently deletes a user file);
   - otherwise Android's system `DownloadManager` downloads the pinned URL directly into `/storage/emulated/0/Download/iPhone14,7_27.2.1_24B156_Restore.ipsw`, showing progress and continuing in the background with a system notification.
   When the download finishes, the app reads the file from MediaStore/Downloads, verifies the exact size and SHA-256 in chunks with progress, and marks it verified. Cancel removes the partial download. `Open Downloads` opens the system Downloads UI.
2. **Prepare / Reset image (planned):** user taps Prepare/Reset. The app reads the verified IPSW from Download (via SAF picker or MediaStore), runs the on-device preparation tooling (iDroid's `fwprep` or equivalent) into `image/root`, writes `image/manifest.json` (profile, build, IPSW path/name, IPSW SHA-256, preparation time) and leaves the IPSW untouched in Download.
3. On reset, the app prefers the IPSW recorded in `image/manifest.json` if it still exists in Download with a matching SHA-256, otherwise falls back to any valid matching IPSW in Download, and only then asks to download again.

## Implementation notes (v0.2.3)

- `IpswManager.java` holds the pin and uses `DownloadManager.Request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, FILE_NAME)`; it queries the download by saved ID across activity pauses/restarts and polls progress while visible.
- Existing files are discovered through `MediaStore.Downloads` (`DISPLAY_NAME = iPhone14,7_27.2.1_24B156_Restore.ipsw`), requiring no storage permission.
- SHA-256 verification runs on a background executor (`MessageDigest("SHA-256")`) and stores the verified URI + hash in app-private SharedPreferences; a changed URI or `Check again` re-verifies.
- The app declares only `INTERNET` for this user-initiated download; it has no storage permission and never writes to system partitions.

## Image contract (stage)

```
/data/local/tmp/hyperios/image/
├── manifest.json     # profile/build, ipsw { path, sha256, size }, root_dir, prepared_at
└── root/             # iDroid-compatible prepared root (System + Data volumes, registry)
```

`image/manifest.json` must include the IPSW provenance (Download path/name, SHA-256, size) so a reset can find and verify the cached IPSW again. `image/root` is rebuilt by the reset; the Download IPSW and the iKernel runtime are not touched.

## Acceptance checklist

- [x] Download path and metadata are pinned in `profiles/ipsw-iphone14-7-27.2.1.toml` and implemented in `IpswManager.java` (DownloadManager → shared Downloads, 11.4 GB, SHA-256 verification, reuse, cancel).
- [ ] A fresh download lands in `/storage/emulated/0/Download/` with the expected filename and SHA-256 (needs on-device run).
- [ ] Re-running prepare/reset with airplane mode on succeeds from the cached IPSW in Download with no network request (prepare/reset still to be implemented).
- [x] A corrupted IPSW in Download is detected (size/hash mismatch), refused, and not deleted without the user asking.
- [ ] The same cached IPSW is reused after deleting only `image/root` + `image/manifest.json` (prepare/reset still to be implemented).
- [x] No IPSW or cryptex is tracked in git, uploaded as a CI artifact or included in an APK.
