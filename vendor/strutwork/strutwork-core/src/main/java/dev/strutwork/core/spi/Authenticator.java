package dev.strutwork.core.spi;

import dev.strutwork.core.model.Principal;
import java.util.Optional;

/** Turns a presented credential into an identity. Replace this bean to use OIDC, mTLS or another scheme. */
@FunctionalInterface
public interface Authenticator {

    Optional<Principal> authenticate(String credential);
}
