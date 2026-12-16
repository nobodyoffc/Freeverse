package core.crypto;

import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.NoSuchProviderException;
import java.security.Provider;
import java.security.Security;

/**
 * The BouncyCastle provider that FC-JDK's own crypto uses, held by FC-JDK's class loader.
 *
 * Looking BouncyCastle up by name ("BC") goes through the JVM-wide provider list, where the first
 * registrant wins. In a servlet container that registrant is whichever webapp got there first; once
 * it is redeployed or stopped, its class loader is closed, and every BouncyCastle class it had not yet
 * loaded fails with NoClassDefFoundError in all the other webapps (APIP's encrypted replies failed so,
 * on DSTU7624Engine). Passing this instance to getInstance() keeps each webapp on its own copy.
 */
public final class BcProvider {
    public static final Provider INSTANCE = new BouncyCastleProvider();

    private BcProvider() {}

    /** This instance for "BC" (or null); any other name is looked up in the JVM-wide list. */
    public static Provider resolve(String name) throws NoSuchProviderException {
        if (name == null || name.equals(INSTANCE.getName())) return INSTANCE;
        Provider p = Security.getProvider(name);
        if (p == null) throw new NoSuchProviderException("No such provider: " + name);
        return p;
    }
}
