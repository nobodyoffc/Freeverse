# FEIP22V1_Remark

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
|Title|Remark|
|Type|FEIP|
|SN|22|
|Version|1|
|Category|Publish|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-03-24|
|PID|edd5753c5f5ed9f9df0625ec3b8d7fe5974d0b77a405e7a423ba7049b8766344|

General consensus of FEIP: [FEIP0V1_FEIP](FEIP0V1_FEIP.md)

## Abstract

The **Remark** protocol indexes **annotations** on-chain: metadata about a comment or note anchored to another object via **`onId`** (the **target**'s id), plus an indexer-made **`rootId`** that gathers a remark and all the remarks on it into one thread, plus optional **`did`** for this remark’s own body pointer. The lifecycle matches [FEIP21 Text](FEIP21V1_Text.md) / [FEIP24 Image](FEIP24V1_Image.md): **`publish`**, **`update`**, **`delete`**, **`recover`**, **`rate`**, with **`remarkId`** / **`remarkIds`**, string **`ver`**, **`publisher`**, and CDD-weighted **`tRate`** / **`tCdd`**.

## Motivation

- **Threaded discourse**: Link remarks to essays, images, sound, video, apps, services, protocols, code, other remarks, or any file **`did`**; read a whole thread with one query on **`rootId`**.
- **Same indexer patterns** as other **Publish** FEIPs for clients and APIs.

## Specification

### Remark entity (indexed)

|Field|Source|Description|
|---|---|---|
|`id`|Publish txid|Stable remark id (same as **`remarkId`** on **publish**).|
|`title`|Op|Title (required on **publish** / **update** in reference).|
|`ver`|Indexer|Decimal **string**; **`1`** on **publish**; each **update** increments by `parseInt(ver)+1`.|
|`did`|Op|Optional **DID** of the content: sha256x2 of its bytes, as defined in [FVEP11](../FVEP/FVEP11V1_Release.md). Earlier revisions let `did` be any pointer (URI, CID, DISK id); where to fetch the content now belongs in `locas`.|
|`onId`|Op (**publish** only)|Optional id of the **target**, the object being remarked on: a record id (the publish txid of a work, app, service, protocol, code or another remark) or a file **`did`**. Fixed at **publish**; **update** cannot change it.|
|`rootId`|Indexer|The id at the top of the remark's thread; see [Threads](#threads). Never carved.|
|`depth`|Indexer|The remark's level in its thread: `1` on any target that is not a remark, its parent's `depth + 1` on a remark; see [Threads](#threads). Never carved.|
|`lang`|Op|Optional language tag.|
|`authors`|Op|Optional author list.|
|`format`|Op|Optional format hint.|
|`summary`|Op|Optional short text.|
|`locas`|Op|Optional list of places the content can be fetched: `(sid)<SID>` for a DISK service ([FVEP2](../FVEP/FVEP2V1_ID.md) typed ID), or a URL. Hints, not guarantees; see [Locations](#locations).|
|`publisher`|Publish signer|**update** requires this FID; **delete** / **recover** allow [FEIP6](FEIP6V1_Master.md) **master** bypass when signer ≠ publisher.|
|`birthTime`, `birthHeight`, `lastTxId`, `lastTime`, `lastHeight`|Tx / block|Lifecycle.|
|`tCdd`, `tRate`|**rate**|CDD-weighted rating aggregate.|
|`deleted`|**delete** / **recover**|Logical deletion flag.|

### `data.op` values

Lowercase: **`publish`**, **`update`**, **`delete`**, **`recover`**, **`rate`** ([RemarkOpData](../../FC-JDK/src/main/java/data/feipData/RemarkOpData.java)).

### Operations

#### 1. publish

- **Required:** `op`, non-empty **`title`**.
- **Optional:** `did`, **`onId`**, `lang`, `authors`, `format`, `summary`, `locas`. Entity **`ver`** is **`1`** in the reference.
- The indexer sets **`rootId`** and **`depth`** as in [Threads](#threads).
- **`remarkId`** MUST NOT be set; **`id`** = **`remarkId`** = this **txid**.
- **CDD:** when height exceeds **`CddCheckHeight`**, **`cdd`** MUST be non-null and **≥ `CddRequired`** (**makeRemark**).
- Reject if document already exists.

#### 2. update

- **Required:** **`remarkId`**, non-empty **`title`**.
- **Optional:** `did`, `lang`, `authors`, `format`, `summary`, `locas` — reference overwrites from history (nulls may clear stored fields).
- **`onId`** is not an update field: an `onId` in an **update** is ignored, and the remark keeps its `onId` and `rootId`. Moving a remark would strand the remarks on it in the wrong thread.
- Signer MUST equal **`publisher`**.
- Remark must exist, **`deleted`** false; bump **`ver`**.

#### 3. delete

- **Required:** **`remarkIds`** (string array).
- Per hit: publisher or **Freer.master** gate (same as [FEIP21](FEIP21V1_Text.md) **delete**); set **`deleted` = true**.

#### 4. recover

- Same as **delete** with **`remarkIds`**, **`deleted` = false**.

#### 5. rate

Score somebody else's remark, weighted by the transaction's **CDD**. A
remark is rated exactly as the work it annotates is: same fields, same
range, same weighting, same publisher bar.

**`data` fields:**

|Field|Required|Type|Description|
|---|---|---|---|
|`op`|Y|String|`"rate"`|
|`remarkId`|Y|String|Target remark **`id`**. Absent or unparsable ignores the operation.|
|`rate`|Y|Integer|MUST be present and **0–5** inclusive; an absent or out-of-range value ignores the operation.|
|`cause`|N|String|Free text saying **why**, carried with the rating and stored on **RemarkHistory**. Omit the field entirely when there is no reason to give; a client MUST NOT carve it as an empty string. Counts against the OP_RETURN size limit like any other field.|

**Consensus rules**

- **CDD** on the operation MUST be non-null and **≥ `CddRequired`** (**makeRemark**); otherwise ignore.
- **Signer MUST NOT equal `publisher`.** A remark's author cannot rate their own remark.
- The remark MUST exist; otherwise no state change.
- **`tRate`** / **`tCdd`**: if unset, initialize from this op; else CDD-weighted average:
  **`tRate ← (tRate * tCdd + rate * cdd) / (tCdd + cdd)`**, **`tCdd ← tCdd + cdd`**.
- `cause` does **not** affect `tRate` / `tCdd`; it is recorded on the history row only.
- Refresh **`lastTxId`** / **`lastTime`** / **`lastHeight`**.

**On the range.** Earlier revisions of this document said the reference
did not clamp `rate`, and it did not: a value outside the range was
indexed and folded into `tRate`, where no client could correct it and no
op removes it. Bounded in place rather than by a version bump — the
range was always the intended one (`FeipConstants.MAX_RATE`), and the
Construct protocols have enforced it since v1.

### Threads

A remark may be on another remark, so remarks form trees. The indexer stamps each remark with the **`rootId`** of its tree and its **`depth`** in it when it is published:

1. **`onId`** absent: **`rootId`** = the remark's own **`id`**, **`depth`** = `0`. It heads its own thread.
2. **`onId`** names a remark in the index (deleted or not): **`rootId`** = that remark's **`rootId`**, **`depth`** = that remark's **`depth` + 1**.
3. Otherwise (a work, an app, a service, a protocol, a code, a file `did`, or an id the index does not hold): **`rootId`** = **`onId`**, **`depth`** = `1`.

Chain order puts a remark in the index before any remark on it, so one lookup decides. Because **update** cannot change `onId`, neither `rootId` nor `depth` changes after publish.

A reader gets a whole thread with one search on **`rootId`**, and nests it by **`onId`**. The direct remarks on a target are a search on **`onId`**. A large thread can be read a few levels at a time with a range on **`depth`**.

### Locations

`locas` tells a reader where to download the content that `did` identifies. It uses the same notation as the `home` maps of FEIP1, FEIP2 and FEIP15 and the `locas` the apps keep on a [FVEP10 HAT](../FVEP/FVEP10V1_HAT.md).

1. Each entry is one of:
   - `(sid)<SID>`: the service id of a DISK server that holds the bytes under `did`. A client resolves the SID to the service's API address and calls `disk.get` with `did`.
   - `fudp://<host>:<port>`: a DISK server addressed directly.
   - an `https://` URL that serves the bytes.
2. Entries are **hints, not guarantees**. A location may have dropped the content or never held it. A client tries them in any order.
3. A client MUST check that the bytes it fetched hash (sha256x2) to `did` before showing or using them. When `did` is absent or is not a 64-hex DID (carves made before this rule), the bytes cannot be checked and the client SHOULD say so to the user.
4. A client MAY fetch from `(sid)` and `fudp://` entries on its own, since it checks what arrives against `did`. It SHOULD present an `https://` URL for the user to open rather than fetch it unasked, because that request goes to a server nobody vouched for.
5. **update** replaces `locas` with the op's value, as it does every other field: an **update** that omits `locas` clears it. To add or drop a mirror, resend the full list. Doing so bumps `ver` like any other update.
6. Entries count against the OP_RETURN size limit; a `(sid)` entry is about 72 bytes. A publisher SHOULD list no more than 3.

### OP_RETURN envelope

```json
{
  "type": "FEIP",
  "sn": "22",
  "ver": "1",
  "name": "Remark",
  "data": { }
}
```

### RemarkHistory (audit)

[RemarkHistory](../../FC-JDK/src/main/java/data/feipData/RemarkHistory.java) stores block context, `signer`, `op`, `remarkId` / `remarkIds`, `onId` (on **publish**), the other metadata fields, and — for **rate** — `rate`, `cdd`, and `cause` when the op supplied one.

The `remark_history` index mapping previously declared neither **`rate`** nor **`remarkIds`**, so a rating's score was dynamic-mapped as `long` where every sibling index uses `short`, and the plural key `delete` / `recover` write was dynamic-mapped as text. Both are declared now.

## Examples

### publish (remark on another document)

```json
{
  "type": "FEIP",
  "sn": "22",
  "ver": "1",
  "name": "Remark",
  "data": {
    "op": "publish",
    "title": "Errata for section 3",
    "onId": "<target record id or did>",
    "did": "<sha256x2 of the content>",
    "locas": ["(sid)<SID>", "https://example.com/<file>"],
    "summary": "Suggested correction."
  }
}
```

### update

```json
{
  "type": "FEIP",
  "sn": "22",
  "ver": "1",
  "name": "Remark",
  "data": {
    "op": "update",
    "remarkId": "<publish_txid>",
    "title": "Errata for section 3 (v2)"
  }
}
```

### delete / recover

```json
{
  "type": "FEIP",
  "sn": "22",
  "ver": "1",
  "name": "Remark",
  "data": {
    "op": "delete",
    "remarkIds": ["<publish_txid>"]
  }
}
```

### rate

```json
{
  "type": "FEIP",
  "sn": "22",
  "ver": "1",
  "name": "Remark",
  "data": {
    "op": "rate",
    "remarkId": "<publish_txid>",
    "rate": 4,
    "cause": "Adds the benchmark the parent post was missing."
  }
}
```

## Versioning

|Version|Date|Summary|
|---|---|---|
|1|2026-03-24|Initial spec; aligned with `Feip.REMARK` (`22`/`1`).|
|1|2026-09-06|Optional **`cause`** added to the **rate** op (free text saying why, stored on history, no effect on `tRate` / `tCdd`). Added in place rather than by a version bump: it is a new optional field, so every carve valid before this change is still valid and reads identically, and a parser that does not know `cause` simply drops it. Mirrors [FEIP16 Reputation](FEIP16V1_Reputation.md), where a rating has carried a `cause` from the start. **`remark_history`** additionally gained explicit `rate` and `cause` mappings; `rate` had never been mapped at all, so a Remark rating's score was dynamic-mapped as `long` where every sibling index uses `short`.|
|1|2026-09-06|**`rate` is now bounded to 0–5** in the reference parser. It previously required only a non-null value, so an out-of-range score was indexed and folded into `tRate` permanently. Bounded in place: the range matches `FeipConstants.MAX_RATE`, which the Construct protocols have enforced all along.|
|1|2026-10-09|Optional **`locas`** added to **publish** / **update** (where to download the content: `(sid)<SID>` of a DISK service, or a URL), indexed on the entity and history; see [Locations](#locations). **`did`** is now the sha256x2 of the content rather than any pointer, so fetched bytes can be checked against it. Added in place rather than by a version bump: `locas` is a new optional field, so every earlier carve is still valid, and a parser that does not know it drops it. An index built before this change needs a FEIP reparse to pick it up.|
|1|2026-12-10|**`onDid` renamed to `onId`**: the target is usually a record id (a work's publish txid, another remark), not a file `did`. A carve that still says `onDid` has no target. **`onId` is now fixed at publish**; an **update** no longer changes it. Indexed **`rootId`** and **`depth`** added ([Threads](#threads)) so a whole thread is one query, and a large one can be read level by level. Changed in place rather than by a version bump because the protocol is still in testing and every index is reparsed with it.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|FEIP0|Envelope, CDD.|
|FEIP21 Text|Parallel publish/update/delete/rate; **Remark** adds **`onId`**, **`rootId`** and **`depth`**.|
|FEIP21, FEIP23–25|Publish media; remarks target their record ids via **`onId`**.|
|FEIP6 Master|**delete** / **recover** when signer ≠ publisher.|

## Reference Implementation

|Component|Location|
|---|---|
|`Remark`| [FC-JDK/src/main/java/data/feipData/Remark.java](../../FC-JDK/src/main/java/data/feipData/Remark.java) |
|`RemarkOpData`| [FC-JDK/src/main/java/data/feipData/RemarkOpData.java](../../FC-JDK/src/main/java/data/feipData/RemarkOpData.java) |
|`RemarkHistory`| [FC-JDK/src/main/java/data/feipData/RemarkHistory.java](../../FC-JDK/src/main/java/data/feipData/RemarkHistory.java) |
|`PublishParser.makeRemark` / `parseRemark`| [FEIP/FeipParser/src/main/java/publish/PublishParser.java](../../FEIP/FeipParser/src/main/java/publish/PublishParser.java) |
|`Feip.REMARK`| [FC-JDK/src/main/java/data/feipData/Feip.java](../../FC-JDK/src/main/java/data/feipData/Feip.java) |

