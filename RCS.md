# srw-sms: Full RCS Support Plan

| Field | Value |
|-------|--------|
| **Document title** | srw-sms — Rich Communication Services (RCS) integration plan |
| **Project** | srw-sms |
| **Related** | [PLAN.md](PLAN.md) (SMS/MMS design), [AGENTS.md](AGENTS.md) |
| **Date** | 2026-07-12 |
| **Status** | Draft plan — not approved for implementation until strategy track is chosen |
| **Target platform** | Android 12+ primary QA (API 31+); minSdk 29 retained |
| **Audience** | Engineers implementing RCS on top of the existing SMS/MMS stack |

---

## 1. Executive summary

**Full RCS** means person-to-person (P2P) messaging with GSMA Universal Profile features: IP transport, capability discovery, 1:1 and group chat, delivery/read receipts, typing indicators, high-quality file transfer, reactions, and (where available) end-to-end encryption—with automatic SMS/MMS fallback when RCS is unavailable.

For a **third-party default SMS app** on Android in 2026, this is **not a normal feature flag**. There is:

- **No public, stable Android SDK** that lets arbitrary apps send/receive P2P RCS the way `SmsManager` sends SMS.
- A **closed Google Messages + Jibe** path that carries most consumer RCS in the US and many markets.
- A **framework UCE surface** (`ImsRcsManager` / `RcsUceAdapter`) for capability discovery registration state—not a chat API.
- A **standards-based path** (SIP/IMS + MSRP/HTTP file transfer per GSMA RCC.xx / Universal Profile) that any client *may* implement—but requires a working RCS core network (carrier or self-provisioned), complex provisioning, and multi-year effort.

This document defines:

1. Honest platform reality and strategic options  
2. Product definition of “full RCS” for srw-sms  
3. Architecture that preserves the existing module DAG and local-first principles  
4. Schema, ports, and UI changes  
5. Phased PR plan (from near-term UX to full stack)  
6. Risks, non-goals, test matrix, and go/no-go gates  

**Recommended default strategy:** implement **Track A + Track B** (fallbacks, transport selection, UCE, feature UI shells) as product value *now*, keep **Track C** (native UP client) as a long-horizon optional program with explicit funding gates—and **reject Track D** (Google Messages bridge) unless privacy goals change.

---

## 2. Background & current state

### 2.1 What srw-sms has today

| Area | State |
|------|--------|
| Default SMS role | Implemented (`ROLE_SMS`) |
| SMS send/receive | Production-quality path |
| MMS send/receive | Working with carrier-specific hardening (APN, proxy, multipart.related `0x33`, group rethread) |
| Threading / folders | Spam > Contacts > Inbox; Archive sticky; auto-unarchive on inbound |
| Reactions | **Inbound SMS fallbacks only** (`ReactionParser`: iMessage Tapback + Google “Reacted … to …”); no send |
| Module DAG | `app` wires ports; `ui`/`telephony`/`data` → `domain`; Room UX source of truth + Telephony dual-write |
| Network policy | `INTERNET` for MMS only; privacy copy; no analytics |
| Explicit non-goal (PLAN) | “RCS / Google Messages Chat / carrier RCS stack integration” |

### 2.2 Platform reality (2026)

```mermaid
flowchart LR
  subgraph Public["Public third-party APIs"]
    SMS[SmsManager / Telephony SMS]
    MMS[MMSC HTTP / WAP push]
    UCE[ImsRcsManager + RcsUceAdapter UCE]
  end

  subgraph Closed["Privileged / closed"]
    GM[Google Messages]
    Jibe[Jibe RCS core]
    OEM[OEM signature RCS stacks]
  end

  subgraph Standards["Open standards — build yourself"]
    UP[GSMA Universal Profile client]
    IMS[SIP/IMS registration]
    Chat[CPIM/IMDN + MSRP/HTTP FT]
  end

  SMS --> App[srw-sms]
  MMS --> App
  UCE -.->|limited| App
  GM --> Jibe
  OEM --> Jibe
  UP --> IMS --> Chat
  Chat -.->|if provisioned| CarrierRCS[Carrier / NNI RCS cores]
```

| Mechanism | What it provides | Usable by srw-sms? |
|-----------|------------------|--------------------|
| `SmsManager` + default SMS role | SMS | Yes |
| MMSC + WAP push | MMS | Yes |
| `ImsRcsManager` | RCS registration state, UCE opt-in / capability discovery **settings** | Partially (permissions, OEM support vary) |
| `RcsUceAdapter` | Query/publish contact RCS capabilities (carrier UCE) | Partially; often needs privileged perms / carrier config |
| Google Messages “Android Messages API” | SMS/MMS/RCS via Messages | Hidden allowlist — **not** for Play distribution of independents |
| RCS Business Messaging (RBM) | Business → consumer agents | Different product; not P2P |
| Beeper-style GM linked device | RCS via pairing Google Messages | Requires Google account + Messages; contradicts local-first |
| Full UP client stack | True P2P RCS if network accepts the client | Technically possible; massive build + carrier access |

**Key fact:** Becoming the default SMS app **does not** grant RCS. On many devices, switching default messaging **away from Google Messages turns RCS off** for the user entirely, because only Messages holds the Jibe session.

### 2.3 Why PLAN.md listed RCS as a non-goal

- Privacy: Jibe/Google Guest paths process messages on Google infrastructure.  
- Complexity: IMS provisioning, multi-SIM, dual-registration, encryption, group conference factories.  
- Interop risk: SMS/MMS already carrier-fragile; RCS multiplies that.  
- Scope control: SMS-only → MMS beta was the correct ship sequence.

This plan **reopens** RCS as a deliberate multi-year program, not a single PR.

---

## 3. Goals & non-goals

### 3.1 Goals (full RCS product definition)

When complete, srw-sms users should be able to:

1. **Discover** whether self and peers are RCS-capable (per subscription).  
2. **Prefer RCS** for 1:1 and group chats when all required participants are capable and registered.  
3. **Send/receive** rich chat: text, images, video, files (size limits per UP/carrier config).  
4. **See and emit** delivery receipts, read receipts (user-toggleable), and typing indicators.  
5. **React** natively over RCS; continue to understand SMS reaction fallbacks.  
6. **Fall back** to SMS/MMS automatically and visibly when RCS is offline, unsupported, or fails.  
7. **Keep** folder routing, spam rules, local Room durability, and dual-write discipline for SMS/MMS.  
8. **Surface** clear UI: chat vs text (green/blue or equivalent), encryption badge when MLS/E2EE is active.  
9. **Survive** multi-SIM: subscription-scoped RCS registration and capability cache.  
10. **Remain** default SMS handler for non-RCS traffic without regressions.

### 3.2 Non-goals

| Non-goal | Rationale |
|----------|-----------|
| RCS Business Messaging (RBM) agent platform | Different API/product surface |
| Replacing WhatsApp/Signal as primary E2EE social chat | RCS E2EE is still uneven cross-platform |
| Google Messages deep-link “open in Messages for RCS” as primary UX | Confusing dual-app story |
| Cloud message sync / multi-device RCS without explicit design | Conflicts with local-first (separate future doc) |
| Video calling / geolocation share (UP optional features) | Phase later if ever |
| Carrier VoLTE/VoWiFi integration | Out of messaging scope |
| Root/Xposed hooks into Google Messages | Fragile, unshippable, security nightmare |
| Guaranteeing interop with 100% of global carriers on day one | Same realism as MMS beta criteria |

### 3.3 Product principles (must not violate)

1. **Local-first Room is still UX truth** — RCS events land in Room before UI claims success.  
2. **No silent Google/Jibe dependency** unless user opts into an explicitly labeled path.  
3. **Fail open to SMS/MMS** rather than drop messages.  
4. **Module DAG intact** — UI never imports `data`/`telephony`; new RCS stack lives behind domain ports.  
5. **Privacy copy honest** — if any RCS path uses third-party servers, Diagnostics and Settings must say so.  
6. **Feature flags** — `rcs_enabled` off by default until QA gates pass (mirror `mms_enabled` history).

---

## 4. Strategy tracks (choose explicitly)

Implementation is organized into **tracks**. Tracks A and B are sequential near-term. Track C is the only path to *independent* full RCS. Track D is an emergency/interop alternative.

### Track A — Protocol-agnostic chat UX + SMS/MMS parity gaps  
**Effort:** S–M · **Depends on:** nothing external · **Ship value:** high  

Close gaps that look like “RCS lite” without a stack:

- Outbound reactions (SMS fallback text + UI chip)  
- Per-thread transport indicator (SMS / MMS / RCS-pending)  
- Read/delivered UI states already partially present for SMS; unify  
- Better group MMS as RCS substitute until IP chat works  
- Capability *cache schema* populated from heuristics (e.g. last RCS-looking reaction from peer)

### Track B — Android framework RCS surfaces (UCE + registration)  
**Effort:** M · **Depends on:** device IMS support, permissions · **Ship value:** medium  

Use public `ImsRcsManager` / `RcsUceAdapter` where available:

- Observe RCS IMS registration state per `subscriptionId`  
- UCE opt-in intent (`ACTION_SHOW_CAPABILITY_DISCOVERY_OPT_IN`)  
- Cache peer capabilities when APIs succeed  
- Diagnostics panel: registration, transport type, UCE enabled, carrier config flags  

**Limitation:** does **not** send chat messages by itself.

### Track C — Native GSMA Universal Profile client (true full RCS)  
**Effort:** XL (multi-year) · **Depends on:** SIP/IMS stack, carrier or core network access · **Ship value:** high *if* provisioned  

Build or embed a UP-compliant client:

- Configuration: autoconfig HTTP(S) RCC.14 / client config XML  
- IMS registration (SIP REGISTER over IMS APN or dual registration)  
- Capability discovery: SIP OPTIONS and/or presence (UCE)  
- Standalone messaging / chat sessions (CPIM, IMDN)  
- File transfer HTTP (UP preferred)  
- Group chat (full stand-alone messaging / conference factory)  
- Optional MLS / E2EE when standardized path is available  

This is the only track that can truthfully claim “full RCS” **without** Google Messages.

### Track D — Google Messages bridge (not recommended)  
**Effort:** M–L · **Depends on:** Google account, Messages installed · **Privacy:** poor fit  

Pair as linked device or reverse-engineer closed APIs. **Reject for default srw-sms roadmap** unless product goals change. Document only for completeness.

### Track E — Watch / adopt future public P2P RCS APIs  
**Effort:** continuous · **Depends on:** Google/AOSP  

If Android ever exposes a default-SMS-app RCS session API (or carrier-privileged chat API opens to ROLE_SMS), implement a thin adapter behind the same ports defined for Track C and **prefer it over a home-grown SIP stack**.

---

## 5. Feature matrix (Universal Profile → product)

| UP feature | Product UX | Track | Priority |
|------------|------------|-------|----------|
| Chat (1:1 text) | Bubble, IP transport badge | C (or E) | P0 |
| Group chat | Multi-party thread, roster, subject | C | P0 |
| File transfer (HTTP) | Attach photo/video/file without 1 MB MMS clamp | C | P0 |
| Delivery receipts (IMDN) | Checkmarks | C + UI from A | P0 |
| Read receipts | Double-check / blue; per-user toggle | C + A | P0 |
| Typing indicators | “…” row in thread | C + A | P1 |
| Capability discovery | Grey out / enable chat features | B + C | P0 |
| Geolocation push | Optional share sheet | C late | P3 |
| Audio messaging | Voice note UI | C late | P2 |
| Enriched calling | Out of scope | — | — |
| E2EE / MLS | Lock icon when active | C late | P1 when available |
| Reactions (native) | Chip on bubble; native CPIM disposition | C | P1 |
| Reactions (SMS fallback) | Existing parser + send text | A | P0 |
| Spam / folders | Same FolderRouter over RCS threads | All | P0 |
| Business chat / RBM | Out of scope | — | — |

---

## 6. Architecture

### 6.1 Module layout (proposed)

Preserve DAG; add a dedicated RCS implementation module so `telephony` does not become a god-module.

```
app  →  ui, telephony, rcs, data, domain, core:*
ui   →  domain, core:*
telephony → domain, core:*     # SMS/MMS only
rcs  →  domain, core:*         # NEW: IMS/SIP/UP adapters
data → domain, core:*
domain → core:*
```

| Module | Responsibility |
|--------|----------------|
| `domain` | Ports: `RcsGateway`, `RcsCapabilityRepository`, use cases `SendMessage` (transport select), `IngestRcsEvent`, `PublishTyping`, `SendReadReceipt` |
| `rcs` | UP client wrapper, SIP stack binding, HTTP FT, config store, WorkManager workers for registration keepalive |
| `data` | Room entities for RCS sessions, capabilities, IMDN state; dual-write policy for provider if any |
| `telephony` | Unchanged SMS/MMS; may share `PhoneNormalize`, subscription helpers via domain/core |
| `ui` | Transport badges, typing row, receipts, RCS settings, compose transport picker |
| `app` | Hilt bindings; feature flag; receivers if any RCS intents appear |

**Alternative (smaller teams):** put early Track B code in `telephony/ims/` and extract `:rcs` only when Track C starts. Plan assumes eventual `:rcs` module.

### 6.2 Domain ports (sketch)

```kotlin
// domain — ports only

enum class Transport { SMS, MMS, RCS }

data class PeerCapability(
    val address: String,
    val subscriptionId: Int,
    val chat: Boolean,
    val fileTransfer: Boolean,
    val groupChat: Boolean,
    val typing: Boolean,
    val readReceipts: Boolean,
    val source: CapabilitySource, // UCE, SIP_OPTIONS, HEURISTIC, MANUAL
    val checkedAtEpochMs: Long,
    val ttlMs: Long,
)

interface RcsRegistrationGateway {
    fun observeRegistration(subscriptionId: Int): Flow<RcsRegistrationState>
    suspend fun refreshRegistration(subscriptionId: Int)
}

interface RcsCapabilityGateway {
    suspend fun queryCapabilities(addresses: List<String>, subscriptionId: Int): List<PeerCapability>
    fun observeCapabilities(address: String): Flow<PeerCapability?>
}

interface RcsChatGateway {
    suspend fun sendText(sessionKey: RcsSessionKey, body: String, idempotencyKey: String): RcsSendResult
    suspend fun sendFile(sessionKey: RcsSessionKey, path: String, contentType: String, idempotencyKey: String): RcsSendResult
    suspend fun sendReaction(sessionKey: RcsSessionKey, targetRcsMessageId: String, emoji: String): RcsSendResult
    suspend fun sendReadReceipt(sessionKey: RcsSessionKey, rcsMessageIds: List<String>)
    suspend fun sendTyping(sessionKey: RcsSessionKey, isTyping: Boolean)
    fun observeInboundEvents(): Flow<RcsInboundEvent>
}

interface TransportSelector {
    /** Chooses RCS vs MMS vs SMS given recipients, body, attachments, registration. */
    suspend fun select(request: OutboundRequest): TransportDecision
}
```

`SendMessageUseCase` (evolve existing send paths) becomes:

1. Normalize recipients (`PhoneNormalize`).  
2. `TransportSelector.select`.  
3. Branch to `SmsSender` / MMS pipeline / `RcsChatGateway`.  
4. Upsert Room with `type = RCS` (or keep `MessageType` + `transport` column—see schema).  
5. On RCS failure with `fallbackAllowed`, retry SMS/MMS and mark `fellBackFromRcs = true`.

### 6.3 Runtime flow (Track C target)

```mermaid
sequenceDiagram
  participant UI
  participant UC as SendMessageUseCase
  participant TS as TransportSelector
  participant Cap as RcsCapabilityGateway
  participant RCS as RcsChatGateway
  participant SMS as SmsSender
  participant Room as MessageRepository

  UI->>UC: send(recipients, body, attachments)
  UC->>Cap: queryCapabilities
  UC->>TS: select(...)
  alt RCS available
    UC->>Room: upsert SENDING type=RCS
    UC->>RCS: sendText/sendFile
    RCS-->>UC: ACCEPTED / FAILED
    UC->>Room: SENT or fallback
  else SMS/MMS
    UC->>SMS: existing path
  end
```

Inbound:

```mermaid
sequenceDiagram
  participant Stack as :rcs stack
  participant Ing as IngestRcsEventUseCase
  participant Spam as SpamClassifier
  participant Folder as FolderRouter
  participant Room as MessageRepository
  participant Notif as NotificationPolicy

  Stack->>Ing: RcsInboundEvent
  Ing->>Room: idempotent upsert
  Ing->>Spam: classify (same RE2 budget)
  Ing->>Folder: recompute thread
  Ing->>Notif: maybe notify
```

### 6.4 Dual-write & system provider

RCS messages **are not** first-class rows in `Telephony.Sms` / `Telephony.Mms` on stock Android the way SMS is. Policy:

| Event | Room | Telephony provider |
|-------|------|--------------------|
| SMS/MMS | Yes | Dual-write when default (existing) |
| RCS chat | Yes | **No** (or optional opaque stub only if OEM requires—default **no**) |
| RCS→SMS fallback outbound | Yes | Yes as SMS |
| History import | N/A for pure RCS | Google Messages RCS history is not in Telephony |

Document this clearly in UI (“RCS chats are stored in srw-sms only”) to avoid user expectation that switching apps preserves RCS history via system provider.

### 6.5 Network & privacy

| Path | Network | Permission | Privacy note |
|------|---------|------------|--------------|
| SMS | Carrier signaling | SMS role | Cleartext on carrier |
| MMS | MMSC HTTP | `INTERNET` + MMS APN bind | Carrier MMSC |
| Track B UCE | Carrier IMS | `READ_PRECISE_PHONE_STATE` etc. | Contact numbers may be uploaded for discovery—**must** surface system opt-in |
| Track C UP | IMS APN + media HTTP | `INTERNET`, possibly `CHANGE_NETWORK_STATE` | Carrier RCS core processes content unless E2EE |
| Track D | Google | Play Services | Google can see content — **label as such** |

`rcs_enabled` must not force UCE bulk upload without the system opt-in dialog.

### 6.6 Process / reliability

- Registration + keepalive: `WorkManager` + optional FGS when sending large files.  
- Single-process v1 (same as PLAN KD).  
- Crash in `:rcs` must not block SMS receive path (isolate coroutines; consider separate process only later).

---

## 7. Data model changes

### 7.1 Room migration plan

Prefer **additive** migrations (continue v7+ non-destructive style).

#### Messages

| Column | Type | Purpose |
|--------|------|---------|
| `transport` | TEXT | `SMS` / `MMS` / `RCS` (prefer over overloading `MessageType` alone) |
| `rcs_message_id` | TEXT NULL | Network/CPIM message-id for IMDN correlation |
| `rcs_session_id` | TEXT NULL | Chat session / conversation id |
| `delivery_state` | TEXT | `NONE` / `SENT` / `DELIVERED` / `DISPLAYED` / `FAILED` |
| `fell_back_from_rcs` | INTEGER | 1 if sent as SMS/MMS after RCS fail |
| `is_encrypted` | INTEGER | E2EE/MLS active for this message |

Keep `MessageType` for backward compatibility: `SMS`, `MMS`, add `RCS` **or** map `type=SMS`+`transport=RCS`—**recommendation:** add `MessageType.RCS` and `transport` mirroring it for queries.

#### Threads

| Column | Type | Purpose |
|--------|------|---------|
| `preferred_transport` | TEXT | Last successful or user pin |
| `rcs_group_id` | TEXT NULL | Conference / group chat id |
| `rcs_subject` | TEXT NULL | Group subject (distinct from custom_title?) — or unify with `custom_title` |
| `peer_chat_capable` | INTEGER | Cached for list badges |
| `typing_until_elapsed` | INTEGER NULL | UI typing indicator expiry |

#### New tables

**`rcs_capabilities`**

- `address_normalized` PK part  
- `subscription_id`  
- `caps_bitmask` or columns for chat/ft/group/typing  
- `source`, `checked_at`, `expires_at`  

**`rcs_sessions`**

- `session_id` PK  
- `thread_id` FK  
- `kind` (1:1 / group)  
- `state` (idle / active / terminated)  
- `last_activity_at`  

**`rcs_registration`**

- `subscription_id` PK  
- `state` (registered / registering / failed / unsupported)  
- `transport_type`  
- `last_error`  
- `updated_at`  

**`rcs_imdn`**

- `rcs_message_id`  
- `type` (delivery / display)  
- `from_address`  
- `timestamp`  

### 7.2 Idempotency

RCS inbound keys: prefer `sha256(subscriptionId + rcs_message_id)`; fallback `sha256(session + timestamp + body + sender)` if id missing.

Never double-insert SMS fallback of the same logical reaction (coordinate with `ReactionParser`).

### 7.3 Domain model updates (`core/model`)

```kotlin
enum class MessageType { SMS, MMS, RCS }

enum class Transport { SMS, MMS, RCS }

enum class DeliveryState {
    NONE, SENDING, SENT, DELIVERED, DISPLAYED, FAILED
}

// Extend Message, ThreadSummary, drafts with transport + rcs ids
```

---

## 8. Transport selection algorithm (normative)

```
function selectTransport(req):
  if !featureFlags.rcs_enabled → SMS or MMS per existing rules
  if !registration.registered(req.subscriptionId) → SMS/MMS
  if req.recipients.size > 1:
    if all recipients groupChat capable AND rcs group available → RCS_GROUP
    else → MMS (existing multi-recipient rule)
  if req.hasLargeOrManyAttachments beyond MMS clamp:
    if peer.fileTransfer → RCS_FT
    else → reject or compress-to-MMS with user prompt
  if peer.chat capable → RCS_CHAT
  if req.body only → SMS
  else → MMS
```

**User override:** per-thread “Prefer text messages” forces SMS/MMS (important for carriers with flaky RCS).

**Failure policy:**

1. Transient RCS fail → retry once with backoff.  
2. Then fallback SMS/MMS if content allows (text / small media).  
3. Surface snackbar: “Sent as text (RCS unavailable)”.  
4. Do not fallback for content that cannot fit SMS/MMS without user confirmation.

---

## 9. UI/UX plan

### 9.1 Visual language

| State | Indication |
|-------|------------|
| SMS/MMS thread | Existing styling; optional “Text message” subtitle |
| RCS capable / active | Distinct accent (avoid pure iMessage-blue clone if branding matters); “Chat” / “RCS” label |
| Encrypted RCS | Small lock on toolbar |
| Fallback message | Caption under bubble: “Sent as SMS” |
| Typing | Ephemeral row at bottom of LazyColumn |
| Receipts | Single check sent, double delivered, filled displayed |

### 9.2 Screens

| Screen | Changes |
|--------|---------|
| Conversation list | Optional RCS badge on avatar/title; snippet for typing rare |
| Thread detail | Toolbar capability; typing; receipt icons; reaction picker (send) |
| Compose | Attachment limits change when RCS; “Sending as Chat/Text” chip |
| Settings → RCS | Master toggle, read receipts toggle, typing toggle, “prefer text”, registration status link |
| Diagnostics | Registration dump, last UCE query, last send error, feature flag, stack version |
| First-run / education | Explain SMS default vs RCS; UCE privacy |

### 9.3 Notifications

- Same folder policy engine.  
- Typing never notifies.  
- Read receipts never notify.  
- RCS media: download progress optional (silent channel).  
- Group RCS: conversation-style notifications with participant name.

### 9.4 Accessibility

- Content descriptions for receipt icons and transport badges.  
- Do not rely on color alone for chat vs text.

---

## 10. Security & spam

1. **SpamClassifier** runs on RCS text/subjects with same RE2 budget and fail-open.  
2. **Attachments:** virus scanning not in scope; size limits; MIME allowlist (image/*, video/*, audio/*, application/pdf initially).  
3. **Link previews:** out of scope v1 RCS (privacy).  
4. **E2EE:** when MLS/path available, do not log plaintext bodies in logcat (existing discipline).  
5. **UCE:** only after system opt-in; document contact list upload.  
6. **Auth:** SIM/IMS credentials never written to Room; only registration state.

---

## 11. Phased delivery plan

Each phase has **exit criteria**. Do not start Phase N+1 until exit criteria pass or an explicit waiver is recorded in this doc.

### Phase 0 — Research spike (2–4 weeks)

**Work**

- Device matrix: Pixel + 1–2 OEMs; AT&T/T-Mobile/Verizon (or local carriers).  
- Probe `ImsRcsManager` registration + `RcsUceAdapter` with/without default SMS = srw-sms.  
- Document carrier config keys (`KEY_USE_RCS_*`).  
- Inventory open-source SIP/IMS libraries (license, mobile fitness).  
- Decision workshop: confirm Track C vs wait-for-E.

**Exit criteria**

- Written spike report: what works without privileged perms.  
- Go/no-go for Track C funding.  
- Updated risk register.

### Phase 1 — Track A foundations (near-term product)  
**Estimate:** 3–6 weeks · **PRs:** RCS-1 … RCS-4  

| PR | Title | Scope |
|----|-------|-------|
| RCS-1 | Schema: transport + delivery_state | Room migration, mappers, no behavior change |
| RCS-2 | Transport indicator UI | Thread list/detail badges for SMS/MMS; plumbing for RCS |
| RCS-3 | Send reactions (SMS fallback) | Outbound “Reacted 👍 to …” / Tapback-style; link to target message |
| RCS-4 | Unified send pipeline refactor | `TransportSelector` interface + SMS/MMS only implementation |

**Exit criteria**

- No regression on SMS/MMS tests.  
- Users can send reactions.  
- Feature flag `rcs_enabled` exists (default false) and is a no-op.

### Phase 2 — Track B UCE / registration  
**Estimate:** 4–8 weeks · **PRs:** RCS-5 … RCS-8  

| PR | Title | Scope |
|----|-------|-------|
| RCS-5 | `:rcs` module skeleton + Hilt | Empty gateways returning Unsupported |
| RCS-6 | Registration observer | `ImsRcsManager` callbacks → Room `rcs_registration` |
| RCS-7 | Capability cache + query | Best-effort UCE; heuristic fallback |
| RCS-8 | Diagnostics + Settings RCS page | Status, opt-in intent launcher, toggles |

**Exit criteria**

- On at least one test device, registration state displays correctly **or** clean “unsupported”.  
- No crash when IMS feature missing.  
- Privacy strings reviewed.

### Phase 3 — Chat UX shells (still no network chat)  
**Estimate:** 2–4 weeks · **PRs:** RCS-9 … RCS-11  

| PR | Title | Scope |
|----|-------|-------|
| RCS-9 | Typing indicator UI (local state) | Show/hide driven by gateway Flow (empty) |
| RCS-10 | Receipt icons | Wire `delivery_state` for SMS delivered + future RCS |
| RCS-11 | Compose “sending as” chip | Driven by TransportSelector decision |

**Exit criteria**

- UI complete under fake gateway in debug builds (`FakeRcsChatGateway`).

### Phase 4 — Track C vertical slice: 1:1 text  
**Estimate:** 3–9 months (high variance) · **PRs:** RCS-12 … RCS-20  

| PR | Title | Scope |
|----|-------|-------|
| RCS-12 | Client configuration / autoconfig | RCC.14 fetch, store, SIM change invalidation |
| RCS-13 | IMS registration | SIP REGISTER, auth, multi-SIM |
| RCS-14 | Capability OPTIONS/presence | Fill `rcs_capabilities` for real |
| RCS-15 | 1:1 send text | CPIM over MSRP/session or pager-mode per config |
| RCS-16 | 1:1 receive text | Ingest path + notifications + folders |
| RCS-17 | IMDN delivery | Sent/delivered states |
| RCS-18 | Fallback path | Automatic SMS on failure |
| RCS-19 | QA harness | Emulator/lab fixtures; record/replay PDUs |
| RCS-20 | Beta flag enablement | `rcs_enabled` for dogfood builds |

**Exit criteria (beta)**

- 1:1 text RCS between two lab accounts **or** two SIMs on cooperating cores.  
- Fallback to SMS works offline.  
- Spam/folder routing correct.  
- No SMS regression on Pixel + primary carrier.

### Phase 5 — File transfer + receipts + typing  
**Estimate:** 2–4 months · **PRs:** RCS-21 … RCS-26  

- HTTP FT upload/download, progress UI  
- Display (read) receipts + settings  
- Typing publish/subscribe  
- Attachment size policy (replace 1 MB clamp when transport=RCS)

**Exit criteria**

- Image send/receive >1 MB on RCS path.  
- Read receipts respect user toggle.

### Phase 6 — Group chat  
**Estimate:** 2–5 months · **PRs:** RCS-27 … RCS-32  

- Create/join group, subject, roster  
- Map to existing group thread model (`GroupParticipants`, custom title)  
- MMS fallback for mixed-capability groups (define matrix)

**Exit criteria**

- 3-participant group text stable in lab.  
- Mixed RCS/SMS group policy documented and implemented.

### Phase 7 — Native reactions + polish + E2EE  
**Estimate:** 2–4 months · **PRs:** RCS-33 … RCS-38  

- Native RCS reactions (not SMS text)  
- Encryption badge / MLS when available  
- Performance (large history), battery (registration)  
- Production readiness review

**Exit criteria (production)**

- Dogfood ≥4 weeks.  
- Crash-free rate target met.  
- Privacy review signed.  
- PLAN.md non-goal updated; AGENTS.md RCS section rewritten.

---

## 12. Detailed work breakdown by layer

### 12.1 Domain

| Component | Notes |
|-----------|-------|
| `TransportSelector` | Pure Kotlin; unit-test all matrix rows |
| `SendMessageUseCase` | Merge SMS/MMS/RCS entry |
| `IngestRcsEventUseCase` | Parallel to `IngestSmsUseCase` / MMS ingest |
| `RcsFallbackPolicy` | When to SMS vs fail |
| `ReactionSendUseCase` | SMS now; RCS later |
| Ports | No Android imports |

### 12.2 Data

| Component | Notes |
|-----------|-------|
| Entities + DAOs | capabilities, sessions, registration, imdn |
| Migrations | Additive only |
| `MessageRepositoryImpl` | Upsert RCS drafts; observe delivery state |
| No SIP in `data` | |

### 12.3 `:rcs` module

| Component | Notes |
|-----------|-------|
| `SipStackFacade` | Wrap chosen library |
| `ImsRegistrant` | Per-subscription |
| `AutoconfigClient` | HTTPS config |
| `ChatSessionManager` | Session lifecycle |
| `HttpFileTransfer` | Upload/download with auth tokens from config |
| `RcsEventMapper` | Stack events → domain `RcsInboundEvent` |
| `AndroidImsUceAdapter` | Track B implementation |
| Workers | Register, token refresh, FT |

### 12.4 UI

| Component | Notes |
|-----------|-------|
| `RcsSettingsScreen` | |
| Thread toolbar badges | |
| `TypingIndicatorRow` | |
| Receipt composables | |
| Reaction picker | Reuse for SMS + RCS |
| Diagnostics cards | |

### 12.5 App / Manifest

| Item | Notes |
|------|-------|
| Permissions | Document each; avoid over-declare |
| Feature flag remote? | Local DataStore only (no cloud config product) |
| Boot / SIM change | Re-register RCS |
| Backup rules | Exclude SIP credentials; include messages |

---

## 13. Permissions inventory (expected)

| Permission | Why | Phase |
|------------|-----|-------|
| Existing SMS role set | SMS/MMS | done |
| `INTERNET` | RCS media + autoconfig + SIP over IP | 4+ (already for MMS) |
| `READ_PHONE_STATE` | subscription | done |
| `READ_PRECISE_PHONE_STATE` | IMS registration callbacks | 2 (sensitive—justify) |
| `ACCESS_NETWORK_STATE` / change network | IMS APN bind | 4 |
| Carrier privileges | Ideal but not available to Play apps | N/A |
| UCE-related privileged perms | May be unobtainable; degrade gracefully | 2 |

Any permission that cannot be granted must yield **Unsupported** state, not crashes.

---

## 14. Testing strategy

### 14.1 Unit (domain)

- Transport matrix tables  
- Fallback policy  
- Idempotency of RCS ingest  
- Spam on RCS bodies  
- Reaction send formatting  

### 14.2 Instrumented / lab

| Test | Environment |
|------|-------------|
| Registration state machine | Device with IMS |
| UCE query | Carrier supporting bulk/options |
| 1:1 chat | Two devices on lab core or cooperative carrier |
| FT progress / cancel | Lab |
| Airplane mode fallback | Device |
| Multi-SIM swap | Dual-SIM device |
| Default SMS role toggle | Ensure SMS still works when RCS dies |

### 14.3 Compatibility matrix (minimum for production RCS)

| Device | Carrier | Android | Result required |
|--------|---------|---------|-----------------|
| Pixel (latest-1) | Primary dogfood carrier | 14/15/16 | Pass beta criteria |
| Pixel | Second carrier | current | Chat or clean unsupported |
| One popular OEM | Primary | current | No SMS regression |

### 14.4 Non-goals for test

- Every MVNO  
- Every UP optional feature  

### 14.5 Fake gateway

Debug builds ship `FakeRcsChatGateway` simulating peers, typing, receipts—so UI can be developed without a core network.

---

## 15. Risks & mitigations

| Risk | Impact | Likelihood | Mitigation |
|------|--------|------------|------------|
| No viable P2P API; Track C too hard | Cannot ship “full RCS” | High | Cap product marketing; ship A+B; revisit E |
| Carrier rejects third-party IMS client | Registration fails | High | Lab core; partnerships; honest unsupported UX |
| Google Guest shutdown reduces RCS everywhere | Peer capability low | Medium | SMS/MMS excellence remains core value |
| UCE privacy backlash | Trust | Medium | System opt-in only; clear copy |
| Battery drain from SIP keepalive | 1-star reviews | Medium | Align with carrier recommended timers; batch |
| Message loss on fallback race | Trust | Medium | Idempotency + single send pipeline |
| E2EE complexity | Delay | High | Phase 7 only; no block on clear RCS |
| DAG violations under schedule pressure | Maintainability | Medium | Code review gate: ports only |
| Legal: intercept / default app duties | Compliance | Low | RCS still user-visible messaging; consult if commercializing |

---

## 16. Open questions (resolve before Phase 4)

1. **Is Track C funded?** If no, freeze at Phase 3 and monitor Android API changes (Track E).  
2. **Which SIP/IMS stack?** License (Apache/MIT preferred), mobile support, IPv6, TLS.  
3. **Will any carrier provide autoconfig for non-Messages clients?** Without this, Track C is lab-only.  
4. **Should RCS history export include media?** Size vs completeness.  
5. **Group mixed-mode:** fan-out SMS to non-RCS members vs force MMS vs refuse?  
6. **Read receipts default on or off?** (Recommend off for privacy-aligned product.)  
7. **Package visibility / OEM RCS apps** interaction when not default.  
8. **minSdk 29 vs raise for better IMS APIs?** Prefer keep 29 with capability checks.

---

## 17. Success criteria

### 17.1 Near-term (Phases 1–3) — shippable without true RCS

- [ ] Outbound + inbound SMS reactions  
- [ ] Transport badges for SMS/MMS  
- [ ] Registration/UCE diagnostics without crashes on unsupported devices  
- [ ] Zero SMS/MMS regressions  

### 17.2 RCS beta (end of Phase 5)

- [ ] 1:1 RCS text + image on lab or one real carrier path  
- [ ] Delivery + optional read receipts  
- [ ] Typing indicators  
- [ ] Automatic SMS/MMS fallback  
- [ ] Folders/spam/notifications work for RCS threads  

### 17.3 Full RCS production (end of Phase 7)

- [ ] Group chat  
- [ ] Native reactions  
- [ ] Stable multi-SIM  
- [ ] Documented privacy behavior  
- [ ] Dogfood acceptance  
- [ ] PLAN.md / AGENTS.md updated: RCS no longer “out of scope”

---

## 18. Relation to existing documents

| Doc | Change when RCS proceeds |
|-----|---------------------------|
| [PLAN.md](PLAN.md) | Move RCS from Non-Goals to phased Goals; add KD entries for transport selection & no Telephony dual-write for RCS |
| [AGENTS.md](AGENTS.md) | Replace “Full RCS stack (only SMS reaction fallbacks)” with pointer to this file and current phase |
| [TODO.md](TODO.md) | Link Phase 1 PRs when scheduled |

---

## 19. Suggested near-term backlog (actionable now)

These items deliver user-visible value **without** solving Jibe access:

1. **RCS-1** schema transport columns  
2. **RCS-3** send SMS reactions  
3. **RCS-4** `TransportSelector` refactor (SMS/MMS)  
4. **RCS-6/8** registration + diagnostics (best-effort)  
5. Spike report for Track C go/no-go  

Defer any public marketing claim of “RCS support” until Phase 4 exit criteria.

---

## 20. Appendix A — Glossary

| Term | Meaning |
|------|---------|
| **RCS** | Rich Communication Services — GSMA IP messaging successor to SMS/MMS |
| **Universal Profile (UP)** | GSMA-agreed feature set / technical enablers for interoperable RCS |
| **Jibe** | Google’s RCS platform used by Messages and many carriers |
| **UCE** | User Capability Exchange — discover whether a number supports RCS features |
| **IMDN** | Interworking Message Disposition Notification — delivery/display receipts |
| **CPIM** | Common Profile for Instant Messaging — message format in RCS chat |
| **MSRP** | Message Session Relay Protocol — media/session messaging |
| **HTTP FT** | File transfer via HTTP content server (UP preferred) |
| **MLS** | Messaging Layer Security — emerging E2EE standard path for RCS |
| **RBM** | RCS Business Messaging — A2P, not P2P |
| **NNI** | Network-to-Network Interface — carrier interconnect for RCS |

---

## 21. Appendix B — Reference standards & APIs (non-exhaustive)

- GSMA RCC.07 (IMS profile for voice/RCS enablers), RCC.11, RCC.14 (autoconfig), RCC.71 (Universal Profile SDD)  
- GSMA Universal Profile 2.x / 3.x / 4.x feature lists  
- Android `android.telephony.ims.ImsRcsManager`  
- Android `android.telephony.ims.RcsUceAdapter`  
- Android `CarrierConfigManager` RCS-related keys  
- Existing srw-sms: `SmsSender`, MMS download/send workers, `ReactionParser`, `FolderRouter`, Room dual-write rules  

---

## 22. Appendix C — Decision record (to be filled)

| Date | Decision | Notes |
|------|----------|-------|
| 2026-07-12 | Plan authored | Strategy default: A+B now; C gated; D rejected |
| | | Track C go/no-go: **TBD** |
| | | SIP stack choice: **TBD** |
| | | Read receipts default: **TBD (recommend off)** |

---

## 23. One-page roadmap

```text
Now          Phase1-3 (A+B)        Phase4-5 (C slice)     Phase6-7
───────────  ───────────────────  ────────────────────  ─────────────
SMS/MMS ✅   Reactions send       1:1 RCS text+FT       Groups
Folders ✅   Transport UX         Receipts+typing       Native react
SMS react ✅ UCE/registration     Fallback solid        E2EE badge
             Fake gateway UI      Lab/carrier beta      Production
             
             ▲ Ship value         ▲ Real RCS            ▲ "Full RCS"
             without Jibe         if provisioned        claim allowed
```

---

*End of RCS.md — implement only after strategy track confirmation; Phase 0 spike is the first executable step for Track C.*
