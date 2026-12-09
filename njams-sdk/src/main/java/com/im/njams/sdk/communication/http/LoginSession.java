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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.im.njams.sdk.utils.JsonUtils;

import okhttp3.Cookie;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The nJAMS server session of one identity (login URL, user, password), shared JVM-wide by every HTTP client of that
 * identity. It is obtained by logging in, renewed when the server no longer accepts it, and ended when no client uses
 * it anymore.
 */
final class LoginSession {

    private static final Logger LOG = LoggerFactory.getLogger(LoginSession.class);
    private static final int OK = 200;
    private static final int UNAUTHORIZED = 401;
    private static final String SESSION_COOKIE = "JSESSIONID";
    private static final ConcurrentMap<String, LoginSession> SESSIONS = new ConcurrentHashMap<>();

    /** An obtained server session; compared by identity. */
    static final class Session {
        final String cookieHeader;

        private Session(String cookieHeader) {
            this.cookieHeader = cookieHeader;
        }
    }

    /** The outcome of a login: either a session, or the status with which the server rejected the login. */
    static final class LoginResult {
        private final Session session;
        private final int failedStatus;

        private LoginResult(Session session, int failedStatus) {
            this.session = session;
            this.failedStatus = failedStatus;
        }

        /** @return the session, or {@code null} if the login was rejected. */
        Session session() {
            return session;
        }

        /** @return the status of the rejected login; only meaningful without a session. */
        int failedStatus() {
            return failedStatus;
        }
    }

    private final HttpUrl loginUrl;
    private final String user;
    private final String password;
    private volatile Session current;
    private volatile boolean lastLoginFailed;
    private CompletableFuture<LoginResult> pendingLogin;
    private boolean ended;
    private int holders;

    private LoginSession(HttpUrl loginUrl, String user, String password) {
        this.loginUrl = loginUrl;
        this.user = user;
        this.password = password;
    }

    /**
     * @return the one session of the given identity in this JVM.
     */
    static LoginSession forIdentity(HttpUrl loginUrl, String user, String password) {
        final String key = loginUrl + "\n" + user + "\n" + password;
        return SESSIONS.computeIfAbsent(key, k -> new LoginSession(loginUrl, user, password));
    }

    /** @return the current session, or {@code null} if there is none. */
    Session current() {
        return current;
    }

    /**
     * Returns a session that is not the given stale one, logging in if needed; concurrent callers share one login, and
     * the session it replaces is logged out. Once the session has ended, no login takes place.
     *
     * @param stale the session the server no longer accepted, or {@code null} if the caller had none.
     * @param loginClient the client to log in with.
     * @param logoutClient the client to log out replaced or orphaned sessions with.
     * @return the session, or the status that denied one: the server's rejection of the login, or 401 once the session
     *         has ended.
     * @throws IOException if the login request fails or yields no session cookie.
     */
    LoginResult login(Session stale, OkHttpClient loginClient, OkHttpClient logoutClient) throws IOException {
        final CompletableFuture<LoginResult> flight;
        final boolean leader;
        synchronized (this) {
            if (ended) {
                return new LoginResult(null, UNAUTHORIZED);
            }
            final Session existing = current;
            if (existing != null && existing != stale) {
                return new LoginResult(existing, 0);
            }
            current = null;
            leader = pendingLogin == null;
            if (leader) {
                pendingLogin = new CompletableFuture<>();
            }
            flight = pendingLogin;
        }
        if (!leader) {
            return awaitLogin(flight);
        }
        try {
            final LoginResult result = performLogin(loginClient);
            final Session orphan = finishLogin(result.session);
            flight.complete(result);
            if (stale != null && result.session != null) {
                logout(stale, logoutClient);
            }
            if (orphan != null) {
                logout(orphan, logoutClient);
            }
            return result;
        } catch (IOException | RuntimeException e) {
            finishLogin(null);
            flight.completeExceptionally(e);
            throw e;
        }
    }

    /** Registers one more holder of this session. */
    synchronized void hold() {
        holders++;
        ended = false;
    }

    /**
     * Unregisters one holder; when the last one is gone, the session ends: it is logged out on the server, and no new
     * login takes place until a holder registers again. A failed logout is ignored.
     *
     * @param logoutClient the client to log out with.
     */
    void release(OkHttpClient logoutClient) {
        final Session session;
        synchronized (this) {
            if (holders > 0) {
                holders--;
            }
            if (holders > 0) {
                return;
            }
            ended = true;
            session = current;
            if (session == null) {
                return;
            }
            current = null;
        }
        logout(session, logoutClient);
    }

    /**
     * Ends a login: the obtained session becomes current, unless the session ended meanwhile.
     *
     * @return the obtained session if it has no holder left and must be logged out again, otherwise {@code null}.
     */
    private synchronized Session finishLogin(Session session) {
        pendingLogin = null;
        if (session == null) {
            return null;
        }
        if (ended) {
            return session;
        }
        current = session;
        return null;
    }

    private void logout(Session session, OkHttpClient logoutClient) {
        final Request request = new Request.Builder().url(loginUrl).header("Cookie", session.cookieHeader)
            .delete().build();
        try (Response response = logoutClient.newCall(request).execute()) {
            LOG.debug("Logged out from {} as {} (status {}).", loginUrl, user, response.code());
        } catch (IOException | RuntimeException e) {
            LOG.debug("Logout from {} as {} failed; the server session expires on its own.", loginUrl, user, e);
        }
    }

    private LoginResult performLogin(OkHttpClient loginClient) throws IOException {
        final Map<String, String> body = new LinkedHashMap<>();
        body.put("username", user);
        body.put("password", password);
        final Request request = new Request.Builder().url(loginUrl)
            .header("Accept", "application/json, text/plain")
            .post(RequestBody.create(JsonUtils.serialize(body), HttpClientFactory.MEDIA_TYPE_JSON)).build();
        try (Response response = loginClient.newCall(request).execute()) {
            if (response.code() != OK) {
                logLoginFailure("Login to {} as {} failed with status {}.", response.code());
                return new LoginResult(null, response.code());
            }
            final long now = System.currentTimeMillis();
            final List<Cookie> cookies = Cookie.parseAll(loginUrl, response.headers()).stream()
                .filter(c -> c.expiresAt() > now).collect(Collectors.toList());
            if (cookies.stream().noneMatch(c -> SESSION_COOKIE.equals(c.name()))) {
                logLoginFailure("Login to {} as {} returned no session cookie (status {}).", response.code());
                throw new IOException("Login to " + loginUrl + " returned no session cookie");
            }
            lastLoginFailed = false;
            LOG.debug("Logged in to {} as {}.", loginUrl, user);
            return new LoginResult(
                new Session(cookies.stream().map(c -> c.name() + "=" + c.value()).collect(Collectors.joining("; "))),
                0);
        }
    }

    private static LoginResult awaitLogin(CompletableFuture<LoginResult> flight) throws IOException {
        try {
            return flight.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for a login");
        } catch (ExecutionException e) {
            throw new IOException("Login failed: " + e.getCause().getMessage(), e.getCause());
        }
    }

    private void logLoginFailure(String message, int status) {
        if (lastLoginFailed) {
            LOG.debug(message, loginUrl, user, status);
        } else {
            LOG.warn(message, loginUrl, user, status);
        }
        lastLoginFailed = true;
    }
}
