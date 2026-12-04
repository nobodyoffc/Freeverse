# FEIP18V1_Team

## Contents

[Summary](#summary)

[Abstract](#abstract)

[Motivation](#motivation)

[Specification](#specification)

[Examples](#examples)

[Versioning](#versioning)

[Related Protocols](#related-protocols)

[Reference Implementation](#reference-implementation)

---

## Summary

|Field|Content|
|---|---|
|Title|Team|
|Type|FEIP|
|SN|18|
|Version|1|
|Category|Organize|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-03-23|
|PID|c54f56380ce7bae15c1852d045a12f07603a7686fc9cb90fde9914928c665ae4|

General consensus of FEIP: [FEIP0V1_FEIP](FEIP0V1_FEIP.md)

## Abstract

The **Team** protocol defines **owner-managed** on-chain organizations: a stable **`tid`** (team id = **create** txid), **`owner`**, **`consensusId`** (binding members to a shared rule set), **`members`**, **`managers`** (who may **invite** / **withdraw invitation**), optional **waiters** / **accounts** / **localNames** / **home** / **desc**, lifecycle **`active`**, and reputation fields **`tCdd`** / **`tRate`**. Operations cover **create**, **update**, **join**, **leave**, **transfer** / **take over**, **disband**, **agree consensus**, **invite**, **withdraw invitation**, **dismiss**, **appoint**, **cancel appointment**, and **rate**. Several ops require exact **`confirm`** sentences.

## Motivation

- **Governance**: Clear **owner** and **managers** vs **members**; consensus changes tracked via **`notAgreeMembers`** until **agree consensus**.
- **Membership workflow**: **Invite** → **join** (with consensus acknowledgment); **leave** / **dismiss** / **exMembers** history.
- **Succession**: **transfer** sets **`transferee`**; **take over** completes handoff when the transferee signs.
- **Reputation**: **rate** (0–5) weighted by **CDD** into **`tRate`**.

## Specification

### Team entity (indexed)

|Field|Description|
|---|---|
|`id`, `tid`|Team id = **create** transaction id (same value in reference).|
|`owner`|Current owner FID (creator on **create**; may change on **take over**).|
|`stdName`|Canonical team name.|
|`localNames`|Optional map of locale → display name.|
|`consensusId`|Identifier of the active team consensus / rules (opaque string; compared for equality).|
|`desc`|Optional description.|
|`home`|Optional `Map<String,String>` links (cf. [FEIP9](FEIP9V1_Home.md)).|
|`waiters`, `accounts`|Optional FID lists from **create** / **update**.|
|`logo`|Optional **record id of a [FEIP24 Image](FEIP24V1_Image.md)** (its `imageId`, 64 hex digits) shown as the team's logo. Shown only when that Image was published by the current **owner**. See [Logo](#logo).|
|`members`|Current member FIDs.|
|`memberNum`|`members.length` (maintained explicitly).|
|`exMembers`|FIDs who left or were dismissed.|
|`managers`|FIDs who may **invite** / **withdraw invitation** (initially creator on **create**).|
|`invitees`|FIDs invited but not yet joined.|
|`notAgreeMembers`|Members who must still **agree consensus** after a consensus change.|
|`transferee`|Pending new owner after **transfer** until **take over**.|
|`birthTime`, `birthHeight`, `lastTxId`, `lastTime`, `lastHeight`|Lifecycle.|
|`tCdd`, `tRate`|Cumulative CDD weight and weighted average rating from **rate** ops.|
|`active`|`false` after **disband**.|

### Global CDD gate (reference)

[OrganizationParser.makeTeam](../../FEIP/FeipParser/src/main/java/organize/OrganizationParser.java) returns **null** when `height > CddCheckHeight` and `cdd < CddRequired` **before** dispatching the op — i.e. **all** team ops require minimum CDD above the threshold (except inner **rate** also checks CDD separately). Conforming indexers SHOULD match this.

### `op` strings (normative)

Use **FeipOp** values (case as serialized in JSON, typically lowercase where single token):

| `op` value | Enum / notes |
|---|---|
| `create` | `CREATE` |
| `update` | `UPDATE` |
| `join` | `JOIN` |
| `leave` | `LEAVE` |
| `transfer` | `TRANSFER` |
| `take over` | `TAKE_OVER` (space, not underscore) |
| `disband` | `DISBAND` |
| `agree consensus` | `AGREE_CONSENSUS` |
| `invite` | `INVITE` |
| `withdraw invitation` | `WITHDRAW_INVITATION` |
| `dismiss` | `DISMISS` |
| `appoint` | `APPOINT` |
| `cancel appointment` | `CANCEL_APPOINTMENT` |
| `rate` | `RATE` |

[TeamOpData.toLowerCase()](../../FC-JDK/src/main/java/data/feipData/TeamOpData.java) uses `FeipOp.getValue().toLowerCase()` — multi-word ops keep spaces (e.g. **`take over`**, **`agree consensus`**).

### Required `confirm` strings (exact)

| Op | `confirm` MUST equal |
|---|---|
| `join` | `I join the team and agree with the team consensus.` |
| `transfer` | `I transfer the team to the transferee.` |
| `take over` | `I take over the team and agree with the team consensus.` |
| `agree consensus` | `I agree with the new consensus.` |

### Operations (consensus summary)

#### 1. create

- **Fields:** `stdName` (required), `consensusId` (required), optional `localNames`, `waiters`, `accounts`, `desc`, `home`, `logo`. **`tid` MUST be absent** on create.
- **Effect:** New team; `id` = `tid` = txid; `owner` = signer; `members` = [signer]; `managers` = [signer]; `active` = true; CDD checks (global + duplicate in reference).

#### 2. update

- **Fields:** `tid`, `stdName`, `consensusId` required; optional `localNames`, `waiters`, `accounts`, `desc`, `home`, `logo`.
- **Effect:** Only **`owner`** may update, and only an **active** team. **An update replaces the whole editable record:** `stdName`, `localNames`, `waiters`, `accounts`, `desc`, `home` and `logo` are each set to what the op carries, and a field the op leaves out is **removed** from the team, not kept. A writer therefore sends the full intended record, not only the fields it changes. If **`consensusId`** differs from the stored one, it is replaced and **`notAgreeMembers`** is set to every member except the owner; an unchanged `consensusId` leaves `notAgreeMembers` as it was.

#### 3. join

- **Fields:** `tid`, **`confirm`** (exact), `consensusId` MUST **match** team’s current consensus.
- **Effect:** Signer must appear in **`invitees`**; move signer from invitees to **`members`**; adjust **`exMembers`** if re-joining.

#### 4. leave

- **Fields:** `tids` (array of team ids).
- **Effect:** For each team: skip if inactive; **owner cannot leave** via this op; remove signer from **`members`**, add to **`exMembers`**, strip from **`managers`** if present; bulk index.

#### 5. transfer

- **Fields:** `tid`, `transferee` (MUST be a well-formed FID, otherwise the op is invalid), **`confirm`** (exact).
- **Effect:** Signer **must be owner**, or reference allows non-owner path using signer’s **Freer** `master` field (see implementation notes). Sets **`transferee`** (cleared if transferee equals current owner).

#### 6. take over

- **Fields:** `tid`, **`confirm`** (exact); optional `consensusId` in op — if present MUST equal team’s `consensusId`.
- **Effect:** Team must be **active**, **`transferee`** non-null, signer must equal **`transferee`**; signer becomes **`owner`**, **`managers`** = [signer], **`transferee`** cleared, signer added to **`members`**.

#### 7. disband

- **Fields:** `tids`.
- **Effect:** For each id: only **owner** may disband; skip inactive; set **`active`** false; bulk index; **News** entry in reference.

#### 8. agree consensus

- **Fields:** `tid`, **`confirm`** (exact); `consensusId` in op MUST equal team’s current **`consensusId`**.
- **Effect:** Signer must be in **`notAgreeMembers`**; remove signer from that set.

#### 9. invite

- **Fields:** `tid`, `list` (non-empty FID array; if any entry is not a well-formed FID the whole op is invalid — this applies to every op that takes a `list`: invite, withdraw invitation, dismiss, appoint, cancel appointment).
- **Effect:** Signer must be in **`managers`**; add FIDs to **`invitees`** (skip owner and existing members).

#### 10. withdraw invitation

- **Fields:** `tid`, `list`.
- **Effect:** Signer must be in **`managers`**; remove listed FIDs from **`invitees`**.

#### 11. dismiss

- **Fields:** `tid`, `list`.
- **Effect:** Signer must be in **`managers`**; remove listed **members** (not owner) from **`members`**, add to **`exMembers`**, remove from **`managers`** if listed.

#### 12. appoint

- **Fields:** `tid`, `list`.
- **Effect:** **Owner** only; each FID in `list` that is already a **member** (not owner) is added to **`managers`**.

#### 13. cancel appointment

- **Fields:** `tid`, `list`.
- **Effect:** **Owner** only; remove listed FIDs from **`managers`** (not owner).

#### 14. rate

- **Fields:** `tid`, `rate` integer **0–5** inclusive.
- **Optional `cause`:** free text saying **why**, carried with the rating and stored on **TeamHistory**. Omit the field entirely when there is no reason to give; a client MUST NOT carve it as an empty string. Counts against the OP_RETURN size limit like any other field.
- **Effect:** Signer **must not** be **owner**; requires sufficient **CDD** on the op; updates **`tRate`** as CDD-weighted average with **`tCdd`**.

### Logo

`logo` names the image shown with the team. It is a reference to an Image record, as `cover` is in the publish protocols ([FEIP21 Cover](FEIP21V1_Text.md#cover)) and as `logo` is in [FEIP20 Token](FEIP20V1_Token.md#logo).

1. It is the **record id** (`imageId`, the txid of the Image's **publish**) of a [FEIP24 Image](FEIP24V1_Image.md), written as 64 hex digits, given on **create** or **update**. The reference parser stores it lowercase and drops any other value, keeping the rest of the op.
2. A reader looks the Image up by that id and shows its current `did`, fetched from its `locas`. The owner changes the logo either by updating that Image or by naming another one in a team **update**; an update without `logo` removes it.
3. **A reader MUST show the logo only when the Image's `publisher` equals the team's current `owner`**, and SHOULD show nothing when the id is not an Image record or the Image is deleted. Otherwise whoever published the Image could change a team's logo, and a team could take on another's logo by naming its Image. After a **take over** the old logo stops showing until the new owner names an Image they published (it may point at the same `did`).
4. The parser does not check that the id is an Image, that it exists, or who published it; rule 3 is the reader's.

### OP_RETURN envelope

```json
{
  "type": "FEIP",
  "sn": "18",
  "ver": "1",
  "name": "Team",
  "data": { }
}
```

### TeamHistory (audit)

[TeamHistory](../../FC-JDK/src/main/java/data/feipData/TeamHistory.java) records block context, `signer`, `cdd` (e.g. for **rate**), `op`, `tid` / `tids`, and op-specific fields (`stdName`, `consensusId`, `transferee`, `list`, `rate`, `cause`, etc.). **`confirm` is validated in `makeTeam` but not stored** on `TeamHistory`.

## Examples

### Example — create

```json
{
  "type": "FEIP",
  "sn": "18",
  "ver": "1",
  "name": "Team",
  "data": {
    "op": "create",
    "stdName": "Core dev",
    "consensusId": "feip:team-rules:v1",
    "desc": "Protocol maintainers"
  }
}
```

### Example — invite and join

**Invite** (manager signs):

```json
{
  "type": "FEIP",
  "sn": "18",
  "ver": "1",
  "name": "Team",
  "data": {
    "op": "invite",
    "tid": "<create_txid>",
    "list": ["FID_INVITED..."]
  }
}
```

**Join** (invitee signs):

```json
{
  "type": "FEIP",
  "sn": "18",
  "ver": "1",
  "name": "Team",
  "data": {
    "op": "join",
    "tid": "<create_txid>",
    "consensusId": "feip:team-rules:v1",
    "confirm": "I join the team and agree with the team consensus."
  }
}
```

### Example — transfer / take over

**Transfer** (owner):

```json
{
  "op": "transfer",
  "tid": "<create_txid>",
  "transferee": "FID_NEW_OWNER...",
  "confirm": "I transfer the team to the transferee."
}
```

**Take over** (transferee):

```json
{
  "op": "take over",
  "tid": "<create_txid>",
  "confirm": "I take over the team and agree with the team consensus."
}
```

## Versioning

|Version|Date|Summary|
|---|---|---|
|1|2026-03-23|Initial spec text aligned with `Feip.TEAM` (`18`/`1`) and `OrganizationParser`.|
|1|2026-09-06|Optional **`cause`** added to the **rate** op (free text saying why, stored on history, no effect on `tRate` / `tCdd`). Added in place rather than by a version bump: it is a new optional field, so every carve valid before this change is still valid and reads identically, and a parser that does not know `cause` simply drops it. Mirrors [FEIP16 Reputation](FEIP16V1_Reputation.md), where a rating has carried a `cause` from the start.|
|1|2026-12-04|**update** now replaces the whole editable record: a field left out of the op is removed instead of kept (the reference parser used to keep any field the op omitted, unlike every other FEIP entity with an **update**). Optional **`logo`** added to **create** / **update**: the record id (`imageId`) of a FEIP24 Image, indexed on the entity and history; shown only when the Image's publisher is the current owner. See [Logo](#logo). An index built before this change needs a FEIP reparse.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|FEIP0|Envelope, parsing, CDD.|
|FEIP6 Master|Referenced for non-owner **transfer** signer check (`Freer.master`).|
|FEIP19 Square|**Unmanaged** squares vs **managed** teams ([FEIP19V4_Square](FEIP19V4_Square.md)).|

## Reference Implementation

|Component|Location|
|---|---|
|`Team`| [FC-JDK/src/main/java/data/feipData/Team.java](../../FC-JDK/src/main/java/data/feipData/Team.java) |
|`TeamOpData`| [FC-JDK/src/main/java/data/feipData/TeamOpData.java](../../FC-JDK/src/main/java/data/feipData/TeamOpData.java) |
|`TeamHistory`| [FC-JDK/src/main/java/data/feipData/TeamHistory.java](../../FC-JDK/src/main/java/data/feipData/TeamHistory.java) |
|`OrganizationParser.makeTeam` / `parseTeam`| [FEIP/FeipParser/src/main/java/organize/OrganizationParser.java](../../FEIP/FeipParser/src/main/java/organize/OrganizationParser.java) |
|`Feip.TEAM`| [FC-JDK/src/main/java/data/feipData/Feip.java](../../FC-JDK/src/main/java/data/feipData/Feip.java) |

