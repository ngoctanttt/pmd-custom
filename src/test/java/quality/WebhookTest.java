package quality;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;

class WebhookTest {
    @Test void githubExample() throws Exception {
        String key = "It's a Secret to Everybody";
        String sig = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";
        assertTrue(Server.signed(key,"Hello, World!".getBytes(),sig));
        assertFalse(Server.signed(key,"Hello, World".getBytes(),sig));
        assertFalse(Server.signed(key,new byte[0],null));
    }
    @Test void inheritance() {
        var p = new Server.Policy(Set.of("NullGuard"),Map.of("a/b",Set.of("ControllerEntity")));
        assertEquals(Set.of("NullGuard","ControllerEntity"),p.effective("a/b"));
        assertEquals(Set.of("NullGuard"),p.effective("other/repo"));
    }
}
