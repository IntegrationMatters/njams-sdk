package com.im.njams.sdk.communication.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.faizsiegeln.njams.messageformat.v4.logmessage.LogMessage;
import com.im.njams.sdk.Njams;
import com.im.njams.sdk.NjamsSettings;
import com.im.njams.sdk.Path;
import com.im.njams.sdk.common.NjamsSdkRuntimeException;
import com.im.njams.sdk.communication.NjamsSender;
import com.im.njams.sdk.communication.TestSender;
import com.im.njams.sdk.settings.ClientSettings;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * SDK-506: with credentials configured, the HTTP transport logs in once and uses the server session for all
 * requests, instead of authenticating every request; it logs out when its last connection closes.
 */
public class HttpSessionAuthTest {

    /** Unique per test: the login session is JVM-wide per identity, so no test may share one with another. */
    private final String USER = "sdk-" + UUID.randomUUID();
    private static final String PASSWORD = "secret";

    @Rule
    public FakeNjamsAuthServer server = new FakeNjamsAuthServer();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final List<AutoCloseable> closeables = new ArrayList<>();

    @After
    public void closeAll() throws Exception {
        for (int i = closeables.size() - 1; i >= 0; i--) {
            try {
                closeables.get(i).close();
            } catch (Exception e) {
                // best effort
            }
        }
    }

    private Map<String, String> props(String user, String password) {
        return props(server.baseUrl(), user, password);
    }

    private static Map<String, String> props(String baseUrl, String user, String password) {
        final Map<String, String> p = new HashMap<>();
        p.put(NjamsSettings.PROPERTY_COMMUNICATION, HttpSender.NAME);
        p.put(NjamsSettings.PROPERTY_HTTP_BASE_URL, baseUrl);
        p.put(NjamsSettings.PROPERTY_HTTP_DATAPROVIDER_SUFFIX, FakeNjamsAuthServer.SUFFIX);
        if (user != null) {
            p.put(NjamsSettings.PROPERTY_HTTP_USER, user);
            p.put(NjamsSettings.PROPERTY_HTTP_PASSWORD, password);
        }
        return p;
    }

    private static ClientSettings settings(Map<String, String> props) {
        return ClientSettings.from(new HashMap<>(props));
    }

    private HttpSender sender(Map<String, String> props) {
        final HttpSender sender = new HttpSender();
        sender.init(settings(props));
        closeables.add(sender::close);
        return sender;
    }

    private HttpSender connectedSender() {
        server.addUser(USER, PASSWORD);
        final HttpSender sender = sender(props(USER, PASSWORD));
        sender.connect();
        return sender;
    }

    private Map<String, String> groupProps() {
        final Map<String, String> p = props(USER, PASSWORD);
        p.put(NjamsSettings.PROPERTY_DISCARD_POLICY, "none");
        p.put(NjamsSettings.PROPERTY_MIN_SENDER_THREADS, "2");
        p.put(NjamsSettings.PROPERTY_MAX_SENDER_THREADS, "2");
        return p;
    }

    private static LogMessage logMessage(String logId) {
        final LogMessage msg = new LogMessage();
        msg.setLogId(logId);
        msg.setPath(">a>b>");
        return msg;
    }

    private static Throwable connectFailure(HttpSender sender) {
        try {
            sender.connect();
        } catch (NjamsSdkRuntimeException e) {
            return e.getCause() != null ? e.getCause() : e;
        }
        fail("connect must fail");
        return null;
    }

    private static boolean await(BooleanSupplier condition) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            Thread.sleep(10);
        }
        return true;
    }

    @Test
    public void continuousSendingOverHttpHoldsOneServerSession() {
        final HttpSender sender = connectedSender();
        for (int i = 0; i < 5; i++) {
            sender.send(logMessage("log-" + i), "client-1");
        }
        assertEquals(5, server.receivedBodies().size());
        assertEquals(1, server.sessionsCreated());
        assertEquals(0, server.basicAuthRequests());
    }

    @Test
    public void sendersAndReceiverOfOneClientShareOneSession() throws Exception {
        final HttpSender first = connectedSender();
        final HttpSender second = sender(props(USER, PASSWORD));
        second.connect();
        first.send(logMessage("log-1"), "client-1");
        second.send(logMessage("log-2"), "client-1");

        final HttpClientFactory receiverFactory = new HttpClientFactory(settings(props(USER, PASSWORD)),
            new URI(server.baseUrl() + "api/httpcommunication/subscribe"));
        final OkHttpClient client = receiverFactory.createClient();
        try (Response response = client.newCall(new Request.Builder()
            .url(server.baseUrl() + "api/httpcommunication/subscribe").get().build()).execute()) {
            assertEquals(200, response.code());
        }
        assertEquals(1, server.sessionsCreated());
    }

    @Test
    public void sendingContinuesInNewSessionAfterSessionIsKilledWhileIngestRequiresPrivilege() {
        server.setRequirePrivilege(true);
        final HttpSender sender = connectedSender();
        sender.send(logMessage("log-1"), "client-1");
        server.invalidateAllSessions();
        sender.send(logMessage("log-2"), "client-1");
        sender.send(logMessage("log-3"), "client-1");

        assertEquals(3, server.receivedBodies().size());
        assertEquals(2, server.sessionsCreated());
    }

    @Test
    public void expiredSessionWithoutPrivilegeCheckIsSentAnonymouslyWithoutNewLogin() {
        final HttpSender sender = connectedSender();
        sender.send(logMessage("log-1"), "client-1");
        server.invalidateAllSessions();
        sender.send(logMessage("log-2"), "client-1");

        assertEquals(2, server.receivedBodies().size());
        assertEquals(1, server.sessionsCreated());
        assertTrue(server.anonymousRequests() >= 1);
    }

    @Test
    public void failedLoginMakesConnectFailWithAuthorizationFailure() {
        server.addUser(USER, PASSWORD);
        final HttpSender sender = sender(props(USER, "wrong"));

        final Throwable cause = connectFailure(sender);

        assertTrue(cause.getMessage(), cause.getMessage().contains("Authorization failure"));
        assertEquals(0, server.basicAuthRequests());
    }

    @Test
    public void loginAnsweringServerErrorMakesConnectFailWithUnexpectedStatus() {
        server.addUser(USER, PASSWORD);
        server.setLoginStatus(500);
        final HttpSender sender = sender(props(USER, PASSWORD));

        final Throwable cause = connectFailure(sender);

        assertTrue(cause.getMessage(), cause.getMessage().contains("unexpected status 500"));
    }

    @Test
    public void differentUsersGetSeparateSessions() {
        final String userA = USER + "-a";
        final String userB = USER + "-b";
        server.addUser(userA, "pa");
        server.addUser(userB, "pb");
        final HttpSender senderA = sender(props(userA, "pa"));
        final HttpSender senderB = sender(props(userB, "pb"));
        senderA.connect();
        senderB.connect();
        senderA.send(logMessage("log-a"), "client-a");
        senderB.send(logMessage("log-b"), "client-b");

        assertEquals(2, server.sessionsCreated());
        assertTrue(server.receivedPrincipals().contains(userA));
        assertTrue(server.receivedPrincipals().contains(userB));
    }

    @Test
    public void withoutCredentialsIngestIsUsedAnonymouslyWithoutLoginOrLogout() {
        final HttpSender sender = sender(props(null, null));
        sender.connect();
        sender.send(logMessage("log-1"), "client-1");
        sender.close();

        assertEquals(1, server.receivedBodies().size());
        assertEquals("<anonymous>", server.receivedPrincipals().get(0));
        assertEquals(0, server.loginCount());
        assertEquals(0, server.logoutCount());
        assertTrue(server.headerValues("authorization").isEmpty());
        assertTrue(server.headerValues("cookie").isEmpty());
    }

    @Test
    public void freshSessionRejectedWith401IsNotRenewedAgain() throws Exception {
        server.addUser(USER, PASSWORD);
        server.setRejectSessions(true);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final OkHttpClient client =
            new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest)).createClient();

        try (Response response = client.newCall(new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build()).execute()) {
            assertEquals(401, response.code());
        }
        assertEquals(1, server.loginCount());
    }

    @Test
    public void concurrentRequestsAfterSessionLossLogInOnlyOnce() throws Exception {
        server.setRequirePrivilege(true);
        server.addUser(USER, PASSWORD);
        final List<HttpSender> senders = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            final HttpSender sender = sender(props(USER, PASSWORD));
            sender.connect();
            sender.send(logMessage("first-" + i), "client-1");
            senders.add(sender);
        }
        server.invalidateAllSessions();

        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final HttpSender sender = senders.get(i);
                final String logId = "second-" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    sender.send(logMessage(logId), "client-1");
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(16, server.receivedBodies().size());
        assertEquals(2, server.sessionsCreated());
    }

    @Test
    public void passwordWithJsonSpecialCharactersLogsIn() {
        final String password = "p\"a\\ss€";
        server.addUser(USER, password);
        final HttpSender sender = sender(props(USER, password));
        sender.connect();
        sender.send(logMessage("log-1"), "client-1");

        assertEquals(1, server.receivedBodies().size());
        assertEquals(1, server.sessionsCreated());
    }

    @Test
    public void loginWithoutSessionCookieMakesConnectFail() {
        server.addUser(USER, PASSWORD);
        server.setLoginWithoutCookie(true);
        final HttpSender sender = sender(props(USER, PASSWORD));

        connectFailure(sender);

        assertEquals(1, server.loginCount());
        assertTrue(server.receivedBodies().isEmpty());
    }

    @Test
    public void loginRedirectIsNotFollowedAndFailsConnect() {
        server.addUser(USER, PASSWORD);
        server.setLoginStatus(302);
        final HttpSender sender = sender(props(USER, PASSWORD));

        final Throwable cause = connectFailure(sender);

        assertTrue(cause.getMessage(), cause.getMessage().contains("unexpected status 302"));
        assertEquals(1, server.loginCount());
    }

    @Test
    public void renewalResendsCompressedBodyIntact() {
        server.setRequirePrivilege(true);
        server.addUser(USER, PASSWORD);
        final Map<String, String> p = props(USER, PASSWORD);
        p.put(NjamsSettings.PROPERTY_HTTP_COMPRESSION_ENABLED, "true");
        final HttpSender sender = sender(p);
        sender.connect();
        sender.send(logMessage("log-1"), "client-1");
        server.invalidateAllSessions();
        sender.send(logMessage("log-2"), "client-1");

        assertEquals(2, server.receivedBodies().size());
        assertTrue(server.receivedBodies().get(0).contains("log-1"));
        assertTrue(server.receivedBodies().get(1).contains("log-2"));
        assertEquals(2, server.sessionsCreated());
    }

    @Test
    public void closingTheLastSenderLogsOut() {
        final HttpSender first = connectedSender();
        final HttpSender second = sender(props(USER, PASSWORD));
        second.connect();
        first.send(logMessage("log-1"), "client-1");
        second.send(logMessage("log-2"), "client-1");

        first.close();
        assertEquals(0, server.logoutCount());
        second.close();
        assertEquals(1, server.logoutCount());
        assertEquals(0, server.activeSessions());
        second.close();
        assertEquals(1, server.logoutCount());
    }

    @Test
    public void shutdownOfTheSenderGroupLogsOutOnce() throws Exception {
        server.addUser(USER, PASSWORD);
        final NjamsSender group = new NjamsSender(settings(groupProps()));
        closeables.add(group::close);
        assertTrue(group.startWithTimeout(5000));
        for (int i = 0; i < 3; i++) {
            group.send(logMessage("log-" + i), "client-1");
        }
        assertTrue(await(() -> server.receivedBodies().size() == 3));

        group.close();

        assertEquals(1, server.logoutCount());
        assertEquals(0, server.activeSessions());
    }

    @Test
    public void receiverStopLogsOutWhenItIsTheLastHolder() {
        server.addUser(USER, PASSWORD);
        final Njams njams = new Njams(Path.of("SDK4", "SDK506"), "1.0", "test", TestSender.getSettings());
        final HttpSseReceiver receiver = new HttpSseReceiver();
        receiver.setNjams(njams);
        receiver.init(settings(props(USER, PASSWORD)));
        closeables.add(() -> {
            receiver.setShouldShutdown(true);
            receiver.stop();
        });

        receiver.connect();
        assertTrue(receiver.isConnected());
        assertEquals(1, server.sessionsCreated());

        receiver.setShouldShutdown(true);
        receiver.stop();
        assertEquals(1, server.logoutCount());
    }

    @Test
    public void closeCompletesWhenLogoutFails() throws Exception {
        final HttpSender sender = connectedSender();
        sender.send(logMessage("log-1"), "client-1");
        server.stopServer();

        sender.close();

        server.startServer();
        server.addUser(USER, PASSWORD);
        // the first attempt may hit a pooled connection to the stopped server; the reconnect loop retries likewise
        for (int attempt = 0; !sender.isConnected() && attempt < 3; attempt++) {
            try {
                sender.connect();
            } catch (NjamsSdkRuntimeException e) {
                // retry
            }
        }
        assertTrue(sender.isConnected());
        sender.send(logMessage("log-2"), "client-1");
        // a connect attempt failing on a stale pooled connection closes the sender, which logs out again
        assertTrue(server.loginCount() >= 1);
        assertEquals(1, server.activeSessions());
        assertEquals(1, server.receivedBodies().size());
    }

    @Test
    public void connectAfterLogoutLogsInAgain() {
        final HttpSender sender = connectedSender();
        sender.send(logMessage("log-1"), "client-1");
        sender.close();
        sender.connect();
        sender.send(logMessage("log-2"), "client-1");

        assertEquals(2, server.sessionsCreated());
        assertEquals(1, server.logoutCount());
        assertEquals(2, server.receivedBodies().size());
    }

    @Test
    public void sharedSenderLogsOutOnlyAfterItsLastUserClosesIt() throws Exception {
        server.addUser(USER, PASSWORD);
        final NjamsSender first = NjamsSender.takeSharedSender(settings(groupProps()));
        closeables.add(first::close);
        final NjamsSender second = NjamsSender.takeSharedSender(settings(groupProps()));
        closeables.add(second::close);
        assertTrue(first == second);
        assertTrue(first.startWithTimeout(5000));
        first.send(logMessage("log-1"), "client-1");
        assertTrue(await(() -> server.receivedBodies().size() == 1));

        closeables.remove(closeables.size() - 1);
        second.close();
        assertEquals(0, server.logoutCount());
        closeables.remove(closeables.size() - 1);
        first.close();
        assertEquals(1, server.logoutCount());
    }

    @Test
    public void twoUnsharedSenderGroupsOfOneIdentityShareTheSessionUntilBothClose() throws Exception {
        server.addUser(USER, PASSWORD);
        final NjamsSender first = new NjamsSender(settings(groupProps()));
        closeables.add(first::close);
        final NjamsSender second = new NjamsSender(settings(groupProps()));
        closeables.add(second::close);
        assertTrue(first.startWithTimeout(5000));
        assertTrue(second.startWithTimeout(5000));
        first.send(logMessage("log-1"), "client-1");
        second.send(logMessage("log-2"), "client-2");
        assertTrue(await(() -> server.receivedBodies().size() == 2));
        assertEquals(1, server.sessionsCreated());

        first.close();
        assertEquals(0, server.logoutCount());
        second.close();
        assertEquals(1, server.logoutCount());
    }

    @Test
    public void loginIngestAndLogoutWorkOverHttps() throws Exception {
        final File keystore = new File(tmp.getRoot(), "server.p12");
        final Process keytool = new ProcessBuilder(System.getProperty("java.home") + File.separator + "bin"
            + File.separator + "keytool", "-genkeypair", "-alias", "njams", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-storetype", "PKCS12",
            "-keystore", keystore.getAbsolutePath(), "-storepass", "changeit", "-keypass", "changeit", "-noprompt")
            .redirectErrorStream(true).start();
        assertTrue(keytool.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, keytool.exitValue());

        final FakeNjamsAuthServer https = new FakeNjamsAuthServer();
        https.useHttps(keystore, "changeit");
        https.addUser(USER, PASSWORD);
        https.startServer();
        try {
            final Map<String, String> p = props(https.baseUrl(), USER, PASSWORD);
            p.put(NjamsSettings.PROPERTY_HTTP_TRUSTSTORE_PATH, keystore.getAbsolutePath());
            p.put(NjamsSettings.PROPERTY_HTTP_TRUSTSTORE_TYPE, "PKCS12");
            p.put(NjamsSettings.PROPERTY_HTTP_TRUSTSTORE_PASSWORD, "changeit");
            final HttpSender sender = sender(p);
            sender.connect();
            sender.send(logMessage("log-1"), "client-1");
            sender.close();

            assertEquals(1, https.loginCount());
            assertEquals(1, https.receivedBodies().size());
            assertEquals(1, https.logoutCount());
        } finally {
            https.stopServer();
        }
    }

    @Test
    public void loginIngestAndLogoutGoThroughTheConfiguredProxy() throws Exception {
        final FakeNjamsAuthServer proxy = new FakeNjamsAuthServer();
        proxy.requireProxyCredentials("proxyUser", "proxyPw");
        proxy.addUser(USER, PASSWORD);
        proxy.startServer();
        try {
            final Map<String, String> p = props("http://njams.invalid/njams/", USER, PASSWORD);
            p.put(NjamsSettings.PROPERTY_HTTP_PROXY_HOST, "localhost");
            p.put(NjamsSettings.PROPERTY_HTTP_PROXY_PORT, String.valueOf(proxy.port()));
            p.put(NjamsSettings.PROPERTY_HTTP_PROXY_USER, "proxyUser");
            p.put(NjamsSettings.PROPERTY_HTTP_PROXY_PASSWORD, "proxyPw");
            final HttpSender sender = sender(p);
            sender.connect();
            sender.send(logMessage("log-1"), "client-1");
            sender.close();

            assertEquals(1, proxy.loginCount());
            assertEquals(1, proxy.receivedBodies().size());
            assertEquals(1, proxy.logoutCount());
            assertTrue(proxy.proxiedRequests() >= 4);
            assertFalse(proxy.headerValues("proxy-authorization").isEmpty());
        } finally {
            proxy.stopServer();
        }
    }

    @Test
    public void closeDoesNotWaitForALoginInProgress() throws Exception {
        final HttpSender first = connectedSender();
        final HttpSender second = sender(props(USER, PASSWORD));
        second.connect();
        first.send(logMessage("log-1"), "client-1");
        server.setRequirePrivilege(true);
        server.invalidateAllSessions();
        final CountDownLatch gate = new CountDownLatch(1);
        server.setLoginGate(gate);
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            final Future<?> sending = pool.submit(() -> first.send(logMessage("log-2"), "client-1"));
            assertTrue("the renewal login must be in progress", await(() -> server.loginCount() == 2));

            // must complete while the login is still blocked on the server
            pool.submit(second::close).get(10, TimeUnit.SECONDS);

            gate.countDown();
            sending.get(30, TimeUnit.SECONDS);
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    public void requestsQueuedBehindAFailedLoginShareItsFailure() throws Exception {
        server.addUser(USER, PASSWORD);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final OkHttpClient client =
            new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest)).createClient();
        final Request post = new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build();
        try (Response response = client.newCall(post).execute()) {
            assertEquals(200, response.code());
        }
        server.setRequirePrivilege(true);
        server.invalidateAllSessions();
        final CountDownLatch gate = new CountDownLatch(1);
        server.setLoginGate(gate);
        server.setLoginStatus(500);

        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    try (Response response = client.newCall(post).execute()) {
                        return response.code();
                    }
                }));
            }
            assertTrue("three requests must wait for the login of the fourth",
                await(() -> threadsWaitingForALogin() == 3));
            gate.countDown();
            for (Future<Integer> result : results) {
                assertEquals(500, (int) result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
        assertEquals(2, server.loginCount());
    }

    @Test
    public void requestsQueuedBehindALoginThatThrowsShareItsException() throws Exception {
        server.addUser(USER, PASSWORD);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final OkHttpClient client =
            new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest)).createClient();
        final Request post = new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build();
        try (Response response = client.newCall(post).execute()) {
            assertEquals(200, response.code());
        }
        server.setRequirePrivilege(true);
        server.invalidateAllSessions();
        final CountDownLatch gate = new CountDownLatch(1);
        server.setLoginGate(gate);
        server.setLoginWithoutCookie(true);

        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                results.add(pool.submit(() -> {
                    try (Response response = client.newCall(post).execute()) {
                        return response.code();
                    }
                }));
            }
            assertTrue("three requests must wait for the login of the fourth",
                await(() -> threadsWaitingForALogin() == 3));
            gate.countDown();
            for (Future<Integer> result : results) {
                try {
                    result.get(30, TimeUnit.SECONDS);
                    fail("every request must fail with the login's exception");
                } catch (ExecutionException e) {
                    assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof IOException);
                }
            }
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
        assertEquals(2, server.loginCount());
    }

    @Test
    public void loginAndRequestShareOneConnection() throws Exception {
        server.addUser(USER, PASSWORD);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final OkHttpClient client =
            new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest)).createClient();
        final Request post = new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build();

        try (Response response = client.newCall(post).execute()) {
            assertEquals(200, response.code());
        }

        assertEquals(1, server.loginCount());
        assertEquals(1, server.clientConnections());
    }

    @Test
    public void renewalLogsOutTheReplacedSession() throws Exception {
        server.addUser(USER, PASSWORD);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final OkHttpClient client =
            new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest)).createClient();
        final Request post = new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build();
        try (Response response = client.newCall(post).execute()) {
            assertEquals(200, response.code());
        }
        // the server rejects the still existing session, e.g. for a reason other than its expiry
        server.setRejectSessions(true);

        try (Response response = client.newCall(post).execute()) {
            assertEquals(401, response.code());
        }

        assertEquals(2, server.loginCount());
        assertTrue("the replaced session must be logged out", await(() -> server.activeSessions() == 1));
    }

    @Test
    public void requestAfterTheLastReleaseDoesNotLogInAgain() throws Exception {
        server.addUser(USER, PASSWORD);
        server.setRequirePrivilege(true);
        final String ingest = server.baseUrl() + "api/processing/ingest/" + FakeNjamsAuthServer.SUFFIX;
        final HttpClientFactory factory = new HttpClientFactory(settings(props(USER, PASSWORD)), new URI(ingest));
        final OkHttpClient client = factory.createClient();
        final Request post = new Request.Builder().url(ingest)
            .post(RequestBody.create("{}", HttpClientFactory.MEDIA_TYPE_JSON)).build();
        factory.holdSession();
        try (Response response = client.newCall(post).execute()) {
            assertEquals(200, response.code());
        }
        factory.releaseSession();
        assertTrue(await(() -> server.logoutCount() == 1));

        // a request still in flight when the last holder released the session
        try (Response response = client.newCall(post).execute()) {
            assertEquals(401, response.code());
        }

        assertEquals(1, server.loginCount());
        assertEquals(0, server.activeSessions());
    }

    @Test
    public void loginWithoutTheSessionCookieMakesConnectFail() {
        server.addUser(USER, PASSWORD);
        server.setLoginCookieName("AWSALB");
        final HttpSender sender = sender(props(USER, PASSWORD));

        connectFailure(sender);

        assertEquals(1, server.loginCount());
    }

    @Test
    public void lastReleaseDuringALoginLogsTheNewSessionOut() throws Exception {
        final HttpSender sender = connectedSender();
        sender.send(logMessage("log-1"), "client-1");
        server.setRequirePrivilege(true);
        server.invalidateAllSessions();
        final CountDownLatch gate = new CountDownLatch(1);
        server.setLoginGate(gate);
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            final Future<?> sending = pool.submit(() -> sender.send(logMessage("log-2"), "client-1"));
            assertTrue("the renewal login must be in progress", await(() -> server.loginCount() == 2));

            sender.close();
            gate.countDown();
            try {
                sending.get(30, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                // the closed sender's request may fail: its session is logged out as soon as it is obtained
            }
        } finally {
            gate.countDown();
            pool.shutdownNow();
        }
        assertTrue("the session obtained after the last release must be logged out",
            await(() -> server.activeSessions() == 0));
    }

    @Test
    public void loginWithAnExpiredSessionCookieMakesConnectFail() {
        server.addUser(USER, PASSWORD);
        server.setLoginCookieExpired(true);
        final HttpSender sender = sender(props(USER, PASSWORD));

        connectFailure(sender);

        assertEquals(1, server.loginCount());
    }

    private static long threadsWaitingForALogin() {
        return Thread.getAllStackTraces().values().stream()
            .filter(stack -> Arrays.stream(stack).anyMatch(f -> f.getClassName().equals(LoginSession.class.getName())
                && f.getMethodName().equals("awaitLogin")))
            .count();
    }
}
