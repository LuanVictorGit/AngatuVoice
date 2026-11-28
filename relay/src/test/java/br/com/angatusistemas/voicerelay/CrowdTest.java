package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A crowded conversation on the real server: the ticks still reach whoever needs them without every cursor being sent to
 * everyone for every message.
 *
 * @author Angatu Sistemas
 */
class CrowdTest {

    @BeforeAll
    static void start() throws Exception {
        TestClient.startServer();
    }

    @Test
    void inACrowdDeliveryGoesToTheAuthorAndReadingIsGathered() throws Exception {
        List<TestClient> crowd = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            crowd.add(TestClient.modern("Pessoa " + i, "[]").ready());
        }
        TestClient author = crowd.get(0);
        TestClient first = crowd.get(1);
        TestClient second = crowd.get(2);
        Thread.sleep(300);
        crowd.forEach(client -> client.frames.clear());

        long seq = author.say("publico", "para todos").get("seq").getAsLong();
        JsonObject delivered = author.next("chat.receipts");
        assertEquals(35, delivered.getAsJsonArray("receipts").size(), "one event with everyone online");
        first.next("chat.new");
        assertFalse(first.received("chat.receipts", 500), "the others are not told who received it");

        first.ok("chat.read", "\"chat\":\"publico\",\"seq\":" + seq);
        second.ok("chat.read", "\"chat\":\"publico\",\"seq\":" + seq);
        JsonArray gathered = author.next("chat.receipts").getAsJsonArray("receipts");
        assertEquals(2, gathered.size(), "both readings in one event: " + gathered);
        assertEquals(seq, gathered.get(0).getAsJsonObject().get("r").getAsLong());
        assertEquals(2, second.next("chat.receipts").getAsJsonArray("receipts").size());
        assertEquals(36 - 1, author.ok("chat.history", "\"chat\":\"publico\"").getAsJsonArray("receipts").size(),
                "the history still carries every cursor");
    }
}
