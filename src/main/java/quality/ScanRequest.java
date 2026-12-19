package quality;

import com.fasterxml.jackson.databind.JsonNode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import java.io.IOException;
import java.util.Set;

record ScanRequest(String repo, int pr, String action, String title, String branch,
                   String target, String base, String head) {
    ScanRequest {
        if (!ObjectId.isId(base) || !ObjectId.isId(head) || head.equals(ObjectId.zeroId().name())
                || (pr != 0 && base.equals(ObjectId.zeroId().name()))) {
            throw new IllegalArgumentException("Missing or invalid SHA");
        }
    }

    static ScanRequest parse(String repo, String event, JsonNode payload) {
        if ("push".equals(event)) {
            String ref = payload.path("ref").asText();
            if (!ref.startsWith("refs/heads/") || payload.path("deleted").asBoolean()) return null;
            return new ScanRequest(repo,0,"push","",ref.substring(11),"",
                    payload.path("before").asText(),payload.path("after").asText());
        }
        if (!"pull_request".equals(event)) return null;
        String action = payload.path("action").asText();
        boolean retargeted = action.equals("edited") && payload.path("changes").has("base");
        if (!retargeted && !Set.of("opened","reopened","synchronize","ready_for_review").contains(action)) return null;
        JsonNode pull = payload.path("pull_request");
        if ("closed".equals(pull.path("state").asText())) return null;
        int number = payload.path("number").asInt();
        if (number < 1) throw new IllegalArgumentException("Invalid PR number");
        return new ScanRequest(repo,number,action,pull.path("title").asText(),
                pull.at("/head/ref").asText(),pull.at("/base/ref").asText(),
                pull.at("/base/sha").asText(),pull.at("/head/sha").asText());
    }

    String comparisonBase(Repository git) throws IOException {
        if (pr == 0) return git.getObjectDatabase().has(ObjectId.fromString(base)) ? base : ObjectId.zeroId().name();
        try (var walk = new RevWalk(git)) {
            walk.setRevFilter(RevFilter.MERGE_BASE);
            walk.markStart(walk.parseCommit(ObjectId.fromString(base)));
            walk.markStart(walk.parseCommit(ObjectId.fromString(head)));
            var ancestor = walk.next();
            if (ancestor == null) throw new IOException("No common ancestor");
            return ancestor.name();
        }
    }
}
