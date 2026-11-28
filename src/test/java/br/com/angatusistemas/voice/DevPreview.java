package br.com.angatusistemas.voice;

import br.com.angatusistemas.lib.AngatuLib;
import br.com.angatusistemas.voice.services.Migrations;
import br.com.angatusistemas.voice.services.PeerNetwork;
import br.com.angatusistemas.voice.services.SessionService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Development only: serves the interface to an ordinary browser, without the window. It keeps writing a fresh boot address
 * to the file named by {@code angatu.preview.file}; open it to get a session. Needs {@code angatu.db}, {@code angatu.data}
 * and {@code angatu.server} pointing at throwaway places, never at the real data or the production server.
 *
 * @author Angatu Sistemas
 */
public final class DevPreview {

    private static final long TOKEN_REFRESH_MS = 20_000;

    private DevPreview() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        String server = System.getProperty("angatu.server", "");
        if (!server.startsWith("ws://127.0.0.1") && !server.startsWith("ws://localhost")) {
            throw new IllegalStateException("angatu.server must point at a local relay");
        }
        int port = Integer.getInteger("angatu.preview.port", 17600);
        Path file = Path.of(System.getProperty("angatu.preview.file", "target/preview-" + port + ".txt"));
        Main.configure(port);
        Migrations.run();
        new AngatuLib("localhost", port, false);
        PeerNetwork.start();
        while (true) {
            Files.writeString(file, "http://127.0.0.1:" + port + "/boot?t=" + SessionService.newBootToken());
            Thread.sleep(TOKEN_REFRESH_MS);
        }
    }
}
