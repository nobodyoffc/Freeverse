# FBP5V1_BlockReward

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
|Title|BlockReward|
|Type|FBP|
|SN|5|
|Ver|1|
|Category|Mining|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines the coinbase transaction of a Freecash block: the miner subsidy, the public fund output that every block must pay, how both decrease every 576,000 blocks, and how long coinbase outputs must wait before they can be spent.

## Motivation

The Freecash reward differs from Bitcoin in three ways. Each block pays a second reward to a fixed public fund address. The two rewards decrease at different rates and stop decreasing after 21 reductions, so issue never ends. The maturity periods are long and depend on the output index. All of these are consensus rules.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply.

### Parameters

|Parameter|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Initial miner subsidy|2,500,000,000 satoshi (25 FCH)|Same|Same|
|Initial public fund reward|2,500,000,000 satoshi (25 FCH)|Same|Same|
|Era length (`ERA_LENGTH`)|576,000 blocks (400 days)|576,000|150|
|Last era with a change|21|21|21|
|Exact fund payment required above block|6,600|6,600|6,600|
|Maturity of output 0 (`MINER_MATURITY`)|14,400 blocks (10 days)|14,400|100|
|Maturity of output 1 (`FUND_MATURITY`)|144,000 blocks (100 days)|144,000|110|
|Maturity of outputs 2 and above|`MINER_MATURITY`, from block 3,700,000|From block 280,000|From block 0|

### Public Fund Address

|Network|Address|HASH160|
|---|---|---|
|Mainnet|`FTqiqAyXHnK7uDTXzMap3acvqADK4ZGzts`|`f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca`|
|Testnet|`n3XZfRdRFVXi4A47rEu2u7JifVo12WPE8d`|`f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca`|
|Regtest|`mhf3NbUU8zFTCBg14D9tifsyiyyPrVYoDK`|`1777d1834f6a9f195de519aeead7c0258936fef2`|

The reference client also calls this output the "dev reward" in names and error codes.

### Reward Schedule

`era = min(21, floor(N / ERA_LENGTH))`, where N is the block height and `ERA_LENGTH` is the value for the network.

```
subsidy(0)     = 2,500,000,000
subsidy(e)     = floor(subsidy(e − 1) × 4 / 5)      miner, reduced by 20%
fund(e)        = floor(2,500,000,000 / 2^e)         public fund, reduced by 50%
```

`subsidy` MUST be computed step by step with rounding down at each step. Computing `2,500,000,000 × 0.8^e` directly gives different results.

The first blocks below are for mainnet and testnet. On regtest, the first block of an era is `era × 150`.

|Era|First block|Miner subsidy (satoshi)|Public fund (satoshi)|
|---|---|---|---|
|0|0|2,500,000,000|2,500,000,000|
|1|576,000|2,000,000,000|1,250,000,000|
|2|1,152,000|1,600,000,000|625,000,000|
|3|1,728,000|1,280,000,000|312,500,000|
|4|2,304,000|1,024,000,000|156,250,000|
|5|2,880,000|819,200,000|78,125,000|
|6|3,456,000|655,360,000|39,062,500|
|7|4,032,000|524,288,000|19,531,250|
|8|4,608,000|419,430,400|9,765,625|
|9|5,184,000|335,544,320|4,882,812|
|10|5,760,000|268,435,456|2,441,406|
|11|6,336,000|214,748,364|1,220,703|
|12|6,912,000|171,798,691|610,351|
|13|7,488,000|137,438,952|305,175|
|14|8,064,000|109,951,161|152,587|
|15|8,640,000|87,960,928|76,293|
|16|9,216,000|70,368,742|38,146|
|17|9,792,000|56,294,993|19,073|
|18|10,368,000|45,035,994|9,536|
|19|10,944,000|36,028,795|4,768|
|20|11,520,000|28,823,036|2,384|
|21|12,096,000|23,058,428|1,192|

From era 21 on, the rewards stay at 23,058,428 and 1,192 satoshi per block without end.

### Supply

If every block claims its full reward, eras 0 to 20 issue 71,335,917.11232 FCH to miners and 28,799,986.22784 FCH to the public fund, 100,135,903.34016 FCH in total. After that, about 132,823 FCH are issued in each 576,000 blocks. There is no maximum supply. The total counts the genesis block, whose 50 FCH cannot be spent.

### Coinbase Rules

For every block except genesis:

1. `tx[0]` MUST be a coinbase, as defined in [FBP2](FBP2V1_Transaction.md#coinbase), and MUST satisfy the context-free rules 1 to 4 of FBP2.

2. The input script MUST be 2 to 100 bytes long and MUST begin with the block height ([FBP1](FBP1V1_Block.md#block-rules), rule 11).

3. The coinbase MUST have **at least two outputs**.

4. **Output 1** (the second output) MUST pay the public fund address. A script qualifies if it has one of these forms, where the key hashes to the HASH160 in the table above:

   |Form|Script|
   |---|---|
   |Pay to public key hash|`76 a9 14 <HASH160> 88 ac`|
   |Pay to public key|`<public key> ac`, with a 33-byte key (`02`, `03`) or 65-byte key (`04`, `06`, `07`)|
   |Bare multisignature|`m <keys> n ae`, with m and n as `OP_1` to `OP_16`, m ≤ n, and n pushes of 33 to 65 bytes, exactly one of which is a key as defined below|

   In this rule, a push is a *key* if it is 33 bytes long and begins with `02` or `03`, or 65 bytes long and begins with `04`, `06`, or `07`. This is a test of length and first byte only. A validator MUST NOT check whether the key is a point on the curve. In a multisignature script, the other pushes count toward n but are otherwise ignored. A script with two keys does not qualify, even if both are the same. This test is different from the key encoding rule in [FBP3](FBP3V1_Script.md#signature-encoding).

   In all three forms, the hash or key may be pushed with any push opcode that gives the same bytes. For example, `76 a9 4c 14 <HASH160> 88 ac` also qualifies. A validator MUST therefore parse the script and MUST NOT compare it with one fixed byte string.

   Miners MUST use the first form exactly as shown. The other forms are accepted by the reference client, so validators MUST accept them. No mainnet block up to 3,501,495 uses them. A P2SH script with the same 20 bytes does **not** qualify.

5. The value of output 1 MUST NOT exceed `fund(era)`.

6. In every block **above height 6,600**, the value of output 1 MUST be exactly `fund(era)`.

7. The sum of **all** coinbase outputs MUST NOT exceed `subsidy(era) + fund(era) + fees`, where `fees` is the sum of the fees of all other transactions in the block. A miner may claim less. The difference is never issued.

8. Output 0 and outputs with index 2 and above have no script or value rules other than rule 7. Coinbase `OP_RETURN` outputs are not limited by [FBP2](FBP2V1_Transaction.md#op_return-rules).

### Maturity

For a transaction in block N that spends a coinbase output created in block C, let `depth = N − C`:

9. Output 0: `depth` MUST be at least `MINER_MATURITY`.

10. Output 1: `depth` MUST be at least `FUND_MATURITY`.

11. Outputs with index 2 and above: in Freecash 1.0.5 there is **no** maturity requirement in blocks. They can even be spent in the block that creates them (`depth` 0). [FBP10](FBP10V1_ExtraCoinbaseMaturity.md) requires `MINER_MATURITY` from its activation height, which is 3,700,000 on mainnet.

### Activation

All rules apply from block 1, except rule 6 (from block 6,601) and the change described in rule 11.

## Examples

### Coinbase Limits

A block at height 3,501,495 with 20,000 satoshi in fees is in era 6 (3,501,495 / 576,000 = 6.07).

|Item|Value|
|---|---|
|Output 1 must be exactly|39,062,500|
|All outputs may total at most|655,360,000 + 39,062,500 + 20,000 = 694,442,500|
|Outputs 0, 2, 3, … may total at most|655,380,000|

### Regtest Reward

Block 150 on regtest is in era 1: the miner subsidy is 2,000,000,000 satoshi and the public fund reward is 1,250,000,000 satoshi.

### Maturity

A coinbase created in block 1,000,000 on mainnet:

|Output|First block that can spend it|
|---|---|
|0|1,014,400|
|1|1,144,000|

### Mainnet History

In all blocks from 1 to 3,501,495, output 1 uses the pay to public key hash form and pays exactly `fund(era)`, including blocks 1 to 6,600.

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected the era and maturity rules for regtest. Defined the key test for the fund output.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Coinbase position and height encoding.|
|[FBP2V1_Transaction](FBP2V1_Transaction.md)|Fees and transaction rules.|
|[FBP10V1_ExtraCoinbaseMaturity](FBP10V1_ExtraCoinbaseMaturity.md)|Scheduled change to rule 11.|
|[FVEP5V1_Currency](../FVEP/FVEP5V1_Currency.md)|Units of FCH.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Reward schedule|`validation.cpp`: `getSubsidy`, `GetBlockSubsidy`, `GetBlockRewardSubsidy`|
|Coinbase structure|`consensus/tx_verify.cpp`: `CheckCoinbase`|
|Reward amounts|`validation.cpp`: `CChainState::ConnectBlock`|
|Maturity|`consensus/tx_verify.cpp`: `CheckTxInputs`|
|Address and maturity values|`chainparams.cpp`|
