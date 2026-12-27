package de.raindancer.apm.support;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;

import de.raindancer.apm.core.ApmConfig;
import de.raindancer.apm.util.Downloader;

/** A catalogue API on localhost. Answers exactly the paths it was given, everything else is a 404. */
public final class FakeCatalogue implements AutoCloseable {

    private final HttpServer server;
    private final Map<String, byte[]> answers = new LinkedHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();

    public FakeCatalogue() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String asked = exchange.getRequestURI().toString();
            requests.add(asked);
            byte[] body = answers.get(asked);
            try (exchange) {
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    public String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    public FakeCatalogue answer(String pathAndQuery, String body) {
        return answer(pathAndQuery, body.getBytes(StandardCharsets.UTF_8));
    }

    public FakeCatalogue answer(String pathAndQuery, byte[] body) {
        answers.put(pathAndQuery, body);
        return this;
    }

    public List<String> requests() {
        return List.copyOf(requests);
    }

    /** A downloader that accepts plain HTTP, which only this localhost server needs. */
    public static Downloader downloader() {
        return new Downloader(new ApmConfig(false, Set.of(), 10_000_000L, 5, 5,
                false, false, 0, false, "paper"), "apm-test");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
