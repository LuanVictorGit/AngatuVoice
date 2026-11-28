package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.lib.gson.GsonAPI;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import io.javalin.http.HttpResponseException;
import io.javalin.http.ServiceUnavailableResponse;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The pictures of profiles and spaces on their way to the server, which checks what they really are; this side only
 * bounds their size and passes the server's answer back with the same meaning.
 *
 * @author Angatu Sistemas
 */
public final class MediaService {

    private static final Set<Integer> PASSED_ON = Set.of(400, 413, 415, 429, 507);
    private static final String FAILED = "Não foi possível enviar a imagem.";

    private MediaService() {
    }

    public static JsonObject upload(Kind kind, byte[] data) {
        // Without a connection the upload itself says so.
        if (PeerNetwork.connected()) {
            ServerInfo.requireModern();
        }
        HttpResponse<String> response;
        try {
            response = RelayFiles.uploadMedia(kind.header(), data);
        } catch (IOException e) {
            throw new ServiceUnavailableResponse(FAILED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceUnavailableResponse(FAILED);
        }
        if (response.statusCode() == 201) {
            try {
                JsonObject stored = GsonAPI.get().fromJson(response.body(), JsonObject.class);
                if (stored != null) {
                    return stored;
                }
            } catch (JsonParseException e) {
                throw new ServiceUnavailableResponse(FAILED);
            }
        }
        if (PASSED_ON.contains(response.statusCode())) {
            throw new HttpResponseException(response.statusCode(), RelayFiles.said(response.body()).orElse(FAILED));
        }
        // Anything else, an expired token included, goes away by itself once the connection is renewed.
        throw new ServiceUnavailableResponse(FAILED);
    }

    public enum Kind {
        AVATAR(1024 * 1024),
        BANNER(3 * 1024 * 1024),
        ICON(1024 * 1024);

        private final int maxBytes;

        Kind(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        public static Optional<Kind> of(String header) {
            return Arrays.stream(values()).filter(kind -> kind.header().equals(header)).findFirst();
        }

        public static int largestBytes() {
            return BANNER.maxBytes;
        }

        public int maxBytes() {
            return maxBytes;
        }

        public String tooLarge() {
            return "A imagem passa de " + maxBytes / (1024 * 1024) + " MB.";
        }

        private String header() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
