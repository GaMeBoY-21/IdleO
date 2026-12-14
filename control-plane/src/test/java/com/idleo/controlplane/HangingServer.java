package com.idleo.controlplane;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;

/**
 * A service outside the cluster that takes the connection and then never finishes answering (ADR 0072): it says nothing,
 * or only the start of an answer. It keeps every connection open, and what it was sent, until it's closed.
 */
public final class HangingServer implements AutoCloseable {

    private final ServerSocket server;
    private final @Nullable String greeting;
    private final @Nullable String startOfAnswer;
    private final AtomicInteger connections = new AtomicInteger();
    private final List<Socket> open = new CopyOnWriteArrayList<>();
    private final StringBuffer received = new StringBuffer();

    private HangingServer(@Nullable String greeting, @Nullable String startOfAnswer) {
        this.greeting = greeting;
        this.startOfAnswer = startOfAnswer;
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.startVirtualThread(this::accept);
    }

    /** Takes the connection and says nothing. */
    public static HangingServer silent() {
        return new HangingServer(null, null);
    }

    /** Answers 200 with its headers and the first bytes of a JSON body, then stops. */
    public static HangingServer stopsAfterTheHeaders() {
        return new HangingServer(
                null, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 4096\r\n\r\n{\"id\":");
    }

    /** A mail server that greets, then never answers. */
    public static HangingServer greetsThenStops() {
        return new HangingServer("220 mail.example.invalid ESMTP\r\n", null);
    }

    /** The {@link OutsideServices} a client under test is made with, pausing a service for {@code pause}. */
    public static OutsideServices outsideServices(Duration pause) {
        return new OutsideServices(pause, new SimpleMeterRegistry());
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getLocalPort());
    }

    public int port() {
        return server.getLocalPort();
    }

    /** How many connections it has taken. */
    public int connections() {
        return connections.get();
    }

    /** Everything it was sent, on every connection. */
    public String received() {
        return received.toString();
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                var socket = server.accept();
                connections.incrementAndGet();
                open.add(socket);
                Thread.startVirtualThread(() -> hold(socket));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void hold(Socket socket) {
        try (socket) {
            var out = socket.getOutputStream();
            if (greeting != null) {
                out.write(greeting.getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
            var in = socket.getInputStream();
            var buffer = new byte[8192];
            boolean answered = false;
            for (int read; (read = in.read(buffer)) >= 0; ) {
                received.append(new String(buffer, 0, read, StandardCharsets.ISO_8859_1));
                if (startOfAnswer != null && !answered) {
                    out.write(startOfAnswer.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    answered = true;
                }
            }
        } catch (IOException e) {
            // The client gave up, or the server closed: either ends the connection.
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (var socket : open) {
            socket.close();
        }
    }
}
