# APIP3 Freer APIs: freerByIds, freerSearch, avatars, cidAvatarByIds

These four APIs belong to APIP3 (Freer, serial number `sn3`). They return information about FCH addresses (FIDs), which the system calls **Freers**, and the avatar images generated for them.

| API | Path | What it returns |
|-----|------|-----------------|
| `freerByIds` | `/sn3/freerByIds/v1` | Full Freer records for the given FIDs, keyed by FID |
| `freerSearch` | `/sn3/freerSearch/v1` | A page of Freer records matching an FCDSL query |
| `avatars` | `/sn3/avatars/v1` | Avatar PNGs (Base64) for the given FIDs |
| `cidAvatarByIds` | `/sn3/cidAvatarByIds/v1` | CID and avatar PNG (Base64) for the given FIDs |

Each path is appended to the APIP server's URL head (the `apiUrl` of the API account), e.g. `https://<host>/<apip-root>/sn3/freerByIds/v1`.

Source: `APIP/ApipServer/src/main/java/APIP3V1_Freer/`. The shared handlers for the first two APIs are in `FC-JDK/src/main/java/server/FcHttpRequestHandler.java`.

---

## Common rules

### Request methods and authentication

All four APIs accept both methods:

| Method | Auth type | Where the query goes |
|--------|-----------|----------------------|
| POST | `ENCRYPTED`: the request body is encrypted for the server | The `fcdsl` object in the request body |
| GET  | `FC_SIGN_URL`: the full URL is signed with the session key | URL query parameters |

For a signed GET:

- Put `nonce` and `time` in the URL query string (`via` is optional).
- Send headers `SessionName: <session name>` and `Sign: <signature of the full URL>`. The signature is a SHA-256 symmetric signature made with the session key.

**Free access.** When the server setting `forbidFreeApi` is `false`, a GET request without a valid signature or session is still served, free of charge. When it is `true`, a missing or bad signature gets an error. Examples include `1008` (bad sign), `1009` (session expired), and `1007` (used nonce).

### Passing FIDs

Three of the APIs (`freerByIds`, `avatars`, `cidAvatarByIds`) take a list of FIDs:

- **GET:** `?ids=FID1,FID2,FID3` (comma-separated)
- **POST:** `{"fcdsl": {"ids": ["FID1", "FID2", "FID3"]}}`

### Reply envelope

Each reply is a standard `ReplyBody` JSON object:

```json
{
  "code": 0,
  "message": "Success.",
  "nonce": 123456,
  "balance": 1000000,
  "got": 2,
  "total": 2,
  "last": ["..."],
  "data": { }
}
```

`got` is the number of records in `data`. `total` is the number of matching records. `last` is only present on search results and is the cursor for the next page. Which other fields appear depends on the server and the auth mode.

---

## 1. freerByIds

Returns the stored Freer record for each FID requested.

**Path:** `/sn3/freerByIds/v1`

### Parameters

| Param | Required | Description |
|-------|----------|-------------|
| `ids` | yes | FIDs to look up. At most 3000 per request. |

### Processing

1. Each FID is fetched directly from the `freer` Elasticsearch index.
2. The server then recomputes the following from the live `cash` index, overwriting the stored values:
   - `income` (total received)
   - `balance` (sum of unspent cash)
   - `cash` (UTXO count)
   - the spent-side totals (`expend`, `cdd`)
3. `weight` is recalculated from `cd`, `cdd` and `reputation`.

### Result

`data` is a map from FID to its Freer record. FIDs that do not exist are left out. `got` and `total` both equal the number of FIDs found.

```json
{
  "code": 0,
  "got": 1,
  "total": 1,
  "data": {
    "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK": {
      "id": "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK",
      "cid": "Alice_mcjWK",
      "pubkey": "02…",
      "balance": 123456789,
      "cash": 12,
      "income": 500000000,
      "expend": 376543211,
      "cd": 1024,
      "cdd": 88,
      "reputation": 0,
      "weight": 1234,
      "guide": "F…",
      "birthHeight": 1000,
      "lastHeight": 2500000,
      "btcAddr": "1…",
      "ethAddr": "0x…"
    }
  }
}
```

The fields are described in [Freer record fields](#freer-record-fields) below.

### Errors

| Code | When |
|------|------|
| other error, "The parameter 'ids' is required." | `ids` missing or empty |
| `1010` (too much data) | more than 3000 ids |

> **Known behavior:** if **none** of the requested FIDs exists, or Elasticsearch fails, the server builds a `1011`/`1012` error but does not write it. The client receives an empty response body instead of an error object, so treat an empty body as "not found".

### Examples

```
GET /sn3/freerByIds/v1?ids=FEk41Kqjar45fLDriztUDTUkdki7mmcjWK,F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW
```

```json
POST /sn3/freerByIds/v1
{ "fcdsl": { "ids": ["FEk41Kqjar45fLDriztUDTUkdki7mmcjWK"] } }
```

Java client: `apipClient.freerByIds(RequestMethod.POST, AuthType.ENCRYPTED, fid1, fid2)` returns `Map<String, Freer>`. `apipClient.freerById(fid)` is a single-FID shortcut.

---

## 2. freerSearch

Searches the `freer` index with an FCDSL query and returns one page of records.

**Path:** `/sn3/freerSearch/v1`

### Parameters

Any FCDSL element can be used. With POST they go in `fcdsl`; with GET they go in the URL.

| FCDSL / URL param | Description |
|-------------------|-------------|
| `query` / `terms`, `match`, `part`, `range`, `equals`, `unequals`, `exists`, `unexists` | Conditions that must match |
| `filter` | Like `query`, but does not affect scoring |
| `except` | Conditions that must **not** match |
| `size` | Page size. Default 20. A value of 0 or more than 3000 is replaced by 20. |
| `sort` | Overrides the default sort. GET form: `sort=field,desc,field2,asc` |
| `after` | Paging cursor: pass the previous reply's `last` |
| `fields` / `noFields` | Return only these fields, or omit these fields |
| `ids` | If given, the search behaves like `freerByIds` and returns a **list** instead of a map |

With no conditions at all, the search matches all Freers.

GET formats for the common conditions (from `Fcdsl.urlParamsToFcdsl`):

| Param | Format | Example |
|-------|--------|---------|
| `terms` | `<fieldCount>,<field…>,<value…>` | `terms=1,guide,FEk41…` |
| `match` / `part` | `<field…>,<value>` (value last) | `part=cid,id,alice` |
| `range` | `<field>,<op>,<value>[,<op>,<value>]` with op `gt`/`gte`/`lt`/`lte` | `range=balance,gte,100000000` |
| `equals` / `unequals` | `<field>,<value…>` | `equals=reputation,0` |
| `exists` / `unexists` | `<field…>` | `exists=cid` |

### Default sort

`lastHeight` descending, then `id` ascending. Records that changed most recently come first.

### Result

`data` is a **list** of Freer records. `weight` is recalculated for each record. Unlike `freerByIds`, the balance and cash numbers are **not** refreshed from the `cash` index: they are the values stored in the `freer` index.

```json
{
  "code": 0,
  "got": 20,
  "total": 3521,
  "last": ["2500000", "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK"],
  "data": [ { "id": "FEk41…", "cid": "Alice_mcjWK", "balance": 123456789 } ]
}
```

To fetch the next page, send the same query with `after` set to `last`.

### Errors

| Code | When |
|------|------|
| `1011` (data not found) | Nothing matched, or the query was rejected by Elasticsearch |
| other error | Malformed URL parameter (e.g. bad sort order) |

### Examples

The 50 Freers with the most FCH:

```
GET /sn3/freerSearch/v1?sort=balance,desc&size=50
```

Freers whose CID or FID contains "alice":

```
GET /sn3/freerSearch/v1?part=cid,id,alice
```

Freers guided by a given FID, next page:

```json
POST /sn3/freerSearch/v1
{
  "fcdsl": {
    "query": { "terms": { "fields": ["guide"], "values": ["FEk41Kqjar45fLDriztUDTUkdki7mmcjWK"] } },
    "size": "100",
    "after": ["2500000", "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW"]
  }
}
```

Java client: `apipClient.freerSearch(fcdsl, RequestMethod.POST, AuthType.ENCRYPTED)` returns `List<Freer>`.

---

## 3. avatars

Generates the avatar image for each FID and returns it as Base64 PNG. Every FID has a deterministic avatar that is drawn from the address itself, so it does not need to exist on chain.

**Path:** `/sn3/avatars/v1`

### Parameters

| Param | Required | Description |
|-------|----------|-------------|
| `ids` | yes | FIDs to draw. Entries that are not 34 characters long are skipped. |

### Processing

The server calls `AvatarMaker.getAvatars`. It uses the element images in the `avatarElementsPath` setting and writes `<FID>.png` files into `avatarPngPath`. Each file is read, Base64-encoded and then deleted.

### Result

`data` maps FID to a Base64 PNG string:

```json
{
  "code": 0,
  "got": 2,
  "total": 2,
  "data": {
    "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK": "iVBORw0KGgoAAAANSUhEUgAA…",
    "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW": "iVBORw0KGgoAAAANSUhEUgAA…"
  }
}
```

To display one, decode the string to bytes, or use `data:image/png;base64,<value>` directly as an image URL.

### Errors

| Code | When |
|------|------|
| `1012` (bad query) | `ids` missing |
| other error, "No qualified FID." | `ids` empty |
| other error, "Failed to get the png." | Avatar generation failed (e.g. avatar paths not configured) |

### Examples

```
GET /sn3/avatars/v1?ids=FEk41Kqjar45fLDriztUDTUkdki7mmcjWK,F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW
```

Java client: `apipClient.avatars(fids, RequestMethod.POST, AuthType.ENCRYPTED)` returns `Map<String, String>`.

To get a single avatar as raw PNG bytes without Base64, use the free API `getAvatar` (`/sn3/getAvatar/v1?fid=<FID>`; client: `apipClient.getAvatar(fid)`).

---

## 4. cidAvatarByIds

Combines a CID lookup with `avatars`. It is meant for contact lists and message views that need a display name and a picture in one request.

**Path:** `/sn3/cidAvatarByIds/v1`

### Parameters

| Param | Required | Description |
|-------|----------|-------------|
| `ids` | yes | FIDs to look up |

### Result

`data` maps each FID to an object with:

| Field | Description |
|-------|-------------|
| `cid` | The FID's CID (registered name). Omitted when the FID has none or the lookup failed. |
| `avatar` | Base64 PNG of the FID's avatar |

```json
{
  "code": 0,
  "got": 1,
  "total": 1,
  "data": {
    "FEk41Kqjar45fLDriztUDTUkdki7mmcjWK": {
      "cid": "Alice_mcjWK",
      "avatar": "iVBORw0KGgoAAAANSUhEUgAA…"
    }
  }
}
```

An FID appears in `data` only if its avatar was generated. A CID lookup failure does not fail the request; the `cid` field is just left out.

### Errors

| Code | When |
|------|------|
| other error, "The parameter 'ids' is required." | `ids` missing or empty |
| other error, "Failed to get the png." | Avatar generation failed |

### Examples

```
GET /sn3/cidAvatarByIds/v1?ids=FEk41Kqjar45fLDriztUDTUkdki7mmcjWK
```

```json
POST /sn3/cidAvatarByIds/v1
{ "fcdsl": { "ids": ["FEk41Kqjar45fLDriztUDTUkdki7mmcjWK", "F86zoAvNaQxEuYyvQssV5WxEzapNaiDtTW"] } }
```

Java client: `apipClient.cidAvatarByIds(RequestMethod.POST, AuthType.ENCRYPTED, fid1, fid2)`.

---

## Freer record fields

| Field | Type | Description |
|-------|------|-------------|
| `id` | string | The FID (FCH address) |
| `cid` | string | Current CID: the registered name plus an address suffix |
| `usedCids` | string[] | CIDs this FID has used before |
| `pubkey` | string | Public key (hex), known once the FID has signed a transaction |
| `isNobody` | boolean | `true` if the private key has been announced as leaked (FEIP4 Nobody) |
| `balance` | long | Unspent FCH, in satoshi |
| `cash` | long | Number of unspent cashes (UTXOs) |
| `income` | long | Total FCH ever received, in satoshi |
| `expend` | long | Total FCH ever spent, in satoshi |
| `cd` | long | Coin-days currently held |
| `cdd` | long | Total coin-days destroyed |
| `reputation` | long | Reputation score from FEIP reputation operations |
| `hot` | long | Hotness score |
| `weight` | long | Weight computed from `cd`, `cdd` and `reputation` (recalculated in every reply) |
| `master` | string | FID set as this FID's master |
| `guide` | string | FID that sent this FID its first FCH |
| `noticeFee` | string | Fee this FID asks for receiving notices |
| `home` | map | Home info published by the FID (e.g. CALL endpoints) |
| `btcAddr`, `ethAddr`, `ltcAddr`, `dogeAddr`, `trxAddr`, `bchAddr` | string | Addresses on other chains derived from the same public key |
| `birthHeight` | long | Block height where the FID received its first FCH |
| `nameTime` | long | Time the current CID was registered |
| `lastHeight` | long | Height of the latest change to this record |

Fields with no value are omitted from the JSON.
