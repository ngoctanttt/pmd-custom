package quality;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.eclipse.jgit.internal.storage.dfs.*;
import org.eclipse.jgit.lib.*;

class ScannerTest {
    static final Set<String> RULES = Set.of("NullGuard","ControllerEntity","EmptyCatchBlock");
    String source(String guard) {
        return "class Repo { void find(String cif, String id) {\n" + guard + "\nquery.setParameter(1,cif);\n}}";
    }
    int count(String guard) {
        return Scanner.analyze(Map.of("Repo.java",source(guard)),RULES).issues().size();
    }
    @Test void guards() {
        assertEquals(1,count(""));
        assertEquals(0,count("if(cif==null) return;"));
        assertEquals(0,count("if(null==cif || id==null){return;}"));
        assertEquals(1,count("if(cif==null && id==null) return;"));
        assertEquals(1,count("if(cif==null) log();"));
        assertEquals(1,count("if(cif==null) return; cif=null;"));
    }
    @Test void scopes() {
        var files = Map.of("A.java","package app.controller; class A { CustomerEntity value; }");
        assertEquals(1,Scanner.analyze(files,RULES).issues().size());
        assertEquals(0,Scanner.analyze(files,Set.of("NullGuard")).issues().size());
    }
    @Test void invalidJava() {
        assertThrows(IllegalStateException.class, () -> Scanner.analyze(Map.of("X.java","class {"),RULES));
    }
    String commit(Repository repo, String guard, String... parents) throws Exception {
        try(var ins = repo.newObjectInserter()) {
            var tree = new TreeFormatter();
            tree.append("Other.java", FileMode.REGULAR_FILE, ins.insert(Constants.OBJ_BLOB, source("").getBytes()));
            tree.append("Repo.java", FileMode.REGULAR_FILE, ins.insert(Constants.OBJ_BLOB, source(guard).getBytes()));
            var c = new CommitBuilder();
            for (var parent : parents) c.addParentId(ObjectId.fromString(parent));
            var who = new PersonIdent("Test","test@example.org");
            c.setAuthor(who);
            c.setCommitter(who);
            c.setTreeId(ins.insert(tree));
            c.setMessage("test");
            var id = ins.insert(c);
            ins.flush();
            return id.name();
        }
    }
    @Test void pullRequestIncludesEarlierChangesAndExcludesTargetHistory() throws Exception {
        try(var repo = new InMemoryRepository(new DfsRepositoryDescription("pr"))) {
            var common = commit(repo,"if(cif==null)return;");
            var target = commit(repo,"",common);
            var first = commit(repo,"// first change",common);
            var head = commit(repo,"",first);
            var request = new ScanRequest("a/b",7,"synchronize","PR","feature","main",target,head);
            assertEquals(common,request.comparisonBase(repo));
            assertEquals(0,Scanner.scan(repo,target,head,RULES).files());
            var report = Scanner.scan(repo,request.comparisonBase(repo),head,RULES);
            assertEquals(1,report.issues().size());
            var entry = new Server.Result("a",1,request,"FAIL",RULES,common,report);
            assertEquals(entry,Server.JSON.readValue(Server.JSON.writeValueAsBytes(entry),Server.Result.class));
            var unrelated = commit(repo,"// no parent");
            var bad = new ScanRequest("a/b",9,"opened","","f","main",unrelated,head);
            assertThrows(java.io.IOException.class,()->bad.comparisonBase(repo));
        }
    }
    @Test void deletedGuard() throws Exception {
        try(var repo = new InMemoryRepository(new DfsRepositoryDescription("demo"))) {
            var a = commit(repo,"if(cif==null)return;");
            var b = commit(repo,"");
            var report = Scanner.scan(repo,a,b,RULES);
            assertEquals(1,report.files());
            assertEquals(3,report.issues().get(0).line());
            assertEquals(0,Scanner.scan(repo,b,a,RULES).issues().size());
            assertEquals(2,Scanner.scan(repo,ObjectId.zeroId().name(),b,RULES).files());
        }
    }
}
