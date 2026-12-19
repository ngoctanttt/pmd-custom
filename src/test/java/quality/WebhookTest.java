package quality;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;

class WebhookTest {
    @Test void branchAndPullRequestEvents() throws Exception {
        var data = Server.JSON.createObjectNode();
        var a = "a".repeat(40);
        var b = "b".repeat(40);
        data.put("ref","refs/heads/team/feature").put("before",a).put("after",b);
        assertEquals("team/feature",ScanRequest.parse("a/b","push",data).branch());
        assertNull(ScanRequest.parse("a/b","push",data.put("deleted",true)));
        assertNull(ScanRequest.parse("a/b","push",data.put("deleted",false).put("ref","refs/tags/v1")));
        var pull = data.put("number",45).putObject("pull_request");
        pull.putObject("base").put("sha",a).put("ref","main");
        pull.putObject("head").put("sha",b).put("ref","topic");
        for(var action: List.of("opened","reopened","synchronize","ready_for_review")) {
            var job = ScanRequest.parse("a/b","pull_request",data.put("action",action));
            assertEquals(45,job.pr());
            assertEquals(b,job.head());
            assertEquals("main",job.target());
        }
        assertNull(ScanRequest.parse("a/b","pull_request",data.put("action","closed")));
        assertNull(ScanRequest.parse("a/b","pull_request",data.put("action","edited")));
        data.putObject("changes").putObject("base");
        assertNotNull(ScanRequest.parse("a/b","pull_request",data));
        pull.remove("head");
        assertThrows(IllegalArgumentException.class,()->ScanRequest.parse("a/b","pull_request",data));
    }
    @Test void dotenv(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var file = dir.resolve(".env");
        assertTrue(Server.settings(file, Map.of()).isEmpty());
        java.nio.file.Files.writeString(file, "# local\nGITHUB_REPOS='a/b'\nWEBHOOK_SECRET=x=y#z\nGITHUB_TOKEN=\n");
        assertEquals(Map.of("GITHUB_REPOS","a/b","WEBHOOK_SECRET","x=y#z","GITHUB_TOKEN","override"),
            Server.settings(file, Map.of("GITHUB_TOKEN","override")));
    }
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
