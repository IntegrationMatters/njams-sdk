package com.im.njams.sdk.communication.http;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.junit.rules.ExternalResource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/**
 * Emulates the authentication contract of nJAMS server 6.2.0 (SER-6339) for the HTTP transport: a session comes
 * only from the explicit form login, Basic authentication is stateless, a valid session cookie takes precedence,
 * and a request without valid authentication runs anonymously unless the ingest privilege check is on.
 */
public class FakeNjamsAuthServer extends ExternalResource {

    public static final String SUFFIX = "testdp";
    private static final String API = "/njams/api/";
    private static final String LOGIN = API + "usermanagement/authentication";
    private static final String INGEST = API + "processing/ingest/" + SUFFIX;
    private static final String SUBSCRIBE = API + "httpcommunication/subscribe";
    private static final String VERSION = API + "public/version";
    private static final String COOKIE_NAME = "JSESSIONID";

    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, String> users = new ConcurrentHashMap<>();
    private final Map<String, String> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger logins = new AtomicInteger();
    private final AtomicInteger sessionsCreated = new AtomicInteger();
    private final AtomicInteger logouts = new AtomicInteger();
    private final AtomicInteger basicAuthRequests = new AtomicInteger();
    private final AtomicInteger anonymousRequests = new AtomicInteger();
    private final AtomicInteger proxiedRequests = new AtomicInteger();
    private final AtomicInteger unauthorizedRequests = new AtomicInteger();
    private final Set<Integer> clientPorts = ConcurrentHashMap.newKeySet();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> principals = new CopyOnWriteArrayList<>();
    private final List<Map<String, String>> requestHeaders = new CopyOnWriteArrayList<>();

    private volatile int loginStatus = 0;
    private volatile CountDownLatch loginGate = null;
    private volatile String loginCookieName = COOKIE_NAME;
    private volatile boolean loginCookieExpired = false;
    private volatile boolean loginWithoutCookie = false;
    private volatile boolean requirePrivilege = false;
    private volatile boolean rejectSessions = false;
    private File keystore;
    private String keystorePassword;
    private String proxyCredential;

    private HttpServer server;
    private ExecutorService executor;
    private CountDownLatch stopped;
    private int port;

    public String baseUrl() {
        return (keystore != null ? "https" : "http") + "://localhost:" + port + "/njams/";
    }

    public int port() {
        return port;
    }

    public void addUser(String user, String password) {
        users.put(user, password);
    }

    /** Serves HTTPS with the given PKCS12 key store; call before {@link #startServer()}. */
    public void useHttps(File pkcs12, String password) {
        keystore = pkcs12;
        keystorePassword = password;
    }

    /** Acts as an HTTP proxy requiring the given credentials; call before {@link #startServer()}. */
    public void requireProxyCredentials(String user, String password) {
        proxyCredential = "Basic " + base64(user + ":" + password);
    }

    public void setLoginStatus(int status) {
        loginStatus = status;
    }

    /** While set, every login blocks until the latch is released. */
    public void setLoginGate(CountDownLatch gate) {
        loginGate = gate;
    }

    /** Makes the login set a cookie of the given name instead of the session cookie. */
    public void setLoginCookieName(String name) {
        loginCookieName = name;
    }

    /** Makes the login set its cookie already expired ({@code Max-Age=0}). */
    public void setLoginCookieExpired(boolean value) {
        loginCookieExpired = value;
    }

    public void setLoginWithoutCookie(boolean value) {
        loginWithoutCookie = value;
    }

    public void setRequirePrivilege(boolean value) {
        requirePrivilege = value;
    }

    public void setRejectSessions(boolean value) {
        rejectSessions = value;
    }

    public void invalidateAllSessions() {
        sessions.clear();
    }

    public int loginCount() {
        return logins.get();
    }

    public int sessionsCreated() {
        return sessionsCreated.get();
    }

    public int activeSessions() {
        return sessions.size();
    }

    public int logoutCount() {
        return logouts.get();
    }

    public int basicAuthRequests() {
        return basicAuthRequests.get();
    }

    public int anonymousRequests() {
        return anonymousRequests.get();
    }

    /** Number of requests that arrived with an absolute-form request target, i.e. through a proxy. */
    public int proxiedRequests() {
        return proxiedRequests.get();
    }

    /** Number of API requests answered 401 because they had no valid authentication. */
    /** The distinct client ports requests came from, i.e. the number of TCP connections used. */
    public int clientConnections() {
        return clientPorts.size();
    }

    public int unauthorizedRequests() {
        return unauthorizedRequests.get();
    }

    public List<String> receivedBodies() {
        return bodies;
    }

    /** The principal of each received ingest POST, {@code "<anonymous>"} for anonymous ones. */
    public List<String> receivedPrincipals() {
        return principals;
    }

    /** Headers of every request (except proxy-rejected ones), names lower-cased. */
    public List<Map<String, String>> receivedHeaders() {
        return requestHeaders;
    }

    public void startServer() throws Exception {
        sessions.clear();
        logins.set(0);
        sessionsCreated.set(0);
        logouts.set(0);
        basicAuthRequests.set(0);
        anonymousRequests.set(0);
        proxiedRequests.set(0);
        unauthorizedRequests.set(0);
        clientPorts.clear();
        bodies.clear();
        principals.clear();
        requestHeaders.clear();
        stopped = new CountDownLatch(1);
        if (keystore != null) {
            final HttpsServer https = HttpsServer.create(new InetSocketAddress("localhost", port), 0);
            https.setHttpsConfigurator(new HttpsConfigurator(sslContext()));
            server = https;
        } else {
            server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        }
        port = server.getAddress().getPort();
        server.createContext("/", this::handle);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.start();
    }

    public void stopServer() {
        if (server != null) {
            stopped.countDown();
            server.stop(0);
            executor.shutdownNow();
            server = null;
        }
    }

    @Override
    protected void before() throws Throwable {
        startServer();
    }

    @Override
    protected void after() {
        stopServer();
    }

    private SSLContext sslContext() throws Exception {
        final KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(keystore)) {
            ks.load(in, keystorePassword.toCharArray());
        }
        final KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, keystorePassword.toCharArray());
        final SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private void handle(HttpExchange ex) throws IOException {
        clientPorts.add(ex.getRemoteAddress().getPort());
        try {
            if (proxyCredential != null
                && !proxyCredential.equals(ex.getRequestHeaders().getFirst("Proxy-Authorization"))) {
                ex.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"proxy\"");
                respond(ex, 407);
                return;
            }
            final URI uri = ex.getRequestURI();
            if (uri.isAbsolute()) {
                proxiedRequests.incrementAndGet();
            }
            recordHeaders(ex);
            final String path = uri.getPath();
            final String method = ex.getRequestMethod();
            if (LOGIN.equals(path)) {
                if ("POST".equals(method)) {
                    login(ex);
                } else if ("DELETE".equals(method)) {
                    logout(ex);
                } else {
                    respond(ex, 405);
                }
                return;
            }
            handleApi(ex, path, method);
        } catch (RuntimeException e) {
            respond(ex, 500);
        } finally {
            ex.close();
        }
    }

    private void handleApi(HttpExchange ex, String path, String method) throws IOException {
        final String sid = sessionId(ex);
        String principal = null;
        if (sid != null && sessions.containsKey(sid)) {
            if (rejectSessions) {
                respond(ex, 401);
                return;
            }
            principal = sessions.get(sid);
        } else {
            final String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth != null && auth.startsWith("Basic ")) {
                final String[] userPw =
                    new String(Base64.getDecoder().decode(auth.substring(6)), StandardCharsets.UTF_8).split(":", 2);
                if (userPw.length != 2 || !userPw[1].equals(users.get(userPw[0]))) {
                    ex.getResponseHeaders().add("WWW-Authenticate", "BASIC realm=\"application\"");
                    respond(ex, 401);
                    return;
                }
                basicAuthRequests.incrementAndGet();
                principal = userPw[0];
            } else {
                anonymousRequests.incrementAndGet();
            }
        }
        if (requirePrivilege && principal == null) {
            unauthorizedRequests.incrementAndGet();
            respond(ex, 401);
            return;
        }
        if (INGEST.equals(path) && "HEAD".equals(method)) {
            respond(ex, 200);
        } else if (INGEST.equals(path) && "POST".equals(method)) {
            bodies.add(readBody(ex));
            principals.add(principal == null ? "<anonymous>" : principal);
            respond(ex, 200);
        } else if (SUBSCRIBE.equals(path) && "GET".equals(method)) {
            stream(ex);
        } else if (VERSION.equals(path) && "GET".equals(method)) {
            respond(ex, 200, "{}");
        } else {
            respond(ex, 404);
        }
    }

    private void login(HttpExchange ex) throws IOException {
        logins.incrementAndGet();
        final byte[] raw = readAll(ex.getRequestBody());
        final CountDownLatch gate = loginGate;
        if (gate != null) {
            try {
                gate.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (loginStatus != 0) {
            if (loginStatus / 100 == 3) {
                ex.getResponseHeaders().add("Location", "/njams/login");
            }
            respond(ex, loginStatus);
            return;
        }
        final JsonNode json = mapper.readTree(raw);
        final String user = json.path("username").asText(null);
        final String password = json.path("password").asText(null);
        if (user == null || password == null || !password.equals(users.get(user))) {
            respond(ex, 401);
            return;
        }
        if (!loginWithoutCookie) {
            final String id = UUID.randomUUID().toString();
            sessions.put(id, user);
            sessionsCreated.incrementAndGet();
            ex.getResponseHeaders().add("Set-Cookie", loginCookieName + "=" + id + "; path=/njams"
                + (loginCookieExpired ? "; Max-Age=0" : ""));
        }
        respond(ex, 200, "1");
    }

    private void logout(HttpExchange ex) throws IOException {
        logouts.incrementAndGet();
        final String sid = sessionId(ex);
        if (sid != null) {
            sessions.remove(sid);
        }
        respond(ex, 204);
    }

    private void stream(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        final OutputStream out = ex.getResponseBody();
        out.write(": open\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        try {
            stopped.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void recordHeaders(HttpExchange ex) {
        final Map<String, String> h = new HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.isEmpty() ? "" : v.get(0)));
        requestHeaders.add(h);
    }

    private static String sessionId(HttpExchange ex) {
        final List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return null;
        }
        for (String header : cookies) {
            for (String part : header.split(";")) {
                final String[] kv = part.trim().split("=", 2);
                if (kv.length == 2 && COOKIE_NAME.equals(kv[0])) {
                    return kv[1];
                }
            }
        }
        return null;
    }

    private static String readBody(HttpExchange ex) throws IOException {
        final String encoding = ex.getRequestHeaders().getFirst("Content-Encoding");
        final InputStream in = "gzip".equalsIgnoreCase(encoding) ? new GZIPInputStream(ex.getRequestBody())
            : ex.getRequestBody();
        return new String(readAll(in), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange ex, int status) throws IOException {
        drainRequest(ex);
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        drainRequest(ex);
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** Reads what is left of the request body: JDK 11's server would otherwise parse it as the next request. */
    private static void drainRequest(HttpExchange ex) throws IOException {
        readAll(ex.getRequestBody());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String base64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    /** Returns all header values recorded for the given (lower-case) header name, {@code null} entries skipped. */
    public List<String> headerValues(String name) {
        final List<String> values = new ArrayList<>();
        for (Map<String, String> h : requestHeaders) {
            if (h.get(name) != null) {
                values.add(h.get(name));
            }
        }
        return values;
    }
}
