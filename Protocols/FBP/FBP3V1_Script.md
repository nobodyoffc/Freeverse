# FBP3V1_Script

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
|Title|Script|
|Type|FBP|
|SN|3|
|Ver|1|
|Category|Transaction|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-12-23|
|PID||

## Abstract

This protocol defines how Freecash evaluates scripts: the opcodes, limits, signature algorithm, signature hash, and the rules in force at each height. Freecash accepts **only 64-byte Schnorr signatures** with a mandatory fork identifier flag, from the first block. ECDSA signatures are never valid in scripts.

## Motivation

The script system comes from Bitcoin Cash, but the set of active rules at each height does not match any Bitcoin or Bitcoin Cash release. The most important difference is that ECDSA is not accepted at all. Reusing an existing script library without the changes given here will split a node from the network.

## Specification

The conventions in [FBP1](FBP1V1_Block.md#conventions) apply.

### Rules in Force

|Rule|Mainnet|Testnet|Regtest|
|---|---|---|---|
|P2SH (BIP16)|Block 1|Block 1|Block 1|
|`OP_CHECKLOCKTIMEVERIFY` (BIP65)|Block 1|Block 1|Block 1|
|`OP_CHECKSEQUENCEVERIFY` (BIP112)|Block 1|Block 1|Block 1|
|Schnorr signatures only|Block 1|Block 1|Block 1|
|Strict encoding, `FORKID` required|Block 1|Block 1|Block 1|
|`NULLFAIL`|Block 1|Block 1|Block 1|
|`OP_CHECKDATASIG` counted as a signature operation, in the count at connection only|Block 556,767|Block 1,267,997|Block 1|
|`SIGPUSHONLY`: input scripts contain only pushes|Block 556,767|Block 1,267,997|Block 1|
|`CLEANSTACK`: exactly one stack item remains|Block 556,767|Block 1,267,997|Block 1|

`OP_CHECKDATASIG` and `OP_CHECKDATASIGVERIFY` themselves execute at **all** heights. Only their inclusion in the count at connection changes. The context-free count includes them from block 1 ([Signature Operation Counting](#signature-operation-counting)).

These rules are **not** consensus and MUST NOT be applied to blocks: minimal data pushes, minimally encoded numbers, empty dummy item for `OP_CHECKMULTISIG`, minimal `OP_IF` arguments, and rejection of upgradable `OP_NOP`s. Some of them are relay policy ([FBP9](FBP9V1_MempoolPolicy.md)).

There is no replay-protection flag and no scheduled change of the fork value.

### Script Verification

Input: `script_sig`, `script_pubkey`, the amount being spent, and the spending transaction and input index.

1. If `SIGPUSHONLY` is in force and `script_sig` is not push-only, fail.
2. Evaluate `script_sig` on an empty stack. Keep a copy of the resulting stack.
3. Evaluate `script_pubkey` on that stack.
4. If the stack is empty or its top item is false, fail.
5. If `script_pubkey` is P2SH (exactly 23 bytes: `a9 14 <20 bytes> 87`):
   1. If `script_sig` is not push-only, fail.
   2. Restore the stack copy from step 2, and pop the top item as the redeem script.
   3. If the stack is now empty **and** the redeem script is a witness program, **succeed immediately**.
   4. Evaluate the redeem script on the stack. If the stack is empty or its top item is false, fail.
6. If `CLEANSTACK` is in force and the stack does not have exactly one item, fail.
7. Succeed.

A script is *push-only* if it parses completely and every opcode is ≤ `0x60`.

A *witness program* is a script of 4 to 42 bytes whose first byte is `00` or `51` to `60`, and whose second byte equals the script length minus 2.

> **Step 5.3** is inherited from Bitcoin Cash "segwit recovery". It means that coins sent to a P2SH address whose redeem script is a witness program can be spent by anyone who knows that script. Wallets MUST NOT create such addresses. Nodes do not relay these spends, but blocks that contain them are valid.

### Limits

|Limit|Value|
|---|---|
|Script size|10,000 bytes. A longer script fails.|
|Item size pushed or produced by `OP_CAT` / `OP_NUM2BIN`|520 bytes|
|Opcodes above `0x60` per script|201, counted even in branches that are not executed. `OP_CHECKMULTISIG` also adds its number of public keys when executed.|
|Main stack plus alternate stack|1,000 items, checked after each opcode|
|Public keys in `OP_CHECKMULTISIG`|20|

The opcode count and the alternate stack are reset for each script evaluated.

### Values

- **Boolean**: an item is false if it is empty, all zero bytes, or all zero bytes except a last byte of `80`. Results are pushed as `01` (true) or an empty item (false).
- **Number**: little-endian magnitude, with the top bit of the last byte as the sign. Zero is the empty item. Operands may be at most **4 bytes**; a longer operand fails the script. There are two exceptions. `OP_CHECKLOCKTIMEVERIFY` and `OP_CHECKSEQUENCEVERIFY` accept up to 5 bytes. The value operand `x` of `OP_NUM2BIN` and `OP_BIN2NUM` is a byte string of any length up to the item limit. Results are computed as 64-bit integers and may be longer than 4 bytes. They then cannot be used as numeric operands. Non-minimal encodings are accepted.
- **Minimal encoding** of a byte string, used by `OP_NUM2BIN` and `OP_BIN2NUM`: remove the sign bit from the last byte, remove all zero bytes from the end, then put the sign bit back into the top bit of the last remaining byte, or into an added byte if that bit is already used. If no byte remains, the result is the empty item, also for negative zero. The operation works on the bytes. It MUST NOT convert the input to a fixed-size integer.

### Opcodes

`(a b -- c)` shows the stack before and after, with the top on the right. An opcode that needs more items than the stack holds fails the script.

**Push**

|Code|Name|Action|
|---|---|---|
|`00`|`OP_0`|Push the empty item.|
|`01`–`4b`||Push the next 1 to 75 bytes.|
|`4c`, `4d`, `4e`|`OP_PUSHDATA1/2/4`|Length in the next 1, 2, or 4 bytes, then push that many bytes.|
|`4f`|`OP_1NEGATE`|Push −1.|
|`51`–`60`|`OP_1`–`OP_16`|Push the number 1 to 16.|

A push that runs past the end of the script fails. A push larger than 520 bytes fails, even in a branch that is not executed.

**Control**

|Code|Name|Action|
|---|---|---|
|`61`|`OP_NOP`|Nothing.|
|`63`|`OP_IF`|`(x -- )` Execute the following statements if x is true.|
|`64`|`OP_NOTIF`|`(x -- )` Execute the following statements if x is false.|
|`67`|`OP_ELSE`|Invert the current branch. May appear more than once per `OP_IF`.|
|`68`|`OP_ENDIF`|End the branch.|
|`69`|`OP_VERIFY`|`(x -- )` Fail if x is false.|
|`6a`|`OP_RETURN`|Fail.|

Unbalanced conditionals fail.

**Stack**

|Code|Name|Action|
|---|---|---|
|`6b`|`OP_TOALTSTACK`|`(x -- )` Move to the alternate stack.|
|`6c`|`OP_FROMALTSTACK`|`( -- x)` Move from the alternate stack.|
|`6d`|`OP_2DROP`|`(a b -- )`|
|`6e`|`OP_2DUP`|`(a b -- a b a b)`|
|`6f`|`OP_3DUP`|`(a b c -- a b c a b c)`|
|`70`|`OP_2OVER`|`(a b c d -- a b c d a b)`|
|`71`|`OP_2ROT`|`(a b c d e f -- c d e f a b)`|
|`72`|`OP_2SWAP`|`(a b c d -- c d a b)`|
|`73`|`OP_IFDUP`|`(x -- x x)` if x is true, otherwise no change.|
|`74`|`OP_DEPTH`|`( -- n)` Number of stack items.|
|`75`|`OP_DROP`|`(x -- )`|
|`76`|`OP_DUP`|`(x -- x x)`|
|`77`|`OP_NIP`|`(a b -- b)`|
|`78`|`OP_OVER`|`(a b -- a b a)`|
|`79`|`OP_PICK`|`(xn ... x0 n -- xn ... x0 xn)` Fail if n is out of range.|
|`7a`|`OP_ROLL`|`(xn ... x0 n -- ... x0 xn)` Fail if n is out of range.|
|`7b`|`OP_ROT`|`(a b c -- b c a)`|
|`7c`|`OP_SWAP`|`(a b -- b a)`|
|`7d`|`OP_TUCK`|`(a b -- b a b)`|

**Bytes and bits**

|Code|Name|Action|
|---|---|---|
|`7e`|`OP_CAT`|`(a b -- a‖b)` Fail if the result exceeds 520 bytes.|
|`7f`|`OP_SPLIT`|`(x n -- x[0..n] x[n..])` Fail if n < 0 or n > size.|
|`80`|`OP_NUM2BIN`|`(x size -- out)` `size` is a normal number of up to 4 bytes. x is a byte string. Minimally encode x, then widen to exactly `size` bytes, keeping the sign in the top bit of the last byte. Fail if `size` < 0 or > 520, or if x does not fit.|
|`81`|`OP_BIN2NUM`|`(x -- n)` x is a byte string. Minimally encode x. Fail if the **result** exceeds 4 bytes. The input may be longer.|
|`82`|`OP_SIZE`|`(x -- x n)` Size of x in bytes.|
|`84` `85` `86`|`OP_AND` `OP_OR` `OP_XOR`|`(a b -- out)` Fail if the sizes differ.|
|`87`|`OP_EQUAL`|`(a b -- bool)`|
|`88`|`OP_EQUALVERIFY`|`(a b -- )` Fail if not equal.|

**Numbers**

|Code|Name|Action|
|---|---|---|
|`8b` `8c`|`OP_1ADD` `OP_1SUB`|x + 1, x − 1|
|`8f` `90`|`OP_NEGATE` `OP_ABS`|−x, absolute value|
|`91`|`OP_NOT`|1 if x = 0, otherwise 0|
|`92`|`OP_0NOTEQUAL`|0 if x = 0, otherwise 1|
|`93` `94`|`OP_ADD` `OP_SUB`|a + b, a − b|
|`96` `97`|`OP_DIV` `OP_MOD`|Division truncates toward zero. The remainder has the sign of a. Fail if b = 0.|
|`9a` `9b`|`OP_BOOLAND` `OP_BOOLOR`|Logical and, or|
|`9c` `9e`|`OP_NUMEQUAL` `OP_NUMNOTEQUAL`|`(a b -- bool)` Numeric comparison|
|`9d`|`OP_NUMEQUALVERIFY`|`(a b -- )` Fail if a ≠ b. Leaves no result.|
|`9f` `a0` `a1` `a2`|`OP_LESSTHAN` `OP_GREATERTHAN` `OP_LESSTHANOREQUAL` `OP_GREATERTHANOREQUAL`|a compared with b|
|`a3` `a4`|`OP_MIN` `OP_MAX`||
|`a5`|`OP_WITHIN`|`(x min max -- bool)` True if min ≤ x < max.|

**Hashes and signatures**

|Code|Name|Action|
|---|---|---|
|`a6` `a7` `a8`|`OP_RIPEMD160` `OP_SHA1` `OP_SHA256`|Replace the item with its hash.|
|`a9` `aa`|`OP_HASH160` `OP_HASH256`|`HASH160(x)`, `H(x)`|
|`ab`|`OP_CODESEPARATOR`|The script code for later signature checks starts after this opcode.|
|`ac`|`OP_CHECKSIG`|`(sig pubkey -- bool)` See below.|
|`ad`|`OP_CHECKSIGVERIFY`|`(sig pubkey -- )` See below.|
|`ae`|`OP_CHECKMULTISIG`|`(dummy sig1..sigM M key1..keyN N -- bool)` See below.|
|`af`|`OP_CHECKMULTISIGVERIFY`|`(dummy sig1..sigM M key1..keyN N -- )` See below.|
|`ba`|`OP_CHECKDATASIG`|`(sig message pubkey -- bool)` See below.|
|`bb`|`OP_CHECKDATASIGVERIFY`|`(sig message pubkey -- )` See below.|

The `VERIFY` form of an opcode consumes the same operands as the base opcode and fails the script if the result is false. On success it leaves **no result** on the stack. `OP_CHECKLOCKTIMEVERIFY` and `OP_CHECKSEQUENCEVERIFY` are different: they leave their argument in place.

**Lock time and reserved**

|Code|Name|Action|
|---|---|---|
|`b1`|`OP_CHECKLOCKTIMEVERIFY`|See below. Leaves its argument on the stack.|
|`b2`|`OP_CHECKSEQUENCEVERIFY`|See below. Leaves its argument on the stack.|
|`b0`, `b3`–`b9`|`OP_NOP1`, `OP_NOP4`–`OP_NOP10`|Nothing.|
|`83` `8d` `8e` `95` `98` `99`|`OP_INVERT` `OP_2MUL` `OP_2DIV` `OP_MUL` `OP_LSHIFT` `OP_RSHIFT`|**Disabled**: fail even in a branch that is not executed.|
|`65` `66`|`OP_VERIF` `OP_VERNOTIF`|Fail even in a branch that is not executed.|
|`50` `62` `89` `8a`, `bc`–`ff`|Reserved and undefined|Fail when executed.|

### Signature Encoding

A **transaction signature** (used by `OP_CHECKSIG` and `OP_CHECKMULTISIG`) MUST be either:

- empty, which is a well-formed signature that never verifies; or
- exactly **65 bytes**: a 64-byte Schnorr signature followed by one hash type byte.

A **data signature** (used by `OP_CHECKDATASIG`) MUST be either empty or exactly **64 bytes**. It has no hash type byte.

Any other length fails the script, including every DER-encoded ECDSA signature.

A **public key** MUST be 33 bytes starting with `02` or `03`, or 65 bytes starting with `04`. Any other form fails the script. A key of valid form that is not a point on the curve does not fail by itself: the signature is simply not valid.

### Hash Type

|Bits|Name|Meaning|
|---|---|---|
|`0x01`|`ALL`|Sign all outputs.|
|`0x02`|`NONE`|Sign no outputs.|
|`0x03`|`SINGLE`|Sign the output with the same index as the input.|
|`0x40`|`FORKID`|**Required.**|
|`0x80`|`ANYONECANPAY`|Sign only this input.|

The valid hash types are therefore `41`, `42`, `43`, `c1`, `c2`, and `c3`. Any other value fails the script.

### Signature Hash

The message signed is `H(preimage)`. The preimage is the concatenation of:

|#|Field|Size|Value|
|---|---|---|---|
|1|`version`|4|From the transaction|
|2|`hash_prevouts`|32|`H` of all inputs' (`prev_txid` ‖ `prev_index`). Zero if `ANYONECANPAY`.|
|3|`hash_sequence`|32|`H` of all inputs' `sequence`. Zero if `ANYONECANPAY`, `NONE`, or `SINGLE`.|
|4|`outpoint`|36|`prev_txid` ‖ `prev_index` of this input|
|5|`script_code`|var|CompactSize length, then the script code|
|6|`value`|8|Amount of the output being spent|
|7|`sequence`|4|Of this input|
|8|`hash_outputs`|32|`ALL`: `H` of all serialized outputs. `SINGLE`: `H` of the output with this input's index, or zero if there is none. `NONE`: zero.|
|9|`lock_time`|4|From the transaction|
|10|`hash_type`|4|The hash type byte as a uint32, for example `41000000`|

This is the BIP143 layout with a fork value of 0. A Bitcoin Cash transaction has the same layout, so there is no replay protection at this level. The two chains have separate coins.

The **script code** is the script being evaluated, from just after the last executed `OP_CODESEPARATOR` (or from its start) to its end. For P2SH it is the redeem script. Unlike legacy Bitcoin, signatures and later `OP_CODESEPARATOR`s are not removed from it.

### Schnorr Verification

The curve is secp256k1, with field prime `p`, order `n`, and generator `G`. `m` is a 32-byte message, `P` the public key, and the signature is `r ‖ s`, 32 bytes each, big-endian.

1. Fail if `P` is not a valid point, `r ≥ p`, or `s ≥ n`.
2. `e = int(SHA256(r ‖ compressed(P) ‖ m)) mod n`. `compressed(P)` is the 33-byte form, even if the key was given in the 65-byte form. SHA256 is applied **once**. `int` reads the digest as a **big-endian** number, unlike the little-endian convention of FBP1.
3. `R = s·G − e·P`.
4. Fail if `R` is infinity, if `R.y` is not a quadratic residue modulo `p`, or if `R.x ≠ r`.

> **This is not BIP340.** BIP340 uses a tagged hash, 32-byte x-only public keys, and requires an even `R.y`. The `schnorr` module of the common Rust crate `secp256k1` implements BIP340, and using it here would reject every Freecash signature. Freecash uses the scheme deployed by Bitcoin Cash in 2019.

Signing: choose a nonce `k` and compute `R = k·G`. If `R.y` is not a quadratic residue, replace `k` by `n − k`. Then `r = R.x` and `s = k + e·x mod n`, where `x` is the private key. The nonce MUST be secret and MUST never be reused for two messages. The reference client derives it with the RFC 6979 generator of libsecp256k1, seeded with `private key ‖ m ‖ tag`, where the tag is the 16 ASCII bytes `Schnorr+SHA256` followed by two spaces. The tag keeps the nonce different from an ECDSA nonce for the same key and message. The choice of nonce is not a consensus rule. A signer that supports ECDSA with the same key MUST ensure that the two algorithms cannot produce the same nonce.

### OP_CHECKSIG

1. Check the encoding of the signature and the public key. Fail the script if either is malformed.
2. Verify the Schnorr signature on the signature hash.
3. If it is not valid and the signature is not empty, fail the script (`NULLFAIL`).
4. `OP_CHECKSIG`: push the result. `OP_CHECKSIGVERIFY`: fail the script if the result is false, otherwise push nothing.

### OP_CHECKMULTISIG

1. Read N (0 to 20), N keys, M (0 to N), and M signatures. Add N to the opcode count.
2. Starting at the **last** signature and the **last** key (nearest the top of the stack), repeat while signatures remain:
   1. Check the encoding of the current signature and key. Fail the script if either is malformed.
   2. If the signature is valid for the key, move to the next signature.
   3. Move to the next key.
   4. If more signatures than keys remain, the result is false. Stop.
3. If the result is false and any signature is not empty, fail the script (`NULLFAIL`).
4. Remove all arguments, and **one more item** (the dummy). The dummy may have any content.
5. `OP_CHECKMULTISIG`: push the result. `OP_CHECKMULTISIGVERIFY`: fail the script if the result is false, otherwise push nothing.

Keys that are never reached are not checked for encoding. Signatures must appear in the same order as their keys. The signatures are ordinary 65-byte Schnorr signatures, checked one by one. There is no bit-field dummy as in later Bitcoin Cash versions.

### OP_CHECKDATASIG

As `OP_CHECKSIG` and `OP_CHECKSIGVERIFY`, except that the signature has no hash type byte and the signed message is `SHA256(message)`, hashed **once**.

### OP_CHECKLOCKTIMEVERIFY

Let `n` be the top item, a number of up to 5 bytes. Fail the script if any is true:

- `n` < 0.
- `n` and the transaction's `lock_time` are not both below, or both at or above, 500,000,000.
- `n` > `lock_time`.
- This input's `sequence` is `0xffffffff`.

### OP_CHECKSEQUENCEVERIFY

Let `n` be the top item, a number of up to 5 bytes. Fail the script if `n` < 0. If bit 31 of `n` is set, do nothing. Otherwise fail the script if any is true:

- The transaction's `version`, read as unsigned, is less than 2.
- Bit 31 of this input's `sequence` is set.
- With `mask = 0x0040ffff`: bit 22 of `n & mask` and of `sequence & mask` differ, or `n & mask` > `sequence & mask`.

### Signature Operation Counting

Counting parses a script without executing it. If the script cannot be parsed to the end, the count up to that point is used.

|Opcode|Count|
|---|---|
|`OP_CHECKSIG`, `OP_CHECKSIGVERIFY`|1|
|`OP_CHECKDATASIG`, `OP_CHECKDATASIGVERIFY`|1 when counted (see below)|
|`OP_CHECKMULTISIG`, `OP_CHECKMULTISIGVERIFY`|20. In *accurate* mode, if the previous opcode is `OP_1` to `OP_16`, that number.|

- **Count without P2SH**: the sum over all input and output scripts of the transaction, not accurate mode.
- **P2SH count**: for each input that spends a P2SH output, the accurate count of the redeem script, which is the last item pushed by `script_sig`. It is 0 if `script_sig` is not push-only. The coinbase has no P2SH count.

A block is checked twice, and both MUST pass:

|Check|Per transaction|Per block|`OP_CHECKDATASIG` counted|
|---|---|---|---|
|Context-free|Without P2SH ≤ 20,000|Sum ≤ 20,000|At all heights|
|At connection|Without P2SH + P2SH ≤ 20,000|Sum, including the coinbase, ≤ 20,000|From block 556,767|

The block limit is formally 20,000 for each started 1,000,000 bytes of block size. With a maximum block size of 1,000,000 bytes this is always 20,000.

## Examples

### Pay to Public Key Hash

First non-coinbase transaction on mainnet, in block 14,405. It spends an output of 2,500,000,000 satoshi with script `76a914076e87dedcd3ef20d2f0355261b022253ca615ad88ac`.

Transaction:

```
0200000001b91e8df5d43d9d1fe47c0adab042013dd96f9a409fe7b27a17178d52435efdbb000000006441c87cb93567db59557bce867e43ea4165185b908e1ae7374ab7b91d598db0422483554ff7b9af46d87419bdcbe394563cabd0075b2d1507ce01f97daefcabc3cd412103911331fa6028e71e869be1bd926c6c5f85d4777a07010eff52dc5f2f4403d90bfeffffff02252e6859000000001976a914ae1e5587849cd6863009606da6e311f65623d05c88ac00ca9a3b000000001976a9142d18a4fb3117b2785d3855c2f39b6f7c186f268288ac44380000
```

Preimage:

```
02000000
3b73b09e4e2fd93699df6913fe45e89d83860d09e724800aaf587550611627ae
18606b350cd8bf565266bc352f0caddcf01e8fa789dd8a15386327cf8cabe198
b91e8df5d43d9d1fe47c0adab042013dd96f9a409fe7b27a17178d52435efdbb00000000
1976a914076e87dedcd3ef20d2f0355261b022253ca615ad88ac
00f9029500000000
feffffff
18a4c64f9c08b56250fd530a0ff7cc0b8c26794507d58cfeb33298ce71222f7b
44380000
41000000
```

|Item|Value|
|---|---|
|Message (`H(preimage)`, in byte order)|`328004d5454168f42017bcfb9b868b0ceafcff10a216892024b2944e6f0be1c9`|
|Public key|`03911331fa6028e71e869be1bd926c6c5f85d4777a07010eff52dc5f2f4403d90b`|
|`r`|`c87cb93567db59557bce867e43ea4165185b908e1ae7374ab7b91d598db04224`|
|`s`|`83554ff7b9af46d87419bdcbe394563cabd0075b2d1507ce01f97daefcabc3cd`|
|Hash type|`41`|
|Result|Valid|

### Stack Effects

Scripts in hexadecimal, evaluated with an empty `script_sig` and `CLEANSTACK` in force:

|`script_pubkey`|Result|Reason|
|---|---|---|
|`51 51 9d 51`|Valid|`OP_NUMEQUALVERIFY` leaves nothing; the last `OP_1` remains.|
|`51 51 9d`|Invalid|The stack is empty.|
|`00 00 00 af 51`|Valid|Dummy, zero signatures, and zero keys are consumed.|
|`00 00 00 af`|Invalid|The stack is empty.|
|`05 0100000000 81 51 87`|Valid|`OP_BIN2NUM` reduces a 5-byte input to `01`.|
|`05 0100000000 51 80 51 87`|Valid|`OP_NUM2BIN` reduces a 5-byte input to 1 byte.|
|`05 0100000000 8b`|Invalid|`OP_1ADD` does not accept a 5-byte operand.|

### Pay to Script Hash

Transaction `ae71042d25bb2ff2aa7e8c12b1ee78dd48bfeba01686e3b42c52a60b10c3cd9d`, in block 1,738,416, is the first P2SH spend on mainnet.

## Versioning

|Ver|Date|Author|Summary|
|---|---|---|---|
|1|2026-12-23|C_armX, No1_NrC7|Initial version, from the Freecash 1.0.5 code.|
|1|2026-12-23|C_armX, No1_NrC7|Corrected the stack effects of the `VERIFY` opcodes and the operand size of `OP_NUM2BIN` and `OP_BIN2NUM`. Added test scripts.|

## Related Protocols

|Protocol|Relationship|
|---|---|
|[FBP1V1_Block](FBP1V1_Block.md)|Conventions and the block signature operation limit.|
|[FBP2V1_Transaction](FBP2V1_Transaction.md)|Transaction format and lock times.|
|[FBP9V1_MempoolPolicy](FBP9V1_MempoolPolicy.md)|Additional script rules for relay.|

## Reference Implementation

|Component|Location in `freecash/src`|
|---|---|
|Interpreter and signature hash|`script/interpreter.cpp`|
|Signature and key encoding|`script/sigencoding.cpp`|
|Rules by height|`validation.cpp`: `GetNextBlockScriptFlags`|
|Signature operation counting|`script/script.cpp`: `CScript::GetSigOpCount`; `consensus/tx_verify.cpp`|
|Schnorr|`secp256k1/src/modules/schnorr/schnorr_impl.h`|
|Opcode values and limits|`script/script.h`|
