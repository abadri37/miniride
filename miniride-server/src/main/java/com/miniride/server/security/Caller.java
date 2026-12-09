package com.miniride.server.security;

import io.grpc.Context;

/**
 * Who is making the current call. The AuthInterceptor puts it into the gRPC
 * Context; service code reads it with Caller.current().
 *
 * gRPC's Context is like a ThreadLocal that follows the CALL (not the thread),
 * so it is available in every callback of that call.
 */
public record Caller(String userId, Role role) {

    static final Context.Key<Caller> KEY = Context.key("miniride-caller");

    /** The caller of the call being handled right now. */
    public static Caller current() {
        Caller caller = KEY.get();
        if (caller == null) throw new IllegalStateException("no caller in context (is AuthInterceptor registered?)");
        return caller;
    }
}
