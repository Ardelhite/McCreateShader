package com.novacraftshader.testing;

import java.util.Map;

/**
 * Wire format for the TestController.
 *
 * <p>Newline-delimited JSON over a loopback TCP socket. One request per line,
 * one response per line. Every message carries a protocol version so a client
 * built against an older shape fails loudly instead of misreading fields.
 */
public final class TestProtocol {

    /** Bumped whenever the request or response shape changes. */
    public static final int VERSION = 1;

    private TestProtocol() {}

    /**
     * A command from the client.
     *
     * @param protocol  must equal {@link #VERSION}
     * @param id        client-chosen request ID, echoed back
     * @param token     the per-launch auth token
     * @param command   command name
     * @param args      command arguments
     * @param timeoutMs how long the server may spend, or 0 for the default
     */
    public record Request(
            int protocol,
            String id,
            String token,
            String command,
            Map<String, Object> args,
            long timeoutMs
    ) {
        /** An argument as a string, or the fallback when absent. */
        public String string(String key, String fallback) {
            Object value = args == null ? null : args.get(key);
            return value == null ? fallback : String.valueOf(value);
        }

        /** An argument as a double, or the fallback when absent or unparseable. */
        public double number(String key, double fallback) {
            Object value = args == null ? null : args.get(key);
            if (value instanceof Number n) {
                return n.doubleValue();
            }
            if (value == null) {
                return fallback;
            }
            try {
                return Double.parseDouble(String.valueOf(value));
            } catch (NumberFormatException e) {
                return fallback;
            }
        }
    }

    /** How a command ended. */
    public enum Status {
        /** Completed as asked. */
        OK,
        /** Rejected or failed. {@code detail} says why. */
        ERROR,
        /** A real command, but the phase that implements it has not landed. */
        UNSUPPORTED,
        /** Ran out of time before finishing. */
        TIMEOUT
    }

    /**
     * The server's reply.
     *
     * @param protocol {@link #VERSION}
     * @param id       the request ID, echoed
     * @param command  the command name, echoed
     * @param status   how it ended
     * @param detail   human-readable outcome, always populated
     * @param tick     client tick when the reply was produced
     * @param frame    rendered frame when the reply was produced
     * @param data     command-specific payload, or null
     */
    public record Response(
            int protocol,
            String id,
            String command,
            Status status,
            String detail,
            long tick,
            long frame,
            Object data
    ) {

        public static Response of(Request request, Status status, String detail, Object data) {
            return new Response(
                    VERSION,
                    request == null ? null : request.id(),
                    request == null ? null : request.command(),
                    status,
                    detail,
                    FrameCounter.tick(),
                    FrameCounter.frame(),
                    data);
        }

        public static Response ok(Request request, String detail) {
            return of(request, Status.OK, detail, null);
        }

        public static Response ok(Request request, String detail, Object data) {
            return of(request, Status.OK, detail, data);
        }

        public static Response error(Request request, String detail) {
            return of(request, Status.ERROR, detail, null);
        }

        public static Response error(Request request, String detail, Object data) {
            return of(request, Status.ERROR, detail, data);
        }

        public static Response unsupported(Request request, String detail) {
            return of(request, Status.UNSUPPORTED, detail, null);
        }

        public static Response timeout(Request request, String detail) {
            return of(request, Status.TIMEOUT, detail, null);
        }

        public static Response timeout(Request request, String detail, Object data) {
            return of(request, Status.TIMEOUT, detail, data);
        }
    }

    /**
     * The handshake file, written on startup so a client can find the server.
     *
     * <p>The host is published rather than assumed. Loopback resolves to
     * {@code ::1} on a JVM that prefers IPv6, and a client that hard-codes
     * {@code 127.0.0.1} is then refused by a server that is running perfectly.
     *
     * @param protocol {@link #VERSION}
     * @param host     the address the socket is bound to
     * @param port     the bound port
     * @param token    the per-launch auth token
     * @param pid      the game's process ID, so a stale file is recognizable
     */
    public record Handshake(int protocol, String host, int port, String token, long pid) {
    }
}
