package dev.strutwork.core.spi;

/**
 * Address and credential of another STRUTWORK application.
 *
 * @param forwardUser tell it which end user the call is for; it must trust this application to say so
 */
public record RemoteTarget(String name, String address, String credential, boolean plaintext, boolean forwardUser) {

    public RemoteTarget(String name, String address, String credential, boolean plaintext) {
        this(name, address, credential, plaintext, false);
    }

    @Override
    public String toString() {
        return "RemoteTarget[name=" + name + ", address=" + address + "]";
    }
}
