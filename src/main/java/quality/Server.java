package quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Server {
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> RULES = List.of("NullGuard","ControllerEntity","EmptyCatchBlock");
    static final Path DATA = Path.of("data"), CONFIG = DATA.resolve("rules.json");
    static final String SECRET = System.getenv("WEBHOOK_SECRET");
    static final Set<String> REPOS = new TreeSet<>();
    static final ExecutorService WORKER = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32));
    static volatile Policy policy;
    static final Map<String,Result> latest = new ConcurrentHashMap<>();
    record Result(String sha, String state, Set<String> rules, Scanner.Report report) {}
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
        for (String raw : System.getenv().getOrDefault("GITHUB_REPOS","").split(",")) {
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
            System.out.println("GitHub push receiver on 127.0.0.1:8080");
        }
        var admin = HttpServer.create(new InetSocketAddress("127.0.0.1",8081),8);
        admin.createContext("/", x -> handle(x,false));
        admin.start();
        System.out.println("Dashboard http://127.0.0.1:8081");
    }

    static void handle(HttpExchange x, boolean webhook) {
        try (x) {
            try {
                if (webhook) push(x);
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

    static void push(HttpExchange x) throws Exception {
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
        if (!"push".equals(headers.getFirst("X-GitHub-Event")) || !json.path("ref").asText().startsWith("refs/heads/")
            || json.path("deleted").asBoolean()) { send(x,200,"Acknowledged"); return; }
        String before = json.path("before").asText(), after = json.path("after").asText();
        if (!ObjectId.isId(before) || !ObjectId.isId(after) || after.equals(ObjectId.zeroId().name())) {
            send(x,400,"Invalid SHA"); return;
        }
        var rules = policy.effective(repo);
        WORKER.execute(() -> run(repo,before,after,rules));
        send(x,202,Map.of("repository",repo,"sha",after));
    }

    static void run(String repo,String before,String after,Set<String> rules) {
        latest.put(repo,new Result(after,"RUNNING",rules,null));
        var dir = DATA.resolve("git").resolve(repo + ".git").toFile();
        try (Git git = dir.toPath().resolve("HEAD").toFile().exists() ? Git.open(dir)
                : Git.init().setBare(true).setDirectory(dir).call()) {
            var fetch = git.fetch().setRemote("https://github.com/" + repo + ".git")
                .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"))
                .setTagOpt(TagOpt.NO_TAGS).setTimeout(90);
            String token = System.getenv("GITHUB_TOKEN");
            if (token != null && !token.isBlank()) fetch.setCredentialsProvider(new UsernamePasswordCredentialsProvider("x-access-token", token));
            fetch.call();
            var report = Scanner.scan(git.getRepository(),before,after,rules);
            latest.put(repo,new Result(after,report.issues().isEmpty()?"PASS":"FAIL",rules,report));
        } catch (Exception ex) {
            latest.put(repo,new Result(after,"ERROR · " + ex.getClass().getSimpleName(),rules,null));
        }
        System.out.println(repo + " " + after + " " + latest.get(repo).state());
    }

    static void admin(HttpExchange x) throws Exception {
        if (!"127.0.0.1:8081".equals(x.getRequestHeaders().getFirst("Host"))) { send(x,403,"Local only"); return; }
        String path = x.getRequestURI().getPath();
        if (x.getRequestMethod().equals("GET")) {
            if (path.equals("/")) {
                try(var in = Server.class.getResourceAsStream("/index.html")) {
                    send(x,200,in.readAllBytes());
                }
            } else if (path.equals("/state")) send(x,200,Map.of("rules",RULES,"repos",REPOS,"policy",policy,"results",latest));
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
