# FBP6V1_ChainParameters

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
|Title|ChainParameters|
|Type|FBP|
|SN|6|
|Ver|1|
|Category|Foundation|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol collects the constants that identify each Freecash network: genesis blocks, message start bytes, ports, address prefixes, seeds, and the activation height of every consensus rule.

## Motivation

Many constants in the reference client were inherited from Bitcoin or Bitcoin Cash, and some comments there describe those chains. This document states which values apply to Freecash, in one place, and explains the one-block difference between rules that share a parameter.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply.

### Network Identity

|Parameter|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Message start (network)|`e8 f4 f3 e5`|`f4 b5 f3 f4`|`da b5 bf fa`|
|Block file marker (disk)|`f9 be b4 d9`|`0b 11 09 07`|`fa bf b5 da`|
|Default P2P port|8333|18333|18444|
|DNS seeds|See below|None|None|

> The network and disk values are different. The mainnet disk marker is the same as Bitcoin's, and the default port is the same as Bitcoin's and Bitcoin Cash's. A node MUST identify the network by the message start bytes, never by the port.

### Genesis Block

All three networks use the same coinbase transaction. It has **two** outputs of 25 FCH each, both to `76a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac`.

|Field|Mainnet|Testnet|Regtest|
|---|---|---|---|
|`version`|1|1|1|
|`time`|1577836802|1577802142|1577802142|
|`bits`|`1d00ffff`|`1d0b6666`|`207fffff`|
|`nonce`|223904032|1166079915|5|

|Network|Block identifier|
|---|---|
|Mainnet|`00000000cbe04361b1d6de82b893a7d8419e76e99dd2073ac0db2ba0e652eea8`|
|Testnet|`00000000d9fa0d78a101f122559f1c91289dceb8781c50d6301ee1906ab0109d`|
|Regtest|`611439dbfd1662271672f2c577e7730d363c505bbc18e1bb3d6eadf29c30af9a`|

Merkle root, equal to the coinbase identifier: `2fa578c425d4c6872d1ebd6a4b28c6d42a2d3c7826158956b8cd326de789f65a`

The coinbase message is: *Satoshi Nakamoto opened the door for freedom. We have to find the way.*

The genesis block is accepted by identity. The coinbase rules of [FBP5](FBP5V1_BlockReward.md) do not apply to it, and its outputs cannot be spent.

### Activation Heights

The table gives the **first block** to which each rule applies.

|Rule|Defined in|Mainnet|Testnet|Regtest|
|---|---|---|---|---|
|Block height in coinbase, version ≥ 4|FBP1|1|1|1|
|Median-time-past lock times, relative lock times|FBP2|1|1|1|
|P2SH, `OP_CHECKLOCKTIMEVERIFY`, `OP_CHECKSEQUENCEVERIFY`|FBP3|1|1|1|
|Schnorr only, `FORKID`, strict encoding, `NULLFAIL`|FBP3|1|1|1|
|Per-block difficulty adjustment|FBP4|148|148|—|
|Exact public fund payment|FBP5|6,601|6,601|6,601|
|Minimum transaction size 100 bytes|FBP2|556,766|1,267,996|0|
|Canonical transaction ordering|FBP1|556,767|1,267,997|1|
|`SIGPUSHONLY`, `CLEANSTACK`, `OP_CHECKDATASIG` counted at connection|FBP3|556,767|1,267,997|1|
|`OP_RETURN` up to 4,004 bytes, one per transaction|FBP2|637,600|Not enforced|Not enforced|
|Maturity for coinbase outputs 2 and above|FBP10|3,700,000|280,000|0|

**Why 556,766 and 556,767.** One parameter in the reference client (`magneticAnomalyHeight` = 556,766) controls both rows. The size rule compares it with the height of the block itself. The other rules compare it with the height of the parent block.

The value 556,766 was inherited from Bitcoin Cash, but the rules did activate at that height on the Freecash chain, on January 23, 2021. It is part of consensus and MUST NOT be changed. The testnet has not reached its activation height.

### Address Prefixes

Addresses are Base58Check: `Base58(prefix ‖ payload ‖ first 4 bytes of H(prefix ‖ payload))`.

|Type|Payload|Mainnet|Testnet and regtest|
|---|---|---|---|
|Public key hash|HASH160 of the public key|`23` (35), addresses begin with `F`|`6f` (111)|
|Script hash|HASH160 of the script|`05` (5)|`c4` (196)|
|Private key|32 bytes, plus `01` for compressed keys|`80` (128)|`ef` (239)|
|Extended public key|BIP32|`04 88 b2 1e`|`04 35 87 cf`|
|Extended private key|BIP32|`04 88 ad e4`|`04 35 83 94`|

> The mainnet script hash prefix is the same as Bitcoin's, so script hash addresses of the two chains look the same.

### Seeds

Mainnet DNS seeds:

- `seed.freecash.info`, `seed1.freecash.info`, `seed2.freecash.info`, `seed3.freecash.info`
- `seed1.freecash.org`, `seed2.freecash.org`, `seed3.freecash.org`

Fixed seeds, for use if DNS gives no result:

|Network|Address|
|---|---|
|Mainnet|`39.104.93.114:8333`, `121.36.141.190:8333`|
|Testnet|`39.104.93.114:18333`|

### Chain Reference Points

These values are **not** consensus rules. They help a new node to test its implementation and to resist low-work chains during the first synchronization.

|Mainnet block|Identifier|
|---|---|
|1|`000000008689ad0d21c19733b451fe054bb7b3e321d04093484472a52f7c6417`|
|6,601|`0000000000000015eab00ca34d48dfe404edaa357d02f82d441a42de56a9f90c`|
|556,766|`000000000000000465ab675c8d4747f3469bea4c9974b5a442deef3d93abea48`|
|556,767|`0000000000000017f2039088ccc8f62a6338669fa8502df01d4c1b644aae4ac1`|
|637,600|`0000000000000006f5f9826440c19def10d663bb94d845408668867c0cca958e`|
|3,400,000|`00000000000017443ed843d4cea63c17af6a8939eda9c992639b54fb812b83d9`|
|3,500,000|`0000000000000be04e17d766e7bb9014ccb32a15be4278a737c963cace6f64dd`|

|Network|Suggested minimum chain work|At block|
|---|---|---|
|Mainnet|`17f9f449539270c42b196`|3,400,000|
|Testnet|`63085870b5283af3`|279,000|

There are no checkpoints other than genesis.

A node MAY skip script execution for ancestors of a block that its developers have verified (the reference client uses block 3,400,000). All other checks MUST still be done.

## Examples

### Address of the Public Fund

`prefix ‖ payload` = `23 f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca`, which encodes to `FTqiqAyXHnK7uDTXzMap3acvqADK4ZGzts`.

### Genesis Coinbase

```
01000000010000000000000000000000000000000000000000000000000000000000000000ffffffff4e04ffff001d0104465361746f736869204e616b616d6f746f206f70656e65642074686520646f6f7220666f722066726565646f6d2e205765206861766520746f2066696e6420746865207761792effffffff0200f90295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00f90295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00000000
```

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code and its later corrections.|
|1|2026-12-23|C_armX, No1_NrC7|Clarified the activation of the `OP_CHECKDATASIG` count.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md) to [FBP5V1_BlockReward](FBP5V1_BlockReward.md)|Define the rules listed under Activation Heights.|
|[FBP8V1_Network](FBP8V1_Network.md)|Uses the message start bytes, ports, and seeds.|
|[FBP10V1_ExtraCoinbaseMaturity](FBP10V1_ExtraCoinbaseMaturity.md)|The scheduled activation.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|All parameters|`chainparams.cpp`, `consensus/params.h`|
|Fixed seeds|`chainparamsseeds.h`|
|Activation tests|`consensus/activation.cpp`|
|Address encoding|`base58.cpp`|
