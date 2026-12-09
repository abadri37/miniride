package com.miniride.proto;

import io.grpc.Metadata;

/**
 * gRPC metadata (= HTTP/2 headers) that MiniRide clients send with every call.
 * Lives in the shared contract module so client and server use the same names.
 *
 * Metadata keys are lowercase. ASCII values use ASCII_STRING_MARSHALLER;
 * binary values would need a key ending in "-bin".
 */
public final class Headers {

    /** Which APP is calling (rider app / driver app). A shared secret per app. */
    public static final Metadata.Key<String> API_KEY =
            Metadata.Key.of("x-api-key", Metadata.ASCII_STRING_MARSHALLER);

    /** Which USER is calling (rider-1, driver-3, ...). A real system would use a signed token (JWT) instead. */
    public static final Metadata.Key<String> USER_ID =
            Metadata.Key.of("x-user-id", Metadata.ASCII_STRING_MARSHALLER);

    private Headers() { }
}
