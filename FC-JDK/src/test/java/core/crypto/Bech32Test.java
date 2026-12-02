package core.crypto;

import org.junit.jupiter.api.Test;

import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Native SegWit v0 (P2WPKH) addresses against BIP173 / BIP84 vectors. The witness
 * version is its own 5-bit value; the old code converted it with the program, as BCH
 * CashAddr does, which gave addresses no Bitcoin wallet holds the key to.
 */
class Bech32Test {
    // BIP173 example: the key with private key 1
    private static final String H1 = "751e76e8199196d454941c45d1b3a323f1433bd6";
    private static final String A1 = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4";
    // BIP84 example: m/84'/0'/0'/0/0 of "abandon ... about"
    private static final String H84 = "c0cebcd6c3d3ca8c75dc5ec62ebe55330ef910e2";
    private static final String A84 = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu";

    @Test
    void encodesBip173AndBip84Vectors() {
        assertEquals(A1, BtcAddrConverter.hash160ToBech32(HexFormat.of().parseHex(H1)));
        assertEquals(A84, BtcAddrConverter.hash160ToBech32(HexFormat.of().parseHex(H84)));
        assertEquals(A1, KeyTools.hash160ToBtcBech32Addr(H1));
        assertEquals(A1, KeyTools.hash160ToBtcBech32Addr(HexFormat.of().parseHex(H1)));
    }

    @Test
    void decodesRealAddresses() {
        assertArrayEquals(HexFormat.of().parseHex(H1), BtcAddrConverter.bech32ToHash160(A1));
        assertArrayEquals(HexFormat.of().parseHex(H1), BtcAddrConverter.bech32ToHash160(A1.toUpperCase()));
        assertArrayEquals(HexFormat.of().parseHex(H84), KeyTools.bech32BtcToHash160(A84));
    }

    @Test
    void convertsBetweenLegacyAndBech32() {
        assertEquals(A1, BtcAddrConverter.legacyToBech32("1BgGZ9tcN4rm9KBzDn7KprQz87SZ26SAMH"));
        assertEquals("1BgGZ9tcN4rm9KBzDn7KprQz87SZ26SAMH", BtcAddrConverter.bech32ToLegacy(A1));
    }

    @Test
    void rejectsInvalidAddresses() {
        // The old, wrong encoding of H84
        assertThrows(IllegalArgumentException.class,
                () -> BtcAddrConverter.bech32ToHash160("bc1qrqva0xkc0fu4rr4m30vvt4725esa7gsughzjxww"));
        // Bad checksum
        assertThrows(IllegalArgumentException.class,
                () -> BtcAddrConverter.bech32ToHash160("bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t5"));
        // Mixed case
        assertThrows(IllegalArgumentException.class,
                () -> BtcAddrConverter.bech32ToHash160("bc1qw508d6qejxtdg4y5r3zarvaRy0c5xw7kv8f3t4"));
        // Testnet
        assertThrows(IllegalArgumentException.class,
                () -> BtcAddrConverter.bech32ToHash160("tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"));
        // P2WSH: a 32-byte program, not a key hash
        assertThrows(IllegalArgumentException.class,
                () -> BtcAddrConverter.bech32ToHash160("bc1qrp33g0q5c5txsp9arysrx4k6zdkfs4nce4xj0gdcccefvpysxf3qccfmv3"));
    }
}
