# FBP10V1_ExtraCoinbaseMaturity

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
|Title|ExtraCoinbaseMaturity|
|Type|FBP|
|SN|10|
|Ver|1|
|Category|Mining|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol extends coinbase maturity to all coinbase outputs. Until now, only the first two outputs of a coinbase had to mature. From block 3,700,000 on mainnet, outputs with index 2 and above must wait 14,400 blocks, like output 0 on the same network. The change is a soft fork.

> **Status.** The change is in the source code after release 1.0.5 but is not part of a release yet. The activation height MUST be confirmed before a release that contains it, and this document updated if it changes.

## Motivation

Coinbase maturity protects users from payments that disappear: when a block is replaced in a reorganization, its coinbase and everything that depends on it cease to exist. The original code checks output 0 and output 1 only, so further outputs can be spent in the next block, or even in the block that creates them. Miners do use such outputs. The gap defeats the purpose of maturity.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply.

### Parameters

|Parameter|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Activation height|3,700,000|280,000|0|
|Maturity of outputs 0, and 2 and above (`MINER_MATURITY`)|14,400|14,400|100|
|Maturity of output 1 (`FUND_MATURITY`)|144,000|144,000|110|

### Validation

For a transaction in block N that spends output `i` of the coinbase of block C:

|Output|Condition|Applies to|
|---|---|---|
|`i` = 0|`N − C ≥ MINER_MATURITY`|All blocks|
|`i` = 1|`N − C ≥ FUND_MATURITY`|All blocks|
|`i` ≥ 2|`N − C ≥ MINER_MATURITY`|Blocks with `N ≥` activation height|
|`i` ≥ 2|None. `N − C` may be 0.|Blocks with `N <` activation height|

### Rules

1. The test uses the height of the **spending** block. Coinbase outputs created before the activation height are covered as well.

2. A block that breaks the condition is invalid.

3. Nodes that implement this protocol MUST apply the maturity to all coinbase outputs in the mempool at once, before activation ([FBP9](FBP9V1_MempoolPolicy.md)).

4. Outputs 0 and 1 are not changed.

### Activation

|Item|Value|
|---|---|
|Activation block|3,700,000 on mainnet, expected in mid-March 2027|
|Type|Soft fork: blocks valid under the new rule are valid for old nodes|
|Minimum node version|The first release after 1.0.5 (to be decided)|
|Transition period|From that release to the activation block|

Most of the mining power MUST enforce the rule at activation. Otherwise, a block that breaks it would split upgraded nodes from the others. Miners who run old software and include such a spend would lose their block.

### Compatibility

On mainnet up to block 3,501,495 there are 41,929 spends of these outputs, and every one has a depth of at least 14,401 blocks. No existing transaction would have been affected.

A node that is written before activation MUST NOT apply the rule to blocks below the activation height.

## Examples

Mainnet. A coinbase created in block 3,699,000 with output 2:

|Spending block|Depth|Result|
|---|---|---|
|3,699,001|1|Valid, but not relayed by upgraded nodes|
|3,699,999|999|Valid, but not relayed by upgraded nodes|
|3,700,000|1,000|**Invalid**|
|3,713,399|14,399|**Invalid**|
|3,713,400|14,400|Valid|

A transaction that spends output 2 of the coinbase of its **own** block passes the maturity check in block 3,699,999, and fails it in block 3,700,000.

Regtest activates the rule at block 0, so it cannot be used to test the behavior before activation unless the activation height is made configurable.

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected the maturity for regtest and the behavior before activation.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP5V1_BlockReward](FBP5V1_BlockReward.md)|Current maturity rules.|
|[FBP6V1_ChainParameters](FBP6V1_ChainParameters.md)|Activation heights.|
|[FBP9V1_MempoolPolicy](FBP9V1_MempoolPolicy.md)|Relay before activation.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Block rule|`consensus/tx_verify.cpp`: `CheckTxInputs`|
|Mempool rule|`consensus/tx_verify.cpp`: `isImmature`; `validation.cpp`: `AcceptToMemoryPoolWorker`|
|Activation height|`chainparams.cpp`: `extraCoinbaseOutputMaturityHeight`|

Commit `74ab2c2a3`, "fix: apply coinbase maturity to outputs after vout[1]".
