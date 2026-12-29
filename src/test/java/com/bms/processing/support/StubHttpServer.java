package com.bms.processing.support;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** A loopback HTTP server for tests of clients that talk to external services (archive, Keycloak, ...). */
public final class StubHttpServer implements AutoCloseable {

    public record Request(String method, String path, String query, Map<String, List<String>> headers) {
        public String header(String name) {
            for (var entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }

            return null;
        }
    }

    public record Response(int status, String contentType, String body, long delayMillis, Map<String, String> headers) {
        public static Response json(String body) {
            return new Response(200, "application/dicom+json", body, 0, Map.of());
        }

        public static Response status(int status) {
            return new Response(status, "text/plain", "", 0, Map.of());
        }

        public static Response delayed(long millis) {
            return new Response(200, "application/dicom+json", "[]", millis, Map.of());
        }

        public static Response redirect(String location) {
            return new Response(302, "text/plain", "", 0, Map.of("Location", location));
        }
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Request, Response> handler = request -> Response.status(404);

    public StubHttpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            Request request = new Request(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getRawQuery(),
                    Map.copyOf(exchange.getRequestHeaders()));
            requests.add(request);

            Response response = handler.apply(request);

            if (response.delayMillis() > 0) {
                try {
                    Thread.sleep(response.delayMillis());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }

            byte[] body = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", response.contentType());
            response.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));

            if (response.status() == 204 || body.length == 0) {
                exchange.sendResponseHeaders(response.status(), -1);
            } else {
                exchange.sendResponseHeaders(response.status(), body.length);
                exchange.getResponseBody().write(body);
            }

            exchange.close();
        });
        server.start();
    }

    public StubHttpServer respond(Function<Request, Response> handler) {
        this.handler = handler;
        return this;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public List<Request> requests() {
        return requests;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
