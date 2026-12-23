# FBP1V1_Block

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
|Title|Block|
|Type|FBP|
|SN|1|
|Ver|1|
|Category|Foundation|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines the serialized form of Freecash blocks, how block and transaction identifiers are computed, and every rule a block must satisfy that is not specific to scripts, difficulty, or rewards. It also gives the order in which a node must validate a block, and names the document that defines each step.

## Motivation

Freecash is derived from Bitcoin Cash, but it differs in block interval, timestamp limits, activation heights, and coinbase structure. An implementer cannot assume that a Bitcoin or Bitcoin Cash library is correct for Freecash. This document states the block rules completely so that an independent node can be written from it.

## Specification

### Conventions

These conventions apply to all FBP documents.

- All integers are little-endian unless stated otherwise.
- `H(x) = SHA256(SHA256(x))`. `HASH160(x) = RIPEMD160(SHA256(x))`.
- Hashes are 32-byte strings. They are **displayed** as hexadecimal in reversed byte order. When a hash is compared as a number, it is read as a 256-bit little-endian integer.
- **Height** of the genesis block is 0. "Block N" is the block at height N.
- Amounts are signed 64-bit integers in satoshi. 1 FCH = 100,000,000 satoshi ([FVEP5](../FVEP/FVEP5V1_Currency.md)).
- `CompactSize` is a variable-length unsigned integer:

|Value|Encoding|
|---|---|
|< 253|1 byte|
|≤ 0xFFFF|`fd` + 2 bytes|
|≤ 0xFFFFFFFF|`fe` + 4 bytes|
|larger|`ff` + 8 bytes|

A decoder MUST reject a CompactSize that is not in its shortest form, and a CompactSize greater than `0x02000000` (33,554,432) where it is used as a length or count.

### Block Header

The header is exactly 80 bytes.

|Offset|Size|Type|Field|Description|
|---|---|---|---|---|
|0|4|int32|`version`|Signed. See rule 6.|
|4|32|hash|`prev_block`|Identifier of the previous block. All zero for genesis.|
|36|32|hash|`merkle_root`|Merkle root of the transaction identifiers.|
|68|4|uint32|`time`|UNIX time in seconds.|
|72|4|uint32|`bits`|Compact proof-of-work target ([FBP4](FBP4V1_ProofOfWork.md)).|
|76|4|uint32|`nonce`|Free for the miner.|

The block identifier is `H(header)`.

### Block

```
block = header (80 bytes) || CompactSize(tx_count) || tx[0] || tx[1] || ...
```

Transactions are serialized as defined in [FBP2](FBP2V1_Transaction.md). `tx[0]` is the coinbase transaction.

### Merkle Root

1. Start with the list of transaction identifiers in block order.
2. While the list has more than one entry: if its length is odd, append a copy of the last entry; then replace each consecutive pair `(a, b)` with `H(a || b)`.
3. The remaining entry is the merkle root. For a block with one transaction it is that transaction's identifier.

Because the last entry may be duplicated, different transaction lists can give the same root. At every level, **before** padding, a node MUST check whether any pair `(list[2i], list[2i+1])` holds two equal hashes. If so, the block is *mutated* and MUST be rejected.

> A wrong merkle root or a mutated block does not prove that the header is bad, because the transactions may have been altered in transit. A node MUST NOT record the block identifier as permanently invalid for either of these two failures.

### Median Time Past

`MTP(N)` is the median of the timestamps of block N and up to 10 blocks before it. The timestamps are sorted in ascending order, and the element at index `count / 2` (integer division) is taken. With fewer than 11 blocks available, `count` is the number that exist.

### Parameters

|Parameter|Value|
|---|---|
|Maximum block size|1,000,000 bytes (complete serialized block)|
|Target block interval|60 seconds|
|Maximum future block time|720 seconds (12 minutes)|
|Minimum block version|4|
|Coinbase script length|2 to 100 bytes|
|Signature operations per block|20,000|

> The reference client has a local option (`-excessiveblocksize`) to raise its own size limit. It is not a network rule. A node MUST use 1,000,000 bytes to stay in consensus with the network.

### Header Rules

For a block at height N ≥ 1 whose parent is the block at height N − 1:

1. `prev_block` MUST identify a known block that is not invalid.

2. The header MUST satisfy proof of work: see `CheckProofOfWork` in [FBP4](FBP4V1_ProofOfWork.md).

3. `bits` MUST equal the value computed from the parent by [FBP4](FBP4V1_ProofOfWork.md). The comparison is on the exact 32-bit value.

4. `time` MUST be strictly greater than `MTP(N − 1)`.

5. `time` MUST NOT be greater than the node's adjusted time plus 720 seconds. A header that fails only this rule is not permanently invalid. It may be accepted later. Adjusted time is defined in [FBP8](FBP8V1_Network.md).

6. `version`, read as a signed integer, MUST be at least 4. There is no version-bits signalling. All other bits are ignored.

### Block Rules

7. The merkle root MUST match and the block MUST NOT be mutated.

8. The block MUST contain at least one transaction.

9. The serialized block MUST NOT exceed 1,000,000 bytes.

10. `tx[0]` MUST be a coinbase, and no other transaction may be a coinbase. The coinbase MUST also satisfy [FBP5](FBP5V1_BlockReward.md).

11. The coinbase input script MUST begin with the block height, encoded as the reference client encodes a script integer:

    |Height|Leading bytes|
    |---|---|
    |1 to 16|One byte: `0x50 + height`|
    |≥ 17|One length byte, then the height as a minimal little-endian signed number (append `00` if the top bit of the last byte would be set)|

    Any bytes may follow, up to the 100-byte script limit.

12. Every transaction MUST satisfy the context-free rules and the finality rule of [FBP2](FBP2V1_Transaction.md). For the finality rule, the block time is `MTP(N − 1)`, not the header's `time`.

13. From block **556,767** on mainnet, all transactions after the coinbase MUST be in strictly ascending order of transaction identifier, compared as numbers (canonical transaction ordering). Two equal identifiers are invalid.

14. The sum of signature operations in the block MUST NOT exceed 20,000, counted both ways described in [FBP3](FBP3V1_Script.md).

15. Every non-coinbase transaction MUST satisfy the contextual rules of [FBP2](FBP2V1_Transaction.md), and every input script MUST succeed under [FBP3](FBP3V1_Script.md).

### Applying a Block to the UTXO Set

The order below is consensus behavior, not an implementation choice.

1. **First add the outputs of all transactions** in the block, including the coinbase, to the UTXO set.
2. Then, for each non-coinbase transaction in block order, check it and remove the outputs it spends.

A transaction may therefore spend an output that is created **later** in the same block. This holds at all heights, before and after rule 13 activates. Each output can still be spent only once.

This also applies to coinbase outputs, subject to maturity ([FBP5](FBP5V1_BlockReward.md#maturity)). Outputs 0 and 1 cannot be spent in the block that creates them. Outputs with index 2 and above **can** be spent in the same block before [FBP10](FBP10V1_ExtraCoinbaseMaturity.md) activates on the network, if all other checks pass. From its activation on, they cannot.

Provably unspendable outputs are never added to the set: those whose script starts with `OP_RETURN` (`0x6a`), and those whose script is longer than 10,000 bytes.

The outputs of the genesis block are never added to the UTXO set and cannot be spent.

### Disconnecting a Block

When a block is removed from the active chain, the UTXO set MUST return to exactly the state before the block:

1. **First restore the outputs spent** by all non-coinbase transactions of the block, with their original height and coinbase status.
2. Then remove all outputs **created** by the block.

The order matters. If a transaction spends an output created in the same block, step 1 restores that output and step 2 removes it. With the steps mixed, transaction by transaction, such an output could remain in the set after the block is gone.

### Validation Order

A node SHOULD validate in this order so that cheap checks come first and invalid blocks are classified correctly.

|Stage|Needs|Checks|
|---|---|---|
|1. Header|Header only|Rule 2|
|2. Header in context|Ancestor headers|Rules 1, 3, 4, 5, 6|
|3. Block|Block only|Rules 7 to 10, context-free parts of 12, first count of 14|
|4. Block in context|Ancestor headers|Rules 11, 13, finality and minimum size in 12|
|5. Connection|UTXO set|Rule 15, second count of 14, reward amounts|

Stages 1 and 2 let a node verify the complete header chain before it downloads any blocks.

### Activation

|Rule|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Rules 1 to 12, 14, 15|Block 1|Block 1|Block 1|
|Rule 13|Block 556,767|Block 1,267,997|Block 1|

The parameter in the reference client is 556,766. Rule 13 tests the height of the **parent** block, so the first block it applies to is one higher. See [FBP6](FBP6V1_ChainParameters.md) for all activation heights.

## Examples

### Mainnet Genesis Header

```
01000000
0000000000000000000000000000000000000000000000000000000000000000
5af689e76d32cdb856891526783c2d2ad4c6284b6abd1e2d87c6d425c478a52f
02e10b5e
ffff001d
2081580d
```

Block identifier: `00000000cbe04361b1d6de82b893a7d8419e76e99dd2073ac0db2ba0e652eea8`

### Height Encoding

|Height|Script prefix|
|---|---|
|1|`51`|
|16|`60`|
|17|`01 11`|
|128|`02 80 00`|
|556,767|`03 df 7e 08`|
|3,501,495|`03 b7 6d 35`|

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected: some coinbase outputs can be spent in their own block before FBP10. Added block disconnection.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP2V1_Transaction](FBP2V1_Transaction.md)|Transaction format and rules.|
|[FBP3V1_Script](FBP3V1_Script.md)|Script execution and signature operation counts.|
|[FBP4V1_ProofOfWork](FBP4V1_ProofOfWork.md)|`bits` and proof of work.|
|[FBP5V1_BlockReward](FBP5V1_BlockReward.md)|Coinbase structure, amounts, and maturity.|
|[FBP6V1_ChainParameters](FBP6V1_ChainParameters.md)|Constants and activation heights per network.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Header and block format|`primitives/block.h`|
|Merkle root|`consensus/merkle.cpp`|
|Context-free checks|`validation.cpp`: `CheckBlockHeader`, `CheckBlock`|
|Contextual checks|`validation.cpp`: `ContextualCheckBlockHeader`, `ContextualCheckBlock`|
|Connection|`validation.cpp`: `CChainState::ConnectBlock`|
|Median time past|`chain.h`: `CBlockIndex::GetMedianTimePast`|
