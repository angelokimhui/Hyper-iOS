# iOS image preparation and IPSW cache (goal / planned)

Hyper iOS does not ship Apple files. When image preparation is implemented, it must follow this contract.

## IPSW download cache: the phone's normal Download folder

- **Download the IPSW once, into the shared Download folder** on the device: `/storage/emulated/0/Download/` — the ordinary **Downloads** folder visible in Files, the browser and the system picker (for example `Download/iPhone18,2_27.2.1_24B156_Restore.ipsw`).
- **Keep the IPSW there.** Do not move it into app-private storage and do not delete it after building or after a boot. It is the reusable source for reinstalling/resetting the iOS install.
- **Reuse before re-downloading.** Before any download, image rebuild or reset, look for a matching IPSW in the Download folder. If its size and SHA-256 match the pinned image profile, use it directly with no network access. Download again only when no valid cached file exists and the user confirms (Wi-Fi/charging/space checks first).
- **Verify before use.** Check the file size and SHA-256 against the pinned image profile (e.g. `iPhone18,2` iOS 27.x profile). On a mismatch, refuse to use it: show the expected/actual hash and let the user choose another file in Download. Never silently overwrite or delete a user's Download file; deletion is the user's action.
- **Scoped storage.** On Android 10+ the app has no storage permission. It can save to the shared Download collection through `MediaStore.Downloads` (user-initiated), and can read an existing downloaded IPSW through the system document picker (`ACTION_OPEN_DOCUMENT`) or `MediaStore` read access. Termux paths under `~/storage/downloads/` map to the same shared Download folder after `termux-setup-storage`.
- **Reset flow.** Reset deletes/rebuilds only `image/root` and `image/manifest.json` inside `/data/local/tmp/hyperios` (stage-only). The IPSW in Download and the staged iKernel runtime stay intact, so the image can be rebuilt from the cached IPSW without downloading it again.
- **No Apple files in git or releases.** The Download-folder cache exists only on the device. IPSWs, cryptexes, kernelcaches and prepared roots are never committed, uploaded as artifacts or bundled in an APK.

## Intended user flow (to implement)

1. User taps **Download IPSW** (or downloads it in the browser to Downloads). The app checks for an existing valid IPSW in Download first; if none, it downloads the pinned restore IPSW over the network with resumable progress, verifies size + SHA-256 and saves it to the shared Download folder.
2. User taps **Prepare / Reset image**. The app reads the verified IPSW from Download (via SAF picker or MediaStore), runs the on-device preparation tooling (iDroid's `fwprep` or equivalent) into `image/root`, writes `image/manifest.json` (profile, build, IPSW path/name, IPSW SHA-256, preparation time) and leaves the IPSW untouched in Download.
3. On reset, the app prefers the IPSW recorded in `image/manifest.json` if it still exists in Download with a matching SHA-256, otherwise falls back to any valid matching IPSW in Download, and only then asks to download again.

## Image contract (stage)

```
/data/local/tmp/hyperios/image/
├── manifest.json     # profile/build, ipsw { path, sha256, size }, root_dir, prepared_at
└── root/             # iDroid-compatible prepared root (System + Data volumes, registry)
```

`image/manifest.json` must include the IPSW provenance (Download path/name, SHA-256, size) so a reset can find and verify the cached IPSW again. `image/root` is rebuilt by the reset; the Download IPSW and the iKernel runtime are not touched.

## Acceptance checklist for the future implementation

- [ ] A fresh download lands in `/storage/emulated/0/Download/` with the expected filename and SHA-256.
- [ ] Re-running prepare/reset with airplane mode on succeeds from the cached IPSW in Download with no network request.
- [ ] A corrupted IPSW in Download is detected (size/hash mismatch), refused, and not deleted without the user asking.
- [ ] The same cached IPSW is reused after deleting only `image/root` + `image/manifest.json`.
- [ ] No IPSW or cryptex is tracked in git, uploaded as a CI artifact or included in an APK.
