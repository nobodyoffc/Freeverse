# FUDP4V1_Security

## Contents

[Summary](#summary)

[Abstract](#abstract)

[Motivation](#motivation)

[Encryption Model](#encryption-model)

[Handshake Security](#handshake-security)

[Session Epoch](#session-epoch)

[Replay Protection](#replay-protection)

[Sensitive Data Handling](#sensitive-data-handling)

[Security Considerations](#security-considerations)

[Related Protocols](#related-protocols)

[Reference Implementation](#reference-implementation)

---

## Summary

|Field|Content|
|---|---|
|Title|Security|
|Type|FUDP|
|SN|4|
|Ver|1|
|Status|Draft|
|Author|C_armX|
|Created|2026-03-28|
|PID|a32ead6b4d42ac6d7140c135b092f8c73b74d67f30afdb065824d44c1c16162c|

## Abstract

This document specifies the security mechanisms of the FUDP transport protocol. FUDP uses exclusively AsyTwoWay (asymmetric two-way) encryption based on ECDH key exchange with secp256k1 elliptic curve cryptography. There is no symmetric key negotiation phase in the handshake; all encrypted packets use ECDH-derived keys as specified by FTSP11 (Ecc256K1AesGcm256) and FTSP13 (HKDF). This document defines the encryption model, handshake security properties, session epoch management, and replay protection.

## Motivation

FUDP requires mandatory encryption for all data packets (see FUDP0, General Rule 4). The security model must satisfy several constraints:

1. **Identity-native cryptography.** Peers are identified by secp256k1 public keys. The encryption scheme must use these same keys directly rather than introducing a separate key infrastructure.

2. **Zero-round-trip encryption.** Once a peer's public key is known, encrypted packets can be sent immediately. The ECDH shared secret is derived deterministically from the two peers' key pairs, requiring no negotiation round-trips.

3. **Replay resistance.** UDP is inherently unordered and unreliable. An attacker who captures packets can replay them. The protocol must detect and reject replayed packets without relying on TCP-style sequence guarantees.

4. **Restart resilience.** Peers in a P2P network may restart at any time. The protocol must detect peer restarts and reset stale connection state to avoid protocol errors from mismatched state.

This document specifies how these requirements are met.

## Encryption Model

FUDP uses exclusively AsyTwoWay (asymmetric two-way) encryption based on ECDH key exchange with secp256k1 elliptic curve cryptography. There is NO symmetric key negotiation in the handshake. All encrypted packets use ECDH-derived keys.

### Cryptographic Profile

FUDP relies on FTSP11 (Ecc256K1AesGcm256) for all packet encryption:

1. **Key Exchange**: ECDH on secp256k1 curve.
2. **Key Derivation**: HKDF-SHA512 (per FTSP13) with info string `"hkdf"`.
   - Extract: HKDF-Extract(salt=IV, ikm=ecdhSharedSecret) using HMAC-SHA512.
   - Expand: HKDF-Expand(prk, info="hkdf", length=32) to produce a 32-byte AES key.
3. **Encryption**: AES-256-GCM with 12-byte random IV and 128-bit authentication tag.

### Identity Model

Each FUDP node is identified by its secp256k1 key pair:

- **Public Key**: 33-byte compressed secp256k1 public key (serves as node identity).
- **Private Key**: 32-byte scalar (never transmitted).
- **FID**: Freeverse Identity derived from the public key (for human-readable identification).

The public key doubles as both the encryption key and the node's identity. No separate identity certificates are needed.

### Encrypted Packet Structure

For DATA and ACK packets, the payload after the 21-byte header (as defined in FUDP1) is an encrypted bundle in CryptoDataByte format per FTSP11:

```
Encrypted Bundle (layout per FTSP30, cipher per FTSP11), in wire order:
  - Algorithm ID (6 bytes): a5acd7077805 = EccK1AesGcm256@No1_NrC7
  - Type (1 byte): 2 = AsyTwoWay
  - Public Key A (33 bytes, sender's compressed public key)
  - IV (12 bytes, random per packet)
  - Ciphertext (variable length, includes AES-GCM 128-bit auth tag)
```

The plaintext before encryption has the following layout:

```
Bytes 0-7:   Timestamp (64-bit big-endian, optional when HAS_TIMESTAMP flag is set)
Bytes 8-15:  Session Epoch (64-bit big-endian, optional when HAS_EPOCH flag is set)
Bytes N+:    Frames (concatenated frame data)
```

### Encryption Procedure

**Sender:**

1. Serialize frames into plaintext bytes.
2. Prepend optional timestamp/session-epoch fields according to header flags, then append frame bytes.
3. Encrypt the plaintext using FTSP11 with the sender's private key and the receiver's public key, binding the 21-byte packet header as AEAD AAD.
4. The resulting CryptoDataByte bundle becomes the packet payload.

**Receiver:**

1. Parse the 21-byte header to obtain the packet type and connection ID.
2. Decrypt the payload using FTSP11 with the receiver's private key and the sender's public key (extracted from the CryptoDataByte bundle).
3. Extract timestamp/session-epoch only when corresponding header flags are set, then parse frames from the remaining plaintext. If the frames cannot be parsed (for example an unknown frame type, FUDP1 [Versioning](FUDP1V1_CoreTransport.md#versioning)), drop the packet. It authenticated, so this MUST NOT be treated as a decrypt failure (§7).
4. Validate the timestamp and session epoch (see Replay Protection).
5. Process frames.

### Shared Secret Caching

Computing ECDH shared secrets is computationally expensive. Implementations SHOULD cache the ECDH shared secret per peer public key. Only the shared secret can be cached: the AES key is derived with the packet's IV as the HKDF salt, so it is different for every packet.

The cache MUST be bounded. A secret computed for a received packet SHOULD be cached only after that packet has authenticated: anyone can put any public key in a packet, and caching those would push out the secrets of real peers.

## Handshake Security

The handshake flow (as defined in FUDP1) exchanges public keys in plaintext:

1. Initiator sends CONTROL_HELLO (plaintext).
2. Responder sends CONTROL_PUBLIC_KEY containing their 33-byte compressed public key (plaintext).
3. Initiator sends first encrypted DATA packet using ECDH with the responder's public key.
4. Responder decrypts, learning the initiator's public key from the CryptoDataByte bundle.

### Public Key Response Rate Limiting

To prevent amplification attacks via PUBLIC_KEY responses, implementations SHOULD rate-limit public key responses per remote address:

- Maximum 3 responses per 2-second window per source address.

Implementations MAY use stricter limits.

### Security Properties of the Handshake

The plaintext HELLO/PUBLIC_KEY exchange is vulnerable to man-in-the-middle attacks at the network level. However:

- Once the first encrypted packet is sent, the ECDH shared secret binds both parties' identities cryptographically.
- An FID is derived from its public key. An initiator that knows the FID of the peer it wants MUST check that the key in the PUBLIC_KEY answer yields that FID, and MUST NOT encrypt to it or store it otherwise. The same goes for a key it has stored. Without this check, whoever answers the HELLO first receives everything meant for the peer.
- An initiator that knows only an address cannot check the key. Applications SHOULD then verify the FID through an out-of-band mechanism (e.g., blockchain-published identity records).
- A PUBLIC_KEY payload that is not a 33-byte compressed key (prefix `0x02` or `0x03`) MUST be ignored without ending the wait for the real answer.
- The CryptoDataByte bundle in every encrypted packet carries the sender's public key (`pubkeyA`), so the receiver can verify the peer's identity on every packet. The receiver's own public key is not carried; it is implied by which private key opens the packet.

An attacker who intercepts the HELLO/PUBLIC_KEY exchange and substitutes their own public key would need to maintain an active man-in-the-middle position for the entire connection, decrypting and re-encrypting every packet. Checking the key against the FID eliminates this attack.

## Session Epoch

Each node generates a random 64-bit Session Epoch value at startup. This value:

- Is included in encrypted packet plaintext while the peer has not yet confirmed the epoch. The Java reference implementation omits it after an ACK confirms receipt, using the header `HAS_EPOCH` flag to indicate presence.
- Changes only when the node restarts.
- Allows peers to detect that a node has restarted and reset stale connection state.

The Session Epoch MUST be generated using a cryptographically secure random number generator. The value `0` is reserved on the wire to mean "unknown or omitted" and SHOULD NOT be generated as a real session epoch.

**The epoch is a random value, not a counter, so implementations MUST NOT order two epochs or treat a later one as superseding an earlier one.** A connection records the peer's epoch once, on the first packet that carries one, and does not overwrite it; detecting a *change* is the replay window's job (step 3 below), and a change means restart, not progress. An implementation that assigns the epoch from every packet lets a delayed or reordered packet carrying the previous epoch replace the current one, after which the connection believes a restart it has already handled is still to come. On handling a restart, the connection clears its stored epoch so the next packet establishes the new one, and clears `epochConfirmed` so its own epoch is announced again — a restarted peer has forgotten that it ever acknowledged it, and without this it can never detect the local node's restart for the remainder of the connection.

### Restart Detection

When a receiver observes a change in the Session Epoch for an existing connection:

1. The old connection state (replay window, ACK tracking, retransmission state) MUST be reset.
2. The connection MAY be re-established or the old connection evicted.
3. Stale connections (different epoch AND idle for more than 30 seconds) SHOULD be evicted.

## Replay Protection

FUDP implements replay protection using a per-connection sliding window combined with timestamp validation.

**The check comes first.** An authentic packet can be captured and sent again by anyone, from any address, at any time. Receivers MUST therefore run this check directly after decryption and before the packet changes anything: before it creates, migrates, resets or closes a connection (FUDP1, [Path Migration](FUDP1V1_CoreTransport.md#path-migration)).

**What the window belongs to.** A window is identified by the sender's FID and the Connection ID in the packet header, not by the receiver's own connection object. It MUST outlive the connection: if it is dropped when a connection closes or is rebuilt, every packet captured within the timestamp tolerance is accepted again. It MAY be dropped once unused for longer than twice the timestamp tolerance (the Java reference keeps it 10 minutes).

### Parameters

|Parameter|Value|Description|
|---|---|---|
|Window Size|65,536|Number of packet numbers tracked in the sliding window|
|Timestamp Tolerance|+/- 60 seconds (default)|Maximum clock skew allowed between peers|

### Packets Without a Timestamp

Senders MUST put a timestamp in every encrypted packet. Implementations before 2026-12-23 left it out of packets with only ACK frames. The age of such a packet is unknown, so a receiver:

- MUST drop it if it carries anything but ACK and PADDING frames;
- otherwise checks it against the window of its sender and Connection ID, if there is one, and MUST NOT create a window for it;
- if there is no window, MAY process it as an ACK on an existing connection of that peer at that address, but MUST NOT create, bind, migrate, reset or close a connection because of it.

### Replay Check Algorithm

The following pseudocode defines the replay check procedure. Implementations MUST implement equivalent logic.

**An omitted session epoch is not a change.** The epoch rides in the packet plaintext only until the peer has seen it acknowledged (see [Session Epoch](#session-epoch)); after that the `HAS_EPOCH` flag is cleared to save eight bytes per packet. A packet without the flag is therefore *not* a peer declaring epoch zero — zero means "unknown or omitted". Comparing a literal zero with the stored epoch would report PEER_RESTART, and reset the window, on every packet once the flag goes away: replay protection would be off for the rest of the connection while looking like normal operation. The window's own epoch is set once and not overwritten: see [Session Epoch](#session-epoch).

```
function checkAndRecord(senderFid, connectionId, packetNumber, timestamp, sessionEpoch):
    // Step 1: Validate timestamp
    //
    // Compute the skew without trapping or wrapping: `timestamp` is an
    // attacker-shaped field, and both the subtraction and abs() of its
    // result are undefined at the edges of a signed 64-bit range
    // (abs(INT64_MIN) has no representation). A difference that cannot
    // be represented is further out of tolerance than any tolerance
    // permits.
    if abs(timestamp - currentTime()) > TIMESTAMP_TOLERANCE:
        return INVALID_TIMESTAMP

    // Step 2: Get or create window for this connection
    window = getOrCreateWindow(senderFid, connectionId)

    // Step 3: Check for peer restart (session epoch change)
    // (0 = omitted: nothing to compare)
    if sessionEpoch != 0 AND window.sessionEpoch != 0 AND sessionEpoch != window.sessionEpoch:
        window.reset()
        window.sessionEpoch = sessionEpoch
        window.record(packetNumber)
        return PEER_RESTART

    // Step 4: Initialize session epoch on first packet
    if window.sessionEpoch == 0:
        window.sessionEpoch = sessionEpoch

    // Step 5: Sliding window check
    return window.checkAndRecord(packetNumber)
```

### Sliding Window Algorithm

```
function checkAndRecord(packetNumber):
    if packetNumber < 0:
        return DUPLICATE

    // First packet
    if highestPacketNumber < 0:
        highestPacketNumber = packetNumber
        mark(packetNumber)
        return OK

    // Packet too old (before window)
    if packetNumber <= highestPacketNumber - WINDOW_SIZE:
        return DUPLICATE

    // Packet within current window
    if packetNumber <= highestPacketNumber:
        if isMarked(packetNumber):
            return DUPLICATE
        mark(packetNumber)
        return OK

    // New highest -- move window forward
    if packetNumber - highestPacketNumber >= WINDOW_SIZE:
        clearAll()
    else:
        for n in highestPacketNumber + 1 .. packetNumber - 1:
            unmark(n)
    highestPacketNumber = packetNumber
    mark(packetNumber)
    return OK
```

The sliding window SHOULD be a circular bitmap of WINDOW_SIZE bits, in which packet number `n` has bit `n mod WINDOW_SIZE`. Moving it forward then touches only the numbers skipped. Shifting the whole bitmap instead costs WINDOW_SIZE steps on every packet that arrives in order: 74 µs a packet in the Java reference before 2026-12-23, against 0.3 µs now.

### Check Results

|Result|Meaning|
|---|---|
|OK|Packet is valid and has not been seen before|
|DUPLICATE|Packet number already seen or falls before the window|
|INVALID_TIMESTAMP|Timestamp outside the tolerance window|
|PEER_RESTART|Session epoch changed; the replay window was reset|

### Handling of Results

- **OK**: Process the packet normally.
- **DUPLICATE**: Drop the packet silently. Implementations MUST NOT send any response to duplicate packets, including an ACK.

  This is safe because a packet number is never reused: every send allocates a fresh one (FUDP3, §4.3, "Retransmitted packets carry new packet numbers. The original packet number is permanently retired and MUST NOT be reused"), so a repeated packet number is never the peer retrying something whose ACK was lost. It is a duplicated datagram or a replay, and the peer's loss recovery neither expects nor needs an answer to it.

  Acknowledging one is actively harmful: it feeds an attacker-chosen packet number into the ACK generator, whose retention bookkeeping (FUDP3, §2.1) is keyed on when each number was first received. An implementation that refreshes that timestamp on a duplicate can have its retention pruning stalled indefinitely by a peer replaying a single old packet.
- **INVALID_TIMESTAMP**: Drop the packet. Implementations MUST NOT close the connection on this result.

  An out-of-tolerance timestamp is not evidence of a misbehaving peer, because the attacker chooses when the packet arrives. Any observer who can capture one genuine data packet holds a valid, correctly-signed packet forever; once the tolerance window has elapsed, replaying it fails this check by arithmetic alone. If that tears the connection down, one captured packet becomes an unlimited remote connection-reset primitive against any connection the attacker can observe, requiring no key material and no ability to forge anything.

  Note also that this check runs *before* the sliding-window check, so a replayed packet that the window would otherwise have caught as a DUPLICATE never reaches that branch. Dropping here is therefore the only outcome that leaves the connection's other protections in play.

  Earlier revisions of this document recorded the reference implementations as sending a CONNECTION_CLOSE with `INTERNAL_ERROR` and removing the connection, and permitted other implementations to "drop silently if they prefer not to reveal timestamp-validation policy". That framing treated the choice as a matter of information disclosure; it is not. See the revision history.
- **PEER_RESTART**: Process the packet normally. The connection state has been reset. Implementations SHOULD log the peer restart event.

## Sensitive Data Handling

Implementations MUST:

- Clear private keys from memory when no longer needed.
- Clear derived AES keys after use, and not keep ECDH shared secrets longer than the bounded cache needs them.
- Never log or persist private key material.
- Never log or persist ECDH shared secrets or derived AES keys.

Implementations SHOULD use secure memory allocation (e.g., non-swappable pages) for private key material where the platform supports it.

## Security Considerations

### 1. Forward Secrecy

FUDP does NOT provide forward secrecy. The same ECDH key pair is used for all connections. Compromise of the private key allows decryption of all past and future traffic encrypted with that key pair.

Applications that require forward secrecy MUST implement ephemeral key exchange at a higher layer or rotate their FUDP identity keys periodically.

### 2. Identity Binding

The peer's public key in the CryptoDataByte bundle provides identity binding on every encrypted packet. An attacker cannot inject packets into an existing connection without possessing the private key corresponding to the sender's public key embedded in the bundle. Tampering with the public key field in the bundle will cause decryption failure due to ECDH key mismatch.

### 3. Replay Protection

The sliding window and timestamp check prevent replay attacks within the tolerance window. The default 60-second tolerance balances replay resistance and practical clock drift.

Implementations MAY tune tolerance within a bounded safe range (implementation-constrained).

### 4. Session Epoch

The session epoch mechanism detects peer restarts to prevent stale connection state from causing protocol errors. Without this mechanism, a restarted peer would reset its packet number counter while the remote peer's replay window still expects higher packet numbers, causing all packets to be rejected as duplicates.

### 5. No Key Rotation

FUDP v1 has no key rotation. Every packet has its own AES key, but all of them derive from the one ECDH shared secret of the two identity keys, which does not change between connections either. Only new identity keys change it.

### 6. Amplification Attack Mitigation

The PUBLIC_KEY response rate limit (3 responses per 2-second window per source address) prevents attackers from using FUDP responders as amplifiers. Since CONTROL_HELLO is small and CONTROL_PUBLIC_KEY is larger (contains a 33-byte public key), an attacker could otherwise spoof source addresses to direct amplified responses at victims.

### 7. Denial of Service

An attacker can send a high volume of packets with invalid encryption to force a node to perform ECDH computations. Shared secret caching mitigates this for known peers. For unknown senders nothing does by itself: a DATA packet needs no HELLO before it, so each one from a new public key costs an ECDH computation. Additional DDoS defense mechanisms are specified in FUDP5.
The reference implementation therefore applies a per-source decrypt-failure rate limiter, temporarily dropping packets from abusive sources before decryption to cap CPU burn during attack bursts. Only packets that fail authentication count.

The limiter MUST NOT apply to packets that carry the public key of a peer whose shared secret is cached, neither to drop them nor to count them. They cost no ECDH, and a source address can be spoofed or shared: when the limiter covered them, 20 junk packets a second sent in the name of a peer's address delayed that peer, and 100 a second blocked it.
 A packet that decrypts correctly but whose frames cannot be parsed comes from a genuine peer, typically one using a frame type the receiver does not know; counting it let a legitimate peer shut its own connection off, since after five in a row the limiter dropped everything from that address. Such a packet MUST instead be dropped alone, and it resets the source's failure count like any other successful decrypt.

## Related Protocols

|Protocol|Relationship|
|---|---|
|FTSP11 (Ecc256K1AesGcm256)|Defines the ECDH key agreement and AES-256-GCM encryption procedure used for all packet encryption.|
|FTSP13 (HKDF)|Defines the HKDF-SHA512 key derivation function used to derive AES keys from ECDH shared secrets.|
|FUDP0 (FUDP)|Foundational rules for the FUDP protocol series, including the mandatory encryption requirement.|
|FUDP1 (Core Transport)|Defines the packet header format, frame types, connection lifecycle, and handshake flow that this document secures.|
|FUDP3 (Loss & Congestion)|Defines ACK processing and packet number assignment that the replay protection mechanism operates on.|
|FUDP5 (DDoS Defense)|Defines additional defense mechanisms (proof-of-work, IP verification) that complement the security measures in this document.|

## Versioning

|Ver|Date|Changes|
|---|---|---|
|1|2026-03-28|Initial draft.|
|1 (rev)|2026-09-22|[Encryption Procedure](#encryption-procedure) receiver step 3 and [Denial of Service](#7-denial-of-service): a packet that authenticates but cannot be parsed is dropped alone and MUST NOT count toward the decrypt-failure limiter, which previously let an unknown frame type from a genuine peer black-hole that peer's address.|
|1 (rev)|2026-09-18|Corrections from a cross-implementation audit (Swift/FC-Mac against FC-JDK and FC-AJDK), in each case resolved against the reference implementations rather than in their favour: (1) [Replay Protection](#handling-of-results) — INVALID_TIMESTAMP MUST NOT close the connection. Both references sent a CONNECTION_CLOSE, which turns a single captured packet into an unlimited remote connection-reset primitive, since the attacker chooses when to replay it and the tolerance elapses on its own. The previous text framed the choice as timestamp-policy disclosure, which it is not. (2) [Replay Protection](#handling-of-results) — DUPLICATE MUST NOT be answered, upgraded from SHOULD NOT, with the reason recorded: packet numbers are never reused (FUDP3 §4.3), so a repeated number is never a retransmission needing an ACK, and answering one lets a peer replaying a single old packet stall the ACK generator's retention pruning indefinitely. Both references answered duplicates. (3) [Replay Check Algorithm](#replay-check-algorithm) — documented the epoch fallback the pseudocode omitted: a packet whose HAS_EPOCH flag is clear means the established epoch, not zero, and implementing the pseudocode literally resets the replay window on every packet once the peer stops sending its epoch, silently disabling replay protection. Both references have this fallback; no revision of this document had described it. (4) [Session Epoch](#session-epoch) — stated that the epoch is random and MUST NOT be ordered or overwritten, and that a handled restart clears both the stored peer epoch and `epochConfirmed`.|
|1 (rev)|2026-12-23|From a code and protocol review. (1) [Replay Protection](#replay-protection): the check MUST come before the packet has any effect; the window is identified by sender and Connection ID and outlives the connection; ACK-only packets without a timestamp are restricted, and senders MUST now stamp every packet; an omitted epoch is handled inside the check; the window is a circular bitmap. (2) [Handshake](#security-properties-of-the-handshake): a discovered key MUST match the FID. (3) [Denial of Service](#7-denial-of-service): the decrypt-failure limiter MUST NOT affect peers whose secret is cached. (4) [Shared Secret Caching](#shared-secret-caching) and key rotation: the AES key differs per packet, so only the ECDH secret can be cached.|

## Reference Implementation

The reference implementation is in Java (FC-JDK), located in the `fudp` package:

- `fudp/security/ReplayProtection.java` -- Sliding window replay protection.
- `fudp/connection/ConnectionContext.java` -- Session epoch management and connection security state.
- `fudp/handler/MessageHandler.java` -- Encryption and decryption of packet payloads.
- `fudp/node/FudpNode.java` -- Handshake flow and public key exchange.

The FC-JDK implementation is authoritative for resolving *ambiguities* in this specification — questions this document leaves open, or leaves to the implementer.

It is not authoritative where it **conflicts** with a requirement stated here. A conflict is a bug in one of the two, and which one is settled by argument, not by precedence: the 2026-09-18 revision above records three cases where the reference implementations were found to be wrong and this document right, and one where this document was silently incomplete and only the implementations were correct. A reader who finds a disagreement should expect either outcome and raise it rather than assume the code is the answer.
