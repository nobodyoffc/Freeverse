# FBP0V1_FBP

## Contents

[Summary](#summary)

[Abstract](#abstract)

[What is FBP](#what-is-fbp)

[General Rules](#general-rules)

[Protocol Document Structure](#protocol-document-structure)

[FBP List](#fbp-list)

---

## Summary

|Field|Content|
|---|---|
|Title|FBP|
|Type|FBP|
|SN|0|
|Ver|1|
|Status|Draft|
|Author|C_armX, No1_NrC7|
|Created|2026-03-22|
|PID||

## Abstract

FBP (Freecash Blockchain Protocol) defines the consensus rules of the Freecash blockchain itself — the rules that all nodes must follow to validate blocks and transactions. FBP protocols operate at the lowest layer of the Freeverse ecosystem: the blockchain consensus layer. Changes to FBP protocols may result in hard forks or soft forks of the Freecash network.

This document (FBP0) defines the general rules shared by all FBP protocols.

## What is FBP

### Naming

FBP stands for **Freecash Blockchain Protocol**.

- **F** - Freecash: FBP defines the rules of the Freecash blockchain.
- **B** - Blockchain: FBP operates at the blockchain consensus layer.
- **P** - Protocol: Each FBP defines a formal specification that all nodes MUST follow.

### Identification

Each FBP protocol is identified by its serial number (`sn`) and version (`ver`). The naming convention is:

```
FBP{sn}V{ver}_{Name}
```

For example: `FBP1V1_Block` refers to the Block protocol, serial number 1, version 1.

### Quoting the Family

FBP0 is the root of the FBP family. Its [list](#fbp-list) holds the PID and DID of every other FBP protocol, as defined in FVEP11 Release (section 2.5). A document, code or app can therefore refer to all of them through FBP0:

|Quote|Meaning|
|---|---|
|PID of FBP0|The FBP protocols in their current state. The PID itself never changes.|
|DID of FBP0|The exact text of FBP0 and of every protocol it lists. It changes whenever any of them changes.|

### Position in the Protocol Stack

FBP is the foundation layer of the Freeverse protocol stack:

|Layer|Protocol Series|Scope|
|---|---|---|
|Blockchain Consensus|**FBP**|Block validation, transaction rules, mining, network parameters|
|On-chain Application|FEIP|Structured data in OP_RETURN (identity, publishing, tokens, etc.)|
|Ecosystem Foundation|FVEP|Off-chain concepts (entities, IDs, time, currency, etc.)|
|Technical Standard|FTSP|Cryptographic algorithms, encoding, transport protocols|
|Business Standard|FBSP|Commercial services, marketplace rules, swap protocols|

### Relationship with Other Protocol Series

|Aspect|FBP|FEIP|FVEP|
|---|---|---|---|
|Layer|Blockchain consensus|On-chain application|Off-chain ecosystem|
|Enforcement|All nodes enforce|Parsers enforce|Voluntary adoption|
|Hard Fork Risk|Yes|Possible|None|
|Scope|Block/transaction rules|OP_RETURN data formats|Ecosystem standards|
|Change Frequency|Very rare|Moderate|Moderate|

### Design Principles

1. **Stability**: FBP changes are rare and deliberate. The blockchain consensus rules form the foundation of trust for the entire ecosystem. Unnecessary changes risk network splits and loss of confidence.

2. **Backward Compatibility**: FBP changes SHOULD be backward-compatible (soft forks) whenever possible. Hard forks MUST only be introduced when absolutely necessary and with broad community consensus.

3. **Simplicity**: FBP rules SHOULD be as simple as possible. Complexity in consensus rules increases the risk of implementation bugs and network splits.

4. **Decentralization**: FBP rules MUST NOT favor any particular participant, miner, or group. The rules apply equally to all nodes.

5. **Security**: FBP protocols MUST prioritize network security. Changes that weaken the security model require extraordinary justification.

## General Rules

### 1. Consensus Enforcement

Every FBP rule belongs to one of these layers:

|Layer|Documents|Effect|
|---|---|---|
|Consensus|FBP1 to FBP6, FBP10|Every full node MUST enforce these rules. A block that violates them MUST be rejected. There is no tolerance for non-compliance.|
|Chain selection|FBP7|Local decision of each node about valid blocks. It does not make a block invalid for the network.|
|Network|FBP8|Rules between peers. Violations affect the connection, not the validity of blocks.|
|Policy|FBP9|What a node relays and mines. It MUST NOT be applied to blocks.|

Consensus documents may contain text that is marked as advice, or as a property of the reference client. Such text is not a consensus rule.

The consensus rules for a block are those in force for its **network** and its **height**. Some rules test the height of the parent block. Each document states the activation of its rules, and [FBP6](FBP6V1_ChainParameters.md#activation-heights) lists them all. A rule MUST NOT be applied to blocks below its activation.

### 2. Fork Management

FBP changes that are not backward-compatible constitute a **hard fork** and MUST be activated at a specific block height agreed upon by the community. Backward-compatible changes (soft forks) SHOULD also use block height activation.

### 3. Versioning

FBP protocols evolve through versioning:
- The version number is incremented for each change. Refreshing the generated columns of the [FBP List](#fbp-list) is not a change of FBP0: its version number rises only when its own rules change.
- All previous versions remain documented for historical reference.
- Active nodes MUST implement the latest version of each FBP consensus protocol, and MUST still validate each block with the rules that were in force at its height.

### 4. Reference Client

The Freecash reference client implementation is the authoritative interpretation of FBP protocols. In case of ambiguity between the protocol document and the reference client, the reference client behavior prevails until the protocol document is updated.

The documents FBP1 to FBP10 of 2026-12-23 describe Freecash release 1.0.5 (commit `84e61d98e`) and the later changes up to commit `e3eb332ee`, which are not released yet. Where the two differ, the document says so.

### 5. Activation

FBP changes MUST specify:
- The activation block height.
- The minimum node version required.
- A transition period for nodes to upgrade.

### 6. RFC 2119 Keywords

The key words "MUST", "MUST NOT", "REQUIRED", "SHALL", "SHALL NOT", "SHOULD", "SHOULD NOT", "RECOMMENDED", "MAY", and "OPTIONAL" in FBP documents are to be interpreted as described in [RFC 2119](https://www.ietf.org/rfc/rfc2119.txt).

## Protocol Document Structure

Each FBP protocol document SHOULD follow this structure:

```
# FBP{sn}V{ver}_{Name}

## Contents
## Summary           - Identification table (Title, SN, Ver, Category, Status, Author, PID)
## Abstract           - 2-3 sentence description
## Motivation         - Why this change is needed
## Specification
   ### Parameters     - Network parameters and constants
   ### Validation     - Validation rules
   ### Activation     - Block height and transition plan
   ### Rules          - Numbered consensus rules
## Examples           - Illustrative examples
## Versioning         - Version history table
## Related Protocols
## Reference Implementation
```

### Summary Table Fields

|Field|Description|
|---|---|
|Title|Protocol name|
|Type|Fixed: "FBP"|
|SN|Serial number|
|Ver|Current version number|
|Category|Protocol category|
|Status|One of: Draft, Active, Deprecated, Replaced|
|Author|Author FID or name|
|Created|Creation date|
|PID|Protocol ID (txid of the on-chain publish transaction, if published)|

### Categories

|Category|Description|
|---|---|
|Foundation|Core blockchain rules (block structure, transaction format, consensus algorithm)|
|Mining|Mining rules (difficulty adjustment, block reward, halving)|
|Transaction|Transaction validation rules (script opcodes, size limits, fee policies)|
|Network|Network layer rules (peer discovery, message format, propagation)|

More categories can be added as needed.

## FBP List

`Ver`, `Status`, `PID` and `DID` are filled in by the release tool when the protocols are carved, and MUST NOT be edited by hand. `Status`, `PID` and `DID` are empty until the first publication. `Status` is the state of the protocol's record on chain: `active`, `stopped` or `closed`. A stopped or closed protocol stays in the list, because blocks made under its rules are still validated with them. The row of FBP0 has no PID or DID, because a file cannot contain its own hash.

|SN|Name|Ver|Status|Category|Description|PID|DID|
|---|---|---|---|---|---|---|---|
|0|FBP|1||Foundation|This document. Defines the general rules of FBP.|||
|1|[Block](FBP1V1_Block.md)|1||Foundation|Block and header format, validation rules, and UTXO set order.|||
|2|[Transaction](FBP2V1_Transaction.md)|1||Transaction|Transaction format, limits, lock times, and `OP_RETURN` rules.|||
|3|[Script](FBP3V1_Script.md)|1||Transaction|Script execution, Schnorr signatures, and signature hash.|||
|4|[ProofOfWork](FBP4V1_ProofOfWork.md)|1||Mining|Compact target, proof of work, and difficulty adjustment.|||
|5|[BlockReward](FBP5V1_BlockReward.md)|1||Mining|Miner subsidy, public fund, and coinbase maturity.|||
|6|[ChainParameters](FBP6V1_ChainParameters.md)|1||Foundation|Genesis blocks, activation heights, and address prefixes per network.|||
|7|[ChainSelection](FBP7V1_ChainSelection.md)|1||Foundation|Choice of the active chain, parking, and finalization.|||
|8|[Network](FBP8V1_Network.md)|1||Network|Peer-to-peer messages, synchronization, and limits.|||
|9|[MempoolPolicy](FBP9V1_MempoolPolicy.md)|1||Network|Relay and mining policy. Not consensus.|||
|10|[ExtraCoinbaseMaturity](FBP10V1_ExtraCoinbaseMaturity.md)|1||Mining|Scheduled soft fork: maturity for all coinbase outputs.|||
