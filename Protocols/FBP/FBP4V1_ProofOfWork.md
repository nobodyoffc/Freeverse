# FBP4V1_ProofOfWork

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
|Title|ProofOfWork|
|Type|FBP|
|SN|4|
|Ver|1|
|Category|Mining|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines the Freecash proof of work: the compact target encoding, the hash check, the work of a block, and the difficulty adjustment algorithm (DAA). The target is recalculated for every block from the work and time of the previous 144 blocks, for a block interval of 60 seconds.

## Motivation

The DAA is taken from Bitcoin Cash (2017), but it is used from the start of the chain, with a 60-second interval and a fixed period at the beginning. Every node must obtain exactly the same 32-bit value for every block, so all rounding is specified here.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply. All arithmetic uses unsigned 256-bit integers. Divisions round down.

### Parameters

|Parameter|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Hash function|Double SHA256|Same|Same|
|Block interval|60 s|60 s|60 s|
|Adjustment window|144 blocks|144 blocks|—|
|Minimum clamped timespan|4,320 s (72 × 60)|Same|—|
|Maximum clamped timespan|17,280 s (288 × 60)|Same|—|
|`POW_LIMIT`|`00000000ffff…ff` (2^224 − 1)|`0000000b6666ffff…ff`|`7fff…ff` (2^255 − 1)|
|Genesis `bits`|`1d00ffff`|`1d0b6666`|`207fffff`|
|Minimum-difficulty blocks|No|Yes|Yes, but no effect|
|Retargeting|Yes|Yes|No|

### Compact Target

`bits` is a 32-bit number: `size = bits >> 24`, `mantissa = bits & 0x007fffff`, `sign = bits & 0x00800000`.

**Decode**

- If `size ≤ 3`: `mantissa = mantissa >> (8 × (3 − size))` and `target = mantissa`.
- Otherwise: `target = mantissa << (8 × (size − 3))`.
- *Negative* if `mantissa ≠ 0` and `sign` is set.
- *Overflow* if `mantissa ≠ 0` and (`size > 34`, or `mantissa > 0xff` and `size > 33`, or `mantissa > 0xffff` and `size > 32`).

In the last two tests `mantissa` is the value after any shift.

**Encode**

1. `size` = number of bytes needed for `target`.
2. If `size ≤ 3`: `mantissa = target << (8 × (3 − size))`. Otherwise: `mantissa = target >> (8 × (size − 3))`. The lower bits are lost.
3. If `mantissa & 0x00800000` is not 0: `mantissa = mantissa >> 8` and `size = size + 1`.
4. `bits = (size << 24) | mantissa`.

### CheckProofOfWork

A header is valid if all of these hold:

1. `bits` decodes to a target that is not negative, not an overflow, not 0, and not greater than `POW_LIMIT`.
2. The block identifier, read as a 256-bit little-endian number, is less than or equal to the target.

### Block Work

```
work(block)  = 2^256 / (target + 1)
chainwork(N) = sum of work for blocks 0 to N
```

To compute this without 257-bit numbers: `(~target / (target + 1)) + 1`.

### Difficulty Adjustment

To compute `bits` for the block at height `N`, let `P = N − 1` be its parent.

1. **Regtest**: the result is the parent's `bits`. Stop.

2. **Testnet only**: if the new block's `time` is greater than the parent's `time` + 120, the result is `POW_LIMIT` encoded as compact (`1d0b6666`). Stop.

3. If `P < 147`, the result is the genesis `bits`. Stop. The first adjusted block is therefore block 148.

4. Find the two end blocks. `suitable(X)` is the block with the median `time` among blocks X − 2, X − 1, and X (see below).

   ```
   last  = suitable(P)
   first = suitable(P − 144)
   ```

5. Compute the timespan from the header times, as signed numbers, and clamp it:

   ```
   timespan = last.time − first.time
   timespan = min(max(timespan, 4320), 17280)
   ```

6. Compute the expected work per block. Multiply first, then divide:

   ```
   W = (chainwork(last) − chainwork(first)) × 60 / timespan
   ```

7. Compute the target:

   ```
   target = (2^256 − W) / W
   ```

8. If `target > POW_LIMIT`, then `target = POW_LIMIT`.

9. The result is `target` encoded as compact.

### Median Block Selection

When times are equal, the choice of block matters, because the blocks have different chain work. The exact procedure is this sequence of swaps:

```
b = [block(X−2), block(X−1), block(X)]
if b[0].time > b[2].time: swap(b[0], b[2])
if b[0].time > b[1].time: swap(b[0], b[1])
if b[1].time > b[2].time: swap(b[1], b[2])
suitable = b[1]
```

An implementation MUST NOT replace it with a sort that orders equal times differently.

### Rules

1. The `bits` field of each block MUST equal the computed value exactly.

2. The legacy 2016-block retarget and the "emergency" adjustment exist in the reference source but are never used. They MUST NOT be implemented.

3. Testnet targets depend on the new block's own `time`, so a miner MUST recompute `bits` when it changes `time`.

### Activation

All rules apply from block 1 on every network.

## Examples

### Block 3,501,495 (Mainnet)

`P` = 3,501,494.

|Block|Time|Chain work|
|---|---|---|
|3,501,348|1793311970||
|3,501,349|1793311993|`17fb8ab7265f1b5cd04d2`|
|3,501,350|1793312031||
|3,501,492|1793320490||
|3,501,493|1793320526|`17fb8b15089ab507ef4bc`|
|3,501,494|1793320670||

|Step|Value|
|---|---|
|`first`, `last`|3,501,349 and 3,501,493|
|`timespan`|8,533 (not clamped)|
|Work difference|`5de23b99ab1efea`|
|`W`|`a8ff4f1d13075`|
|`target`|`000000000000183cb0d8eeb9f4119bad4d032c654300bc736c7486c3e918ffd4`|
|`bits`|`1a183cb0`|

### Block 3,400,000 (Mainnet)

|Step|Value|
|---|---|
|`first`|3,399,854: time 1787171409, chain work `17f9f3e36265f6ef59297`|
|`last`|3,399,998: time 1787181283, chain work `17f9f44818ad18460ee49`|
|`timespan`|9,874|
|`W`|`9caaed11962ec`|
|`target`|`0000000000001a24feb91ca7c3b78613563534ebfeb5a6d7adce29bd301931c1`|
|`bits`|`1a1a24fe`|

### Block 148 (Mainnet)

`first` = block 2, `last` = block 146, `timespan` = 11,380, work difference = `9000900090`, `W` = `c25d70ee`. The target exceeds `POW_LIMIT` and is limited to it. `bits` = `1d00ffff`.

### Verification

An independent implementation of this document was run over all mainnet headers up to block 3,501,495. Every `bits` value matched.

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Header format and timestamp rules.|
|[FBP6V1_ChainParameters](FBP6V1_ChainParameters.md)|Network constants.|
|[FBP7V1_ChainSelection](FBP7V1_ChainSelection.md)|Use of chain work.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|DAA and hash check|`pow.cpp`: `GetNextWorkRequired`, `GetNextCashWorkRequired`, `CheckProofOfWork`|
|Compact encoding|`arith_uint256.cpp`: `SetCompact`, `GetCompact`|
|Block work|`chain.cpp`: `GetBlockProof`|
