# FIMP6V1_Game

|Field|Content|
|---|---|
|Title|Game|
|Type|FIMP|
|SN|6|
|Ver|1|
|Status|Draft|
|Author|C_armX|
|Created|2026-12-25|
|Updated|2026-12-26|
|PID||

## Contents

- [Abstract](#abstract)
- [1. Overview](#1-overview)
- [2. The GAME Content Type](#2-the-game-content-type)
  - [2.1. Envelope](#21-envelope)
  - [2.2. Content](#22-content)
  - [2.3. Operations](#23-operations)
  - [2.4. Strict Reading](#24-strict-reading)
  - [2.5. Unknown Games and Versions](#25-unknown-games-and-versions)
- [3. Order and Time](#3-order-and-time)
- [4. The Life of a Game](#4-the-life-of-a-game)
  - [4.1. Starting](#41-starting)
  - [4.2. Moves](#42-moves)
  - [4.3. The Clock](#43-the-clock)
  - [4.4. Ending](#44-ending)
  - [4.5. Support](#45-support)
  - [4.6. Rematch](#46-rematch)
  - [4.7. Draw Offers](#47-draw-offers)
- [5. Gomoku](#5-gomoku)
- [6. Chess](#6-chess)
- [7. Xiangqi](#7-xiangqi)
- [8. Go](#8-go)
- [9. DOCK Use](#9-dock-use)
- [10. Client Behaviour](#10-client-behaviour)
- [11. Test Vectors](#11-test-vectors)
- [12. Security Considerations](#12-security-considerations)
- [13. Versioning](#13-versioning)
- [14. Related Protocols](#14-related-protocols)

---

## Abstract

FIMP6V1 defines small turn-based games played in a Square (FIMP3) or a Room (FIMP2). Two members play; every other member can watch, chat and show support for a side. A game is a series of signed FIMP messages of the content type `GAME`, stored on that chat's DOCK. There is no game server and no transaction: each client replays the same messages in the DOCK's order and reaches the same state. Version 1 defines four games: Gomoku, Chess, Xiangqi and Go, the last on two sizes of board.

## 1. Overview

- **Two kinds of chat.** A Square's games are public: its messages are signed but not encrypted, and anyone who holds them can verify a game. A Room's games are sealed with its symkey, for its members only. **The chat** below means the Square or Room a game is played in. Games are not defined for Teams or P2P.
- **Replayed, not reported.** No message says who won. A client takes a chat's `GAME` messages, orders them (§3) and applies the rules of §4 and of the game (§5-§8). A message that breaks a rule is ignored.
- **Ordered by the DOCK.** "First", "late" and "in time" are decided by when the chat's DOCK stored a message, never by the sender's `timestamp`.
- **Nothing at stake.** The protocol has no bets, points, prizes or rankings. Its trust in the DOCK's clock (§12) is acceptable only because of that.

The key words "MUST", "MUST NOT", "REQUIRED", "SHALL", "SHALL NOT", "SHOULD", "SHOULD NOT", "RECOMMENDED", "MAY", and "OPTIONAL" in this document are to be interpreted as described in RFC 2119.

## 2. The GAME Content Type

### 2.1. Envelope

`GAME` is ContentType ordinal **22**, appended after `CALL` (FIMP0). A `GAME` message is an ordinary message of its chat, signed by its author like every FIMP message:

|Chat|`type`|`targetId`|Body|
|---|---|---|---|
|Square|`SQUARE`|the `squareId`|not sealed (FIMP3 §4.1)|
|Room|`ROOM`|the `roomId`|sealed under the current symkey, with `symkeyVersion` (FIMP2 §4.1)|

It MUST NOT be sent with any other `type`. A receiver MUST ignore a Room's `GAME` message whose body is not sealed.

- Before a `GAME` message is applied it MUST pass the receive checks of FIMP0V3 §Message Signing and the membership check of its chat: FIMP3 §8.2 for a Square, FIMP2 §8.4 for a Room. **Sender** below means the verified sender.
- `EDIT` and `DELETE` never apply to a `GAME` message. It gets no `RECEIPT`.
- `GAME` messages are not chat rows. A client shows one card per game and updates it in place.
- A client that does not know ordinal 22 SHOULD drop such a message quietly rather than show its JSON.

### 2.2. Content

`content` is a JSON object. Every `GAME` message has these fields:

|Field|Type|Meaning|
|---|---|---|
|`game`|string|The game. `"gomoku"`, `"chess"`, `"xiangqi"`, `"go9"` or `"go19"`.|
|`v`|integer|Version of that game's rules: `1`.|
|`op`|string|The operation, §2.3.|
|`gameId`|string|`<challenger FID>.<16 lowercase hex digits>`; the digits are 8 random bytes.|

### 2.3. Operations

|`op`|Sent by|Extra fields|Meaning|
|---|---|---|---|
|`CHALLENGE`|any member|`clock`: `LIVE` or `SLOW`; `to`?: a FID; `first`?: `ACCEPTER` (default) or `CHALLENGER`|Opens a game. With `to`, only that FID can accept. `first` says who moves first.|
|`CANCEL`|the challenger|--|Withdraws a challenge nobody has accepted.|
|`ACCEPT`|another member|--|Starts the game.|
|`MOVE`|the player to move|`moves`: string|The **whole** move list, ending with the new move.|
|`RESIGN`|either player|--|The other player wins.|
|`DRAW`|either player|`n`: integer, the number of moves played so far|Offers a draw, or agrees to the one offered (§4.7).|
|`DECLINE`|the player offered a draw|`n`: integer, the number of moves played so far|Turns the offer down (§4.7).|
|`MARK`|in Go, the player to move|`n`: integer, the number of moves played so far; `dead`: string, points|Says which stones are dead (§8.2).|
|`AGREE`|in Go, the other player|`n`: integer, the number of moves played so far|Accepts the marking and ends the game (§8.2).|
|`DISPUTE`|in Go, the other player|`n`: integer, the number of moves played so far|Refuses the marking (§8.2).|
|`CLAIM`|the player waiting|`n`: integer, the number of moves played so far|Wins because the other player ran out of time.|
|`SUPPORT`|a member who is not playing|`side`: `FIRST` or `SECOND`|Shows support for a side.|

**The first player** is the one who moves first: black in Gomoku and Go, white in Chess, red in Xiangqi. The other is the second.

For example:

```json
{"game":"gomoku","v":1,"op":"MOVE","gameId":"FEk41Kqjar45fLDriztUDTUkdki7mmcjWK.00000000000000a1","moves":"hhihhi"}
```

Each `MOVE` carries the whole list so that a lost or late message is repaired by the next one.

### 2.4. Strict Reading

Every client MUST accept and refuse exactly the same content, or a hostile member could show different games to different clients. JSON libraries disagree about input that is slightly wrong, so a receiver MUST ignore a message whose content:

1. is longer than 4096 bytes of UTF-8, or is not valid JSON;
2. does not begin with `{` and end with `}`, with nothing outside them;
3. holds a control character (below `0x20`) or a backslash anywhere, so the only whitespace between tokens is the space;
4. has a trailing comma;
5. uses the same field name twice anywhere, even in different objects;
6. is nested more than 8 levels deep, counting the outer object;
7. holds a number that is not a whole number from 0, written without a leading zero, sign, fraction or exponent, in at most 15 digits;
8. lacks a field of §2.2, or has a `gameId` that does not match `[1-9A-HJ-NP-Za-km-z]{1,64}\.[0-9a-f]{16}`;
9. has an `op` not listed in §2.3.

For a known `game` and `v`, it MUST also ignore a message:

10. in which any field of §2.3 has the wrong type, even one its `op` does not use;
11. that lacks a required field of its `op`, or gives one of its `op`'s fields a value not listed;
12. that is a `CHALLENGE` whose `to` is the challenger;
13. that is a `MOVE` whose `moves` is not a legal list for the game (§5-§8), or a `CLAIM`, `DRAW`, `DECLINE`, `MARK`, `AGREE` or `DISPUTE` whose `n` is more than the game's longest list;
14. that is a `MARK`, `AGREE` or `DISPUTE` for a game other than Go, or a `MARK` whose `dead` is not a list of points as §8.2 defines.

A field that is JSON `null` counts as absent, and so does an empty `to`. Unknown fields are ignored.

### 2.5. Unknown Games and Versions

A `CHALLENGE` that passes rules 1-9 but names a `game` or `v` the client does not know SHOULD be shown as a card saying that a newer client is needed. Other messages of such a game are ignored.

A later game, or a later version of one, MUST therefore keep the fields of §2.2, the operation name `CHALLENGE` and the reading rules 1-9.

## 3. Order and Time

FAPI13 DOCK stamps each item with a `createTime` when it stores it, including an item forwarded from another DOCK. The items of one chat are ordered by **`(createTime, id)`**, ascending, where `id` is the `DockItem.id`. "First", "before", "after" and "time" in this document refer to that order and to `createTime`.

- A `GAME` message MUST count only when fetched from the chat's own DOCK (`home`, FIMP3 §2 or FIMP2 §2.1). A Room without a DOCK in its `home` has no games. While a client does not yet know the chat's DOCK, it MUST keep the item and judge it later, not drop it. A copy that arrives any other way MUST be dropped **before** its `(senderId, id)` is remembered for de-duplication, or the real one would be dropped as a replay.
- If a message is stored more than once, its earliest item counts.
- `createTime` is kept with the message as a local field. It is not part of the envelope.
- The `dock.put` response carries no `createTime`. A sender learns the time of its own message by fetching it back, so it MUST NOT skip its own `GAME` messages when fetching, and SHOULD show a move as "sending" until then.

**Held messages.** In a Room, the symkey or the member list may reach a client after the messages that need it. A client SHOULD keep a `GAME` message that it cannot open, or whose sender its copy of the Room does not name, together with its `DockItem.id` and `createTime`, and take it in when the key arrives or the owner's `ROOM_INFO` names the sender. It then counts at its own `createTime`. A client MUST limit what it holds, since the DOCK does not check membership; 128 messages for one sender, 512 for one Room and 30 days are RECOMMENDED.

## 4. The Life of a Game

### 4.1. Starting

1. A message whose `game` is not that of the `CHALLENGE` that opened its `gameId` MUST be ignored. A `CHALLENGE` MUST be ignored unless its `gameId` begins with its sender's FID, and if that `gameId` is already used.
2. A challenge lapses when it has not been accepted within **10 minutes** (`LIVE`) or **24 hours** (`SLOW`) of its own time.
3. A FID has one open challenge in a chat. A newer `CHALLENGE` from it, even for a game the client does not know, replaces the open one. Games already started are not affected.
4. The first valid `ACCEPT` or `CANCEL` decides. The challenger cannot accept, and with `to` nobody but that FID can.
5. On `ACCEPT`, the accepter becomes the first player, or the challenger does if `first` was `CHALLENGER`.

### 4.2. Moves

1. A `MOVE` counts only while the game is being played, and only from the player whose turn its **last** move is.
2. Its list MUST begin with every move already accepted and be longer. The first valid message for a move number stands.
3. **A move counts only once the player who made it has signed it.** A list that adds exactly one move is accepted. A list that is further ahead is *held*: it is accepted when the other player has signed the same list without its last move, whichever of the two arrives first. Otherwise a player could sign a list with moves invented for the opponent.
4. After each `MOVE`, a client accepts every held list that can now be accepted, the shortest first. The time of a position is the time of the item that completed it.
5. A client MUST hold the **8** newest lists of each player that are still ahead of the position, and drop older ones.

The last `MOVE` of each player together prove every move of the game, even after earlier items have expired. `CHALLENGE` and `ACCEPT` are still needed to know who played.

### 4.3. The Clock

1. A player has **2 minutes** (`LIVE`) or **24 hours** (`SLOW`) for each move, counted from the time of the previous position, or of the `ACCEPT` for the first move.
2. Running out of time does not end a game by itself. A late move counts if it is stored before a valid `CLAIM`.
3. A `CLAIM` is valid if its sender is the player who is waiting, its `n` equals the number of moves accepted so far, and it is stored after the time ran out. Any other claim is ignored.
4. A game with no accepted move, marking (§8.2), resignation or claim for **7 days** is abandoned and has no winner. Later messages for it are ignored.

A client cannot read the DOCK's clock directly. It SHOULD estimate it from the items it fetches -- each was stored before it arrived, and the client's own were stored after it sent them -- and SHOULD offer to claim only some seconds after the deadline by that estimate.

### 4.4. Ending

A game ends by the first of: a win or a draw on the board, which each client works out for itself; a draw both players agreed to (§4.7); a count both agreed to in Go (§8.2); a `RESIGN` from either player; a valid `CLAIM`. Nothing after that changes the game, its supporters included.

### 4.5. Support

1. Any member except the two players MAY support a side, from the `ACCEPT` until the game ends.
2. A supporter's latest choice counts, and each FID counts once. CD, weight and reputation make no difference.
3. Support earns nothing. Clients MUST NOT attach a reward or a ranking to it.

### 4.6. Rematch

A rematch is a new `CHALLENGE`, with a new `gameId`, `to` set to the opponent, and `first` set so that the loser moves first. After a draw the sides swap.

### 4.7. Draw Offers

1. A `DRAW` counts while the game is being played, from either player, if its `n` equals the number of moves accepted so far. It then stands as that player's offer.
2. An offer ends when a move of the **other** player is accepted. The player's own move does not end it. When one `MOVE` brings several moves at once, every offer ends.
3. When both players' offers stand, the game ends in a draw.
4. A `DECLINE` counts while the other player's offer stands, whoever's turn it is, if its `n` equals the number of moves accepted so far. It ends that offer. Until another move is accepted, a further `DRAW` from the player declined is ignored, unless it agrees to an offer of the other player's.
5. Neither a `DRAW` nor a `DECLINE` changes the clock or puts off abandonment.
6. Go has no draw offers: a `DRAW` in it is ignored.

## 5. Gomoku

`game = "gomoku"`, `v = 1`.

- The board is 15 × 15. The first player has black, and the players take turns.
- `moves` has two letters per move, column then row, each `a` to `o`. `"hhihhi"` is three moves. The longest list is 225 moves, 450 bytes.
- **Five or more** stones of one colour in an unbroken line -- across, down or diagonal -- win. There are no forbidden moves.
- The **winning line**, which clients highlight, is every stone of that unbroken line, listed from its leftmost point, or from its top point when it runs down a column. If the last move completes more than one line, the first in this order is taken: across, down a column, diagonal with column and row both rising, diagonal with the column rising and the row falling. Column `a` is leftmost and row `a` is at the top.
- A full board without a win is a draw.
- A list is **legal** if it has at least one move, every point is on the board and used once, and nobody had won before its last move.

## 6. Chess

`game = "chess"`, `v = 1`. The first player has white. The pieces, their moves, check, castling, taking a pawn in passing and promotion are those of the FIDE Laws of Chess.

- A move in `moves` is the square left and the square reached, each a file `a` to `h` and a rank `1` to `8`. Castling is the king's step of two squares: `e1g1`. A pawn reaching the last rank MUST add what it becomes, `Q`, `R`, `B` or `N`: `"e7e8Q"`. The letter is upper case, so it cannot be taken for a file.
- **Checkmate** wins.
- The game is a **draw**, without anyone claiming it, when:
  1. the player to move has no legal move and is not in check;
  2. the board holds, besides the kings, nothing; or one knight; or only bishops that all stand on squares of one colour;
  3. the position has occurred for the third time. Positions are the same if the same pieces stand on the same squares, the same player is to move, the castling rights are the same, and the same pawn, or none, can be taken in passing by a legal move;
  4. 100 moves in a row, counting both players', had no capture and no pawn move;
  5. the list has 800 moves.

If several ends apply after one move, the first counts, in the order: checkmate, then 1 to 5. A list is **legal** if it has at least one move, every move is legal, and the game had not ended on the board before its last move. The longest list is 800 moves.

## 7. Xiangqi

`game = "xiangqi"`, `v = 1`. The first player has red.

- A move in `moves` is the square left and the square reached, each a file `a` to `i` from Red's left and a rank `0` to `9` from Red's side: `"h2e2"`. The river lies between ranks 4 and 5.
- **General:** one step along a line within its palace. The two generals MUST NOT stand on one file with nothing between them.
- **Advisor:** one step diagonally within its palace. **Elephant:** two steps diagonally, not over a piece, and not across the river.
- **Horse:** one step along a line, then one diagonally outwards; a piece on the first step's point blocks it. **Chariot:** any distance along a line.
- **Cannon:** moves like the chariot, but captures only by jumping exactly one piece.
- **Soldier:** one step forward; once across the river also one step sideways. Never backwards.
- A move MUST NOT leave one's own general in check.
- A player who has **no legal move** loses, in check or not.
- The game also ends on the board when:
  1. neither player has a chariot, horse, cannon or soldier: a draw;
  2. a position, the same pieces on the same points with the same player to move, has occurred for the third time. If exactly one player gave check with every one of their moves since its first occurrence, that player **loses**. Otherwise it is a draw. Chasing without end is not told apart from other repetition;
  3. 120 moves in a row, counting both players', had no capture: a draw;
  4. the list has 800 moves: a draw.

If several ends apply after one move, the first counts, in the order: no legal move, then 1 to 4. A list is **legal** as in §6, and the longest is 800 moves.

## 8. Go

`game = "go9"` on a board of 9 × 9, `game = "go19"` on 19 × 19, `v = 1`. The rules are the same. The first player has black.

### 8.1. Play

- `moves` has two letters per move, column then row, each from `a`; column `a` is leftmost and row `a` is at the top. **`tt` is a pass**, on either board, and is always allowed.
- A **chain** is a stone with all stones of its colour connected to it along the lines. Its **liberties** are the empty points beside it.
- A stone is put on an empty point. Chains of the opponent left without a liberty are then taken off. After that, the chain of the new stone MUST have a liberty.
- The board after a stone MUST NOT be the same as after any earlier move, or as the empty board at the start, whoever was to move.
- A **pause** is two passes in a row. A pass belongs to one pause only: after a pause, two more passes make the next one.
- The **second pause** ends the game on the board. It is counted (§8.3) with every stone alive.
- A list of 800 moves that does not end the game so is a draw. A list is **legal** as in §6, and the longest is 800 moves.

### 8.2. Marking the Dead Stones

These apply only while the list ends with the **first** pause, and only to messages whose `n` equals the number of moves accepted so far.

1. The player to move MAY send a `MARK`. `dead` lists the points of the stones that player takes for dead, ordered by row, then by column, each once; `""` means none. It MUST be ignored if it names an empty point or only a part of a chain, or if there has been a `MARK` in this position already.
2. While the marking stands, the **other** player is waited for. That player may send `AGREE`, which ends the game with the count of §8.3, or `DISPUTE`, after which the marker is to move again and nobody can mark in this position.
3. The time of a `MARK` or `DISPUTE` starts the clock of §4.3 again. For a `CLAIM`, the player waiting is the one who is not waited for.
4. The player to move MAY make a move instead of marking, or after a `DISPUTE`; a `MOVE` that is accepted ends the marking.

No player can hold up the end this way. One who disagrees plays on and takes the stones in question, which costs no points when counting by area, and the next pause ends the game.

### 8.3. The Count

The dead stones are taken off. Each player has one point for every stone of theirs on the board, and for every empty point from which only stones of theirs can be reached along empty points. The second player has 7.5 points more. The player with more points wins.

## 9. DOCK Use

`GAME` messages are posted and fetched as FIMP3 §6 and FIMP2 §6 define: `recipients` holds the `squareId` or `roomId`, `dataType = "IM"`, on the chat's advertised DOCK. A sender MUST NOT fall back to its own DOCK when the chat's cannot be resolved, as the message would never count. Each operation is one paid `dock.put`, almost always of under 1 KB, paid by its sender.

A `SLOW` game can outlast the default storage of 7 days, and without its `CHALLENGE` and `ACCEPT` it cannot be shown. For those two messages of a `SLOW` game, a client SHOULD ask for 30 days (`maxDays`) if the DOCK allows it.

## 10. Client Behaviour

- **Notifications.** A client SHOULD notify members only of a new `CHALLENGE`, and the two players when it becomes their turn.
- **Published keys.** A client SHOULD NOT offer play or support to an FID whose private key is public, since anyone can sign as it.
- **Older clients** drop `GAME` silently. While they are common, a client MAY post, with each `CHALLENGE`, a `TEXT` whose `threadId` is the `gameId`, asking readers to update. A client that knows `GAME` hides a `TEXT` whose `threadId` is a valid `gameId`.

## 11. Test Vectors

`gameVectors.json` holds 152 cases, each a set of items and the games they must give: wins in every direction, six in a row, a full board, two accepts, conflicting moves, gaps, replays, late moves, early claims, changed support, draw offers and their refusal, marking in Go, a forged `gameId` and malformed content. `gameRules.json` tests the rules of Chess and Xiangqi: how many sequences of legal moves 18 known positions have, and 58 whole games with their ends. For Go it holds 17 whole games made with another implementation: every legal move, the last board, and the count. FC-AJDK (Java) checks both files; FCDomain (Swift) checks them as they were before Go. An implementation MUST reproduce every case.

## 12. Security Considerations

1. **Forged moves.** Every move is signed by the player who made it (§4.2), and nobody can open a game in another FID's name (§4.1).
2. **The DOCK operator** can delay, drop or reorder messages, or misstate `createTime`, and so decide who accepted first or who ran out of time. It cannot forge a move. Applications MUST NOT attach value to a result on the strength of this protocol alone.
3. **Diverging clients.** Two clients that read content differently would show different games. §2.4 exists to prevent that; an implementation MUST NOT relax it.
4. **Removed members.** Each client applies the Room member list it holds when it takes a message in. A message sent just as its author is removed may therefore count for one client and not another.
5. **Replay.** Anyone can store a signed message again. Only its earliest item counts (§3).
6. **Flooding.** Storing a message costs its sender, non-members' messages are discarded, content is limited to 4096 bytes, and held lists are limited to 8 for each player.
7. **Collusion.** One person may own both players' FIDs. The protocol cannot detect it, which is another reason for having no reward.
8. **Privacy.** A game in a Square is public: who plays whom, when, and who supports whom. A Room's moves are readable by its members only, but its DOCK sees that `GAME` messages are sent, by whom and when. The `TEXT` of §10 also shows it the `gameId`, in `threadId`.

## 13. Versioning

|Version|Date|Changes|
|---|---|---|
|1|2026-12-25|Initial specification: the `GAME` content type, order and time, challenges, moves, the clock, support, and Gomoku.|
|1|2026-12-26|Still a draft: games in Rooms (§2.1, §3, §9).|
|1|2026-12-26|Still a draft: Chess and Xiangqi (§6, §7) and draw offers, which can be declined (§4.7). `black` became `first`, and `BLACK` and `WHITE` became `FIRST` and `SECOND`. Content may be 4096 bytes.|
|1|2026-12-26|Still a draft: Go (§8), with `MARK`, `AGREE` and `DISPUTE`. Later sections moved by one.|

A new game is added by defining a new `game` value, and a change to a game's rules by raising its `v`. Neither changes the version of this protocol, as long as §2.5 is kept.

## 14. Related Protocols

- **FIMP0V3**: the envelope, the `GAME` ordinal, message signing and receive checks ([FIMP0V3_FIMP](FIMP0V3_FIMP.md)).
- **FIMP2V3**: Rooms, their symkey, membership check and DOCK ([FIMP2V3_Room](FIMP2V3_Room.md)).
- **FIMP3V3**: Squares, their membership check and DOCK ([FIMP3V3_Square](FIMP3V3_Square.md)).
- **FAPI13V1 (DOCK)**: storage, forwarding and `createTime`.
