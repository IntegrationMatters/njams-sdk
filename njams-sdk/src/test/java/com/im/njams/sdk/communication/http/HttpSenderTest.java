package com.im.njams.sdk.communication.http;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.faizsiegeln.njams.messageformat.v4.logmessage.LogMessage;
import com.im.njams.sdk.NjamsSettings;
import com.im.njams.sdk.common.NjamsSdkRuntimeException;
import com.im.njams.sdk.settings.ClientSettings;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Unit tests for {@link HttpSender}: configuration validation in {@link HttpSender#init} and the
 * send / retry / discard behaviour driven through a mocked {@link OkHttpClient}.
 */
public class HttpSenderTest {

    private static ClientSettings settings(Map<String, String> props) {
        return ClientSettings.from(new HashMap<>(props));
    }

    private static Map<String, String> validProps() {
        Map<String, String> props = new HashMap<>();
        props.put(NjamsSettings.PROPERTY_HTTP_BASE_URL, "http://localhost:8080/");
        props.put(NjamsSettings.PROPERTY_HTTP_DATAPROVIDER_SUFFIX, "myDp");
        return props;
    }

    private static HttpSender initializedSender() {
        HttpSender sender = new HttpSender();
        sender.init(settings(validProps()));
        return sender;
    }

    /** A sender with the retry delays removed, for tests that drive many failed attempts. */
    private static HttpSender fastSender(Map<String, String> props) {
        HttpSender sender = new HttpSender() {
            @Override
            protected long[] getSmoothingDelaysMs() {
                return new long[] { 0, 0, 0 };
            }

            @Override
            protected long getCongestionRetryDelayMs() {
                return 0;
            }
        };
        sender.init(settings(props));
        return sender;
    }

    private static LogMessage logMessage() {
        LogMessage msg = new LogMessage();
        msg.setLogId("log-1");
        msg.setPath(">a>b>");
        return msg;
    }

    private static Response response(HttpSender sender, int code) {
        Request dummy = new Request.Builder().url("http://localhost").build();
        return new Response.Builder().request(dummy).protocol(Protocol.HTTP_1_1).code(code).message("x").build();
    }

    private static OkHttpClient mockClientReturning(Response response) throws IOException {
        OkHttpClient client = mock(OkHttpClient.class);
        Call call = mock(Call.class);
        when(client.newCall(any(Request.class))).thenReturn(call);
        when(call.execute()).thenReturn(response);
        return client;
    }

    private static OkHttpClient mockClientThrowing() throws IOException {
        OkHttpClient client = mock(OkHttpClient.class);
        Call call = mock(Call.class);
        when(client.newCall(any(Request.class))).thenReturn(call);
        when(call.execute()).thenThrow(new IOException("connection refused"));
        return client;
    }

    @Test
    public void getNameIsHttp() {
        assertEquals(HttpSender.NAME, new HttpSender().getName());
    }

    @Test
    public void initFailsWhenSuffixMissing() {
        Map<String, String> props = new HashMap<>();
        props.put(NjamsSettings.PROPERTY_HTTP_BASE_URL, "http://localhost:8080/");
        try {
            new HttpSender().init(settings(props));
            fail("expected IllegalStateException for missing dataprovider suffix");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    @Test
    public void initFailsWhenBaseUrlMissing() {
        Map<String, String> props = new HashMap<>();
        props.put(NjamsSettings.PROPERTY_HTTP_DATAPROVIDER_SUFFIX, "myDp");
        try {
            new HttpSender().init(settings(props));
            fail("expected IllegalStateException for missing base url");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    @Test
    public void initBuildsIngestUrl() {
        HttpSender sender = initializedSender();
        assertNotNull(sender.url);
        assertTrue(sender.url.toString().contains("api/processing/ingest/myDp"));
    }

    @Test
    public void connectUsesEachInstancesOwnConnectivityCheckNotAnEarlierInstances() throws IOException {
        HttpSender sender1 = initializedSender();
        sender1.client = mockClientReturning(response(sender1, 200));
        sender1.connect();

        Map<String, String> props2 = validProps();
        props2.put(NjamsSettings.PROPERTY_HTTP_BASE_URL, "http://localhost:9090/");
        HttpSender sender2 = new HttpSender();
        sender2.init(settings(props2));
        sender2.client = mockClientReturning(response(sender2, 200));
        sender2.connect();

        // What this proves is that sender2's OWN client was used at all -- before the fix this was zero, since
        // sender2 silently inherited sender1's cached ConnectionTest. (The exact request count of a first connect
        // is pinned by firstConnectSendsOneConnectivityRequestAndLaterConnectsOneEach.)
        verify(sender2.client, atLeastOnce()).newCall(any(Request.class));
    }

    @Test
    public void firstConnectSendsOneConnectivityRequestAndLaterConnectsOneEach() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientReturning(response(sender, 200));

        sender.connect();
        // the probe that selects the connectivity-check variant doubles as the check itself: a second request
        // right after it could reuse a keep-alive connection the server already closed
        verify(sender.client, times(1)).newCall(any(Request.class));

        sender.close();
        sender.connect();
        verify(sender.client, times(2)).newCall(any(Request.class));
    }

    @Test
    public void connectSwitchesToTheLegacyCheckOnMethodNotAllowedWithOneRequestEach() throws IOException {
        HttpSender sender = initializedSender();
        OkHttpClient client = mock(OkHttpClient.class);
        Call call = mock(Call.class);
        when(client.newCall(any(Request.class))).thenReturn(call);
        when(call.execute()).thenReturn(response(sender, 405), response(sender, 200));
        sender.client = client;

        sender.connect();

        assertEquals("one HEAD that is answered 405, then one legacy GET", 2,
            mockingDetails(client).getInvocations().stream().filter(i -> i.getMethod().getName().equals("newCall"))
                .count());
    }

    @Test
    public void connectFailsWithClearMessageWhenConnectivityProbeGetsNoResponse() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientThrowing();
        try {
            sender.connect();
            fail("expected connect() to fail when the connectivity probe cannot reach the server");
        } catch (NjamsSdkRuntimeException expected) {
            assertFalse("a connectivity probe that gets no response must not surface as a NullPointerException",
                expected.getCause() instanceof NullPointerException);
        }
    }

    @Test
    public void sendSucceedsOnStatus200() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientReturning(response(sender, 200));
        sender.send(logMessage(), "session-1");
        verify(sender.client).newCall(any(Request.class));
    }

    @Test
    public void sendSucceedsOnStatus204() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientReturning(response(sender, 204));
        sender.send(logMessage(), "session-1");
        verify(sender.client).newCall(any(Request.class));
    }

    @Test
    public void sendThrowsHttpSendExceptionAfterRetriesOnIoError() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientThrowing();
        try {
            sender.send(logMessage(), "session-1");
            fail("expected HttpSendException after exhausting retries");
        } catch (HttpSendException expected) {
            // expected: communication failure triggers reconnect
        }
    }

    @Test
    public void sendThrowsRuntimeExceptionAfterRetriesOnErrorStatus() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientReturning(response(sender, 500));
        try {
            sender.send(logMessage(), "session-1");
            fail("expected exception after exhausting retries on error status");
        } catch (HttpSendException e) {
            fail("error status must not raise HttpSendException (no reconnect on message error)");
        } catch (NjamsSdkRuntimeException expected) {
            // expected: server returned an error status repeatedly
        }
    }

    @Test
    public void sendThrowsHttpStatusExceptionCarryingTheCodeAfterRetriesOnErrorStatus() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientReturning(response(sender, 503));
        try {
            sender.send(logMessage(), "session-1");
            fail("expected HttpStatusException after exhausting retries on error status");
        } catch (HttpStatusException expected) {
            assertEquals(503, expected.getStatusCode());
        }
    }

    @Test
    public void isCongestionTrueOnlyForTooManyRequests() {
        HttpSender sender = initializedSender();
        assertTrue(sender.isCongestion(new HttpStatusException(sender.url, 429)));
    }

    @Test
    public void isCongestionFalseForOtherStatusCodes() {
        HttpSender sender = initializedSender();
        assertFalse(sender.isCongestion(new HttpStatusException(sender.url, 404)));
        assertFalse(sender.isCongestion(new HttpStatusException(sender.url, 500)));
        // Deliberately not congestion: a proxy/gateway or app-level "not ready" signal can mean the actual
        // target is unreachable, not merely busy, and none of these lets the SDK tell the two apart.
        assertFalse(sender.isCongestion(new HttpStatusException(sender.url, 502)));
        assertFalse(sender.isCongestion(new HttpStatusException(sender.url, 503)));
        assertFalse(sender.isCongestion(new HttpStatusException(sender.url, 504)));
    }

    @Test
    public void isCongestionFalseForHttpSendException() {
        HttpSender sender = initializedSender();
        assertFalse(sender.isCongestion(new HttpSendException(sender.url, new IOException("connection refused"))));
    }

    @Test
    public void isCongestionFalseForNull() {
        assertFalse(initializedSender().isCongestion(null));
    }

    @Test
    public void isMessageRejectedTrueForPayloadTooLarge() {
        HttpSender sender = initializedSender();
        assertTrue(sender.isMessageRejected(new HttpStatusException(sender.url, 413)));
    }

    @Test
    public void isMessageRejectedFalseForOtherStatusCodes() {
        HttpSender sender = initializedSender();
        assertFalse(sender.isMessageRejected(new HttpStatusException(sender.url, 503)));
        assertFalse(sender.isMessageRejected(new HttpStatusException(sender.url, 500)));
    }

    @Test
    public void isMessageRejectedFalseForNull() {
        assertFalse(initializedSender().isMessageRejected(null));
    }

    @Test
    public void sendRetriesPastTransportRetryBudgetOnCongestionUnderConnectionLossPolicy() throws IOException {
        Map<String, String> props = validProps();
        props.put(NjamsSettings.PROPERTY_DISCARD_POLICY, "onconnectionloss");
        HttpSender sender = fastSender(props);
        OkHttpClient client = mock(OkHttpClient.class);
        Call call = mock(Call.class);
        when(client.newCall(any(Request.class))).thenReturn(call);
        // more failures than MAX_TRIES (20): proves congestion is never discarded or escalated into a throw
        final int congestionAttempts = 25;
        final int[] attempt = { 0 };
        when(call.execute()).thenAnswer(invocation -> {
            attempt[0]++;
            return response(sender, attempt[0] <= congestionAttempts ? 429 : 200);
        });
        sender.client = client;
        sender.send(logMessage(), "session-1");
        verify(sender.client, times(congestionAttempts + 1)).newCall(any(Request.class));
    }

    @Test
    public void sendDiscardsImmediatelyOnServiceUnavailableUnderConnectionLossPolicy() throws IOException {
        Map<String, String> props = validProps();
        props.put(NjamsSettings.PROPERTY_DISCARD_POLICY, "onconnectionloss");
        HttpSender sender = new HttpSender();
        sender.init(settings(props));
        // 503 is deliberately not congestion (an app-level "not ready" signal can outlast any retry budget), so
        // onconnectionloss must discard after the smoothing window rather than retry indefinitely.
        sender.client = mockClientReturning(response(sender, 503));
        try {
            sender.send(logMessage(), "session-1");
            fail("expected the rejected message to be reported to the SDK");
        } catch (HttpStatusException expected) {
            assertEquals(503, expected.getStatusCode());
        }
        verify(sender.client, times(4)).newCall(any(Request.class));
    }

    @Test
    public void payloadTooLargeThrowsOnTheFirstAttemptSoTheSdkCanDropTheMessage() throws IOException {
        Map<String, String> props = validProps();
        props.put(NjamsSettings.PROPERTY_DISCARD_POLICY, "none");
        HttpSender sender = new HttpSender();
        sender.init(settings(props));
        sender.client = mockClientReturning(response(sender, 413));
        try {
            sender.send(logMessage(), "session-1");
            fail("expected the rejected message to be reported to the SDK");
        } catch (HttpStatusException expected) {
            assertEquals(413, expected.getStatusCode());
        }
        verify(sender.client, times(1)).newCall(any(Request.class));
    }

    @Test
    public void connectionLossUnderConnectionLossPolicyIsReportedInsteadOfSilentlyDiscarded() throws IOException {
        Map<String, String> props = validProps();
        props.put(NjamsSettings.PROPERTY_DISCARD_POLICY, "onconnectionloss");
        HttpSender sender = new HttpSender();
        sender.init(settings(props));
        sender.client = mockClientThrowing();
        try {
            sender.send(logMessage(), "session-1");
            fail("a genuine connection loss must reach the SDK, not be swallowed by the sender");
        } catch (HttpSendException expected) {
            // expected: the pool retires the sender, reconnects and notifies listeners
        }
        // one attempt plus the bounded smoothing window
        verify(sender.client, times(4)).newCall(any(Request.class));
    }

    @Test
    public void discardPolicyDoesNotDelayTheApplicationOnAConnectionLoss() throws IOException {
        HttpSender sender = initializedSender();
        sender.client = mockClientThrowing();
        try {
            sender.send(logMessage(), "session-1");
            fail("expected the failure to be reported");
        } catch (HttpSendException expected) {
            // expected
        }
        verify(sender.client, times(1)).newCall(any(Request.class));
    }

    @Test
    public void isCongestionWalksTheCauseChain() {
        HttpSender sender = initializedSender();
        assertTrue("a wrapped 429 must still classify as congestion", sender.isCongestion(
            new NjamsSdkRuntimeException("Failed to send log message", new HttpStatusException(sender.url, 429))));
    }

    @Test
    public void isMessageRejectedWalksTheCauseChain() {
        HttpSender sender = initializedSender();
        assertTrue("a wrapped 413 must still classify as rejected", sender.isMessageRejected(
            new NjamsSdkRuntimeException("Failed to send log message", new HttpStatusException(sender.url, 413))));
    }

    private static Response responseWithBody(int code, ResponseBody body) {
        Request dummy = new Request.Builder().url("http://localhost").build();
        return new Response.Builder().request(dummy).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body)
            .build();
    }

    @Test
    public void sendClosesTheResponse() throws IOException {
        HttpSender sender = initializedSender();
        ResponseBody body = mock(ResponseBody.class);
        sender.client = mockClientReturning(responseWithBody(200, body));

        sender.send(logMessage(), "session-1");

        verify(body).close();
    }

    @Test
    public void connectClosesTheConnectionTestResponse() throws IOException {
        HttpSender sender = initializedSender();
        ResponseBody body = mock(ResponseBody.class);
        sender.client = mockClientReturning(responseWithBody(200, body));

        sender.connect();

        verify(body).close();
    }

    @Test
    public void headersForLogMasksCredentialsAndCookies() {
        String logged = HttpSender.headersForLog(Headers.of("Authorization", "Basic abc", "Cookie", "JSESSIONID=x",
            "Proxy-Authorization", "Basic def", "X-Test", "v"));

        assertTrue(logged, logged.contains("Authorization=***"));
        assertTrue(logged, logged.contains("Cookie=***"));
        assertTrue(logged, logged.contains("Proxy-Authorization=***"));
        assertTrue(logged, logged.contains("X-Test=v"));
        assertFalse(logged, logged.contains("abc") || logged.contains("def") || logged.contains("JSESSIONID=x"));
    }
}
