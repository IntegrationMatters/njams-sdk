# HTTP Login Session

How the HTTP transport authenticates against nJAMS Server. Related: `sender-lifecycle.md` (sender group, pool and
shutdown, which this design hooks into).

## Server contract

1. A server session is obtained only by the explicit form login: `POST api/usermanagement/authentication` with
   `{"username", "password"}` as JSON, answered `200` with a `JSESSIONID` cookie. Basic authentication is stateless
   on the server and never yields a session.
2. Logout is `DELETE` on the same path; a session the server no longer knows is answered without error.
3. Authentication is optional on the server. With the ingest privilege check on, a request without a valid session
   is answered `401`; an authenticated user without the privilege gets `403`.

## Design

1. **Credentials decide.** With `njams.sdk.communication.http.user` set, every request carries the session cookie.
   Without it, the transport uses the server anonymously: no login, no logout, no authentication header.
2. **One session per identity per JVM.** The identity is the login URL, user and password. All senders and the SSE
   receiver of that identity share one session, across all `Njams` instances of the JVM (`LoginSession`).
3. **Lifecycle bound to its holders.** A connected `HttpSender` and a connected `HttpSseReceiver` each hold the
   session. When the last holder releases it, the session is logged out and ends: no login takes place until a
   holder registers again. A login still in progress at that moment is logged out as soon as it completes.
4. **Renewal.** A session the server rejects with `401` is renewed once and the request retried; a session that was
   just obtained is never renewed again for the same request. Concurrent requests share one login and its outcome,
   failure included. The session a renewal replaces is logged out.
5. **No fallback to Basic authentication.** A rejected login fails the request with the login's status.
6. **Only a non-expired `JSESSIONID` counts as a session.** A login answered without one fails the connection; a
   redirect is not followed.
7. Credentials and cookies are masked in the transport's trace log.

## Invariants

1. No network call runs while the session's monitor is held; closing a sender or the receiver never waits for a
   login in progress.
2. The total duration of a login is bounded, since every request of the identity may wait for it.
3. All clients of one `HttpClientFactory` share one connection pool, so the login's connection serves the requests
   after it.
4. No login per request: a session is obtained once and kept until it is rejected or its last holder releases it.

## Rejected alternatives

1. **Falling back to Basic authentication when the login fails:** a failed login is expected to fail with Basic
   authentication as well; if it does not, that is a server defect.
2. **Session affinity or several servers:** nJAMS Server does not support several servers behind a load balancer.

## Classes

`HttpClientFactory` (client construction, holding the session), `LoginSession` (the session of one identity),
`SessionAuthInterceptor` (authenticates requests), `HttpSender` and `HttpSseReceiver` (holders).
