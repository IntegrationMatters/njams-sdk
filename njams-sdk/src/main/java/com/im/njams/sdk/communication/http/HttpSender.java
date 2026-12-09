/*
 * Copyright (c) 2026 Salesfive Integration Services GmbH
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"),
 * to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge,
 * publish, distribute, sublicense,
 * and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to
 * the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or substantial portions of
 * the Software.
 *
 * The Software shall be used for Good, not Evil.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO
 * THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE
 * FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE
 * SOFTWARE OR THE USE OR OTHER DEALINGS
 * IN THE SOFTWARE.
 */
package com.im.njams.sdk.communication.http;

import static com.im.njams.sdk.NjamsSettings.PROPERTY_HTTP_BASE_URL;
import static com.im.njams.sdk.NjamsSettings.PROPERTY_HTTP_DATAPROVIDER_SUFFIX;
import static com.im.njams.sdk.communication.MessageHeaders.*;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.apache.kafka.common.Uuid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.faizsiegeln.njams.messageformat.v4.common.CommonMessage;
import com.faizsiegeln.njams.messageformat.v4.common.MessageVersion;
import com.faizsiegeln.njams.messageformat.v4.logmessage.LogMessage;
import com.faizsiegeln.njams.messageformat.v4.projectmessage.ProjectMessage;
import com.faizsiegeln.njams.messageformat.v4.tracemessage.TraceMessage;
import com.im.njams.sdk.NjamsSettings;
import com.im.njams.sdk.common.NjamsSdkRuntimeException;
import com.im.njams.sdk.communication.AbstractSender;
import com.im.njams.sdk.settings.ClientSettings;
import com.im.njams.sdk.communication.ConnectionStatus;
import com.im.njams.sdk.communication.fragments.SplitSupport;
import com.im.njams.sdk.communication.fragments.SplitSupport.SplitIterator;
import com.im.njams.sdk.utils.JsonUtils;
import com.im.njams.sdk.utils.StringUtils;

import okhttp3.Headers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Request.Builder;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Sends Messages via HTTP to nJAMS
 *
 * @author bwand
 */
public class HttpSender extends AbstractSender {
    @FunctionalInterface
    private interface TestCall {
        Response execute() throws IOException;
    }

    private static class ConnectionTest {
        private final URL url;
        private final TestCall request;
        private final String method;

        private ConnectionTest(URL url, TestCall request, String method) {
            this.url = url;
            this.request = request;
            this.method = method;
        }

        /** @return the response status, or {@code null} if the call failed. */
        private Integer execute() {
            try {
                final Response response = request.execute();
                final int status = response.code();
                HttpClientFactory.closeResponse(response);
                LOG.debug("{} response={}", this, status);
                return status;
            } catch (IOException e) {
                LOG.debug("{} test call failed", this, e);
                return null;
            }
        }

        @Override
        public String toString() {
            return "ConnectionTest[" + method + " " + url + "]";
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(HttpSender.class);
    /** The extract bytes limit of RESTEasy in nJAMS server when using gzip compression (200 MB). */
    private static final int HTTP_COMPRESSION_MAX_SIZE_DEFAULT = 200 * 1024 * 1024;
    /**
     * Name of the HTTP(s) communication implementation.
     */
    public static final String NAME = "HTTP";

    /**
     * this is the API path to the nJAMS ingest service
     */
    private static final String INGEST_API_PATH = "api/processing/ingest/";
    private static final String LEGACY_CONNECTION_TEST_PATH = "api/public/version";

    private static final Set<String> MASKED_HEADERS =
        new HashSet<>(Arrays.asList("authorization", "proxy-authorization", "cookie"));

    private static final int OK = 200;
    private static final int NO_CONTENT = 204;
    private static final int UNAUTHORIZED = 401;
    private static final int FORBIDDEN = 403;
    private static final int NOT_FOUND = 404;
    private static final int METHOD_NOT_ALLOWED = 405;
    private static final int PAYLOAD_TOO_LARGE = 413;
    private static final int TOO_MANY_REQUESTS = 429;

    protected URL url;
    protected OkHttpClient client;
    protected HttpClientFactory clientFactory;
    private SplitSupport splitSupport;

    private enum ConnectionTestMode {
        /** Initial value that triggers trying {@link #STANDARD} first, then falling back to {@link #LEGACY} */
        DETECT,
        /** Standard connection test using <code>HEAD</code> on ingest resource (since nJAMS 5.3.4) */
        STANDARD,
        /** Fallback connection test just checking nJAMS' public API */
        LEGACY
    }

    private ConnectionTest connectionTest = null;

    /**
     * Initializes this sender via the given settings.
     * <p>
     * Valid settings are:
     * <ul>
     * <li>{@value NjamsSettings#PROPERTY_HTTP_BASE_URL}
     * <li>{@value NjamsSettings#PROPERTY_HTTP_DATAPROVIDER_SUFFIX}
     * </ul>
     *
     * @param settings the settings needed to initialize
     */
    @Override
    public void init(ClientSettings settings) {
        super.init(settings);
        try {
            final String suffix = settings.getProperty(PROPERTY_HTTP_DATAPROVIDER_SUFFIX);
            if (StringUtils.isBlank(suffix)) {
                throw new NjamsSdkRuntimeException(
                    "Required parameter " + PROPERTY_HTTP_DATAPROVIDER_SUFFIX + " is missing.");
            }
            final URI uri = createUri(INGEST_API_PATH + suffix);
            url = uri.toURL();
            splitSupport = new SplitSupport(settings, getMaxMessageSize(settings));
            clientFactory = new HttpClientFactory(settings, uri);
            LOG.debug("Initialized sender with URL {}", uri);
        } catch (final Exception e) {
            LOG.debug("Could not initialize sender with URL {}", url, e);
            throw new IllegalStateException("Could not initialize http sender", e);
        }
    }

    private int getMaxMessageSize(final ClientSettings settings) {
        if (!settings.getBool(NjamsSettings.PROPERTY_HTTP_COMPRESSION_ENABLED, false)) {
            return -1;
        }
        // only applies to compressed messages
        return HTTP_COMPRESSION_MAX_SIZE_DEFAULT;
    }

    private URI createUri(String path) throws URISyntaxException {
        final String base = createBaseUri();
        return new URI(base + path);
    }

    private String createBaseUri() {
        String base = settings.getProperty(PROPERTY_HTTP_BASE_URL);
        if (StringUtils.isBlank(base)) {
            throw new NjamsSdkRuntimeException("Required parameter " + PROPERTY_HTTP_BASE_URL + " is missing.");
        }
        if (base.charAt(base.length() - 1) != '/') {
            base += "/";
        }
        return base;
    }

    /**
     * Create the HTTP Client for Events.
     */
    @Override
    public synchronized void connect() {
        if (isConnected()) {
            return;
        }
        try {
            setConnectionStatus(ConnectionStatus.CONNECTING);
            if (client == null) {
                client = clientFactory.createClient();
            }
            clientFactory.holdSession();
            testConnection();
            setConnectionStatus(ConnectionStatus.CONNECTED);
        } catch (final Exception e) {
            close();
            if (e instanceof NjamsSdkRuntimeException) {
                throw e;
            }
            throw new NjamsSdkRuntimeException("Failed to connect", e);
        }
    }

    /**
     * Checks that the target is reachable. This instance's first call also selects the connection test variant (a
     * {@code 405} on {@code HEAD} selects the legacy one): that selecting request is itself the check, so a first
     * connect needs no second request on the connection the probe has just used. Later calls run the cached test
     * once. Only ever called from {@link #connect()}, which is {@code synchronized} per instance.
     */
    private void testConnection() {
        ConnectionTest testCon = connectionTest;
        final Integer status;
        if (testCon == null) {
            testCon = getConnectionTest(ConnectionTestMode.STANDARD);
            Integer probe = testCon.execute();
            if (probe != null && probe == METHOD_NOT_ALLOWED) {
                // 405 -> The server does not know about HEAD on that resource -> use legacy fallback
                testCon = getConnectionTest(ConnectionTestMode.LEGACY);
                LOG.info("Switched to legacy http connection test implementation.");
                probe = testCon.execute();
            }
            connectionTest = testCon;
            status = probe;
        } else {
            status = testCon.execute();
        }
        if (status != null) {
            if (status == OK || status == NO_CONTENT) {
                return;
            }
            if (status == NOT_FOUND) {
                throw new IllegalStateException("No active dataprovider found at: " + testCon.url);
            }
            if (status == UNAUTHORIZED || status == FORBIDDEN) {
                throw new IllegalStateException(
                    "Authorization failure; received status " + status + " from " + testCon);
            }
            throw new IllegalStateException("Received unexpected status " + status + " from: " + testCon);
        }
        throw new IllegalStateException("No response from: " + testCon);

    }

    private ConnectionTest getConnectionTest(ConnectionTestMode mode) {
        if (mode == ConnectionTestMode.LEGACY) {
            // Fallback for old nJAMS not implementing HEAD; however, this does not tell whether a DP is
            // listening on the requested path suffix, but it confirms that a server is listening on that address
            try {
                final URI uri = createUri(LEGACY_CONNECTION_TEST_PATH);
                return new ConnectionTest(uri.toURL(),
                    () -> client.newCall(
                        new Request.Builder().addHeader("Content-Length", "0").url(uri.toURL()).get().build())
                        .execute(),
                    "GET");
            } catch (URISyntaxException | MalformedURLException e) {
                // actually, this cannot happen since creating the actual ingest URI would have failed before
                throw new IllegalArgumentException(e);
            }
        }
        return new ConnectionTest(url,
            () -> client.newCall(new Request.Builder().addHeader("Content-Length", "0").url(url).head().build())
                .execute(),
            "HEAD");

    }

    /**
     * Disconnects this sender and releases its hold on the server session; the last release logs the session out.
     */
    @Override
    public void close() {
        setConnectionStatus(ConnectionStatus.DISCONNECTED);
        if (clientFactory != null) {
            clientFactory.releaseSession();
        }
    }

    @Override
    protected void send(final LogMessage msg, String clientSessionId) {
        try {
            LOG.trace("Sending log message {}", msg.getLogId());
            tryToSend(msg, createHeaders(msg, clientSessionId));
        } catch (final Exception ex) {
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            throw new NjamsSdkRuntimeException("Failed to send log message", ex);
        }
    }

    @Override
    protected void send(final ProjectMessage msg, String clientSessionId) {
        try {
            LOG.trace("Sending project message for {}", msg.getPath());
            tryToSend(msg, createHeaders(msg, clientSessionId));
        } catch (final Exception ex) {
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            throw new NjamsSdkRuntimeException("Failed to send project message", ex);
        }
    }

    @Override
    protected void send(TraceMessage msg, String clientSessionId) throws NjamsSdkRuntimeException {
        try {
            LOG.trace("Sending TraceMessage for {}", msg.getPath());
            tryToSend(msg, createHeaders(msg, clientSessionId));
        } catch (final Exception ex) {
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            throw new NjamsSdkRuntimeException("Failed to send trace message", ex);
        }
    }

    /**
     * For compatibility reasons both the common nJAMS headers and the Nginx compatible headers are added here.
     * @param msg
     * @param clientSessionId
     * @return
     */
    private Map<String, String> createHeaders(CommonMessage msg, String clientSessionId) {
        final Map<String, String> headers = new TreeMap<>();
        headers.put(NJAMS_MESSAGEVERSION_HTTP_HEADER, MessageVersion.V4.toString());
        headers.put(NJAMS_MESSAGEVERSION_HEADER, MessageVersion.V4.toString());
        headers.put(NJAMS_PATH_HTTP_HEADER, msg.getPath());
        headers.put(NJAMS_PATH_HEADER, msg.getPath());
        if (clientSessionId != null) {
            headers.put(NJAMS_CLIENTID_HTTP_HEADER, clientSessionId);
            headers.put(NJAMS_CLIENTID_HEADER, clientSessionId);
        }
        final String msgType;
        if (msg instanceof LogMessage) {
            msgType = MESSAGETYPE_EVENT;
            headers.put(NJAMS_LOGID_HTTP_HEADER, ((LogMessage) msg).getLogId());
            headers.put(NJAMS_LOGID_HEADER, ((LogMessage) msg).getLogId());
        } else if (msg instanceof ProjectMessage) {
            msgType = MESSAGETYPE_PROJECT;
        } else if (msg instanceof TraceMessage) {
            msgType = MESSAGETYPE_TRACE;
        } else {
            throw new IllegalArgumentException("Unknown message type: " + msg.getClass());
        }
        headers.put(NJAMS_MESSAGETYPE_HTTP_HEADER, msgType);
        headers.put(NJAMS_MESSAGETYPE_HEADER, msgType);
        return headers;
    }

    private void tryToSend(final CommonMessage msg, final Map<String, String> headers)
        throws Exception {
        final String data = JsonUtils.serialize(msg);
        if (splitSupport.isSplitting()) {
            final SplitIterator chunks = splitSupport.iterator(data);
            final String messageKey;
            if (chunks.size() > 1) {
                if (msg instanceof LogMessage) {
                    messageKey = ((LogMessage) msg).getLogId() + System.currentTimeMillis();
                } else {
                    // ensure same key for all chunks
                    messageKey = Uuid.randomUuid().toString();
                }
            } else {
                messageKey = null;
            }
            while (chunks.hasNext()) {
                final String chunk = chunks.next();
                splitSupport.addChunkHeaders(headers::put, chunks.currentIndex(), chunks.size(), messageKey);
                sendChunk(chunk, headers);
            }
        } else {
            sendChunk(data, headers);
        }
        LOG.trace("Sent message: headers={},\n{}", headers, data);
    }

    private void sendChunk(final String json, final Map<String, String> headers) throws Exception {
        sendWithRetry(() -> {
            final int responseStatus;
            try {
                responseStatus = send(json, headers);
            } catch (Exception ex) {
                LOG.trace("Failed to send to {}:\n{}\nheaders={}", url, json, headers, ex);
                // A client-side failure: wrapping it in HttpSendException is what tells the SDK to reconnect
                // the command receiver too, which a mere error status must not do.
                throw new HttpSendException(url, ex);
            }
            if (responseStatus != OK && responseStatus != NO_CONTENT) {
                throw new HttpStatusException(url, responseStatus);
            }
        });
    }

    private int send(final String msg, final Map<String, String> headers) throws IOException {
        if (LOG.isTraceEnabled()) {
            LOG.trace("Business-headers={}\nbody={}", headers, msg);
        }
        final Builder requestBuilder =
            new Request.Builder().url(url).post(RequestBody.create(msg, HttpClientFactory.MEDIA_TYPE_JSON));
        headers.entrySet().forEach(e -> requestBuilder.header(e.getKey(), e.getValue()));
        requestBuilder.header("Content-Length", String.valueOf(msg.getBytes("UTF-8").length));
        final Response response = client.newCall(requestBuilder.build()).execute();
        try {
            if (LOG.isTraceEnabled()) {
                // logging request headers after execution to ensure that all interceptors adding headers have been
                // executed
                LOG.trace("Protocol-headers={}", headersForLog(response.request().headers()));
                LOG.trace("POST response: {}", response.code());
            }
            return response.code();
        } finally {
            HttpClientFactory.closeResponse(response);
        }
    }

    /**
     * @return the given headers for logging, with the values of credential and session headers masked.
     */
    static String headersForLog(final Headers headers) {
        return StreamSupport.stream(headers.spliterator(), false)
            .map(h -> h.getFirst() + "=" + (MASKED_HEADERS.contains(h.getFirst().toLowerCase(Locale.ROOT)) ? "***"
                : h.getSecond()))
            .collect(Collectors.joining(", ", "[", "]"));
    }

    @Override
    public String getName() {
        return NAME;
    }

    /**
     * Logs a send failure with the HTTP detail the shared retry handling does not have: the status code and the
     * target URL, plus the setting to check when the target rejected the payload outright.
     *
     * @param outcome what the SDK decided about this failure.
     * @param failure the failure itself.
     */
    @Override
    protected void logError(SendFailureOutcome outcome, Throwable failure) {
        final int status = statusOf(failure);
        switch (outcome) {
        case MESSAGE_REJECTED:
            LOG.error("Server permanently rejected the message with status {} from {}; discarding it. "
                + "Check {} or the target's payload size limit.", status, url,
                NjamsSettings.PROPERTY_MAX_MESSAGE_SIZE);
            break;
        case DISCARDED_BY_POLICY:
            LOG.debug("Applying discard policy [{}] after status {} from {}. Message discarded.", discardPolicy,
                status, url);
            break;
        case ESCALATING:
            if (isMessageRejected(failure) || isCongestion(failure)) {
                LOG.debug("Server responded with status {} from {}; escalating to discard policy [{}].",
                    status, url, discardPolicy);
            } else {
                LOG.warn("The nJAMS server HTTP endpoint {} could not be reached (status {}).", url, status);
            }
            break;
        default:
            LOG.debug("Retrying send to {} after failure (status {}).", url, status, failure);
            break;
        }
    }

    /**
     * Identifies a repeated {@code 429} (Too Many Requests) response as congestion: an explicit rate-limit signal
     * from an otherwise healthy target, expected to clear on its own without help. {@code 502}/{@code 503}/
     * {@code 504} are deliberately <em>not</em> treated as congestion, even though they can also be transient: all
     * three are commonly emitted by a reverse proxy/gateway in front of the actual nJAMS Server, or by the
     * application itself to signal it is not currently processing requests — meaning the thing the SDK actually
     * depends on may be unreachable or not ready, not merely busy — and none of them lets the SDK tell that case
     * apart from a genuinely dead target. Any other failure — including a client-side I/O failure
     * ({@link HttpSendException}) or any other status code — is likewise treated as a real connection problem.
     * This classification holds anywhere in the failure's cause chain, not just at the top level.
     *
     * @param failure the failure that was reported.
     * @return {@code true} only for a repeated {@code 429} response.
     */
    @Override
    protected boolean isCongestion(Throwable failure) {
        return statusOf(failure) == TOO_MANY_REQUESTS;
    }

    /**
     * Identifies a {@code 413} response as a message the target will never accept, no matter how often it is
     * retried or how healthy the connection is. This classification holds anywhere in the failure's cause chain,
     * not just at the top level.
     *
     * @param failure the failure that was reported.
     * @return {@code true} only for a {@code 413} status.
     */
    @Override
    protected boolean isMessageRejected(Throwable failure) {
        return statusOf(failure) == PAYLOAD_TOO_LARGE;
    }

    /** Guards against a pathological transport exception whose cause chain loops back on itself. */
    private static final int MAX_CAUSE_DEPTH = 32;

    /** @return the status code reported anywhere in the failure's cause chain, or -1 if none was. */
    private static int statusOf(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            if (current instanceof HttpStatusException) {
                return ((HttpStatusException) current).getStatusCode();
            }
            final Throwable cause = current.getCause();
            if (cause == current) {
                return -1;
            }
            current = cause;
        }
        return -1;
    }

}
