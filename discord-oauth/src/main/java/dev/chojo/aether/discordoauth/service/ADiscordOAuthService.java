/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.discordoauth.service;

import dev.chojo.aether.commonweb.error.ErrorResponseWrapper;
import dev.chojo.aether.discordoauth.access.IOAuthToken;
import dev.chojo.aether.discordoauth.configuration.DiscordOAuth;
import dev.chojo.aether.discordoauth.pojo.DiscordUser;
import dev.chojo.aether.discordoauth.pojo.TokenResponse;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import org.slf4j.Logger;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.slf4j.LoggerFactory.getLogger;

/**
 * Base service for handling Discord OAuth2 flow with Javalin.
 */
public abstract class ADiscordOAuthService {
    /**
     * The cookie holding the state of a login between its start and Discord's callback.
     */
    public static final String STATE_COOKIE = "oauth_state";

    private static final Logger log = getLogger(ADiscordOAuthService.class);
    private final DiscordClient discordClient;
    private final String host;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();

    /**
     * Creates a new Discord OAuth service. Call {@link #start()} once to refresh expiring tokens.
     *
     * @param config The Discord OAuth configuration
     * @param host   The frontend host to redirect back to after login
     */
    public ADiscordOAuthService(DiscordOAuth config, String host) {
        this(new DiscordClient(config), host);
    }

    /**
     * Creates a new Discord OAuth service with a client of your own, for example one for a stand-in of Discord in tests.
     * Call {@link #start()} once to refresh expiring tokens.
     *
     * @param client The Discord client
     * @param host   The frontend host to redirect back to after login
     */
    protected ADiscordOAuthService(DiscordClient client, String host) {
        this.discordClient = client;
        this.host = host;
    }

    /**
     * Schedules {@link #refreshExpiredTokens()} two minutes from now and every 60 minutes after that. Call it once.
     */
    public void start() {
        executor.scheduleAtFixedRate(this::refreshExpiredTokens, 2, 60, TimeUnit.MINUTES);
    }

    protected void refreshExpiredTokens() {
        log.info("Refreshing expired discord tokens");
        var expiringTokens = getExpiringTokens(Instant.now().plus(1, ChronoUnit.HOURS));
        for (var token : expiringTokens) {
            try {
                token.update(discordClient.refreshToken(token.refreshToken()));
                log.info("Refreshed discord access token for user {}", token.userId());
            } catch (Exception e) {
                token.delete();
                log.error("Failed to refresh discord access token for user {}", token.userId(), e);
            }
        }
    }

    /**
     * Get the tokens that will expire before the given instant.
     *
     * @param instant the instant to check
     * @return the tokens that will expire before the given instant
     * @see IOAuthToken
     */
    protected abstract List<? extends IOAuthToken> getExpiringTokens(Instant instant);

    /**
     * Starts the Discord login flow by redirecting the user to Discord.
     * <p>
     * A 'state' query parameter can be provided to be passed back after login.
     *
     * @param ctx The Javalin context
     */
    public void startDiscordLogin(Context ctx) {
        String next = ctx.queryParam("state");
        String serverState = UUID.randomUUID().toString().replace("-", "");
        Cookie cookie = new Cookie(STATE_COOKIE, serverState);
        cookie.setPath("/");
        cookie.setHttpOnly(true);
        cookie.setMaxAge(300);
        ctx.cookie(cookie);
        String composedState = serverState + "::" + (next != null ? next : "/");
        AuthorizeUrl url = discordClient.buildAuthorizeUrl(composedState);
        ctx.redirect(url.url());
    }

    /**
     * Handles the callback from Discord after the user has authorized the application.
     * <p>
     * The state Discord passes back is checked against the state cookie, then the code is exchanged, the user is loaded
     * and {@link #storeToken(DiscordUser, TokenResponse)} creates the session. {@link #completeLogin} then sends the
     * user back to the frontend; any failure goes to {@link #failLogin}.
     *
     * @param ctx The Javalin context
     */
    public void handleDiscordCallback(Context ctx) {
        String code = ctx.queryParam("code");
        String state = ctx.queryParam("state");
        if (code == null || code.isBlank()) {
            failLogin(ctx, "Invalid Request", "Missing code");
            return;
        }
        if (state == null || state.isBlank()) {
            failLogin(ctx, "Invalid Request", "Missing state");
            return;
        }
        try {
            String cookieState = ctx.cookie(STATE_COOKIE);
            String serverState;
            String nextPath = "/";
            int idx = state.indexOf("::");
            if (idx > 0) {
                serverState = state.substring(0, idx);
                nextPath = state.substring(idx + 2);
            } else {
                serverState = state;
            }
            if (cookieState == null || !cookieState.equals(serverState)) {
                failLogin(ctx, "Invalid State", "OAuth state validation failed");
                return;
            }

            var token = discordClient.exchangeCode(code);
            DiscordUser user = discordClient.user(token);
            String sessionToken = storeToken(user, token);

            if (!isFrontendPath(nextPath)) {
                nextPath = "/";
            }
            ctx.removeCookie(STATE_COOKIE, "/");
            completeLogin(ctx, sessionToken, nextPath);
        } catch (Exception e) {
            log.error("Discord OAuth Flow Failed", e);
            failLogin(ctx, "Discord OAuth Failed", e.getMessage());
        }
    }

    /**
     * Sends the user back to the frontend after a successful login.
     * <p>
     * By default the user is redirected to {@link #frontendUrl(String)} with the session token in a {@code token}
     * query parameter. Override it to hand the session over another way, for example as a cookie.
     * <p>
     * An exception thrown here is passed to {@link #failLogin}.
     *
     * @param ctx          The Javalin context
     * @param sessionToken The token {@link #storeToken(DiscordUser, TokenResponse)} returned
     * @param nextPath     The path of the frontend to return to, always starting with a single slash. Build the
     *                     redirect with {@link #frontendUrl(String)}, never with the path alone.
     */
    protected void completeLogin(Context ctx, String sessionToken, String nextPath) {
        String separator = nextPath.contains("?") ? "&" : "?";
        ctx.redirect(
                frontendUrl(nextPath) + separator + "token=" + URLEncoder.encode(sessionToken, StandardCharsets.UTF_8));
    }

    /**
     * Handles a callback that failed.
     * <p>
     * By default it returns status 400 with an {@link ErrorResponseWrapper}. Override it to send the user back to
     * the frontend instead.
     *
     * @param ctx     The Javalin context
     * @param error   A short title of the failure
     * @param message The detail of the failure
     */
    protected void failLogin(Context ctx, String error, String message) {
        ctx.status(HttpStatus.BAD_REQUEST).json(new ErrorResponseWrapper(error, message));
    }

    /**
     * The address of a path of the frontend.
     *
     * @param path The path, starting with a slash
     * @return The frontend host followed by the path
     */
    protected String frontendUrl(String path) {
        return (host.endsWith("/") ? host.substring(0, host.length() - 1) : host) + path;
    }

    private static boolean isFrontendPath(String path) {
        return path.startsWith("/") && !path.startsWith("//") && !path.startsWith("/\\");
    }

    /**
     * Handle the user after an oauth token was issued.
     *
     * @param user  the user
     * @param token the token
     * @return An access token that can be used to authenticate the user in the backend.
     */
    public abstract String storeToken(DiscordUser user, TokenResponse token);

    /**
     * Get the Discord client used by this service.
     *
     * @return the Discord client
     */
    public DiscordClient client() {
        return discordClient;
    }
}
