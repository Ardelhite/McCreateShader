package com.novacraftshader.testing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.mojang.logging.LogUtils;
import com.novacraftshader.DevMode;
import com.novacraftshader.core.VulkanContext;
import com.novacraftshader.integration.MetalLayerBridge;
import com.novacraftshader.integration.VulkanBridge;
import com.novacraftshader.diagnostics.ArtifactRun;
import com.novacraftshader.diagnostics.CapabilityReport;
import com.novacraftshader.diagnostics.ValidationMessageCollector;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A control socket for driving the game from a test harness.
 *
 * <p>The project plan section 11 wants a coding agent to go from a source
 * change to a judged screenshot without anyone touching a keyboard. Synthetic
 * key and mouse input is too fragile for that, so the game accepts commands
 * directly instead.
 *
 * <p>Three things keep this from being a way in:
 *
 * <ul>
 *   <li>It only exists in a dev build. {@link DevMode#isTestControllerEnabled()}
 *       reads a property that a released jar is never launched with.</li>
 *   <li>It binds to loopback, so nothing off the machine can reach it.</li>
 *   <li>Every request carries a token generated fresh each launch and written
 *       to a file only the running user can read.</li>
 * </ul>
 */
public final class TestControllerServer implements AutoCloseable {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    /** Name of the handshake file inside the artifact directory. */
    public static final String HANDSHAKE_FILE = "testcontroller.json";

    private final ServerSocket socket;
    private final String token;
    private final Path handshakeFile;
    private final TestCommands commands;
    private final Thread acceptThread;

    private volatile boolean running = true;

    private TestControllerServer(ServerSocket socket,
                                 String token,
                                 Path handshakeFile,
                                 TestCommands commands) {
        this.socket = socket;
        this.token = token;
        this.handshakeFile = handshakeFile;
        this.commands = commands;
        this.acceptThread = new Thread(this::acceptLoop, "novacraftshader-testcontroller");
        this.acceptThread.setDaemon(true);
    }

    /**
     * Start the controller, if this build is allowed to have one.
     *
     * @param run        the artifact run; the handshake goes at its root and
     *                   captures go inside it
     * @param report     supplies the capability report on demand
     * @param validation supplies the validation collector on demand
     * @return the running server, or null when it is disabled or failed to bind
     */
    public static TestControllerServer start(ArtifactRun run,
                                             Supplier<CapabilityReport> report,
                                             Supplier<ValidationMessageCollector> validation,
                                             Supplier<VulkanContext> vulkan,
                                             Supplier<VulkanBridge> bridge,
                                             Supplier<MetalLayerBridge> metalBridge) {
        if (!DevMode.isTestControllerEnabled()) {
            return null;
        }

        try {
            ServerSocket socket = new ServerSocket(
                    DevMode.testControllerPort(), 4, InetAddress.getLoopbackAddress());

            String token = newToken();
            Path handshakeFile = run.root().resolve(HANDSHAKE_FILE);

            TestControllerServer server = new TestControllerServer(
                    socket, token, handshakeFile,
                    new TestCommands(report, validation, vulkan, bridge, metalBridge, run));

            server.writeHandshake();
            server.acceptThread.start();

            // Remove the handshake file on the way out, so a client never finds
            // a live-looking file for a game that has stopped. The pid check on
            // the client side covers the crash case this cannot.
            Runtime.getRuntime().addShutdownHook(
                    new Thread(server::close, "novacraftshader-testcontroller-shutdown"));

            LOGGER.info("TestController listening on {}:{}; handshake at {}",
                    socket.getInetAddress().getHostAddress(), socket.getLocalPort(),
                    handshakeFile.toAbsolutePath());
            return server;

        } catch (IOException e) {
            LOGGER.warn("TestController could not start: {}", e.toString());
            return null;
        }
    }

    public int port() {
        return socket.getLocalPort();
    }

    @Override
    public void close() {
        running = false;
        try {
            socket.close();
        } catch (IOException ignored) {
            // Closing to unblock accept(); a failure here changes nothing.
        }
        try {
            Files.deleteIfExists(handshakeFile);
        } catch (IOException ignored) {
            // A stale handshake file is recognizable by its pid.
        }
    }

    // ---- connection handling ----

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = socket.accept();
                // One thread per connection. A harness opens a handful at most,
                // and a shared thread would let a slow command block the rest.
                Thread worker = new Thread(() -> serve(client),
                        "novacraftshader-testcontroller-conn");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (running) {
                    LOGGER.warn("TestController accept failed: {}", e.toString());
                }
            }
        }
    }

    private void serve(Socket client) {
        try (client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(
                     new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8))) {

            String line;
            while (running && (line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                out.write(GSON.toJson(handle(line)));
                out.newLine();
                out.flush();
            }
        } catch (IOException e) {
            LOGGER.debug("TestController connection ended: {}", e.toString());
        }
    }

    private TestProtocol.Response handle(String line) {
        TestProtocol.Request request;
        try {
            request = GSON.fromJson(line, TestProtocol.Request.class);
        } catch (JsonSyntaxException e) {
            return TestProtocol.Response.error(null, "Malformed request JSON: " + e.getMessage());
        }

        if (request == null || request.command() == null) {
            return TestProtocol.Response.error(request, "Request has no command.");
        }
        if (request.protocol() != TestProtocol.VERSION) {
            return TestProtocol.Response.error(request,
                    "Protocol version " + request.protocol() + " is not supported; this server "
                            + "speaks version " + TestProtocol.VERSION + ".");
        }
        if (!tokenMatches(request.token())) {
            // Deliberately vague: a caller that cannot read the handshake file
            // gains nothing from knowing how close it got.
            return TestProtocol.Response.error(request, "Authentication failed.");
        }

        try {
            return commands.dispatch(request);
        } catch (Throwable t) {
            LOGGER.error("TestController command '{}' threw", request.command(), t);
            return TestProtocol.Response.error(request, "Command threw: " + t);
        }
    }

    private boolean tokenMatches(String candidate) {
        if (candidate == null) {
            return false;
        }
        // Constant-time compare so a wrong token cannot be narrowed down by timing.
        return MessageDigest.isEqual(
                candidate.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    // ---- handshake ----

    private void writeHandshake() throws IOException {
        Files.createDirectories(handshakeFile.getParent());

        TestProtocol.Handshake handshake = new TestProtocol.Handshake(
                TestProtocol.VERSION,
                socket.getInetAddress().getHostAddress(),
                socket.getLocalPort(),
                token,
                ProcessHandle.current().pid());

        Files.writeString(handshakeFile, GSON.toJson(handshake), StandardCharsets.UTF_8);
        restrictToOwner(handshakeFile);
    }

    /** Take the token out of reach of other users on shared machines. */
    private static void restrictToOwner(Path file) {
        try {
            Files.setPosixFilePermissions(file, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException e) {
            // Windows has no POSIX permissions. The token is still per-launch
            // and the socket is still loopback-only.
            LOGGER.debug("Could not restrict handshake file permissions: {}", e.toString());
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
