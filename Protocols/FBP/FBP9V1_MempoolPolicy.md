# FBP9V1_MempoolPolicy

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
|Title|MempoolPolicy|
|Type|FBP|
|SN|9|
|Ver|1|
|Category|Network|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol describes which unconfirmed transactions Freecash nodes accept, relay, and put into new blocks. These rules are stricter than the consensus rules. They are **policy**: a block that breaks them is still valid.

## Motivation

A wallet needs to know what the network will relay. A node needs to keep policy and consensus apart: applying a policy rule to a block would split the node from the network. This document lists the policy rules of the reference client so that other nodes can relay the same transactions.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply. "Next block" is the block after the current tip.

### Parameters

|Parameter|Default|Client option|
|---|---|---|
|Minimum relay fee rate|1,000 satoshi per 1,000 bytes|`-minrelaytxfee`|
|Dust fee rate|1,000 satoshi per 1,000 bytes|`-dustrelayfee`|
|Maximum standard transaction size|99,999 bytes|—|
|Maximum input script size|1,650 bytes|—|
|Maximum signature operations per transaction|4,000|—|
|Maximum signature operations in a redeem script|15|—|
|`OP_RETURN` script size|223 or 4,004 bytes (see rule 12)|`-datacarriersize` (can only reduce it)|
|Mempool size|300 MB|`-maxmempool`|
|Mempool expiry|336 hours|`-mempoolexpiry`|
|Ancestors, descendants (including the transaction)|25 each|`-limitancestorcount`, `-limitdescendantcount`|
|Total size of ancestors, descendants|101,000 bytes each|`-limitancestorsize`, `-limitdescendantsize`|

### Acceptance

A transaction is accepted into the mempool only if all of these hold:

1. It satisfies every rule of [FBP2](FBP2V1_Transaction.md) and [FBP3](FBP3V1_Script.md) for the next block. This includes finality and relative lock times.

2. It is not a coinbase.

3. It does not spend an output that is already spent by another mempool transaction. There is **no** replacement by fee. The first transaction seen is kept.

4. It is *standard* (see below). On mainnet this cannot be turned off.

5. **Every** coinbase output that it spends is mature. This includes outputs with index 2 and above, with the maturity of output 0 on the network (14,400 blocks on mainnet and testnet, 100 on regtest), even before [FBP10](FBP10V1_ExtraCoinbaseMaturity.md) activates. Freecash 1.0.5 does not apply this rule to those outputs.

6. Its fee is at least the minimum relay fee, and at least the current minimum fee of a full mempool.

   `minimum fee = max(1, floor(size × rate / 1000))` satoshi

7. It respects the limits on ancestors and descendants.

8. Its scripts succeed with the additional rules below.

### Standard Transactions

9. `version` is 1 or 2.

10. The size is less than 100,000 bytes.

11. Every input script is push-only and at most 1,650 bytes long.

12. Every output script has one of these forms:

    |Type|Script|
    |---|---|
    |Public key hash|`76 a9 <20 bytes> 88 ac`|
    |Public key|`<33 to 65 bytes> ac`|
    |Script hash|`a9 14 <20 bytes> 87`|
    |Multisignature|`m <n pushes of 33 to 65 bytes> n ae`, with 1 ≤ m ≤ n ≤ 3|
    |Data|`6a` followed only by pushes, within the size limit below|

    The pushes in the public key hash, public key, and multisignature forms may use any push opcode. The content of keys is not checked.

    The size limit for data scripts is 223 bytes while the height of the **tip** is below 637,600, and 4,004 bytes from then on. The consensus limit depends on the height of the **block** that contains the transaction. The two differ for one block: with the tip at 637,599, a data script of 224 bytes is not relayed, but is valid in block 637,600.

13. There is at most one data output, at any height.

14. No output is dust. An output is dust if its value is less than

    `3 × floor((serialized output size + 148) × 1000 / 1000)` satoshi

    This is 546 for a public key hash output and 540 for a script hash output. Data outputs are never dust.

15. Every spent output has one of the forms in rule 12, but without the limit of 3 keys: a multisignature output with up to 16 keys can be spent, although creating one with more than 3 is not standard. For script hash outputs, the redeem script has at most 15 signature operations.

### Additional Script Rules

These are applied to mempool transactions, and never to blocks:

|Rule|Meaning|
|---|---|
|`MINIMALDATA`|Pushes and numbers use the shortest encoding.|
|`NULLDUMMY`|The extra item of `OP_CHECKMULTISIG` is empty.|
|`DISCOURAGE_UPGRADABLE_NOPS`|`OP_NOP1`, `OP_NOP4` to `OP_NOP10` fail.|
|`DISALLOW_SEGWIT_RECOVERY`|The exception in [FBP3](FBP3V1_Script.md#script-verification), step 5.3, does not apply.|

`SIGPUSHONLY` and `CLEANSTACK` are also applied, and are consensus rules since block 556,767.

### Mempool Maintenance

16. When a block is connected, its transactions and all transactions that conflict with them are removed.

17. When a block is disconnected, its transactions are returned to the mempool if they are still acceptable. Transactions that are no longer final or that spend immature outputs are removed.

18. When the mempool is full, the transactions with the lowest fee rate, counted with their descendants, are removed first, and the minimum fee rises for a time.

19. When the rules for the next block change at an activation height, a node SHOULD check all mempool transactions again. The reference client does so only when the **script** rules change (block 556,767 on mainnet). A miner MUST in any case include only transactions that are valid for the new block.

### Block Assembly

20. By default the reference client creates blocks of at most 750,000 bytes, with 5% of the space for old high-value coins ("priority"), and the rest by fee rate, with a minimum of 1,000 satoshi per 1,000 bytes.

21. The coinbase it creates has output 0 = subsidy + fees and output 1 = the public fund reward ([FBP5](FBP5V1_BlockReward.md)). It extends the coinbase script if needed to reach the minimum transaction size of 100 bytes.

22. It sets the block `version` to `0x20000000`.

23. The `getblocktemplate` RPC returns the required fund output in `coinbasedevreward`, with `value` (satoshi) and `scriptpubkey` (hexadecimal). Mining software MUST place it as output 1.

### Activation

Policy has no activation height. The `OP_RETURN` size limit changes when the tip reaches block 637,600 (rule 12).

## Examples

|Transaction|Relayed|Valid in a block|
|---|---|---|
|250 bytes, fee 250 satoshi|Yes|Yes|
|250 bytes, fee 100 satoshi|No, fee too low|Yes|
|Output of 500 satoshi to an `F…` address|No, dust|Yes|
|`version` 3|No|Yes|
|`OP_RETURN` output of 4,005 bytes, push-only|No|**No** (consensus, mainnet)|
|Two push-only `OP_RETURN` outputs|No|**No** (consensus, from block 637,600, mainnet)|
|ECDSA signature|No|**No** (consensus)|

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code and its later corrections.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected the `OP_RETURN` limit at activation, the standard forms, and mempool rechecking.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP2V1_Transaction](FBP2V1_Transaction.md), [FBP3V1_Script](FBP3V1_Script.md)|Consensus rules for transactions.|
|[FBP5V1_BlockReward](FBP5V1_BlockReward.md)|Coinbase structure.|
|[FBP8V1_Network](FBP8V1_Network.md)|Relay messages.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Policy values and standard forms|`policy/policy.h`, `policy/policy.cpp`, `script/standard.cpp`|
|Acceptance|`validation.cpp`: `AcceptToMemoryPoolWorker`|
|Mempool|`txmempool.cpp`|
|Block assembly|`miner.cpp`, `rpc/mining.cpp`|
