package quality;

import java.util.*;
import java.nio.charset.StandardCharsets;
import net.sourceforge.pmd.*;
import net.sourceforge.pmd.lang.document.FileId;
import org.eclipse.jgit.diff.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.*;
import org.eclipse.jgit.util.io.DisabledOutputStream;

final class Scanner {
    record Issue(String file, int line, String rule, String message) {}
    record Report(int files, List<Issue> issues) {}

    static Report scan(Repository repo, String before, String after, Set<String> rules) throws Exception {
        Map<String,String> files = new LinkedHashMap<>();
        try (var walk = new RevWalk(repo); var reader = repo.newObjectReader();
             var diff = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            diff.setRepository(repo);
            diff.setDetectRenames(false);
            var base = ObjectId.fromString(before);
            var head = walk.parseCommit(ObjectId.fromString(after)).getTree();
            AbstractTreeIterator old = base.equals(ObjectId.zeroId()) || !reader.has(base)
                ? new EmptyTreeIterator() : new CanonicalTreeParser(null, reader, walk.parseCommit(base).getTree());
            long total = 0;
            for (var entry : diff.scan(old, new CanonicalTreeParser(null, reader, head))) {
                String path = entry.getNewPath();
                if (!path.endsWith(".java") || entry.getNewMode() == FileMode.SYMLINK
                        || entry.getNewMode().getObjectType() != Constants.OBJ_BLOB) continue;
                byte[] bytes = reader.open(entry.getNewId().toObjectId()).getBytes(2_000_000);
                if ((total += bytes.length) > 50_000_000) throw new IllegalStateException("Scan too large");
                files.put(path, new String(bytes, StandardCharsets.UTF_8));
            }
        }
        return analyze(files, rules);
    }

    static Report analyze(Map<String,String> files, Set<String> rules) {
        if (rules.isEmpty()) throw new IllegalArgumentException("No rules");
        if (files.isEmpty()) return new Report(0, List.of());
        var config = new PMDConfiguration();
        config.setThreads(1);
        config.setIgnoreIncrementalAnalysis(true);
        config.setRuleSets(rules.stream().map(r -> r + ".xml").toList());
        try (var pmd = PmdAnalysis.create(config)) {
            files.forEach((name, text) -> pmd.files().addSourceFile(FileId.fromPathLikeString(name), text));
            var report = pmd.performAnalysisAndCollectReport();
            if (!report.getProcessingErrors().isEmpty() || !report.getConfigurationErrors().isEmpty())
                throw new IllegalStateException("PMD could not analyze all files");
            return new Report(files.size(), report.getViolations().stream().map(v ->
                new Issue(v.getFileId().getOriginalPath(), v.getBeginLine(), v.getRule().getName(), v.getDescription())).toList());
        }
    }
}
