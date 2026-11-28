package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.AngatuLib;
import br.com.angatusistemas.voice.Main;
import br.com.angatusistemas.voice.services.Migrations;
import br.com.angatusistemas.voice.services.PeerNetwork;
import br.com.angatusistemas.voice.services.SessionService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/**
 * The real interface server for one test class, with a signed-in client. The peer network points at a closed local
 * port, so a test never reaches the production server.
 *
 * @author Angatu Sistemas
 */
final class TestServer {

    static final HttpClient HTTP = HttpClient.newHttpClient();

    private final int port;
    private final String cookie;

    private TestServer(int port, String cookie) {
        this.port = port;
        this.cookie = cookie;
    }

    static TestServer start() throws IOException, InterruptedException {
        return start("ws://127.0.0.1:9");
    }

    // The server address is read once, when the network class loads: each test class runs in its own process.
    static TestServer start(String relay) throws IOException, InterruptedException {
        if (!relay.startsWith("ws://127.0.0.1:")) {
            throw new IllegalArgumentException("a test only reaches a server on this computer");
        }
        System.setProperty("angatu.server", relay);
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        Main.configure(port);
        Migrations.run();
        new AngatuLib("localhost", port, false);
        PeerNetwork.start();
        return signIn(URI.create("http://127.0.0.1:" + port + "/boot?t=" + SessionService.newBootToken()));
    }

    // A signed-in client of an interface server, from its single-use boot address.
    static TestServer signIn(URI boot) throws IOException, InterruptedException {
        HttpResponse<String> answer = HTTP.send(HttpRequest.newBuilder(boot).build(), HttpResponse.BodyHandlers.ofString());
        return new TestServer(boot.getPort(), answer.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0]);
    }

    int port() {
        return port;
    }

    String cookie() {
        return cookie;
    }

    URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(uri(path)).header("Cookie", cookie);
    }

    HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> postJson(String path, String body) throws IOException, InterruptedException {
        return HTTP.send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> putJson(String path, String body) throws IOException, InterruptedException {
        return HTTP.send(request(path).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
