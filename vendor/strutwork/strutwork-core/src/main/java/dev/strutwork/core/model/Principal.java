package dev.strutwork.core.model;

import java.util.Set;

/**
 * The authenticated caller, usually an application.
 *
 * @param mayActForUsers true when the caller is trusted to say which end user a request is for
 */
public record Principal(String id, Set<String> roles, boolean mayActForUsers) {

    public static final Principal ANONYMOUS = new Principal("anonymous", Set.of());

    public Principal {
        roles = Set.copyOf(roles);
    }

    public Principal(String id, Set<String> roles) {
        this(id, roles, false);
    }

    public boolean isAnonymous() {
        return ANONYMOUS.id.equals(id);
    }
}
