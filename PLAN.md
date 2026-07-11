# srw-sms: Android SMS/MMS Client Design Document

| Field | Value |
|-------|--------|
| **Document title** | srw-sms — Default SMS/MMS App with Folder Routing & Anti-Spam |
| **Project** | srw-sms |
| **Author** | TBD |
| **Date** | 2026-07-11 |
| **Status** | Approved (rev 3 — design review complete; open questions resolved) |
| **Target platform** | Android 12+ (API 31) primary QA; minSdk 29 (Android 10) |
| **Audience** | Senior Android engineers implementing PLAN.md |

---

## Overview

**srw-sms** is a greenfield Android application that replaces the device’s default SMS app and provides first-class SMS and MMS send/receive, conversation threading (1:1 and group), and a three-folder taxonomy driven by spam rules and contact membership:

| Folder | Meaning |
|--------|---------|
| **Spam** | Messages matching user-configurable regular expressions (body, sender, or both) |
| **Contacts** | Non-spam conversations involving at least one known contact from `ContactsContract` |
| **Inbox** | Everything else (not spam, not known contacts) |

Notifications are controlled per folder via a policy engine that supports rate limiting (e.g., Inbox: notify at most once per 6 hours), channel sounds/vibration, DND cooperation, and modern conversation-style notifications.

The app uses Jetpack Compose for UI, a clean layered architecture with a **canonical module DAG** (`app` wires ports; `ui`/`telephony`/`data` → `domain`), Room for local UX state, and dual-write to the system Telephony provider while holding the default SMS role. **SMS-only production binaries do not declare `INTERNET`**; MMS builds add `INTERNET` solely for carrier MMSC HTTP (no analytics/exfiltration).

**Production milestone:** SMS-only with folders, spam, and notifications is a shippable product. MMS is a subsequent beta track with explicit success criteria (Pixel + 1–2 carriers), not universal OEM parity.

---

## Background & Motivation

### Current state

The workspace (`/mnt/bigdisk/home/srwalter/src/srw-sms`) is empty. This is a greenfield product; there is no legacy codebase to migrate.

### Why build this

Stock and third-party SMS clients often:

- Bundle cloud sync, ads, or analytics against message content
- Offer weak or non-configurable spam filtering
- Collapse unknown senders with contacts into one noisy inbox
- Provide coarse notification controls (all-or-nothing)

srw-sms targets users who want **local-first messaging**, **regex-level spam control**, and **folder-scoped notification quieting** without sacrificing being a real default SMS handler.

### Pain points this design addresses

1. **Default-app complexity** — Four mandatory components, role acquisition order, and provider write privileges are easy to get wrong.
2. **MMS fragility** — WAP push → network bind → download → PDU parse → media storage fails silently on many OEMs without careful transport design.
3. **Spam at scale** — Naive per-message regex without a linear-time engine freezes the receive path (ReDoS).
4. **Notification fatigue** — Unknown-sender traffic should not interrupt as often as contact messages.

---

## Goals & Non-Goals

### Goals

1. Become and remain a valid **default SMS app** (`ROLE_SMS`) with full send/receive for SMS; MMS as phased beta.
2. Persist and display **conversations** (1:1 SMS/MMS and group MMS threads).
3. Route each inbound message and its thread into **Spam / Contacts / Inbox** with one normative algorithm.
4. Support **configurable, ordered regex spam rules** (RE2 dialect) with enable/disable and a test harness.
5. Provide **per-folder notification policies**, including minimum interval rate limiting with concurrent safety.
6. Store data **locally** (Room + app-private media); dual-write system provider when default, with failure recovery.
7. Ship incrementally via a phased PR plan with tests as merge gates.

### Non-Goals (v1)

- RCS / Google Messages Chat / carrier RCS stack integration
- iMessage or cross-platform bridges
- Cloud backup/sync of messages (local export deferred; see KD-17)
- Voicemail, visual voicemail, or dialer integration
- End-to-end encryption of SMS (SMS is inherently cleartext on carrier)
- Multi-user / work profile deep support beyond standard Android behavior
- Full MMS feature parity with every OEM — success = reliable text + common attachments on Pixel + 1–2 major carriers
- Call screening / spam-call APIs
- `BlockedNumberContract` integration as primary spam UI (regex Spam folder is v1; system blocked list may be read-only later)
- Full-text search UI (schema may index later; no search PR in v1)
- Notification bubbles (`NotificationCompat` bubble metadata) — v1.1
- Separate `:telephony` process isolation — single process v1 (crash isolation is a later alternative)

---

## Key Decisions

| # | Decision | Rationale |
|---|----------|-----------|
| KD-1 | **Target minSdk 29 / targetSdk current (36 as of 2026); primary QA on API 31+** | ROLE_SMS via `RoleManager` is solid from Q; Compose + notification permission (Tiramisu+) define modern baseline. Keep 29; do not drop to 31 solely for convenience. |
| KD-2 | **Jetpack Compose + Material 3 + Navigation Compose** | Greenfield UI; best long-term maintainability. |
| KD-3 | **Canonical module DAG: `app` → {`ui`, `telephony`, `data`, `domain`}; `ui`→`domain`; `telephony`→`domain`; `data`→`domain`; domain pure + ports only. Hilt bindings in `app`.** | Single implementable graph; no `telephony`→`data` edge; no domain→data compile dependency. |
| KD-4 | **Room as source of truth for app UX; dual-write to `Telephony` provider when default** | Folders/rules/rate state need app schema; provider required for default-app contract and interop. |
| KD-5 | **Folder precedence: Spam > Contacts > Inbox** | Explicit user spam rules override contact membership. |
| KD-6 | **Normative thread folder: `folderOverride ?? (latestInbound.isSpam ? SPAM : hasKnownContact ? CONTACTS : INBOX)`** | One algorithm only. Per-message `isSpam` always stored. No `ANY_MESSAGE` mode in v1. Override sticky until cleared by “Not spam” / “Move to…”. |
| KD-7 | **Spam engine uses RE2/J (`com.google.re2j`), not `java.util.regex`** | Linear-time matching; ReDoS class of attacks eliminated for supported syntax. Document unsupported constructs (backrefs, lookaround) in UX. |
| KD-8 | **Notification rate limit in Room `notification_rate_state` with atomic CAS on single-thread notify dispatcher; intervals use `elapsedRealtime`** | Avoids dual-alert races and wall-clock jumps. |
| KD-9 | **MMS download/send via WorkManager + optional FGS; mandatory `ConnectivityManager.requestNetwork` for MMS capability when available** | Receivers must return quickly; Wi-Fi-active MMS commonly needs cellular/MMS network binding. |
| KD-10 | **`INTERNET` is declared only when MMS code ships (PR 12+), not in SMS-only production binaries. Never for analytics. Privacy copy when present: “Network used only to send/receive MMS via your carrier.” SMS path has no network I/O.** | Aligns with KD-18 SMS-only milestone; avoids Play “why network?” scrutiny before MMSC paths exist. In-process MMSC HTTP requires `INTERNET` once MMS is enabled. |
| KD-11 | **Dual-SIM: subscription-aware SmsManager; store `subscriptionId`; extraction order fixed (see Subscription ID section)** | Wrong sub breaks send/receive attribution. |
| KD-12 | **Import SMS history as soon as default + first SMS pipeline works (before MMS). Full MMS import with MMS pipeline.** | Avoid empty-app abandon when becoming default. |
| KD-13 | **DI: Hilt** (`@HiltAndroidApp`, entry points for receivers) | Team convention; wires domain ports in `app`. |
| KD-14 | **Short codes & alphanumeric senders: never resolve as Contacts unless Contacts provider has an exact match; otherwise Inbox (or Spam if rules hit)** | Most short codes are not contacts; avoids false Contacts folder. |
| KD-15 | **Outbound messages are not auto-classified as spam** (rules apply to inbound only in v1) | Prevents user self-spam on test patterns; simpler UX. |
| KD-16 | **Group compose: >1 recipient always MMS in v1** | True group threads need MMS; fan-out multi-SMS is non-goal. |
| KD-17 | **`android:allowBackup="true"` with `fullBackupContent` / data extraction rules excluding MMS media files; messages/rules included** | Useful device transfer without dumping large media; no cloud product. |
| KD-18 | **SMS-only production milestone; MMS behind `mms_enabled` flag until carrier QA passes** | Reduces risk; ship value earlier. |
| KD-19 | **Classify budget: max 100ms total wall time per message; max 32 rules evaluated; fail-open (non-spam) on budget exceed** | Protects receive path even with many rules. |
| KD-20 | **Thread identity: prefer `providerThreadId` when default; `normalizedAddressKey` fallback for import/reconcile** | OEM Threads API is interop truth; normalized key for stability when provider id missing. |
| KD-21 | **MMS max attachment size: fixed 1 MB clamp in v1** | Simple, predictable UX; reject larger outbound attachments; inbound oversized media may fail carrier-side or show partial failure. Carrier auto-detect deferred. |
| KD-22 | **`BlockedNumberContract` integration in v1.1 (not v1)** | v1 spam is regex-only; v1.1 imports system blocked numbers into Spam routing. |
| KD-23 | **Local JSON message export after SMS production milestone** | Ship folders/spam/notify first; export is post-production. |
| KD-24 | **No SQLCipher in v1 — rely on device encryption / unlock** | Threat boundary is device unlock; encrypted DB optional only if threat model expands later. |

---

## Proposed Design

### High-level architecture

Runtime call flow (adapters invoke use cases; repositories are injected into use cases by `app`):

```mermaid
flowchart TB
  subgraph AppModule["app (DI root, Manifest)"]
    Hilt[Hilt bindings: ports → impls]
  end

  subgraph UI["ui"]
    ConvList[ConversationList]
    ThreadView[ThreadDetail]
    ComposeMsg[ComposeScreen]
    Settings[Settings]
  end

  subgraph Domain["domain (pure Kotlin + port interfaces)"]
    Ports[MessageRepository / ContactRepository / ...]
    MsgUC[MessageUseCases]
    SpamUC[SpamClassifier RE2]
    FolderUC[FolderRouter]
    NotifUC[NotificationPolicyEngine]
  end

  subgraph Data["data"]
    RoomDB[(Room)]
    RepoImpl[Repository implementations]
    MediaStore[AttachmentFileStore]
  end

  subgraph Tel["telephony"]
    SmsRx[SmsDeliverReceiver]
    MmsRx[MmsWapPushReceiver]
    Headless[HeadlessSmsSendService]
    SmsSend[SmsSender]
    MmsTransport[MmsTransport + Workers]
    SysProv[Telephony Provider Writer]
    ContactsAdapter[ContactsContract adapter]
  end

  UI --> Domain
  Tel --> Domain
  Data --> Domain
  AppModule --> UI
  AppModule --> Tel
  AppModule --> Data
  AppModule --> Domain
  RepoImpl --> RoomDB
  Hilt -.->|binds| RepoImpl
  Hilt -.->|binds| ContactsAdapter
  MsgUC --> Ports
```

**Important:** Arrows are **compile-time Gradle dependencies**. Domain defines repository *interfaces*; `data` and `telephony` implement them; only `app` depends on all modules and binds interfaces → implementations. Use cases receive repository interfaces via constructor injection—they do **not** depend on the `data` module.

### Module layout (Gradle)

```
srw-sms/
  settings.gradle.kts
  build.gradle.kts
  app/                          # Application, Manifest, Hilt modules, component entry
  core:model/                   # Pure Kotlin data classes
  core:common/                  # Result types, phone normalize, clocks
  domain/                       # Use cases, ports, SpamClassifier, FolderRouter, NotificationPolicyEngine
  data/                         # Room, repository impls, DataStore
  telephony/                    # Receivers, SmsManager, MMS transport, provider bridge, contact lookup impl
  ui/                           # Compose screens, ViewModels
```

### Canonical dependency DAG (normative)

```
app  →  ui, telephony, data, domain, core:model, core:common
ui   →  domain, core:model, core:common
telephony → domain, core:model, core:common   (+ Android SDK)
data → domain, core:model, core:common        (+ Room)
domain → core:model, core:common              (NO Android framework SMS APIs)
core:* → (nothing internal)
```

**Forbidden edges:** `domain → data`, `domain → telephony`, `telephony → data`, `ui → telephony`, `ui → data` (ViewModels talk to use cases / domain ports only; if a ViewModel needs a port, inject the port interface from domain, bound in `app`).

**Why not `Platform → Data`?** Provider I/O lives in `telephony` adapters. Domain use cases orchestrate: `IngestSmsUseCase` calls `TelephonySmsWriter` (port implemented in telephony) and `MessageRepository` (port implemented in data). Telephony receivers call **use cases**, not DAOs.

### Becoming the default SMS app

#### Eligibility (manifest-required components)

Per Android KitKat+ default SMS contract, the package **must** declare all four:

| Component | Intent / permission | Purpose |
|-----------|---------------------|---------|
| `SmsDeliverReceiver` | `SMS_DELIVER` + `android:permission="android.permission.BROADCAST_SMS"` | Exclusive inbound SMS |
| `MmsWapPushReceiver` | `WAP_PUSH_DELIVER` + MIME `application/vnd.wap.mms-message` + `BROADCAST_WAP_PUSH` | Exclusive inbound MMS notification |
| `MainActivity` / compose host | **Eligibility:** `SENDTO` + schemes `sms`/`smsto`/`mms`/`mmsto` + `DEFAULT`/`BROWSABLE`. **Share-to (separate filter):** `SEND` + MIME types | External compose / share-to |
| `HeadlessSmsSendService` | `RESPOND_VIA_MESSAGE` + schemes; requires `SEND_RESPOND_VIA_MESSAGE` | Quick-response from phone UI |

#### Permissions (annotated)

| Permission | Type | Notes |
|------------|------|-------|
| `SEND_SMS`, `RECEIVE_SMS`, `READ_SMS`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH` | Runtime / role-associated | Request **after** default SMS role per Play default-handler policy |
| `READ_PHONE_STATE`, `READ_PHONE_NUMBERS` | Runtime | Dual-SIM / line number |
| `READ_CONTACTS` | Runtime | Contacts folder; degrade if denied |
| `POST_NOTIFICATIONS` | Runtime (API 33+) | After role + core perms |
| `RECEIVE_BOOT_COMPLETED` | Install-time | Reschedule MMS/import work |
| `WAKE_LOCK` | Install-time | Short critical sections only |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Install-time | **Added with MMS PRs (PR 13+)** together with `MmsForegroundService` (`foregroundServiceType=dataSync`) |
| `INTERNET` | Install-time | **Added with MMS PRs (PR 12+)** only (KD-10). Not present in SMS-only production APK. Never for analytics. |
| `ACCESS_NETWORK_STATE` | Install-time | **Added with MMS PRs** for bind/connectivity detection |
| ~~`WRITE_SMS`~~ | **Do not declare** | Pre-KitKat legacy. Third-party apps do not gain classic `WRITE_SMS`. **Writing the SMS provider is allowed because the app holds the default SMS role**, not because of this permission. |

#### Manifest skeleton (complete)

```xml
<!-- SMS production baseline. Do NOT include WRITE_SMS.
     INTERNET / ACCESS_NETWORK_STATE / FOREGROUND_SERVICE* land with MMS (PR 12–13), not here. -->
<uses-permission android:name="android.permission.SEND_SMS" />
<uses-permission android:name="android.permission.RECEIVE_SMS" />
<uses-permission android:name="android.permission.READ_SMS" />
<uses-permission android:name="android.permission.RECEIVE_MMS" />
<uses-permission android:name="android.permission.RECEIVE_WAP_PUSH" />
<uses-permission android:name="android.permission.READ_PHONE_STATE" />
<uses-permission android:name="android.permission.READ_PHONE_NUMBERS" />
<uses-permission android:name="android.permission.READ_CONTACTS" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
<uses-permission android:name="android.permission.WAKE_LOCK" />

<!-- === MMS product flavor / PR 12+ only (not in SMS-only production APK) ===
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
-->

<application ...>
  <!-- 1) Inbound SMS (default app exclusive) -->
  <receiver
      android:name=".telephony.SmsDeliverReceiver"
      android:permission="android.permission.BROADCAST_SMS"
      android:exported="true">
    <intent-filter>
      <action android:name="android.provider.Telephony.SMS_DELIVER" />
    </intent-filter>
  </receiver>

  <!-- 2) Inbound MMS WAP push (default app exclusive; stub OK while mms_enabled=false) -->
  <receiver
      android:name=".telephony.MmsWapPushReceiver"
      android:permission="android.permission.BROADCAST_WAP_PUSH"
      android:exported="true">
    <intent-filter>
      <action android:name="android.provider.Telephony.WAP_PUSH_DELIVER" />
      <data android:mimeType="application/vnd.wap.mms-message" />
    </intent-filter>
  </receiver>

  <!-- 3) Compose eligibility: SENDTO + schemes ONLY (do not pack ACTION_SEND here) -->
  <activity
      android:name=".ui.MainActivity"
      android:exported="true"
      android:launchMode="singleTop">
    <intent-filter>
      <action android:name="android.intent.action.MAIN" />
      <category android:name="android.intent.category.LAUNCHER" />
    </intent-filter>
    <!-- Default-SMS eligibility filter -->
    <intent-filter>
      <action android:name="android.intent.action.SENDTO" />
      <category android:name="android.intent.category.DEFAULT" />
      <category android:name="android.intent.category.BROWSABLE" />
      <data android:scheme="sms" />
      <data android:scheme="smsto" />
      <data android:scheme="mms" />
      <data android:scheme="mmsto" />
    </intent-filter>
    <!-- Share-to: separate SEND + MIME filter(s) -->
    <intent-filter>
      <action android:name="android.intent.action.SEND" />
      <category android:name="android.intent.category.DEFAULT" />
      <data android:mimeType="text/plain" />
      <data android:mimeType="image/*" />
      <data android:mimeType="video/*" />
      <data android:mimeType="audio/*" />
    </intent-filter>
  </activity>

  <!-- 4) Headless quick reply -->
  <service
      android:name=".telephony.HeadlessSmsSendService"
      android:permission="android.permission.SEND_RESPOND_VIA_MESSAGE"
      android:exported="true">
    <intent-filter>
      <action android:name="android.intent.action.RESPOND_VIA_MESSAGE" />
      <category android:name="android.intent.category.DEFAULT" />
      <data android:scheme="sms" />
      <data android:scheme="smsto" />
      <data android:scheme="mms" />
      <data android:scheme="mmsto" />
    </intent-filter>
  </service>

  <!-- === MMS PR 13+: long download/send FGS (not in SMS-only APK) ===
  <service
      android:name=".telephony.MmsForegroundService"
      android:exported="false"
      android:foregroundServiceType="dataSync" />
  -->

  <provider
      android:name="androidx.core.content.FileProvider"
      android:authorities="${applicationId}.fileprovider"
      android:exported="false"
      android:grantUriPermissions="true">
    <meta-data
        android:name="android.support.FILE_PROVIDER_PATHS"
        android:resource="@xml/file_paths" />
  </provider>
</application>
```

`file_paths.xml` must expose **only** `files/mms/` (and optionally `cache/share/`), never the whole files dir.

**Manifest phasing:** SMS production (PR 1–11) ships without `INTERNET` / FGS. PR 12 adds `INTERNET` + `ACCESS_NETWORK_STATE` with privacy About copy. PR 13 enables `FOREGROUND_SERVICE*` + `MmsForegroundService` when download/send uses FGS. If a product flavor merges all modules early, use Gradle manifest placeholders / product flavors so SMS-only release builds strip network perms.

Optional observer: do **not** rely on `SMS_RECEIVED` for primary ingest when we are default; `SMS_DELIVER` is authoritative.

#### Role acquisition UX

```mermaid
sequenceDiagram
  participant U as User
  participant App as srw-sms
  participant RM as RoleManager / Settings
  participant PM as PermissionController

  U->>App: First launch
  App->>App: Check RoleManager.isRoleHeld(ROLE_SMS)
  alt Not default
    App->>U: Blocking onboarding: Set as default SMS app
    U->>App: Tap Continue
    App->>RM: createRequestRoleIntent(ROLE_SMS)
    RM->>U: System role dialog
    U->>RM: Accept
    RM->>App: RESULT_OK
  end
  App->>PM: Request SMS perms, READ_CONTACTS, POST_NOTIFICATIONS
  Note over App,PM: Play policy: default role BEFORE SMS permissions
  App->>App: Start SMS import worker single-flight
  App->>U: Main folder UI
```

**API strategy:**

- **API 29+:** `RoleManager.isRoleAvailable(ROLE_SMS)`, `isRoleHeld`, `createRequestRoleIntent(ROLE_SMS)`.
- **Fallback check:** `Telephony.Sms.getDefaultSmsPackage(context) == packageName`.
- **Legacy intent:** `Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT` + `EXTRA_PACKAGE_NAME`.

**Onboarding / not-default mode (operability):**

| State | Behavior |
|-------|----------|
| Never default | Block send/compose; onboarding CTA; receivers stub no-op safely; Room empty or prior data read-only |
| Was default, role lost | Freeze provider writes; banner “Restore default SMS app”; keep Room readable; cancel pending MMS workers; diagnostics `isDefault=false` |
| Role re-acquired | Full reconcile: import catch-up by `max(provider.date)`, resume observers, re-enable send |
| Default, MMS flag off | SMS full; WAP receiver persists notification as “MMS disabled” or queues if flag flips |

Play core-functionality: app’s **primary purpose** is send/receive SMS (and MMS when enabled).

#### Provider write responsibilities (when default)

| Event | Provider URI (conceptual) |
|-------|---------------------------|
| Inbound SMS | `content://sms/inbox` |
| Outbound SMS | `content://sms/outbox` → `sent` |
| Drafts | `content://sms/draft` |
| MMS | `content://mms` + `mms/part` + `mms/addr` |
| Read/seen | Update message + conversations |
| Deletes | Delete provider **and** Room |

Room is UX SoT for folders, spam, notification bookkeeping. Provider IDs stored as `providerSmsId` / `providerMmsId` / `providerThreadId`.

---

### Dual-write saga & failure handling

#### Normative durability rule (exclusive `SMS_DELIVER`)

Because `SMS_DELIVER` is delivered **only** to the default SMS app, **this process is the sole owner of the inbound payload**. Losing it before durable storage means the message is gone forever.

**Rule (must not be weakened):**

1. **Always** persist full message content (body, address, timestamps, subId, PDU hash / raw PDUs if available) in Room (or an equivalent durable pending queue that holds the full payload) **before finishing the receiver**, regardless of provider insert outcome.
2. Best-effort insert into the Telephony provider; on success store `providerSmsId` and clear `needsProviderSync`.
3. On provider failure: set `needsProviderSync=true`, enqueue `ProviderWriteWorker` (retry 3× with backoff), still classify, still recompute folder, still notify. Metric `provider_write_fail`.
4. **Never** interpret “provider is interop truth” as “skip Room until provider succeeds.” Provider-first ordering is for *successful* dual-write bookkeeping, not for durability gating.

“Prefer provider first” means: *try* provider insert before or alongside Room for interop visibility when both can succeed—not “defer or skip Room.”

#### Inbound SMS saga (normative)

```mermaid
sequenceDiagram
  participant Rx as SmsDeliverReceiver
  participant UC as IngestSmsUseCase
  participant Prov as TelephonySmsWriter
  participant Repo as MessageRepository
  participant Cl as SpamClassifier
  participant Fr as FolderRouter
  participant N as Notifier

  Rx->>UC: ingest(parsed, idempotencyKey)
  UC->>Repo: findByIdempotencyKey → if exists, return early
  UC->>Cl: classify within budget fail-open
  UC->>Prov: insertInbox best-effort
  alt provider insert fails
    Note over UC,Repo: still Room-persist full payload
    UC->>Repo: upsertInbound providerId=null needsProviderSync=true
    UC->>Repo: enqueue ProviderWriteWorker full payload
  else provider insert OK
    UC->>Repo: self_write_log + upsertInbound with providerId
  end
  alt Room fails after provider success
    UC->>Repo: enqueue ReconcileByProviderId(providerId) + durable fallback file if needed
  end
  UC->>Fr: recomputeThreadFolder
  UC->>N: onNewMessage single-thread dispatcher
  Note over Rx: finish only after durable Room (or pending queue) write succeeded
```

| Step failure | Severity | Recovery |
|--------------|----------|----------|
| **Provider insert fails** | High | **Mandatory Room (or durable full-payload queue) write** with `providerId=null`, `needsProviderSync=true`; enqueue `ProviderWriteWorker` retry (3×) carrying full message content; classify + folder + notify as normal; metric `provider_write_fail`. Message may be missing from system provider until retry succeeds. |
| Room fails after provider OK | High | Persist providerId in `pending_reconcile` (and a tiny durable side file if Room is completely unavailable); `ReconcileWorker` loads provider row → Room. Receiver should still attempt emergency durable write of PDUs to app files if Room insert throws. |
| Room fails and provider failed | Critical | Write raw PDUs + metadata to `files/pending_sms/{idempotencyKey}.bin` before `finish()`; `PendingSmsDrainWorker` on next start inserts Room then provider. |
| Process death mid-saga | Medium | Durable Room/pending file is source of recovery. Provider row without Room → reconcile. Room with `needsProviderSync` → retry provider. |
| Duplicate deliver | Medium | Idempotency key unique index; second insert no-ops |
| **Delete in app** | Medium | **Provider delete first** while default (interop). On provider success: Room delete + `self_write_log`. On provider failure: **do not remove Room row yet**—mark `pending_provider_delete` and keep UX tombstone **or** Room-delete only after recording `pending_provider_delete` with full provider id **before** Room delete (see Delete saga below). |
| Mark read in app | Low | Room read flags + provider update; Room wins for UX badges if provider fails |

**Conflict rule (refined):**

- While default: provider is interop truth for *what other apps see*; Room is truth for *UX fields* (folder, spam, overrides, rate state).
- **Inbound exclusive path:** Room (or durable pending) is truth for *whether we still have the message* after `SMS_DELIVER`. A provider-only existence check must not re-create a user-deleted message (see observer gates).
- On reconcile from provider → Room: never wipe `folderOverride` / `isSpam`. **Skip** any provider id listed in `pending_provider_delete`.

#### Delete saga (normative — prevents resurrection)

Preferred order while holding default SMS role:

```text
1. If message.providerSmsId != null:
     try provider delete
     on success: self_write_log(DELETE, providerSmsId); Room delete; clear any pending_provider_delete
     on failure: insert pending_provider_delete(providerSmsId, roomMessageId, enqueuedAt);
                 optionally Room soft-delete (deleted=true, hidden in UI) OR hard-delete Room
                 BUT pending_provider_delete row MUST remain with providerSmsId
                 enqueue ProviderDeleteWorker
2. If providerSmsId == null (never synced): Room delete only; cancel needsProviderSync insert worker
```

**v1 choice:** After failed provider delete, **hard-delete from Room for UX** *only if* `pending_provider_delete(provider_id)` was written first. Soft-delete (`deleted=true`) is acceptable alternative and slightly safer for undo; either way the gate is the pending table, not soft-delete alone.

#### Idempotency key

Do **not** rely only on `(address, date, body, subId)`.

**Primary key (preferred):**

```
sha256( subscriptionId | originatingAddress | serviceCenter | timestampMillis
        | body | pduBlobSha256OrEmpty | format )
```

- Include raw PDU bytes hash when available from intent extras (`pdus`).
- Unique index on `messages.idempotency_key`.
- After successful provider insert, also unique index on `provider_sms_id` (non-null).

#### Self-write echo suppression & observer / import gates

Room tables:

- `self_write_log(provider_uri, provider_id, op, created_elapsed)` TTL ~5 minutes — inserts/updates/deletes we performed.
- `pending_provider_delete(provider_id PRIMARY KEY, room_message_id?, enqueued_at, attempts)` — durable until provider delete succeeds.

**Normative ContentObserver / import / catch-up filter** for each provider row id `P`:

```text
if P in self_write_log (recent) → skip (echo)
if P in pending_provider_delete → skip upsert; ensure ProviderDeleteWorker scheduled; do NOT re-insert into Room
else → pull delta / upsert Room
```

- **Persisted** gates, not only in-memory, so process death does not thrash import or resurrect deletes.
- `ProviderDeleteWorker`: retry provider delete; on success remove `pending_provider_delete` and ensure Room row absent.
- **Acceptance test (PR 5/7):** delete message while provider delete is forced to fail → message stays absent from UX after observer tick and after import catch-up; `pending_provider_delete` non-empty until provider succeeds.

---

### SMS receive / send pipeline

#### Receive (`SMS_DELIVER`)

**Time budget:** Receiver `goAsync()`; total critical path target **&lt; 1s** typical, hard stop before ANR (~5s). Classification ≤ **100ms** (KD-19). Never run bulk reclassify on receive path.

**Implementation notes:**

- Parse with `Telephony.Sms.Intents.getMessagesFromIntent(intent)`.
- **Subscription ID extraction order** (normative; unit-test with fixture intents):

```kotlin
fun extractSubscriptionId(intent: Intent): Int {
  // 1) Official / common extras (API 22+)
  intent.getIntExtra("subscription", SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }?.let { return it }
  // 2) Telephony extra used on many OEMs / docs
  intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX",
      SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }?.let { return it }
  // 3) Some devices
  intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
      SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }?.let { return it }
  // 4) Fallback: default SMS subscription
  return SubscriptionManager.getDefaultSmsSubscriptionId()
}
```

- **Multipart:** Prefer framework-concatenated body; else buffer `(address, refNumber, seqCount, subId)` in `sms_concat_buffer` with TTL 10 minutes; emit partial on timeout.
- Keep heavy work off the receiver; SMS path should complete classify+Room+notify inline when under budget.

#### Send

```kotlin
interface SmsSender {
  suspend fun sendText(
    addresses: List<String>, // v1: single address for SMS; multi → MMS path
    body: String,
    subscriptionId: Int,
    threadId: Long?,
  ): SendResult
}
```

- `SmsManager.getSmsManagerForSubscriptionId(subId)`.
- `divideMessage` + `sendMultipartTextMessage`.
- Sent/delivered `PendingIntent`s → status machine `SENDING → SENT | FAILED | DELIVERED`.
- Insert provider outbox/sent as default app; mirror Room; folder via normative recompute (outbound not spam-classified).

#### Segment counter UX (v1)

- Compose bar shows **estimated segment count** using the same `SmsManager.divideMessage(body).size` (or equivalent encoding-aware helper).
- Display: `n segments` when `n > 1`; subtle, non-blocking (does not block send).
- GSM-7 vs UCS-2: rely on platform `divideMessage` rather than reimplementing alphabet tables; document that counter matches carrier segmentation only approximately when OEM overrides.

#### Headless respond-via-message

Implemented with **SMS send PR** (not deferred to MMS): read recipients + body from intent, call `SmsSender`, `stopSelf`. Log failures; no UI. MMS quick-reply is non-goal until MMS send works.

#### Premium SMS / short-code send

- System may show premium SMS confirmation dialogs—do not try to bypass.
- On `RESULT_ERROR_GENERIC_FAILURE` / radio errors, surface user-visible failure in thread.
- Optional v1.1: confirm dialog before sending to known premium-rate patterns—non-goal for v1 beyond system dialogs.

---

### MMS receive / send pipeline

Highest-risk subsystem. **Success criteria (v1 beta):** send/receive text + image MMS on **Pixel + at least one major carrier** with mobile data; not universal OEM parity. Proprietary carrier RCS/MMS stacks are **out of scope**.

#### Privacy / INTERNET (normative)

- **SMS-only production APK does not declare `INTERNET`** (KD-10, KD-18).
- When MMS ships (PR 12+): declare `INTERNET` + `ACCESS_NETWORK_STATE`.
- Network use **only**: HTTP(S) to carrier MMSC / content-location for MMS retrieve/send, plus required NotifyResp/Acknowledge transactions.
- No crash analytics, no message upload, no ads SDK.
- Privacy policy and in-app About (required once INTERNET is declared): “Network access is used only to transfer MMS through your mobile carrier.”

#### Receive path

```mermaid
flowchart LR
  WAP[WAP_PUSH_DELIVER] --> ParseNotif[Parse NotificationInd PDU]
  ParseNotif --> UrlPolicy[Validate content-location URL]
  UrlPolicy --> InsertNotif[Room mms_pending]
  InsertNotif --> WM[MmsDownloadWorker]
  WM --> Bind[requestNetwork MMS/cellular]
  Bind --> HTTP[HTTP GET via bound network + APN proxy]
  HTTP --> Ack[NotifyRespInd / AcknowledgeInd]
  HTTP --> PDU[Parse RetrieveConf]
  PDU --> Parts[Parts → app files]
  Parts --> Prov[Write content://mms]
  Prov --> Room[Room + route + notify]
```

**Steps:**

1. `MmsWapPushReceiver`: `intent.getByteArrayExtra("data")` → NotificationInd.
2. Extract: transaction id, **content-location URL**, size, expiry, `subscriptionId`.
3. **URL policy (security):**
   - Allow only `http` and `https` schemes.
   - Reject `file`, `content`, `javascript`, custom schemes.
   - Reject literals that clearly target link-local / obvious non-carrier abuse if easily detectable; do **not** invent a full SSRF firewall—carrier URLs vary. Prefer system/carrier download patterns.
4. Persist `mms_pending`; schedule `MmsDownloadWorker` (network + retry backoff; respect expiry).
5. **Network binding (mandatory attempt):**
   - `ConnectivityManager.requestNetwork` with `NetworkRequest` requesting `NET_CAPABILITY_MMS` and/or `NET_CAPABILITY_INTERNET` + `TRANSPORT_CELLULAR` as fallbacks when MMS cap unsupported.
   - Bind process/socket to granted `Network` (`network.openConnection(url)`).
   - Per-`subscriptionId` APN: query `Telephony.Carriers` / subscription-specific APN where `type` includes `mms`; apply **proxy host/port** if present.
   - If only Wi-Fi and bind fails: status `WAITING_FOR_MOBILE_DATA`; UX “Enable mobile data to download MMS.”
6. HTTP GET content-location; parse RetrieveConf; extract parts.
7. Store under `files/mms/{messageUuid}/{partIndex}_{safeName}`.
8. Dual-write provider + Room; spam/folder/notify.
9. **NotifyRespInd / AcknowledgeInd:** implement and send for reliability; treat send failure as soft error after successful retrieve (metric `mms_ack_fail`)—some carriers require them.

#### Send path

1. Attachments + recipients; build `SendReq` (from MSISDN if known, to list, subject, parts).
2. Size check before send (see limits).
3. Outbox provider + Room `SENDING`.
4. `MmsSendWorker`: bind network, POST to MMSC (per sub APN), parse `SendConf`, update status.
5. Retry 3–5× with backoff; surface permanent failure in UI.

#### Product / engineering limits

| Parameter | v1 value |
|-----------|----------|
| Max outbound attachment total | 1 MB default (configurable later; clamp to carrier if known) |
| Max single part | 1 MB |
| Auto-retrieve | On on non-roaming; **off by default on roaming** (setting) |
| Roaming download | User confirm or manual “Download” |
| User-Agent | Sensible Android MMS UA string; optional UAProf empty/default |
| Proxy auth | Support basic proxy from APN if fields present; else fail clearly |
| IPv6 MMSC | Best-effort; log failures |
| VPN interference | Document; try MMS network request which may bypass VPN depending on OEM |
| Partial download | If HTTP fails mid-body, retry full get; no partial display |
| Dual-SIM MMSC | Always resolve APN/MMSC for message `subscriptionId` |
| Group MMS without data | Fail with mobile-data CTA (carriers may also offer RCS-only group—out of scope) |

**Libraries:** Vendor AOSP-derived MMS PDU codec under `telephony/mms/`. Do not reimplement BER from scratch. Transport (HTTP + bind + APN) is first-party code.

#### MMS PR split (see PR Plan)

Notification persist → download+bind → provider write+UI attachments → send → group compose. Not two mega-PRs.

---

### Conversation model

#### Entities

```text
Thread
  id (Room PK)
  providerThreadId (nullable until known)
  normalizedAddressKey  // sorted normalized addresses joined by \u001F
  participantCount
  isGroup
  snippet
  lastMessageTimestamp
  lastInboundTimestamp
  folder: SPAM | CONTACTS | INBOX
  folderOverride: SPAM | CONTACTS | INBOX | null  // sticky when non-null
  unreadCount
  archived (optional v1)
  notificationMutedUntilEpochMillis: Long?  // wall clock only (System.currentTimeMillis); null = not muted
                                            // NEVER store elapsedRealtime here — rate intervals use a separate table

ThreadParticipant   // current roster (mutable)
  threadId, address, contactId?, displayNameCache, photoUriCache

Message
  id
  threadId
  providerSmsId / providerMmsId
  idempotencyKey
  type: SMS | MMS
  direction: IN | OUT
  senderAddress       // ALWAYS set for inbound (group: PDU from / first non-self)
  body
  subject
  timestamp
  subscriptionId
  status
  read, seen
  spamMatchedRuleId?
  isSpam: Boolean
  needsProviderSync: Boolean

Attachment
  id, messageId, mimeType, relativePath, width, height, sizeBytes, contentId
```

**Per-message `senderAddress` is immutable history.** `ThreadParticipant` is the **current** roster for display and `hasKnownContact`; it may change when contacts change or group membership updates. Do not rely on participants alone to reconstruct who sent an old message.

#### Threading algorithm

1. Normalize addresses: `PhoneNumberUtils` / libphonenumber with device country; short codes and alphanumeric senders **as-is** (no forced E.164).
2. Prefer `Telephony.Threads.getOrCreateThreadId` for provider interop when default.
3. Room: store `providerThreadId` as join key when present.
4. `normalizedAddressKey` = sorted unique normalized participants joined by `\u001F` — fallback match during import if provider ids differ across OEMs.
5. Never merge groups that only share a subset of members.
6. If OEM merges threads differently than our key, **providerThreadId wins** while default; log divergence metric.

#### Contact resolution

- `ContactsContract.PhoneLookup` / phone data with normalized numbers.
- Cache on participants; refresh via throttled ContentObserver.
- **Known contact:** non-null `contactId` for a participant, excluding self MSISDN.
- Short codes / alphanumeric: resolve only on exact provider match (KD-14).
- **READ_CONTACTS denied:** `hasKnownContact=false` always → non-spam goes to Inbox; show settings CTA.

#### Group messages

- v1: multi-recipient compose → **MMS group** (KD-16).
- Inbound group MMS: `senderAddress` = PDU `from` address (or first non-self addr in `mms/addr` if from missing).
- Spam `MatchTarget.SENDER` uses **`message.senderAddress`**, not the whole participant list.

#### Group routing examples

| Scenario | isSpam (latest inbound) | hasKnownContact | folderOverride | Result folder |
|----------|-------------------------|-----------------|----------------|---------------|
| 1:1 spam short code | true | false | null | **Spam** |
| 1:1 friend | false | true | null | **Contacts** |
| Group: you + Alice(contact) + unknown | false | true | null | **Contacts** |
| Same group; Alice’s number spam-matched as sender | true | true | null | **Spam** (precedence) |
| User taps “Not spam” on thread | — | true | CONTACTS | **Contacts** (override sticks) |
| New inbound still matches spam rule after “Not spam” | true | true | CONTACTS | **Contacts** until override cleared; message still `isSpam=true` |
| User “Move to Spam” | — | true | SPAM | **Spam** |
| Contact deleted from address book | false | false | null | **Inbox** on next recompute (contact observer) |
| Contact deleted but override CONTACTS | false | false | CONTACTS | **Contacts** until override cleared |
| Outbound-only to unknown (no inbound yet) | n/a (no inbound) | false | null | **Inbox** |
| Outbound-only to contact | n/a | true | null | **Contacts** |
| Latest inbound was spam; then user sends outbound | (latest **inbound** still spam) | maybe | null | **Spam** until non-spam inbound or override |
| Alphanumeric sender “AMAZON” | false | false | null | **Inbox** |
| Broadcast short code not a “group” | false | false | null | **Inbox** (1:1 thread) |

**“Not spam” semantics (groups and 1:1):**

1. Set `folderOverride = CONTACTS` if `hasKnownContact` else `INBOX`.
2. Do **not** auto-disable the matching rule (offer optional “Edit rule” snackbar).
3. Clear override: Settings on thread → “Use automatic folder” OR moving folder manually sets a new override.

**Thrash UX:** If traffic alternates spam/non-spam without override, thread **moves folders** with latest inbound. Acceptable in v1; user can sticky-override.

---

### Folder taxonomy and routing

#### Message-level classification

```
inbound only:
  match = SpamClassifier.classify(senderAddress, body)  // within budget
  message.isSpam = match != null
```

#### Normative thread folder recompute (v1 — only algorithm)

```kotlin
fun recomputeThreadFolder(
  thread: Thread,
  participants: List<Participant>,
  messages: List<Message>,
): Folder {
  thread.folderOverride?.let { return it }

  val latestInbound = messages
    .filter { it.direction == Direction.IN }
    .maxByOrNull { it.timestamp }

  val spam = latestInbound?.isSpam == true
  val hasKnownContact = participants.any { it.contactId != null }

  return when {
    spam -> Folder.SPAM
    hasKnownContact -> Folder.CONTACTS
    else -> Folder.INBOX
  }
}

// Repository port convenience: load messages for threadId, then call pure function above
// suspend fun MessageRepository.recomputeThreadFolder(threadId: Long)
```

**Triggers:** each ingest; bulk reclassify; contact linkage change; user set/clear override.

**Manual Move to…:** sets `folderOverride` to target folder (including SPAM).

**Appendix B** remains the message-level spam×contact matrix for `isSpam` routing inputs; thread folder always uses the function above.

#### UI

- Tabs/destinations: Inbox | Contacts | Spam.
- Unread badges from Room (not only notifications).
- Spam: bulk delete, “Not spam”, optional rule hint.

---

### Anti-spam system

#### Rule model

```kotlin
data class SpamRule(
  val id: Long,
  val name: String,
  val pattern: String,          // RE2 syntax
  val target: MatchTarget,      // SENDER, BODY, BOTH
  val enabled: Boolean,
  val orderIndex: Int,
  val caseInsensitive: Boolean, // default true → RE2 options
  val createdAt: Long,
)

enum class MatchTarget { SENDER, BODY, BOTH }
// BOTH = OR (sender matches OR body matches)—not AND
```

**Flags:** User toggles **case insensitive** only in v1. No DOTALL/MULTILINE/UNICODE_CASE exposure (RE2 handles Unicode classes differently; document dialect).

#### Engine (RE2/J)

```kotlin
class SpamClassifier(
  private val ruleCache: AtomicReference<List<CompiledRule>>,
  private val clock: MonoClock,
) {
  data class CompiledRule(val rule: SpamRule, val pattern: com.google.re2j.Pattern)

  fun classify(sender: String, body: String): SpamMatch? {
    val start = clock.elapsedMillis()
    val bodyCap = body.take(10_000)
    val senderCap = sender.take(256)
    var evaluated = 0
    for (cr in ruleCache.get()) {
      if (evaluated >= 32) {
        metrics.regexBudgetExceeded++; return null // fail-open
      }
      if (clock.elapsedMillis() - start > 100) {
        metrics.regexBudgetExceeded++; return null // fail-open
      }
      evaluated++
      val senderHit = cr.rule.target != MatchTarget.BODY &&
        cr.pattern.matcher(senderCap).find()
      val bodyHit = cr.rule.target != MatchTarget.SENDER &&
        cr.pattern.matcher(bodyCap).find()
      if (senderHit || bodyHit) return SpamMatch(cr.rule.id, cr.rule.name)
    }
    return null
  }
}
```

**Why not `java.util.regex` + Future timeout?** `Matcher.find()` is not cooperatively cancellable; `Future.cancel(true)` does not stop catastrophic backtracking. **RE2/J provides linear-time guarantees** for its language. Do not document “100ms cancel” as a hard kill for Java regex.

**Fail-open:** budget exceed → treat as non-spam + metric (availability over aggressive blocking).

#### Regex settings UX

| Case | Behavior |
|------|----------|
| Empty pattern | Block save: “Pattern required” |
| Invalid RE2 compile | Block save: show compiler error string |
| Unsupported syntax (e.g. backreferences) | Block save: “This app uses RE2 regex; backreferences/lookaround are not supported.” Link to cheat sheet |
| Complexity heuristic warning | Soft warn for very long patterns; **no hard reject** of nested quantifiers (RE2 makes catastrophic backtracking irrelevant). Optional length cap e.g. 512 chars |
| BOTH meaning | UI copy: “Match if **either** sender or body matches” |
| Disable vs delete | Disable keeps history of `spamMatchedRuleId`; delete nulls future matches only |
| Reorder | Drag handle → rewrite `orderIndex` |
| Examples (ship **disabled**) | (1) body `(?i)free money` style—expressed as RE2 case fold; (2) sender short-code `^[0-9]{5,6}$`; (3) body lottery bait snippet |
| Import/export rules | v1.1 JSON; non-goal v1 |
| Test harness | Sample sender/body → first matching rule name + latency |

#### Performance

- Compile all **enabled** rules on load/edit; atomic swap cache.
- Hot path: ingest only; bulk reclassify via WorkManager.
- No SQL REGEXP on notify path.

#### Test plan (spam)

- RE2 compile failures, BOTH=OR, order, disabled skip, input caps, budget exceed fail-open, 32-rule cap.
- Evil patterns from Java-regex lore should **complete quickly** under RE2 (assert upper bound runtime).

---

### Notification policy engine

#### Per-folder config

```kotlin
data class FolderNotificationConfig(
  val folder: Folder,
  val enabled: Boolean,
  val minIntervalMs: Long,
  val rateLimitScope: RateScope, // GLOBAL_FOLDER | PER_THREAD
  val summaryOnSuppress: Boolean, // default true for Inbox
  val channelId: String,
  val importance: Importance,
  val soundUri: Uri?,
  val vibration: Boolean,
  val lights: Boolean,
  val useConversationStyle: Boolean,
  val showPreview: PreviewMode,
)
```

**Defaults:** Contacts enabled interval 0 PER_THREAD NAME_AND_BODY; Inbox enabled 6h GLOBAL_FOLDER NAME_ONLY summaryOnSuppress=true; Spam disabled.

#### Rate limiter (atomic, elapsedRealtime)

- **Dispatcher:** all notify decisions on a single-thread `Notifier` executor (or mutex) so check-and-set cannot double-fire.
- **Clock:** `SystemClock.elapsedRealtime()` for interval comparisons.
- **Persistence:** Room `notification_rate_state(key PRIMARY KEY, lastShownElapsedRealtime, lastShownWallClockOptional)`.
- On boot, elapsedRealtime resets → intervals restart (acceptable; document). Optionally clamp with wall clock as secondary signal if elapsed went backwards (should not).

```text
key = GLOBAL_FOLDER → "f:$folder"
    | PER_THREAD    → "f:$folder:t:$threadId"

atomic {
  if !folderConfig.enabled → SUPPRESS_SILENT
  if thread.notificationMutedUntilEpochMillis != null
       && nowWallMillis < thread.notificationMutedUntilEpochMillis → SUPPRESS_SILENT
  if !notificationsPermissionOrAppEnabled → SUPPRESS_BADGE_ONLY
  last = state[key]?.lastShownElapsed ?: 0
  now = elapsedRealtime()
  if minIntervalMs > 0 && now - last < minIntervalMs → SUPPRESS_RATE
  else → SHOW; state[key].lastShownElapsed = now
}
```

#### Decision table

| enabled | POST_NOTIFICATIONS / app notifs | mutedUntil active | within minInterval | summaryOnSuppress | Outcome |
|---------|----------------------------------|-------------------|--------------------|-------------------|---------|
| false | * | * | * | * | No notification; in-app unread++ |
| true | denied | * | * | * | No system notification; in-app unread++; optional shortcut badge update |
| true | allowed | yes | * | * | Suppress; unread++ |
| true | allowed | no | yes | false | Suppress fully; unread++ |
| true | allowed | no | yes | true | **Silent/LOW summary** on `messages_summary` (update in place); no sound; unread++ |
| true | allowed | no | no | * | Full notification on folder channel; update rate state |

**DND:** System may still suppress sound; we still update rate state only when we actually post a full (non-summary) notification that was allowed by our engine—if system drops it, we still count as “shown” to avoid bursts when DND ends (v1 simple). Document this.

#### Summary notification behavior

- Channel `messages_summary`, importance LOW, no sound.
- One active summary id per folder (`SUMMARY_INBOX`).
- Content: “N new messages” with backlog count stored in `notification_rate_state.suppressedCount` reset on SHOW or when user opens folder.
- Tap → opens folder list (Inbox), not a specific thread.
- Does not reset full-channel rate timer’s sound window incorrectly: summary updates **do not** write `lastShownElapsed` for the full notify key (only full SHOW does).

#### Folder moves and rate keys

- Rate keys include **folder**. Thread moving Inbox→Contacts uses Contacts key (often interval 0) → **may alert immediately**—intended (user now prioritizes as contact traffic).
- Thread moving to Spam → spam folder disabled → no notify.
- Override changes do not clear rate state (avoid notify storms); next eligible message follows new folder policy.

#### Mute vs folder policy

Precedence: **folder.enabled → thread mute (`notificationMutedUntilEpochMillis` wall clock) → rate limit (elapsedRealtime) → show**.

#### Badges when notifications denied

- Primary: **in-app** tab badges from Room `unreadCount` (always).
- Secondary: update long-lived `ShortcutInfo` unread counts when conversation shortcuts exist (API 25+); best-effort.
- Do not claim launcher badge parity on all OEMs without notifications.

#### Mark read / open thread

- Opening thread or mark-read **does not** reset rate-limit timestamps (explicit).
- Does clear in-app unread and cancel that thread’s notification / update summary counts.

#### Channels

- `messages_contacts` HIGH  
- `messages_inbox` DEFAULT  
- `messages_spam` LOW (unused while disabled)  
- `messages_summary` LOW  
- `mms_progress` LOW  

#### Conversation style

- `MessagingStyle` + shortcuts for Contacts (and optional Inbox).
- Deep link: notification intent → `MainActivity` with `threadId` extra → navigate to thread (dedicated PR).
- Bubbles: non-goal v1.

---

### Local persistence

#### Room

Version 1; export schemas. Tables: `threads`, `participants`, `messages`, `attachments`, `spam_rules`, `folder_notification_prefs`, `notification_rate_state`, `mms_pending`, `sms_concat_buffer`, `self_write_log`, `pending_reconcile`, **`pending_provider_delete`**, `app_meta`.

Include `folderOverride`, `idempotencyKey`, `senderAddress`, `needsProviderSync`, `notificationMutedUntilEpochMillis` from day one (Room freeze before PR data lands).

#### Import single-flight & observer coordination

```text
onBecomeDefault / manualImport:
  acquire import_lock in app_meta (single-flight; if running, no-op)
  set observer_mode = PAUSED_COALESCE
  paged read provider SMS (then MMS if enabled)
  for each provider row P:
    if P in pending_provider_delete: skip (do not resurrect); ensure delete worker scheduled
    else upsert Room with idempotency + provider ids
  classify spam + recompute folders (batched)
  set last_import_watermark = max(provider.date)
  set observer_mode = ACTIVE
  catchUp: query provider where date > watermark (same pending_provider_delete gate)
  release import_lock
```

- Live SMS during import: coalesce provider change notifications into a set; process in catch-up with the **same gates** (`self_write_log`, `pending_provider_delete`).
- Never run two full imports concurrently.
- Never upsert-from-provider a row listed in `pending_provider_delete`.

#### Attachment storage & FileProvider

- Paths: `files/mms/{messageUuid}/{partIndex}_{safeName}` — `safeName` alphanumeric only.
- FileProvider paths XML: **only** that subtree (+ `cache/share` for export).
- Grants: `FLAG_GRANT_READ_URI_PERMISSION` per Intent; no permanent grants to world.
- Delete files when message deleted; orphan GC on maintenance if role lost.

#### Encryption / backup

- CE storage sandbox.
- Backup rules exclude `files/mms/**`; include Room DB (user choice).
- Optional FLAG_SECURE setting for thread view (default off).

#### Not-default operability for data

| Asset | Not default | Re-default |
|-------|-------------|------------|
| Room messages | Read-only UX | Catch-up import |
| Provider rows we wrote | Owned by new default app (still on device) | Re-import by provider id |
| App-private MMS files | May orphan if user deletes in other app | GC orphans not referenced by Room; re-download not possible without content-location |
| Rate state | Kept | Kept |

---

### Architecture layers (detail)

| Layer | Responsibilities | Must not |
|-------|------------------|----------|
| **ui** | Compose, ViewModels, nav, permission UX | SmsManager, PDUs, Room DAOs |
| **domain** | Use cases, FolderRouter, SpamClassifier, NotificationPolicyEngine, ports | Android SMS APIs, Context in pure logic (inject clocks) |
| **data** | Room, repo impls, DataStore | BroadcastReceiver lifecycle |
| **telephony** | Receivers, workers, provider I/O, MMS HTTP, contact lookup impl, role | Compose UI |
| **app** | Hilt graph, Manifest, Application | Business rules |

**Async:** coroutines; receivers `goAsync()` + application scope; notify single-thread.

---

### Background work

| Work | Mechanism |
|------|-----------|
| SMS ingest | Receiver + use case |
| MMS download/send | WorkManager + network bind + optional FGS |
| SMS/MMS import | WorkManager expedited once; single-flight |
| Bulk reclassify | WorkManager |
| Provider reconcile | WorkManager |
| Contact refresh | Observer + debounce |
| Notify | Single-thread dispatcher |

---

## API / Interface Changes

Greenfield internal ports:

```kotlin
interface MessageRepository {
  suspend fun findByIdempotencyKey(key: String): Message?
  suspend fun upsertInbound(msg: InboundMessageDraft): Message
  suspend fun upsertOutbound(msg: OutboundMessageDraft): Message
  suspend fun markRead(threadId: Long, read: Boolean)
  suspend fun deleteMessage(messageId: Long)
  suspend fun deleteThread(threadId: Long)
  suspend fun setFolderOverride(threadId: Long, folder: Folder?)
  suspend fun recomputeThreadFolder(threadId: Long)
  fun observeThreads(folder: Folder): Flow<List<ThreadSummary>>
  fun observeMessages(threadId: Long): Flow<List<Message>>
}

interface TelephonySmsWriter {
  suspend fun insertInbox(inbound: InboundSms): ProviderInsertResult
  suspend fun insertSent(outbound: OutboundSms): ProviderInsertResult
  suspend fun markRead(providerSmsId: Long, read: Boolean)
  suspend fun delete(providerSmsId: Long)
}

interface TelephonyMmsWriter { /* analogous for mms/part/addr */ }

interface SpamRuleRepository {
  fun observeRules(): Flow<List<SpamRule>>
  suspend fun save(rule: SpamRule): SaveRuleResult  // validation errors
  suspend fun reorder(ids: List<Long>)
}

interface ContactRepository {
  suspend fun resolve(address: String): ResolvedContact?
  fun observeContactLinkage(): Flow<Unit>
}

interface SmsRoleController {
  fun isDefaultSms(): Boolean
  fun createRequestRoleIntent(): Intent
}

interface Notifier {
  fun onNewMessage(thread: Thread, message: Message, folder: Folder)
  fun cancelThread(threadId: Long)
}

interface SubscriptionRepository {
  fun defaultSmsSubscriptionId(): Int
  fun activeSubscriptions(): List<SubInfo>
}

interface MmsTransport {
  suspend fun download(pending: MmsPending): MmsDownloadResult
  suspend fun send(request: MmsSendRequest): MmsSendResult
}
```

### External intents

| Intent | Handler |
|--------|---------|
| SENDTO sms/smsto/mms/mmsto | Compose |
| SEND text/image | Compose + attachment |
| SMS_DELIVER / WAP_PUSH_DELIVER | Receivers |
| RESPOND_VIA_MESSAGE | Headless SMS send |
| BOOT_COMPLETED | Reschedule work |
| Notification deep link | Thread by id |

---

## Data Model Changes

v1 greenfield. Future: Room `Migration`s only.

**Storage estimates:** ~10–20 MB DB for 10k SMS; MMS media dominates; maintenance to delete old media.

---

## Alternatives Considered

### A1. System provider only (no Room)

- **Pros:** Single store  
- **Cons:** No folders/rules/rate metadata  
- **Decision:** Reject — Room + dual-write

### A2. Filter-only app without default role

- **Pros:** Simpler perms  
- **Cons:** Cannot be full SMS client under Play policy  
- **Decision:** Reject

### A3. ML on-device spam

- **Pros:** Novel spam  
- **Cons:** Control/privacy/size  
- **Decision:** Defer; regex v1

### A4. System DND only (no rate engine)

- **Pros:** Less code  
- **Cons:** No Inbox 6h product requirement  
- **Decision:** Reject

### A5. Single-module app

- **Pros:** Faster scaffold  
- **Cons:** Untestable telephony tangle  
- **Decision:** Multi-module + canonical DAG

### A6. `java.util.regex` + executor timeout vs RE2/J vs process isolation

| Option | Pros | Cons |
|--------|------|------|
| Java regex + Future timeout | Familiar syntax (backrefs) | **Timeout does not cancel match**; ReDoS risk |
| **RE2/J (chosen)** | Linear time; simple dependency | No backrefs/lookaround; dialect education |
| Separate `:regex` process + kill | Hard kill | IPC complexity, UX latency, battery |

- **Decision:** RE2/J (KD-7). Process isolation reserved if RE2 dialect proves insufficient for power users.

### A7. `BlockedNumberContract` silence vs Spam folder

- **Pros:** System integration  
- **Cons:** Less visible/configurable than regex folder; different UX  
- **Decision:** Regex Spam folder v1; optional read of blocked numbers later

### A8. SMS-only production vs MMS-in-first-release

- **Pros of SMS-only milestone:** Ship folders/spam/notify earlier; avoid APN sinkhole  
- **Cons:** Incomplete “messaging app” story  
- **Decision:** SMS-only **production** milestone; MMS beta behind flag (KD-18)

### A9. Multi-process `:telephony`

- **Pros:** Crash isolation for PDU/HTTP  
- **Cons:** IPC, dual Room, complexity  
- **Decision:** Single process v1

---

## Security & Privacy Considerations

| Threat | Severity | Mitigation |
|--------|----------|------------|
| Malicious read of messages via exported provider | High | No exported message ContentProvider; FileProvider non-exported |
| Exported receiver abuse | Medium | System `BROADCAST_SMS` / `BROADCAST_WAP_PUSH` permission on receivers |
| ReDoS | Medium | RE2/J + input caps + classify budget fail-open |
| MMS content-location abuse | Medium | http(s) only; no file/content schemes; carrier bind path |
| FileProvider over-grant | Medium | Paths limited to `mms/` + share cache; per-URI read grants |
| Premium SMS fraud | Medium | Rely on system premium SMS confirmation; show send failures; no auto-send loops |
| Clipboard / log leakage | Medium | Never log bodies in release; diagnostics ring buffer redacts body/subject (length + hash only) |
| Screenshot leakage | Low | Optional FLAG_SECURE |
| Cloud exfiltration | High if misbuilt | INTERNET only for MMSC; no analytics SDK; code review gate |
| Backup leakage | Medium | Exclude MMS media from backup; document allowBackup |
| Debug diagnostics export | Medium | Share diagnostics **without** message bodies; user-visible confirmation |

**Play:** Primary purpose is SMS messaging; privacy policy required; role before SMS permissions.

---

## Observability

### Logging

Tags: `SmsIngest`, `MmsDownload`, `MmsSend`, `Spam`, `Notify`, `Role`, `ProviderSync`, `Import`.  
Release: no bodies. Debug: gated.

### Local metrics

`sms_received`, `sms_sent_ok/fail`, `mms_download_ok/fail`, `mms_send_ok/fail`, `mms_ack_fail`, `spam_matched`, `notify_shown`, `notify_suppressed`, `regex_budget_exceeded`, `provider_write_fail`, `reconcile_runs`, `import_runs`.

### Diagnostics screen

- `isDefault`, `lastSmsIngestAge`, `pendingMmsCount`, `importLockHeld`, `lastProviderWriteError`, role/permission checklist.
- Watchdog: if default and `lastSmsIngestAge` huge while user expects traffic—informational only (cannot detect all OEM drops).

### Alerting

In-app banners: not default; MMS failing; notifications denied.

---

## Rollout Plan

### Feature flags

- `mms_enabled` (default false until carrier QA)
- `spam_reclassify_on_rule_save`
- `conversation_notifications`
- `dual_sim_picker`
- `import_on_role_granted`

### Staged delivery

1. SMS production track (role, send/receive, folders, contacts, spam, notifications, SMS import)  
2. MMS beta flag-on for testers  
3. MMS default-on after success criteria  

### Rollback

- User switches default SMS app away → previous app handles new messages; our Room retained read-only.
- Re-grant → catch-up reconcile.
- Feature flags kill MMS without uninstall.
- No “disable dual-write while default” flag (would violate default-app duties)—if emergency, user must change default app.

---

## Risk Mitigations

| Risk | Severity | Mitigation |
|------|----------|------------|
| OEM SMS quirks | High | Idempotency + PDU hash; subId extraction order; device lab; diagnostics |
| Default-app UX / Play order | High | Onboarding; role-before-perms; not-default mode table |
| MMS reliability | High | requestNetwork; per-sub APN; roaming policy; multi-PR transport; success criteria limited |
| Regex ReDoS | Medium | RE2/J not Java timeout myth; budget fail-open |
| POST_NOTIFICATIONS | Medium | Request after role; in-app badges; settings link |
| Dual-SIM | Medium | Extraction order + tests; send picker |
| Dual-write races | High | Saga + reconcile workers + self_write_log |
| Import vs live SMS | Medium | Single-flight + observer pause/coalesce + watermark catch-up |
| Group identity OEM drift | Medium | providerThreadId preferred; per-message senderAddress |
| Battery | Medium | Short receivers; WM for long work |
| Premium SMS | Medium | System dialogs; visible failures |

---

## Testing Strategy

### Unit (JVM) — merge gate for domain PRs

- FolderRouter normative function + override matrix + group examples table  
- SpamClassifier RE2: order, BOTH=OR, budget, caps  
- NotificationPolicyEngine: atomic intervals with fake elapsed clock; summary vs full; mute precedence  
- Idempotency key stability  
- Subscription extra extraction with fixture bundles  

### Instrumentation

- Room migrations; dual-write saga with fake ContentProvider  
- Import single-flight  

### PR acceptance mapping (summary)

| PR area | Required tests before merge |
|---------|----------------------------|
| Domain | Folder/spam/notify unit tests green in CI |
| Data | DAO + migration tests |
| SMS ingest | Idempotency + subId fixtures; fake writer |
| Notify | Engine unit + channel smoke |
| MMS | Transport unit with mock network; device carrier manual |

### Manual

Physical SIM SMS; dual-SIM; Pixel MMS carrier; role revoke/regrant; API 33 notification deny; Samsung/Xiaomi smoke.

---

## Open Questions

All load-bearing product questions resolved into Key Decisions (including user resolutions on 2026-07-11):

| Former open question | Resolution |
|----------------------|------------|
| MMS max size | **KD-21**: fixed 1 MB clamp |
| BlockedNumberContract | **KD-22**: v1.1 import into Spam |
| Local JSON export | **KD-23**: after SMS production |
| SQLCipher | **KD-24**: no — device encryption only |

No blocking open questions remain for implementation of PR 1–11.

---

## References

- [Getting Your SMS Apps Ready for KitKat](https://android-developers.googleblog.com/2013/10/getting-your-sms-apps-ready-for-kitkat.html)  
- [Permissions used only in default handlers](https://developer.android.com/guide/topics/permissions/default-handlers)  
- `RoleManager.ROLE_SMS`, `Telephony.Sms`, `Telephony.Mms`, `Telephony.Threads`  
- RE2/J: `com.google.re2j`  
- `ConnectivityManager.requestNetwork`, `NET_CAPABILITY_MMS`  
- Jetpack Room, WorkManager, Compose, Hilt  
- AOSP MMS PDU libraries  

---

## PR Plan

Each PR is **compile-green and independently reviewable**. Feature-complete UX may require several PRs. Unit tests are merge gates where noted. **Parallelism:** PR 2 ∥ PR 4 after PR 1; PR 3 needs PR 2.

---

### PR 1 — Project scaffold

- **Title:** `chore: initialize srw-sms multi-module project + CI`
- **Files:** Gradle modules per canonical DAG, version catalog, Hilt app stub, CI `./gradlew test assembleDebug`, `.gitignore`
- **Deps:** none
- **Description:** Empty Compose MainActivity; enforce module dependency rules (telephony must not depend on data).

---

### PR 2 — Domain models + pure logic

- **Title:** `feat(domain): FolderRouter, SpamClassifier (RE2), NotificationPolicyEngine`
- **Files:** `core:model`, `domain`, RE2/J dependency on domain or common, JVM tests as **merge gate**
- **Deps:** PR 1
- **Description:** Normative folder algorithm, RE2 classifier with budget, atomic rate-limiter logic with injectable elapsed clock. No Android SMS APIs.

---

### PR 3 — Room schema + repositories

- **Title:** `feat(data): Room schema (overrides, idempotency, rate state) + repos`
- **Files:** entities/DAOs including `folderOverride`, `idempotencyKey`, `self_write_log`, `pending_reconcile`; repo impls of domain ports
- **Deps:** PR 2
- **Description:** Freeze v1 schema; migration test harness; Flow queries by folder.

---

### PR 4 — Default SMS role + complete manifest eligibility

- **Title:** `feat: ROLE_SMS onboarding + four eligibility components (stubs)`
- **Files:** Full manifest (activity SEND/SENDTO filters, receivers, headless service, FileProvider paths), `SmsRoleController`, onboarding UI, not-default banner
- **Deps:** PR 1 (parallel with PR 2/3)
- **Description:** Selectable as default SMS app; role-before-permission flow; stubs do not crash. No WRITE_SMS permission.

---

### PR 5 — Contacts resolution (minimal) + SMS receive ingest

- **Title:** `feat: ContactRepository + SMS_DELIVER ingest dual-write saga`
- **Files:** Contacts adapter + READ_CONTACTS UX; `SmsDeliverReceiver`; `TelephonySmsWriter`; `IngestSmsUseCase` (provider → classify → Room → folder); subId extraction; idempotency; multipart buffer
- **Deps:** PR 2, PR 3, PR 4
- **Description:** Correct Contacts vs Inbox from first SMS. Failure-aware saga + reconcile worker stubs. **Acceptance:** unit tests for subId fixtures + folder on ingest; manual SMS receive on device.

*Note: Previously contacts were PR 8—now required on critical path.*

---

### PR 6 — SMS send, compose UI, headless SMS, segment counter

- **Title:** `feat: SMS send path, compose, HeadlessSmsSendService, segment counter`
- **Files:** `SmsSender`, sent/delivered receivers, compose/thread UI, dual-SIM picker, headless service **real SMS send**, `divideMessage` segment hint
- **Deps:** PR 5
- **Description:** Send multipart SMS; SENDTO; quick-reply works; premium SMS relies on system UI.

---

### PR 7 — SMS history import (single-flight) + observer

- **Title:** `feat: SMS provider import + ContentObserver with pause/coalesce`
- **Files:** Import worker, watermark, self_write_log, observer, progress on first default grant
- **Deps:** PR 5
- **Description:** Becoming default populates history (SMS). MMS import deferred. **Acceptance:** no duplicate threads under concurrent live SMS; single-flight lock.

---

### PR 8 — Folder UI (Inbox / Contacts / Spam)

- **Title:** `feat(ui): three-folder navigation + thread list/detail`
- **Files:** nav, badges, empty states, move-to / not-spam actions wiring overrides
- **Deps:** PR 3, PR 5 (ideally PR 6 for send-from-thread)
- **Description:** Browse folders with correct data; deep navigation to thread.

---

### PR 9 — Contact polish (photos, observer refresh)

- **Title:** `feat: contact photos + throttled Contacts observer recompute`
- **Files:** photo binding, debounce refresh, contact-delete → folder recompute
- **Deps:** PR 5, PR 8
- **Description:** UX polish on top of minimal resolve in PR 5.

---

### PR 10 — Spam rules UI + reclassify worker

- **Title:** `feat: spam rules settings, RE2 validation UX, test harness, reclassify`
- **Files:** rule editor, examples disabled, WorkManager bulk reclassify
- **Deps:** PR 2, PR 3, PR 8
- **Description:** CRUD/reorder; BOTH=OR copy; invalid pattern errors; optional reclassify on save.

---

### PR 11 — Notifications + deep links + mark-read dual-write

- **Title:** `feat: per-folder notification policy, summary, deep link, mark read`
- **Files:** channels, `Notifier` impl (single-thread), rate state DAO, POST_NOTIFICATIONS, MessagingStyle, intent → thread, `markRead` Room+provider
- **Deps:** PR 5, PR 8, PR 2
- **Description:** Inbox 6h global; Contacts immediate; Spam off; suppress summary behavior; open thread from notification; mark read dual-write.

---

### PR 12 — MMS notification persist + pending queue

- **Title:** `feat(mms): WAP_PUSH parse, URL policy, mms_pending, flag gate`
- **Files:** `MmsWapPushReceiver`, PDU notif parse (vendored start), pending table, `mms_enabled` flag; **add `INTERNET` + `ACCESS_NETWORK_STATE` + About privacy copy**
- **Deps:** PR 5, PR 3
- **Description:** No download yet—persist + UI “MMS pending / MMS disabled”. First APK variant that may declare network permission (KD-10).

---

### PR 13 — MMS download transport (requestNetwork + APN)

- **Title:** `feat(mms): download worker with MMS network bind + APN proxy`
- **Files:** `MmsTransport`, `MmsDownloadWorker`, roaming policy, mobile-data CTA, retries, metrics; **`MmsForegroundService` + `FOREGROUND_SERVICE_DATA_SYNC` if FGS used**
- **Deps:** PR 12
- **Description:** RetrieveConf bytes on disk; still may not UI-display fully.

---

### PR 14 — MMS provider write + attachments UI

- **Title:** `feat(mms): write Telephony MMS + show attachments in thread`
- **Files:** `TelephonyMmsWriter`, part storage, FileProvider share, folder/spam/notify on MMS
- **Deps:** PR 13, PR 11
- **Description:** End-to-end inbound MMS when flag on; NotifyResp/Ack.

---

### PR 15 — MMS send + group compose

- **Title:** `feat(mms): send MMS, attachment picker, multi-recipient group`
- **Files:** `MmsSendWorker`, compose attachments, group thread UX, size limits
- **Deps:** PR 14, PR 6
- **Description:** Outbound MMS + groups; carriers without data fail with CTA.

---

### PR 16 — MMS import + full reconcile hardening

- **Title:** `feat: MMS history import + dual-write reconcile hardening`
- **Files:** import MMS parts best-effort, reconcile workers, delete dual-write polish
- **Deps:** PR 7, PR 14
- **Description:** Complete KD-12 for MMS; orphan media GC.

---

### PR 17 — Diagnostics, dual-SIM polish, permission recovery

- **Title:** `chore: diagnostics watchdogs, dual-SIM labels, permission recovery UX`
- **Files:** diagnostics screen, metrics, OEM fixes, not-default operability polish
- **Deps:** PR 11–15 as available
- **Description:** Production readiness for SMS track; MMS diagnostics when enabled.

---

### PR 18 — Instrumentation suite expansion

- **Title:** `test: instrumentation for import, notify, folder integration`
- **Files:** `androidTest`, emulator CI API 31/34
- **Deps:** PR 3, PR 7, PR 11
- **Description:** Expand beyond unit gates; manual carrier plan documented in README.

---

## Appendix A — Failure-aware ingest pseudocode

Aligned with the **normative durability rule**: Room (or full-payload pending file) always before receiver `finish()`; provider is best-effort dual-write.

```kotlin
suspend fun ingestSms(inbound: InboundSms, intentPdus: Array<ByteArray>?) {
  val key = idempotencyKey(inbound, intentPdus)
  messageRepo.findByIdempotencyKey(key)?.let { return }

  // Classify early (fail-open); does not depend on provider
  val match = spamClassifier.classify(inbound.address, inbound.body)
  contactRepo.resolve(inbound.address) // warms cache; folder uses participants after upsert

  // Best-effort provider insert (interop). Failure must NOT skip durable app storage.
  val providerResult = runCatching { telephonyWriter.insertInbox(inbound) }
  val providerId = providerResult.getOrNull()?.id
  if (providerId != null) {
    selfWriteLog.recordSmsInsert(providerId)
  } else {
    metrics.providerWriteFail++
    // Worker carries full payload (not just key) so retry does not need provider row
    providerWriteWorker.enqueueInsert(inbound, key, intentPdus)
  }

  // MANDATORY durable persist — exclusive SMS_DELIVER means this is the only copy
  val msg = try {
    messageRepo.upsertInbound(
      InboundMessageDraft(
        idempotencyKey = key,
        providerSmsId = providerId,
        senderAddress = inbound.address,
        body = inbound.body,
        timestamp = inbound.timestamp,
        subscriptionId = inbound.subscriptionId,
        isSpam = match != null,
        spamRuleId = match?.ruleId,
        needsProviderSync = providerId == null,
      )
    )
  } catch (t: Throwable) {
    // Last resort before finish(): survive Room outage
    pendingSmsFileStore.write(key, inbound, intentPdus, match)
    pendingSmsDrainWorker.enqueue(key)
    throw t // goAsync still finishes after catch in receiver wrapper if file write OK
  }

  messageRepo.recomputeThreadFolder(msg.threadId) // loads messages for thread internally
  val thread = messageRepo.getThread(msg.threadId)
  notifier.onNewMessage(thread, msg, thread.folder)
}

/** Receiver wrapper: finish() only after upsertInbound OR pendingSmsFileStore.write succeeds. */
```

### Appendix A2 — Delete dual-write (anti-resurrection)

```kotlin
suspend fun deleteMessage(messageId: Long) {
  val msg = messageRepo.getMessage(messageId) ?: return
  val providerId = msg.providerSmsId
  if (providerId == null) {
    messageRepo.hardDelete(messageId)
    providerWriteWorker.cancelInsert(msg.idempotencyKey)
    return
  }
  val deleted = runCatching { telephonyWriter.delete(providerId) }.getOrDefault(false)
  if (deleted) {
    selfWriteLog.recordSmsDelete(providerId)
    pendingProviderDelete.remove(providerId)
    messageRepo.hardDelete(messageId)
  } else {
    // Gate MUST exist before Room row disappears
    pendingProviderDelete.upsert(providerId, roomMessageId = messageId)
    messageRepo.hardDelete(messageId) // UX: gone; worker retries provider delete
    providerDeleteWorker.enqueue(providerId)
  }
}

// Observer / import:
// if providerId in pendingProviderDelete → skip upsert (never resurrect)
```

## Appendix B — Message-level spam × contact inputs

| isSpam | hasKnownContact | Automatic folder *before* override |
|--------|-----------------|-------------------------------------|
| true | true | **Spam** |
| true | false | **Spam** |
| false | true | **Contacts** |
| false | false | **Inbox** |

Thread folder always applies `folderOverride` first; see normative recompute.

## Appendix C — Default notification matrix

| Folder | Notify | Min interval | Scope | On suppress | Preview |
|--------|--------|--------------|-------|-------------|---------|
| Contacts | Yes | 0 | PER_THREAD | n/a | Name + body |
| Inbox | Yes | 6 hours | GLOBAL_FOLDER | LOW summary | Name only |
| Spam | No | n/a | n/a | n/a | n/a |

## Appendix D — Permission vs role cheat sheet

| Capability | Mechanism |
|------------|-----------|
| Receive `SMS_DELIVER` | Default SMS role + manifest receiver |
| Write `content://sms` | Default SMS role (not `WRITE_SMS` permission) |
| Send SMS | `SEND_SMS` runtime (+ role for writing sent) |
| Read contacts for folder | `READ_CONTACTS` runtime |
| Post notifications | `POST_NOTIFICATIONS` API 33+ |
| MMSC HTTP | `INTERNET` + network bind (PR 12+ only; absent from SMS-only APK) |

---

### PR notes for residual dual-write acceptance

| PR | Extra acceptance criteria |
|----|---------------------------|
| PR 3 | Schema includes `pending_provider_delete`, `needsProviderSync`, `notificationMutedUntilEpochMillis` |
| PR 5 | Ingest: provider fail still Rooms + notifies; file fallback path unit-tested; delete+failed provider delete does not reappear on fake observer tick |
| PR 7 | Import/catch-up skips `pending_provider_delete` ids |
| PR 12 | Adds `INTERNET` + privacy About when MMS code lands |
| PR 13 | Declares `MmsForegroundService` + `FOREGROUND_SERVICE_DATA_SYNC` |

---

*End of design document (rev 3).*
