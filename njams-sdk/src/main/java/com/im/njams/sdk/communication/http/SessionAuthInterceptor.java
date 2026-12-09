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

import com.im.njams.sdk.communication.http.LoginSession.LoginResult;
import com.im.njams.sdk.communication.http.LoginSession.Session;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Authenticates the requests of an HTTP client with the server session of its identity, renewing the session when
 * the server no longer accepts it.
 */
final class SessionAuthInterceptor implements Interceptor {

    private static final int UNAUTHORIZED = 401;

    private final LoginSession session;
    private final OkHttpClient loginClient;
    private final OkHttpClient logoutClient;

    SessionAuthInterceptor(LoginSession session, OkHttpClient loginClient, OkHttpClient logoutClient) {
        this.session = session;
        this.loginClient = loginClient;
        this.logoutClient = logoutClient;
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        final Request request = chain.request();
        Session current = session.current();
        final boolean fresh = current == null;
        if (fresh) {
            final LoginResult result = session.login(null, loginClient, logoutClient);
            if (result.session() == null) {
                return rejectedLogin(request, result.failedStatus());
            }
            current = result.session();
        }
        final Response response = chain.proceed(withSession(request, current));
        if (response.code() != UNAUTHORIZED || fresh) {
            return response;
        }
        HttpClientFactory.closeResponse(response);
        final LoginResult renewed = session.login(current, loginClient, logoutClient);
        if (renewed.session() == null) {
            return rejectedLogin(request, renewed.failedStatus());
        }
        return chain.proceed(withSession(request, renewed.session()));
    }

    private static Request withSession(Request request, Session session) {
        return request.newBuilder().header("Cookie", session.cookieHeader).build();
    }

    private static Response rejectedLogin(Request request, int status) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
            .message("No session").body(ResponseBody.create("", (MediaType) null)).build();
    }
}
