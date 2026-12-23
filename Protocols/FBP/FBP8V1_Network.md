# FBP8V1_Network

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
|Title|Network|
|Type|FBP|
|SN|8|
|Ver|1|
|Category|Network|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines the peer-to-peer protocol between Freecash nodes: message framing, the connection handshake, all messages, block download, transaction relay, limits, and penalties. The protocol version is 70015.

## Motivation

A new node must exchange blocks and transactions with existing Freecash nodes, which ban peers that break the message limits. The protocol is based on that of Bitcoin, with different message start bytes and some differences in limits and services.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply. Message start bytes, ports, and seeds are in [FBP6](FBP6V1_ChainParameters.md).

### Message Framing

Nodes communicate over TCP, without encryption. Every message has a 24-byte header:

|Offset|Size|Field|Description|
|---|---|---|---|
|0|4|`magic`|Message start bytes of the network|
|4|12|`command`|ASCII name, padded with zero bytes|
|16|4|`length`|Payload length, uint32|
|20|4|`checksum`|First 4 bytes of `H(payload)`|

- Command bytes before the padding MUST be in the range `0x20` to `0x7e`, and all bytes after the first zero MUST be zero.
- The payload MUST NOT exceed 2,000,000 bytes (twice the maximum block size).
- A node bans a peer that sends wrong start bytes or a wrong checksum.
- Unknown commands MUST be ignored.

### Common Structures

In this document:

- Every *count* and every *string length* is a CompactSize ([FBP1](FBP1V1_Block.md#conventions)).
- A *bool* is one byte, `00` or `01`.
- Integers are little-endian, except the port.

**Network address**

|Field|Size|Description|
|---|---|---|
|`time`|4|uint32, last seen. **Not present** in the `version` message.|
|`services`|8|uint64 bit field|
|`ip`|16|IPv6, or IPv4 as `::ffff:a.b.c.d`|
|`port`|2|**Big-endian**|

**Inventory entry**: `type` (uint32) ‖ `hash` (32 bytes).

|Type|Object|
|---|---|
|1|Transaction|
|2|Block|
|3|Filtered block (BIP37), in `getdata` only|
|4|Compact block (BIP152), in `getdata` only|

**Block locator**: `version` (int32, ignored) ‖ CompactSize count ‖ block identifiers, from the newest to genesis. The distances from the tip are 0, 1, 2, … 11, then 13, 17, 25, 41, and so on: after the twelfth entry the step is 2 and doubles each time. A distance beyond genesis is replaced by genesis, which is always the last entry.

### Services

|Bit|Name|Meaning|Set by the reference client|
|---|---|---|---|
|0|`NETWORK`|Serves all blocks|Yes, unless pruned|
|2|`BLOOM`|Supports bloom filters|Yes, by default|
|5|`BITCOIN_CASH`|Inherited, no meaning in Freecash|Yes|
|10|`NETWORK_LIMITED`|Serves at least the last 288 blocks|Yes|

The reference client keeps an outbound connection only to a peer that offers `NETWORK`, or, once its own initial synchronization is done, `NETWORK_LIMITED`. A new full node SHOULD set bits 0, 5, and 10. It MUST NOT set `BLOOM` unless it supports BIP37.

### Handshake

1. The node that opens the connection sends `version`.
2. The receiving node answers with its own `version`, then `verack`. It sends nothing before it has received `version`.
3. The opening node answers with `verack`.
4. Until a node has received `verack`, any message other than `version` and `verack` adds to the peer's penalty score.

**`version` payload**

|Field|Type|Description|
|---|---|---|
|`version`|int32|70015|
|`services`|uint64|Services of the sender|
|`time`|int64|UNIX time of the sender|
|`addr_recv`|address, no `time`|Address of the receiver|
|`addr_from`|address, no `time`|The reference client sends services with an empty address|
|`nonce`|uint64|Random. A node that receives its own nonce is connected to itself and disconnects.|
|`user_agent`|CompactSize string|At most 256 bytes, for example `/Freecash:1.0.5(EB1.0)/`|
|`start_height`|int32|Height of the sender's active chain|
|`relay`|bool|If false, transactions are not announced until a filter is set|

The fields from `addr_from` on may be missing in messages from old peers. If `relay` is missing, it is true. The version used on the connection is the lower of the two. Peers below 31800 are disconnected.

Some messages depend on the version of the peer:

|Peer version|Behavior|
|---|---|
|60000 or lower|`ping` has an empty payload and gets no `pong`|
|60001 or higher|`ping` has a nonce and is answered by `pong`|
|70012 or higher|`sendheaders` may be sent|
|70013 or higher|`feefilter` may be sent|
|70014 or higher|`sendcmpct` may be sent|

After `verack`, the reference client sends `sendheaders` and `sendcmpct` (announce = 0, version = 1) to peers that support them.

### Adjusted Time

The *adjusted time* used in [FBP1](FBP1V1_Block.md#header-rules), rule 5, is the local clock plus an offset:

- A sample is `time − local clock` from the `version` message, one per peer IP address, up to 200. The first sample in the list is 0.
- When there are at least 5 samples and their number is odd, the offset is set to the median. If the median is more than 4,200 seconds (70 minutes) in either direction, the offset is set to 0.

> Freecash accepts blocks at most 12 minutes ahead, but this inherited rule allows peers to move the clock by up to 70 minutes. A new node SHOULD run on a synchronized system clock (NTP), and MAY use a smaller limit or no peer offset at all.

### Messages

|Command|Payload|Purpose|
|---|---|---|
|`version`|See above|Handshake|
|`verack`|Empty|Handshake|
|`addr`|Count, addresses|At most 1,000|
|`getaddr`|Empty|Request addresses. Answered once per connection, and only for inbound peers.|
|`inv`|Count, inventory|Announce objects, at most 50,000|
|`getdata`|Count, inventory|Request objects, at most 50,000|
|`notfound`|Count, inventory|Requested transactions that are not available|
|`tx`|Transaction|One transaction|
|`block`|Block|One block|
|`getblocks`|Locator, stop hash|Request `inv` of up to 500 blocks after the locator. The stop block is **not** included.|
|`getheaders`|Locator, stop hash|Request headers. The stop block **is** included.|
|`headers`|Count, headers|At most 2,000. Each 80-byte header is followed by a **zero byte** (an empty transaction count).|
|`sendheaders`|Empty|Announce new blocks to me with `headers`|
|`mempool`|Empty|Request `inv` of the mempool. Requires `BLOOM`.|
|`ping`|nonce (uint64), or empty (see above)|Keep-alive|
|`pong`|nonce (uint64)|Answer with the same nonce|
|`feefilter`|int64|Do not announce transactions below this fee rate (satoshi per 1,000 bytes)|
|`reject`|See below|Reports a rejected message|
|`sendcmpct`|announce (bool), version (uint64)|Compact block support, version 1|
|`cmpctblock`, `getblocktxn`, `blocktxn`|See below|Compact blocks|
|`filterload`, `filteradd`, `filterclear`, `merkleblock`|BIP37|Bloom filters. Filter ≤ 36,000 bytes, ≤ 50 hash functions; element ≤ 520 bytes.|

**`reject` payload**: command string ‖ code (1 byte) ‖ reason string (≤ 111 bytes) ‖ hash (32 bytes, for `tx` and `block` only). It is informative only. A node MUST NOT rely on it.

|Code|Meaning|
|---|---|
|`01`|Malformed|
|`10`|Invalid|
|`11`|Obsolete|
|`12`|Duplicate|
|`40`|Non-standard|
|`42`|Insufficient fee|
|`43`|Checkpoint|

### Header Synchronization

1. Send `getheaders` with a locator and a zero stop hash.
2. Check the `headers` answer: each header MUST connect to the previous one and satisfy the header rules of FBP1.
3. If it holds exactly 2,000 headers, ask again with a locator from the last header.
4. An answer to `getheaders` starts after the first locator entry on the sender's active chain. It ends with the stop block, if the stop hash is not zero and is reached, or after 2,000 headers.
5. If the locator has no entries, the answer is the single header named by the stop hash. If that block is unknown, or is a stale block that the node does not serve (see [Block Download](#block-download)), there is **no answer**.

The reference client does not answer `getheaders` during its own initial synchronization.

A node SHOULD NOT download blocks of a chain with less work than the minimum in [FBP6](FBP6V1_ChainParameters.md#chain-reference-points).

### Block Download

|Limit used by the reference client|Value|
|---|---|
|Blocks requested from one peer at a time|16|
|Download window ahead of the last connected block|1,024 blocks|
|Time before a peer that blocks the window is dropped|2 seconds|

A block that is not on the active chain is served only if it is fully valid, and its age and equivalent work are within 30 days of the best header.

### Block Announcement

A node announces a new block with:

- `cmpctblock`, if the peer asked for it with `sendcmpct` announce = 1;
- otherwise `headers`, if the peer sent `sendheaders` and the headers connect to one the peer has, for at most 8 blocks;
- otherwise `inv`.

A node that receives an `inv` for an unknown block SHOULD answer with `getheaders`, then request the block.

### Compact Blocks

The format is BIP152 version 1, with `txid`-based short identifiers.

**`cmpctblock`**: header (80) ‖ nonce (uint64) ‖ count ‖ short identifiers (6 bytes each) ‖ count ‖ prefilled transactions (differential index ‖ transaction).

Short identifier of a transaction:

1. `k = SHA256(header ‖ nonce)`, hashed **once**. `k0` and `k1` are its first two 8-byte little-endian integers.
2. `id = SipHash-2-4(k0, k1, txid) & 0xffffffffffff`, sent as its 6 low bytes, little-endian.

Indexes are *differential* and encoded as CompactSize: each is the difference from the previous index, minus 1. The first is the index itself. The coinbase is always prefilled by the reference client.

**`getblocktxn`**: block identifier ‖ count ‖ differential indexes. **`blocktxn`**: block identifier ‖ count ‖ transactions.

With `d` the depth below the tip (0 for the tip), the reference client answers a request for:

- a compact block with `cmpctblock` if `d ≤ 5` **and** the time of its tip is greater than the adjusted time minus 1,200 seconds (20 block intervals);
- `getblocktxn` with `blocktxn` if `d ≤ 10`.

Otherwise it sends the full `block`. A node MUST accept a full block as the answer to either request.

A block rebuilt from a compact block may fail because two short identifiers collide. A node MUST then request the full block and MUST NOT treat the header as invalid.

### Transaction Relay

1. Announce with `inv`, send with `tx` when requested by `getdata`.
2. Relay only transactions accepted into the mempool ([FBP9](FBP9V1_MempoolPolicy.md)).
3. A transaction whose inputs are unknown (an *orphan*) MAY be kept and its parents requested. The reference client keeps at most 100, for 20 minutes.

### Penalties and Connections

A peer whose score reaches 100 is disconnected and banned for 24 hours.

|Event|Score|
|---|---|
|Invalid block or header (not for possible data corruption, or a time too far ahead)|Up to 100|
|Transaction that breaks consensus rules|Up to 100|
|Out-of-range `getblocktxn` index, malformed compact block, oversized bloom filter|100|
|`filteradd`, `filterload`, or `filterclear` without `BLOOM`|100|
|`addr`, `inv`, `getdata`, or `headers` above its limit; headers that do not form a chain|20|
|10 `headers` messages that do not connect to a known header|20|
|Second `version`, or a message before the handshake|1|

|Connection setting|Value|
|---|---|
|Outbound connections|8|
|Total connections|125|
|`ping` interval|120 seconds|
|Disconnect after no answer|20 minutes|

### Activation

This protocol has no activation height. Version 70015 is used by Freecash 1.0.5.

## Examples

### verack on Mainnet

```
e8f4f3e5 76657261636b000000000000 00000000 5df6e0e2
magic    "verack"                 length 0 checksum
```

### getheaders From Genesis

Payload for a new mainnet node (69 bytes):

```
7f110100                                                          version 70015
01                                                                1 entry
a8ee52e6a02bdbc03a07d29de9769e41d8a793b882ded6b16143e0cb00000000  genesis
0000000000000000000000000000000000000000000000000000000000000000  stop hash
```

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|
|1|2026-12-23|C_armX, No1_NrC7|Clarified encodings, the locator, old peer versions, stop hashes, and compact block limits.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Header and block format.|
|[FBP6V1_ChainParameters](FBP6V1_ChainParameters.md)|Start bytes, ports, seeds.|
|[FBP7V1_ChainSelection](FBP7V1_ChainSelection.md)|Choice of the active chain.|
|[FBP9V1_MempoolPolicy](FBP9V1_MempoolPolicy.md)|Which transactions are relayed.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Message header, inventory, services|`protocol.h`, `protocol.cpp`|
|Message handling|`net_processing.cpp`|
|Connections|`net.h`, `net.cpp`|
|Compact blocks|`blockencodings.h`, `blockencodings.cpp`|
|Adjusted time|`timedata.cpp`|
