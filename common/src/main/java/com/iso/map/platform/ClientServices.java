package com.iso.map.platform;

/** Kept apart from {@link Services} so the server never loads game-only classes. */
public final class ClientServices {
    public static final ClientPlatform CLIENT = Services.load(ClientPlatform.class);

    private ClientServices() {}
}
