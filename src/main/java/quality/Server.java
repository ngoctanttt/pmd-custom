package quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Server {
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> RULES = List.of("NullGuard","ControllerEntity","EmptyCatchBlock");
    static final Path DATA = Path.of("data"), CONFIG = DATA.resolve("rules.json");
    static final Map<String,String> ENV = settings(Path.of(".env"), System.getenv());
    static final String SECRET = ENV.get("WEBHOOK_SECRET");
    static final String GITHUB_TOKEN = ENV.get("GITHUB_TOKEN");
    static final String COMMENT_MARKER = "<!-- github-pmd-report -->";

    static Map<String,String> settings(Path file, Map<String,String> environment) {
        var keys = Set.of("GITHUB_REPOS", "WEBHOOK_SECRET", "GITHUB_TOKEN");
        var values = new HashMap<String,String>();
        try {
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file, UTF_8)) {
                    String[] pair = line.replace("\uFEFF", "").strip().split("=", 2);
                    if (pair.length != 2 || !keys.contains(pair[0].strip())) continue;
                    String value = pair[1].strip();
                    if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                            || value.startsWith("'") && value.endsWith("'"))) {
                        value = value.substring(1, value.length() - 1);
                    }
                    values.put(pair[0].strip(), value);
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("Cannot read .env", e);
        }
        for (String key : keys) {
            if (environment.containsKey(key)) values.put(key, environment.get(key));
        }
        return Map.copyOf(values);
    }
    static final Set<String> REPOS = new TreeSet<>();
    static final ExecutorService WORKER = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32));
    static volatile Policy policy;
    static final Path REPORTS = DATA.resolve("reports");
    record Result(String id, long time, ScanRequest request, String state, Set<String> rules,
                  String comparisonBase, Scanner.Report report) {}
    static volatile Result active;

    static List<Result> history() throws java.io.IOException {
        List<Result> entries = new ArrayList<>();
        var current = active;
        try (var paths = Files.list(REPORTS)) {
            for (var path : paths.filter(p -> p.toString().endsWith(".json"))
                    .sorted(Comparator.reverseOrder()).limit(100).toList()) {
                var entry = JSON.readValue(path.toFile(), Result.class);
                if (REPOS.contains(entry.request().repo()) && (current == null || !entry.id().equals(current.id())))
                    entries.add(entry);
            }
        }
        if (current != null) entries.add(0,current);
        return entries;
    }
    record Policy(Set<String> global, Map<String,Set<String>> services) {
        Set<String> effective(String repo) {
            var all = new TreeSet<>(global);
            all.addAll(services.getOrDefault(repo,Set.of()));
            return all;
        }
        boolean valid() {
            return global != null && services != null && RULES.containsAll(global)
                && services.values().stream().allMatch(s -> s != null && RULES.containsAll(s))
                && REPOS.stream().noneMatch(r -> effective(r).isEmpty());
        }
    }

    public static void main(String[] args) throws Exception {
        Files.createDirectories(DATA);
        Files.createDirectories(REPORTS);
        for (String raw : ENV.getOrDefault("GITHUB_REPOS","").split(",")) {
            String repo = raw.trim().toLowerCase(Locale.ROOT);
            if (repo.isEmpty()) continue;
            if (!repo.matches("[a-z0-9-]+/[a-z0-9_.-]+") || repo.endsWith("/.") || repo.endsWith("/.."))
                throw new IllegalArgumentException("Expected owner/repo");
            REPOS.add(repo);
        }
        policy = Files.exists(CONFIG) ? JSON.readValue(CONFIG.toFile(),Policy.class)
            : new Policy(Set.of("NullGuard","ControllerEntity"), Map.of());
        if (!policy.valid()) throw new IllegalArgumentException("Invalid data/rules.json");
        if (!REPOS.isEmpty()) {
            if (SECRET == null || SECRET.length() < 32) throw new IllegalArgumentException("Set WEBHOOK_SECRET (32+ chars)");
            var hook = HttpServer.create(new InetSocketAddress("127.0.0.1",8080),16);
            hook.createContext("/api/v1/webhooks/github", x -> handle(x,true));
            hook.start();
            System.out.println("GitHub push and PR receiver on 127.0.0.1:8080");
        }
        var admin = HttpServer.create(new InetSocketAddress("127.0.0.1",8081),8);
        admin.createContext("/", x -> handle(x,false));
        admin.start();
        System.out.println("Dashboard http://127.0.0.1:8081");
    }

    static void handle(HttpExchange x, boolean webhook) {
        try (x) {
            try {
                if (webhook) receive(x);
                else admin(x);
            } catch (RejectedExecutionException ex) { send(x,503,"Queue full"); }
            catch (Exception ex) { send(x,400,"Invalid request or configuration"); }
        } catch (Exception ex) { System.err.println(ex.getClass().getSimpleName()); }
    }

    static boolean signed(String key, byte[] body, String signature) throws Exception {
        if (signature == null || !signature.matches("sha256=[0-9a-f]{64}")) return false;
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(UTF_8),"HmacSHA256"));
        return MessageDigest.isEqual(mac.doFinal(body), HexFormat.of().parseHex(signature.substring(7)));
    }

    static void receive(HttpExchange x) throws Exception {
        if (!x.getRequestMethod().equals("POST") || !x.getRequestURI().getPath().equals("/api/v1/webhooks/github")) {
            send(x,404,"POST only"); return;
        }
        byte[] bytes = x.getRequestBody().readNBytes(25_000_001);
        if (bytes.length > 25_000_000) { send(x,413,"Too large"); return; }
        var headers = x.getRequestHeaders();
        if (!signed(SECRET,bytes,headers.getFirst("X-Hub-Signature-256"))) { send(x,401,"Invalid signature"); return; }
        var json = JSON.readTree(bytes);
        String repo = json.path("repository").path("full_name").asText().toLowerCase(Locale.ROOT);
        if (!REPOS.contains(repo)) { send(x,403,"Repository not registered"); return; }
        var job = ScanRequest.parse(repo,headers.getFirst("X-GitHub-Event"),json);
        if (job == null) { send(x,200,"Acknowledged"); return; }
        var rules = policy.effective(repo);
        var id = System.currentTimeMillis() + "-" + UUID.randomUUID();
        WORKER.execute(() -> run(id,job,rules));
        send(x,202,Map.of("repository",repo,"sha",job.head(),"pr",job.pr(),"id",id));
    }

    static void run(String id,ScanRequest job,Set<String> rules) {
        var repo = job.repo();
        long time = System.currentTimeMillis();
        active = new Result(id,time,job,"RUNNING",rules,null,null);
        Result result;
        String base = null;
        String stage = "Git";
        var dir = DATA.resolve("git").resolve(repo + ".git").toFile();
        try (Git git = dir.toPath().resolve("HEAD").toFile().exists() ? Git.open(dir)
                : Git.init().setBare(true).setDirectory(dir).call()) {
            var specs = new ArrayList<RefSpec>();
            specs.add(new RefSpec("+refs/heads/*:refs/remotes/origin/*"));
            // GitHub exposes fork PRs through the base repository too.
            if (job.pr() > 0) specs.add(new RefSpec("+refs/pull/" + job.pr() + "/head:refs/pmd/pr/" + job.pr()));
            var fetch = git.fetch().setRemote("https://github.com/" + repo + ".git")
                .setRefSpecs(specs)
                .setTagOpt(TagOpt.NO_TAGS).setTimeout(90);
            String token = ENV.get("GITHUB_TOKEN");
            if (token != null && !token.isBlank()) fetch.setCredentialsProvider(new UsernamePasswordCredentialsProvider("x-access-token", token));
            fetch.call();
            stage = "Comparison";
            base = job.comparisonBase(git.getRepository());
            stage = "PMD";
            var report = Scanner.scan(git.getRepository(),base,job.head(),rules);
            result = new Result(id,time,job,report.issues().isEmpty()?"PASS":"FAIL",rules,base,report);
            if (job.pr() > 0 && GITHUB_TOKEN != null && !GITHUB_TOKEN.isBlank()) {
                try { publishPullRequestComment(job, result); }
                catch (Exception ex) { System.err.println("Cannot publish PR report: " + ex.getClass().getSimpleName()); }
            }
        } catch (Exception ex) {
            result = new Result(id,time,job,"ERROR · " + stage + " · " + ex.getClass().getSimpleName(),rules,base,null);
        }
        try {
            Path tmp = REPORTS.resolve(id + ".tmp");
            JSON.writeValue(tmp.toFile(),result);
            Files.move(tmp,REPORTS.resolve(id + ".json"),StandardCopyOption.ATOMIC_MOVE);
            saveHtmlReport(result);
        } catch (java.io.IOException e) {
            System.err.println("Cannot save report " + id);
        } finally {
            active = null;
        }
        System.out.println(repo + " " + job.action() + " " + job.head() + " " + result.state());
    }

    static void saveHtmlReport(Result result) throws IOException {
        var rows = new StringBuilder();
        if (result.report() != null) for (var issue : result.report().issues()) {
            rows.append("<tr><td>").append(html(issue.file())).append("</td><td>").append(issue.line())
                    .append("</td><td>").append(html(issue.rule())).append("</td><td>")
                    .append(html(issue.message())).append("</td></tr>");
        }
        String template = "<!doctype html><html lang=\"vi\"><meta charset=\"utf-8\"><title>PMD report</title>"
                + "<style>body{font:15px system-ui;margin:36px;color:#18253a}h1{color:#086955}table{border-collapse:collapse;width:100%}th,td{padding:10px;border:1px solid #dbe2ea;text-align:left}th{background:#edf5f2}.pass{color:#087961}.fail{color:#b33226}</style>"
                + "<h1>PMD report</h1><p><b>Repository:</b> " + html(result.request().repo())
                + "<br><b>Event:</b> " + html(result.request().action()) + (result.request().pr() > 0 ? " · PR #" + result.request().pr() : "")
                + "<br><b>Commit:</b> " + html(result.request().head()) + "<br><b>Status:</b> <strong class='" + (result.state().equals("PASS") ? "pass" : "fail") + "'>" + html(result.state()) + "</strong></p>"
                + (rows.length() == 0 ? "<p class='pass'>Không có vi phạm.</p>" : "<table><thead><tr><th>File</th><th>Line</th><th>Rule</th><th>Message</th></tr></thead><tbody>" + rows + "</tbody></table>")
                + "</html>";
        Files.writeString(REPORTS.resolve(result.id() + ".html"), template, UTF_8);
    }

    static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    static void publishPullRequestComment(ScanRequest job, Result result) throws Exception {
        var body = new StringBuilder(COMMENT_MARKER).append("\n## PMD ").append(result.state()).append("\n\n")
                .append("Commit `").append(job.head(), 0, 12).append("` · ").append(result.report().files())
                .append(" Java file(s) · ").append(result.report().issues().size()).append(" violation(s)\n\n");
        if (result.report().issues().isEmpty()) body.append("No PMD violations found.");
        else {
            body.append("| File | Line | Rule | Message |\n|---|---:|---|---|\n");
            for (var issue : result.report().issues())
                body.append('|').append(issue.file()).append('|').append(issue.line()).append('|')
                        .append(issue.rule()).append('|').append(issue.message().replace("|","/")).append("|\\n");
        }
        var client = HttpClient.newHttpClient();
        var request = HttpRequest.newBuilder(URI.create("https://api.github.com/repos/" + job.repo() + "/issues/" + job.pr() + "/comments"))
                .header("Accept", "application/vnd.github+json").header("Authorization", "Bearer " + GITHUB_TOKEN)
                .header("X-GitHub-Api-Version", "2022-11-28").header("User-Agent", "github-pmd")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("body", body.toString())), UTF_8)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() / 100 != 2) throw new IOException("GitHub comments API HTTP " + response.statusCode());
    }

    static void admin(HttpExchange x) throws Exception {
        if (!"127.0.0.1:8081".equals(x.getRequestHeaders().getFirst("Host"))) { send(x,403,"Local only"); return; }
        String path = x.getRequestURI().getPath();
        if (x.getRequestMethod().equals("GET")) {
            if (path.equals("/")) {
                try(var in = Server.class.getResourceAsStream("/index.html")) {
                    send(x,200,in.readAllBytes());
                }
            } else if (path.equals("/state")) send(x,200,Map.of("rules",RULES,"repos",REPOS,"policy",policy,"history",history()));
            else if (path.startsWith("/reports/") && path.endsWith(".html")) {
                var name = path.substring("/reports/".length());
                if (!name.matches("[0-9a-f-]+\\.html")) { send(x,404,"Missing"); return; }
                var file = REPORTS.resolve(name).normalize();
                if (!file.startsWith(REPORTS) || !Files.exists(file)) { send(x,404,"Missing"); return; }
                send(x,200,Files.readAllBytes(file));
            }
            else send(x,404,"Missing");
            return;
        }
        if (!x.getRequestMethod().equals("POST") || !"http://127.0.0.1:8081".equals(x.getRequestHeaders().getFirst("Origin"))
            || !"1".equals(x.getRequestHeaders().getFirst("X-Local"))) { send(x,403,"Local only"); return; }
        byte[] body = x.getRequestBody().readNBytes(65537);
        if (body.length > 65536) { send(x,413,"Too large"); return; }
        if (path.equals("/rules")) {
            var next = JSON.readValue(body,Policy.class);
            if (!next.valid()) { send(x,400,"Invalid rules"); return; }
            Path tmp = DATA.resolve("rules.tmp");
            JSON.writeValue(tmp.toFile(),next);
            Files.move(tmp,CONFIG,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
            policy = next;
            send(x,200,"Saved");
        } else if (path.equals("/preview")) {
            var input = JSON.readTree(body);
            var rules = policy.effective(input.path("repo").asText());
            send(x,200,Scanner.analyze(Map.of("Example.java",input.path("source").asText()),rules));
        } else send(x,404,"Missing");
    }

    static void send(HttpExchange x,int status,Object value) throws Exception {
        boolean html = value instanceof byte[];
        byte[] bytes = html ? (byte[])value : JSON.writeValueAsBytes(value);
        x.getResponseHeaders().set("Content-Type",(html?"text/html":"application/json")+"; charset=utf-8");
        x.getResponseHeaders().set("Cache-Control","no-store");
        x.getResponseHeaders().set("X-Frame-Options","DENY");
        x.sendResponseHeaders(status,bytes.length);
        x.getResponseBody().write(bytes);
    }
}
