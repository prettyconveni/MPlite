# PR review follow-up — 2026-12-12 (held cohort + #240/#241)

Follow-up to [PR_REVIEW_2026-12-12.md](PR_REVIEW_2026-12-12.md). Open at
session start: held #222, #224, #236, #238 plus new #240, #241. Also merged
the local unpushed UI-consistency `main` (16 commits) with `origin/main`
(clean `git merge-tree`, exit 0) and removed all stale local branches and
worktrees (every removed local branch tip was an ancestor of `origin/main`
or patch-equivalent per `git cherry`; two untracked leftovers from earlier
repair worktrees were archived outside the repo, not committed).

**Verdict: 6 merged (#222, #224, #236, #238, #240, #241).** #238 initially
held (see its row history in git); merged after the maintainer decision and
repairs below, verified against real Root/Shizuku/Dhizuku services on the
emulator.
All merges are true merges pushed to `main`, so GitHub closes them as merged.

| PR | Verdict | Notes |
| --- | --- | --- |
| #241 | Merged after test fix | Logic reviewed clean. Its JVM test failed on this Windows host (`setWritable(false)` on a directory returns false / keeps `canWrite()`); test now assume-skips when the host ignores the directory write bit, plus a null guard in `isDirectlyAccessible`. Follow-ups (non-blocking): routing-level instrumented test; new-file-in-RO-dir and delete-in-RO-dir escalation gaps are pre-existing. |
| #240 | Merged after fixes | Dropped the `benchmark` build type (it leaked into `test`/`check`/`connectedAndroidTest` aggregates and CI, and escaped the archive pipeline filter). Release archive dirs now suffix opt-in flags (`-abisplits`/`-r8opt`) and `build-info.json` records `r8Optimize`, so default and opt-in mappings cannot overwrite each other. Accepted explicitly: AAPT2 resource-path shortening is now default for all variants (≈0.35% universal; logical names unchanged, `res/raw/keep.xml` protects drawables) — this reverses the old `gradle.properties` offline-inspection policy. R8 optimization and ABI splits remain opt-in; CI does not set them. No size artifacts were in the PR; claims are author-measured. |
| #222 | Merged after repair | Archive rewrite via `IncrementalZipUpdater` (zip4j fallback preserving method/time/dir entries); encrypted/split archives rejected up front as failed; APK `META-INF` signatures stripped; `Outcome.failed` propagated to the dialog (no success toast on failure); folder cancel caught; regex replacement pre-validated; symlink loops/escapes guarded; new `BatchTextReplaceEngineTest` (11 tests). |
| #224 | Merged after repair | Stacked on fixed #222. Same archive/outcome treatment in `AxmlBulkReplaceEngine` (claims scan via `ZipCompat.ArchiveReader`, bounded reads capped by header size); duplicate pool offsets deduped (shared inline entry, untouched bytes verbatim); two-unit UTF-16 lengths implemented for encode/decode; mode help text corrected (all pool strings, incl. tag/attribute names); new engine tests (7) + patcher tests extended (duplicate-offset, ≥0x8000 UTF-16). |
| #236 | Merged after repair | `libc++_shared.so` pinned deterministically: vendored the RocksDB-copy per ABI (symbol superset for both Rive and RocksDB on all ABIs; hashes match the `DatabaseRuntimeLibs` runtime pins) with a build-time SHA-256 verification task that fails packaging on mismatch. Size accounted: native floor +12.08 MiB APK / +30.44 MiB installed (universal). Rive MIT notice added (`AboutLibrary` + `assets/rive-MIT.txt`). Icon contract completed to 33 kinds (parser test, `ImageSlot.RIVE_ICON`, chooser label test, `builtInSpec` case). Failed thumbnails negative-cached; viewer captures keyed by original path; single synchronized Rive init. `strings.xml` union conflict resolved keeping both blocks. |
| #238 | Merged after repair (maintainer decision applied) | Decision: original semantics stand — the render path never persists a channel preference off on transient probe failure; only an explicit toggle-on failure reverts. Repairs: tri-state peeks (throws/timeouts/binder-pending never cache as false; boolean APIs keep per-call contract); migration seeds+flag in one apply with a real fake-prefs JVM test (8 tests); `shell()` peek-only with async warm-up + `shellBlocking()` for IO callers, grant handlers invalidate routing; AppOps channel fall-through, CommandShell priority resolution with direct Dhizuku session, `StartupPrivileges` mirror-only write (no startup clearing); batch extract bounded pool, truncated-output deletion on all paths, honest cancelled counting, `APKLogger` restored; zh format-arg parity (3 keys) + completeness (135 keys added, measured — not the estimated 71), strengthened `StringGovernanceTest` (all-file orphan scan + format-arg parity), duplicate groups 45 → 41 at the existing budget via context-specific wording (two superseded dead keys removed), `build.sh` reverted to pre-PR main (gradle `-PresLocales` stays opt-in). The single textual conflict (`UI_THEME_CONSISTENCY_PLAN.md` waves/checkpoint) was resolved keeping main's checkpoint with the PR's §8.189–8.191 entries retained. Bundle kept as one merge at maintainer request after device verification (below) instead of splitting. |

## UI plan intake

`docs/UI_THEME_CONSISTENCY_PLAN.md` §3 intake updated: #222/#224 entered
Wave C (raw builders/programmatic layouts, `MpFields` migration and
draft/recreation gates open); #236 entered Waves F/C/A (viewer spinners,
thumbnail jank/negative-cache behavior, 33-kind chooser/pack coverage gates
open); #238 entered Waves B/C (channel-card probe rendering, batch dialog
targets/announcements, customizer grid gates open, §8.189–8.191 retained).
#240/#241 add no UI. Merging completes none of these migrations.

## Verification (final combined tree)

- Targeted JVM tests for every merged PR area (`BatchTextReplaceEngineTest`,
  `AxmlStringPoolPatcherTest`, `AxmlBulkReplaceEngineTest`,
  `ThemePackParserTest`, `LocalThemesTest`, `FileIconSpecTest`,
  `RiveThumbnailCacheTest`, `RiveSupportTest`,
  `AccessManagerAccessibilityTest`, `WebProjectDetectorTest`):
  **111 tests, 0 failures, 0 errors, 1 skipped** (Windows directory
  write-bit assumption) — `.\gradlew.bat :app:testLiteDebugUnitTest --tests ...`
  exit 0, BUILD SUCCESSFUL.
- Full JVM suite (pre-#238 tree): **1802 tests, 5 failed, 9 skipped**; after
  #238 repairs: **1826 tests, 4 failed, 9 skipped**. Failures are the
  verified pre-existing set (`DirSizeCacheTest`, `MpioServeProtocolTest`,
  `ShizukuDirStatParseTest`, `ShizukuListingCacheTest` — Windows-host/timing
  artifacts documented in the 2026-12-12 report);
  `ToolRegistrySidebarDefaultsTest` passes on the #238 tree. No new
  deterministic failures.
- #238 targeted JVM tests on the settled tree: **27 tests, 0 failures**
  (`PrivilegeChannelPrefsTest` 8 incl. real migration runs,
  `RegistryPeekTest` 4, `AppOpsRoutingTest` 5, `FileBackendResolutionTest` 2,
  `StringGovernanceTest` 5 incl. format-arg parity, `ArchivePasswordSupportTest` 3).
- `:app:assembleLiteDebug :app:assembleLiteDebugAndroidTest -PeditorRegressionBuild`
  exit 0; `:app:assembleFullRelease` exit 0 with the release archive pipeline
  producing `release-optimization/1.1.4-14-<sha>/…` and `build-info.json`
  recording `r8Optimize` (archive dir removed after inspection; git-ignored).
- Instrumented on `medium_phone_2(AVD) - 12` (regression package):
  `ThemeEditorDialogInstrumentedTest` + `WebPreviewDialogsInstrumentedTest`
  **7/7 passed, 0 skipped** — `connectedLiteDebugAndroidTest` exit 0,
  BUILD SUCCESSFUL in 3m 36s. This also exercises the pinned-`libc++`
  verification task in the liteDebug packaging.
- Instrumented #238 classes on the same emulator: `PrivilegeChannelsInstrumentedTest`
  + `BatchExtractProgressTest` **6/6 passed**, exit 0, BUILD SUCCESSFUL in 3m 17s.
- Real-service device checks (API 31 emulator with Magisk 26.4,
  `shizuku_server` running, Dhizuku installed; regression package only):
  Shizuku toggle-on completed the real permission dialog → "Shizuku
  connected", prefs `shizuku_channel_enabled=true` / mirror
  `working_mode=shizuku`. Killing `shizuku_server` and relaunching Settings
  showed the switch still ON with status "Unavailable" and the pref
  untouched (the decided semantics, end to end); restarting the server via
  Shizuku's rooted starter returned "Shizuku connected" with no re-toggle.
  Root toggle-on succeeded against Magisk (`Root - available`, no prompt
  thanks to a pre-granted policy). Dhizuku toggle-on completed the real
  Grant dialog → "Dhizuku permission granted". All three channel prefs true
  simultaneously (`working_mode=root` mirror). Regression app, its Magisk
  policy row and `adb root` were cleaned up afterwards; the production
  package was never touched.
- `git diff --check` clean on all merge/fix commits (fixer lanes verified
  per-commit ranges; final docs commit checked before push).

Not run: #241 routing on a privileged device (its predicate changed only
the direct-access fast path; the elevated-routing half still wants a
root/Shizuku device pass), Rive+RocksDB dual-load on a physical
arm64/x86_64 device (pinned-copy superset argument is static symbol
evidence; no sample `.riv` was available on the emulator), real TalkBack,
Dhizuku-as-sole-backend operations (Dhizuku was verified granted and
coexisting, not as the only enabled channel).
