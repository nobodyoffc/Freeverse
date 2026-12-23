# FBP7V1_ChainSelection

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
|Title|ChainSelection|
|Type|FBP|
|SN|7|
|Ver|1|
|Category|Foundation|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines how a Freecash node chooses the active chain among valid chains. The base rule is most accumulated proof of work. Two further rules protect against deep reorganizations: *parking*, which asks for extra work before switching to a longer fork, and *finalization*, which rejects forks below a block that has enough confirmations.

## Motivation

All nodes accept the same set of valid blocks under FBP1 to FBP5, but they must also converge on the same chain. Parking and finalization depend on when each node received the data, so they are not block validity rules. A node without them would still follow the network in normal conditions, but could choose another chain than the reference nodes during a deep reorganization. New nodes therefore need them.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply. Chain work is defined in [FBP4](FBP4V1_ProofOfWork.md#block-work).

### Parameters

|Parameter|Default|Client option|
|---|---|---|
|Parking|On|`-parkdeepreorg`|
|Finalization depth|30 blocks|`-maxreorgdepth` (negative: off)|
|Finalization delay|720 seconds|`-finalizationdelay`|

### Base Rule

1. The active chain is the valid chain with the most chain work, not the one with the most blocks.

2. Between chains with equal work, the node prefers the one whose last block became complete **first**: the moment when the node had the data of that block and of all its ancestors. The time when only the header arrived does not count. The order is not stored. For blocks loaded from disk after a restart, the choice between equal chains is arbitrary. (The reference client logs a comparison of timestamps in this case, but does not use it.)

3. A chain that contains an invalid block, or a block whose data is missing, is not a candidate.

### Parking

4. When a node accepts a block at height `h` that is not on the active chain, it finds the fork point `f`, the last block in common with the active chain. If `h > height(f) + 1`, the block is marked *parked*. A competing block at the first height after the fork is never parked.

5. A chain that contains a parked block is not a candidate until it is unparked. The node unparks it when its chain work is **greater than** `required`, with `tip` the current active tip, `d = height(tip) − height(f)`, and `cw` the chain work:

   |`d`|`required`|
   |---|---|
   |1|`cw(tip) + (cw(tip) − cw(f)) / 2`|
   |2 or 3|`cw(tip) + (cw(parent of tip) − cw(f)) / 2`|
   |Other|`cw(tip) + (cw(tip) − cw(f))`|

   Halving rounds down. For `d` of 4 or more, the new chain needs more than twice the work that the active chain has done since the fork.

6. If there is no active tip or no fork point, as during start, the block is unparked without a condition.

7. A parked block is **not** invalid. Nodes MUST NOT penalize peers for it.

### Finalization

8. Each time a block at height `h` is connected to the active chain, the node looks for a block to finalize, starting at height `h − 30` and moving toward genesis until it reaches the block already finalized. The first block whose header was received at least 720 seconds ago becomes the finalized block.

9. No block is finalized in the first 720 seconds after the node starts. Header receive times are not stored. For blocks loaded from disk, the time is taken as 0, so the delay is already over.

10. A chain that does not contain the finalized block MUST NOT become active. Its blocks are marked invalid by this node, whatever its work.

11. Finalized blocks are not stored. After a restart a node has no finalized block until rule 8 selects one again.

12. Finalization is a local decision. A node MUST NOT assume that other nodes have finalized the same block. If two groups of nodes are separated for more than 30 blocks, they may finalize different blocks and will not rejoin without action by the operator.

### Guidance for Applications

*Depth* is the number of blocks above a block. *Confirmations* are depth + 1, because the block itself counts. A block can be finalized when its depth is 30, which is 31 confirmations, about 30 minutes after it was mined. It may take longer because of the delay in rules 8 and 9.

An application that needs a settled payment SHOULD wait for at least 31 confirmations. This does not prove that any node has finalized the block. An application that needs to know SHOULD ask its own node.

### Activation

These rules have no activation height. They apply from the start of a node.

## Examples

All blocks in these examples have the same work, 1 unit. Because halving rounds down, half of 1 unit is 0. With real work values the first two rows need half a block of extra work, and the number of blocks is the same.

### Unparking

|Active blocks since fork (`d`)|Extra work required|Blocks the new chain needs since the fork|
|---|---|---|
|1|0|2|
|2|0|3|
|3|1|5|
|4|4|9|
|10|10|21|

### Finalization

The active tip is block 1,000 and all headers were received more than 720 seconds ago. Block 970 is finalized. A fork from block 970 is still possible. A fork from block 969 is rejected.

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected the equal-work rule, the confirmation count, and the examples.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Block validity.|
|[FBP4V1_ProofOfWork](FBP4V1_ProofOfWork.md)|Block work and chain work.|
|[FBP8V1_Network](FBP8V1_Network.md)|How headers and blocks are obtained.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Chain choice and unparking|`validation.cpp`: `CChainState::FindMostWorkChain`|
|Parking|`validation.cpp`: `CChainState::AcceptBlock`|
|Finalization|`validation.cpp`: `FindBlockToFinalize`, `FinalizeBlockInternal`|
|Defaults|`validation.h`|
