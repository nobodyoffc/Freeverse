# FBP2V1_Transaction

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
|Title|Transaction|
|Type|FBP|
|SN|2|
|Ver|1|
|Category|Transaction|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines the serialized form of Freecash transactions, the transaction identifier, and the rules a transaction must satisfy in a block: structure, size, amounts, inputs, absolute and relative lock times, and the limits on `OP_RETURN` data. Script execution is defined in [FBP3](FBP3V1_Script.md).

## Motivation

All Freeverse on-chain data is carried in transactions, most of it in `OP_RETURN` outputs. In Bitcoin and Bitcoin Cash the limits on `OP_RETURN` are relay policy only. In Freecash they are consensus rules: a block that breaks them is invalid. Nodes, wallets, and parsers need an exact statement of these limits.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply.

### Transaction Format

|Field|Type|Description|
|---|---|---|
|`version`|int32|Any value is valid in a block. BIP68 applies when it is ≥ 2 as an **unsigned** integer.|
|`input_count`|CompactSize||
|`inputs`|input[]|See below.|
|`output_count`|CompactSize||
|`outputs`|output[]|See below.|
|`lock_time`|uint32|See [Finality](#finality-absolute-lock-time).|

**Input**

|Field|Type|Description|
|---|---|---|
|`prev_txid`|hash|Identifier of the transaction that created the output.|
|`prev_index`|uint32|Index of the output in that transaction.|
|`script_len`|CompactSize||
|`script_sig`|bytes|Unlocking script.|
|`sequence`|uint32|See [Relative Lock Time](#relative-lock-time).|

**Output**

|Field|Type|Description|
|---|---|---|
|`value`|int64|Amount in satoshi.|
|`script_len`|CompactSize||
|`script_pubkey`|bytes|Locking script.|

The transaction identifier (`txid`) is `H(serialized transaction)`. There is no segregated witness: no marker, flag, or witness data. The hash covers the input scripts.

### Coinbase

A transaction is a coinbase if and only if it has exactly one input, whose `prev_txid` is all zero and whose `prev_index` is `0xffffffff`.

### Parameters

|Parameter|Value|
|---|---|
|Maximum transaction size|1,000,000 bytes|
|Minimum transaction size|100 bytes (from block 556,766 on mainnet)|
|Maximum amount (`MAX_MONEY`)|7,200,000,000,000,000 satoshi (72,000,000 FCH)|
|Signature operations per transaction|20,000|
|Maximum `OP_RETURN` script before block 637,600|223 bytes|
|Maximum `OP_RETURN` script from block 637,600|4,004 bytes|
|`OP_RETURN` outputs per transaction from block 637,600|1|
|Lock time threshold|500,000,000|

> `MAX_MONEY` is a limit on single amounts and on sums within one transaction or block. It is **not** the money supply. The supply exceeds it; see [FBP5](FBP5V1_BlockReward.md).

### Context-Free Rules

These rules need only the transaction itself.

1. There MUST be at least one input and at least one output.

2. The serialized size MUST NOT exceed 1,000,000 bytes.

3. Each output value MUST be in the range 0 to `MAX_MONEY`, and so MUST the running sum of all output values.

4. The signature operations in all input and output scripts, counted without P2SH, MUST NOT exceed 20,000 ([FBP3](FBP3V1_Script.md#signature-operation-counting)).

5. A non-coinbase transaction MUST NOT have an input whose `prev_txid` is all zero and whose `prev_index` is `0xffffffff`.

6. A non-coinbase transaction MUST NOT spend the same output twice.

### Rules That Depend on Height

For a transaction in block N:

7. The transaction MUST be final (see below). This applies to the coinbase too.

8. From block **556,766** on mainnet, the serialized size MUST be at least 100 bytes. This applies to the coinbase too.

### Finality (Absolute Lock Time)

A transaction in block N is final if any of these is true:

- `lock_time` is 0.
- `lock_time` < 500,000,000 and `lock_time` < N.
- `lock_time` ≥ 500,000,000 and `lock_time` < `MTP(N − 1)`.
- Every input has `sequence` = `0xffffffff`.

### Rules That Depend on the UTXO Set

For a non-coinbase transaction in block N:

9. Every input MUST refer to an output that is in the UTXO set, as it stands at that point in the block ([FBP1](FBP1V1_Block.md#applying-a-block-to-the-utxo-set)).

10. An input that spends a coinbase output MUST satisfy the maturity rules in [FBP5](FBP5V1_BlockReward.md).

11. Each input value and the running sum of input values MUST be in the range 0 to `MAX_MONEY`.

12. The sum of input values MUST be greater than or equal to the sum of output values. The difference is the fee. The running sum of fees in the block MUST be in the range 0 to `MAX_MONEY`.

13. The relative lock times MUST be satisfied (see below).

14. The signature operations, counted **with** P2SH, MUST NOT exceed 20,000.

15. Every input script MUST succeed ([FBP3](FBP3V1_Script.md)).

16. The `OP_RETURN` rules MUST be satisfied (see below).

### Relative Lock Time

Relative lock times (BIP68) are enforced from block 1, for transactions whose `version`, read as unsigned, is at least 2.

For each input, with `h` the height of the block that contains the output being spent:

- If bit 31 of `sequence` (`0x80000000`) is set, the input has no relative lock time.
- Otherwise let `v = sequence & 0xffff`.
  - If bit 22 (`0x00400000`) is **not** set, the lock is by height: the transaction is valid only if `N ≥ h + v`.
  - If bit 22 is set, the lock is by time: the transaction is valid only if `MTP(N − 1) ≥ MTP(max(h − 1, 0)) + v × 512`.

### OP_RETURN Rules

These rules apply to every **non-coinbase** transaction on **mainnet**.

A *data output* is an output whose `script_pubkey`:

- has `OP_RETURN` (`0x6a`) as its first byte, and
- contains only push operations after that byte: every following opcode is ≤ `0x60`, and no push runs past the end of the script. A script that is only `6a` qualifies.

For a transaction in block N:

|Block|Maximum size of each data output script|Maximum number of data outputs|
|---|---|---|
|N < 637,600|223 bytes|No limit|
|N ≥ 637,600|4,004 bytes|1|

17. The size is that of the **whole script**: the `OP_RETURN` byte and the push opcodes are included. 4,004 bytes holds one push of 4,000 data bytes (1 byte `OP_RETURN` + 3 bytes `OP_PUSHDATA2` prefix + 4,000).

18. The value of a data output is not restricted by consensus. Any value placed in it is destroyed.

19. An output that starts with `OP_RETURN` but is **not** push-only is not a data output. It is not limited by these rules, although it is not relayed ([FBP9](FBP9V1_MempoolPolicy.md)).

20. Coinbase transactions are exempt.

> **Why mainnet only.** The reference client performs this check only while its "require standard transactions" setting is on. On mainnet the setting is on and cannot be turned off. On testnet and regtest it is off by default, so blocks there may break these limits. A new implementation SHOULD make this a fixed property of each network, never a user option.

> **Push limit.** A single push larger than 520 bytes is valid in a data output, because the script is never executed.

### Activation

|Rule|Mainnet|Testnet|Regtest|
|---|---|---|---|
|Minimum size 100 bytes|Block 556,766|Block 1,267,996|Block 0|
|`OP_RETURN` limits|Block 1 (223), 637,600 (4,004 and one per transaction)|Not enforced by default|Not enforced by default|
|All other rules|Block 1|Block 1|Block 1|

The minimum size rule tests the height of the block itself. The other rules that share its parameter test the parent height and so begin one block later. This difference is real and MUST be reproduced.

The change at block 637,600 was a hard fork (March 20, 2021) and requires Freecash 1.0.5 or later.

## Examples

### First Non-Coinbase Transaction on Mainnet

Block 14,405, `txid` = `4208a83ba3a1edca41345a4958f88845866b7658e622b0cdf660cfc63201ed89`:

```
02000000                                                            version 2
01                                                                  1 input
  b91e8df5d43d9d1fe47c0adab042013dd96f9a409fe7b27a17178d52435efdbb  prev_txid
  00000000                                                          prev_index 0
  64 41c87cb935...bc3cd41 2103911331fa...3d90b                      script_sig (100 bytes)
  feffffff                                                          sequence
02                                                                  2 outputs
  252e685900000000 19 76a914ae1e5587849cd6863009606da6e311f65623d05c88ac
  00ca9a3b00000000 19 76a9142d18a4fb3117b2785d3855c2f39b6f7c186f268288ac
44380000                                                            lock_time 14404
```

`lock_time` is 14,404 and the sequence is not `0xffffffff`, so 14,405 is the first block that may contain it. The complete bytes and signature check are in [FBP3](FBP3V1_Script.md#examples).

### Data Output Sizes

|Script|Size|Block 637,599|Block 637,600|
|---|---|---|---|
|`6a 4c dc` + 220 bytes|223|Valid|Valid|
|`6a 4c dd` + 221 bytes|224|Invalid|Valid|
|`6a 4d a00f` + 4,000 bytes|4,004|Invalid|Valid|
|`6a 4d a10f` + 4,001 bytes|4,005|Invalid|Invalid|
|Two outputs of `6a 01 00`|3 each|Valid|Invalid|

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Conventions, UTXO set order, median time past.|
|[FBP3V1_Script](FBP3V1_Script.md)|Script execution, signatures, signature operations.|
|[FBP5V1_BlockReward](FBP5V1_BlockReward.md)|Coinbase rules and maturity.|
|[FBP9V1_MempoolPolicy](FBP9V1_MempoolPolicy.md)|Stricter rules for relay.|
|[FEIP0V1_FEIP](../FEIP/FEIP0V1_FEIP.md)|Data formats carried in `OP_RETURN`.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Transaction format|`primitives/transaction.h`|
|Context-free rules|`consensus/tx_verify.cpp`: `CheckTransactionCommon`, `CheckRegularTransaction`|
|Finality, minimum size|`consensus/tx_verify.cpp`: `ContextualCheckTransaction`|
|Relative lock time|`consensus/tx_verify.cpp`: `CalculateSequenceLocks`, `EvaluateSequenceLocks`|
|Inputs and amounts|`consensus/tx_verify.cpp`: `CheckTxInputs`|
|`OP_RETURN` rules|`validation.cpp`: `CChainState::ConnectBlock`|
