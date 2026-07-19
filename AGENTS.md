# AGENTS.md — srw-sms

Guidance for coding agents working in this repository.

## Destructive operations — ASK FIRST

Do **not** run any destructive or potentially irreversible action without explicit user approval. This includes, but is not limited to:

- `adb uninstall <package>` — wipes the app's Room DB, spam rules, folder overrides, MMS state, and app-private storage
- `adb clear` / `pm clear` / `adb shell pm clear`
- `git reset --hard`, `git clean -fd`, force-push, branch deletion
- Wiping or recreating emulator/device data
- Deleting files outside `/tmp`
- Re-running Room migrations destructively or `fallbackToDestructiveMigrationFrom`

If `adb install -r` fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` (signature mismatch), stop and ask the user — do **not** fall back to `adb uninstall` automatically. The Telephony provider's SMS/MMS rows survive an uninstall, but the app's local UX state does not. Offer recovery options (e.g. re-import via ☰ → Import history) only after the user has chosen.

## What this app is

**srw-sms** is an Android default SMS/MMS app (package `com.srwalter.sms`) built incrementally from [PLAN.md](PLAN.md).

- **UI:** Jetpack Compose + Material3 + Navigation + Hilt ViewModels  
- **Architecture:** multi-module DAG with Room as UX source of truth and dual-write to Telephony  
- **Min SDK 29**, target/compile 34, Kotlin 17  

### Module DAG (do not invert)

```
app  →  ui, telephony, data, domain, core:*
ui   →  domain, core:model, core:common   (NOT data/telephony)
telephony → domain, core:*
data → domain, core:*
domain → core:model, core:common
```

Ports live in `domain`; implementations in `data` / `telephony`; wiring in `app` Hilt modules.

## Build / test / install

```bash
./gradlew :domain:test :telephony:test :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.srwalter.sms/.MainActivity
```

Room: **v6→v7 is non-destructive** (`Migrations.MIGRATION_6_7` adds reaction columns and **backfills** existing rows via `ReactionParser` once at upgrade).  
Manual re-scan: **Diagnostics → Scan for reactions** (`backfillReactionsFromBodies`). Do **not** auto-run on every app start.  
Versions 1–5 still use `fallbackToDestructiveMigrationFrom(1..5)`. Prefer additive migrations for future bumps.

## Key product rules (from PLAN + shipping work)

### Folders

Auto: **Spam > Contacts > Inbox** (`FolderRouter`).  
**Archive** is sticky override only (`folder_override = ARCHIVE`); not auto-assigned.

- Contacts: any participant with `contact_id`  
- Default main tab: **Contacts**  
- Archive lives under ☰ menu (not bottom tabs)  
- **New inbound message clears ARCHIVE override** (conversation unarchives)

### SMS ingest

- Room durability first; provider dual-write best-effort  
- Idempotency keys; spam classify fail-open  
- Contact resolve + folder recompute after upsert  

### MMS

- Notification → download (`requestNetwork` + APN/proxy) → parse RetrieveConf → Room + provider  
- **WSP multipart.related** well-known code `0x33` (short-int `0xB3`)  
- Group threads keyed by **remote participant set** (From + To − self)  
- SMIL kept for layout; junk 21-byte “application/smil” stubs discarded  
- On launch: `MmsPduRepair` re-parses `files/mms/*/retrieveconf.bin` for placeholders; rethreads mis-filed groups  
- Keep `retrieveconf.bin` ~7 days for repair  

### Recipients / send

- `PhoneNormalize`: NANP 10-digit → `+1…`; short codes 3–6 digits  
- Outbound validates/normalizes/dedupes; reject names/junk  
- Compose To field: contact autocomplete  

### Import

- SMS then MMS (history import); MMS progress is phase-aware (`ImportProgressStore`)  
- Group MMS import collects **all** addr rows (From/To/Cc), not first only  

### Reactions (SMS)

- `ReactionParser` handles iMessage Tapback SMS fallbacks and Google “Reacted 👍 to …”  
- Stored as message rows with `reaction_emoji` + `reaction_to_message_id`  
- UI hides reaction rows; shows emoji chip on the **target** bubble  
- **Notifications only if target message direction is OUT** (reacted to something we sent)

### UI conventions

- Conversation ☰: Rename (groups), Archive/Unarchive, Not spam, Spam  
- Main ☰ order: Archive, Notifications, Spam rules, MMS, Diagnostics, Import history  
- Message list scrolls to newest on open  
- Timestamps on each bubble  

## Files agents touch often

| Area | Path |
|------|------|
| Folder UI / thread | `ui/.../FolderScreens.kt` |
| ViewModel | `ui/.../MessagingViewModel.kt` |
| Room + import | `data/.../MessageRepositoryImpl.kt`, `MmsImportHelper.kt`, `SmsImportWorker.kt` |
| SMS ingest | `domain/.../IngestSmsUseCase.kt` |
| MMS ingest | `domain/.../IngestDownloadedMmsUseCase.kt` |
| PDU parse | `telephony/.../RetrieveConfParser.kt` |
| Ports | `domain/.../ports/Repositories.kt`, `MmsPorts.kt` |
| Design | `PLAN.md` |

## Coding norms

- Prefer editing existing files; no drive-by refactors  
- Match existing style; skip speculative abstractions  
- Domain stays pure JVM (unit-testable)  
- After behavior changes: `./gradlew :domain:test :app:assembleDebug` at minimum  
- Prefer small, focused commits  

## Dual-write / durability (short)

- Never skip Room because provider failed  
- `pending_provider_delete` gates import/observer resurrection  
- `self_write_log` suppresses echo from our own provider writes  

## Permissions / ROM notes

- Default SMS role required for full pipeline  
- `READ_CONTACTS`, `READ_PHONE_STATE`, `POST_NOTIFICATIONS` as needed  
- GrapheneOS: **INTERNET** may be runtime; hold MMS `NetworkCallback` for retrieve  
- AT&T: prefer APN MMS proxy; cleartext HTTP allowed for MMSC via network security config  

## Out of scope / not done

- Full RCS stack (only SMS reaction fallbacks)  
- Sending reactions  
- Soft delete / undo  
- Non-destructive Room migrations (destructive fallback today)  
