/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.discordoauth.service;

import dev.chojo.aether.discordoauth.access.IOAuthToken;
import dev.chojo.aether.discordoauth.access.OAuthScope;
import dev.chojo.aether.discordoauth.configuration.DiscordOAuth;
import dev.chojo.aether.discordoauth.pojo.DiscordUser;
import dev.chojo.aether.discordoauth.pojo.TokenResponse;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.json.JavalinJackson3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ADiscordOAuthServiceTest {
    private static final String STATE = "abc";

    private Javalin discord;
    private Javalin app;
    private final List<DiscordUser> stored = new ArrayList<>();
    private final HttpClient client =
            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    /**
     * A service with the default handover and failure response.
     */
    private class StoringLogin extends ADiscordOAuthService {
        StoringLogin(DiscordClient client) {
            this(client, "https://frontend.example.com/");
        }

        StoringLogin(DiscordClient client, String host) {
            super(client, host);
        }

        @Override
        protected List<? extends IOAuthToken> getExpiringTokens(Instant instant) {
            return List.of();
        }

        @Override
        public String storeToken(DiscordUser user, TokenResponse token) {
            stored.add(user);
            return "session-" + token.accessToken();
        }
    }

    /**
     * A service that hands the session over as a cookie and sends failures back to the frontend.
     */
    private class CookieLogin extends StoringLogin {
        CookieLogin(DiscordClient client) {
            super(client);
        }

        @Override
        protected void completeLogin(Context ctx, String sessionToken, String nextPath) {
            ctx.cookie("session", sessionToken);
            ctx.redirect(frontendUrl(nextPath));
        }

        @Override
        protected void failLogin(Context ctx, String error, String message) {
            ctx.redirect(frontendUrl("/?login=failed"));
        }
    }

    @BeforeEach
    void setUp() {
        discord = Javalin.create(config -> {
                    config.jsonMapper(new JavalinJackson3(JsonMapper.builder().build(), false));
                    for (String prefix : List.of("", "/discord")) {
                        config.routes.post(
                                prefix + "/api/oauth2/token",
                                ctx -> ctx.json(Map.of(
                                        "access_token", prefix.isEmpty() ? "access" : "prefixed",
                                        "refresh_token", "refresh",
                                        "expires_in", 604800,
                                        "scope", "identify guilds",
                                        "token_type", "Bearer")));
                    }
                    config.routes.get("/api/users/@me", ctx -> ctx.json(Map.of("id", "42", "username", "nora")));
                })
                .start("127.0.0.1", 0);
    }

    @AfterEach
    void tearDown() {
        discord.stop();
        if (app != null) app.stop();
    }

    private DiscordClient discordClient() {
        return new DiscordClient(new DiscordOAuth(), URI.create("http://127.0.0.1:" + discord.port() + "/"));
    }

    private void serve(ADiscordOAuthService service) {
        app = Javalin.create(config -> {
                    config.jsonMapper(new JavalinJackson3(JsonMapper.builder().build(), false));
                    config.routes.get("/login", service::startDiscordLogin);
                    config.routes.get("/callback", service::handleDiscordCallback);
                })
                .start("127.0.0.1", 0);
    }

    private HttpResponse<String> get(String path, String cookie) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + path));
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    @Test
    void authorizeUrlPointsAtTheConfiguredAddress() {
        String url = discordClient().buildAuthorizeUrl("state").url();

        assertTrue(url.startsWith("http://127.0.0.1:" + discord.port() + "/oauth2/authorize?"), url);
        assertTrue(url.contains("state=state"), url);
    }

    @Test
    void theDefaultAddressIsDiscord() {
        String url =
                new DiscordClient(new DiscordOAuth()).buildAuthorizeUrl(null).url();

        assertTrue(url.startsWith("https://discord.com/oauth2/authorize?"), url);
    }

    @Test
    void loginStartSetsTheStateCookieAndRedirectsToDiscord() throws IOException, InterruptedException {
        serve(new CookieLogin(discordClient()));

        HttpResponse<String> response = get("/login?state=/settings", null);

        assertEquals(302, response.statusCode());
        assertTrue(location(response).contains("/oauth2/authorize?"), location(response));
        assertTrue(
                response.headers().allValues("Set-Cookie").stream()
                        .anyMatch(cookie -> cookie.startsWith(ADiscordOAuthService.STATE_COOKIE + "=")),
                response.headers().toString());
    }

    @Test
    void completedLoginGoesThroughTheHook() throws IOException, InterruptedException {
        serve(new CookieLogin(discordClient()));

        HttpResponse<String> response = get(
                "/callback?code=code&state=" + STATE + "::/settings", ADiscordOAuthService.STATE_COOKIE + "=" + STATE);

        assertEquals("https://frontend.example.com/settings", location(response));
        assertTrue(
                response.headers().allValues("Set-Cookie").stream()
                        .anyMatch(cookie -> cookie.startsWith("session=session-access")),
                response.headers().toString());
        assertEquals(List.of(new DiscordUser(42, null)), stored);
    }

    @Test
    void aWrongStateGoesThroughTheFailureHook() throws IOException, InterruptedException {
        serve(new CookieLogin(discordClient()));

        HttpResponse<String> response =
                get("/callback?code=code&state=" + STATE + "::/settings", ADiscordOAuthService.STATE_COOKIE + "=other");

        assertEquals("https://frontend.example.com/?login=failed", location(response));
        assertTrue(stored.isEmpty());
    }

    private HttpResponse<String> callback(String path) throws IOException, InterruptedException {
        return get(
                "/callback?code=code&state=" + STATE + "::" + URLEncoder.encode(path, StandardCharsets.UTF_8),
                ADiscordOAuthService.STATE_COOKIE + "=" + STATE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://elsewhere.example.com", "//elsewhere.example.com", "/\\elsewhere.example.com"})
    void pathsThatCouldLeaveTheFrontendReturnToItsRoot(String path) throws IOException, InterruptedException {
        serve(new CookieLogin(discordClient()));

        assertEquals("https://frontend.example.com/", location(callback(path)));
    }

    @ParameterizedTest
    @CsvSource({
        "https://frontend.example.com, /settings, https://frontend.example.com/settings?token=session-access",
        "https://frontend.example.com/, /settings, https://frontend.example.com/settings?token=session-access",
        "https://frontend.example.com, /settings?tab=1, https://frontend.example.com/settings?tab=1&token=session-access",
        "https://frontend.example.com/, /settings?tab=1, https://frontend.example.com/settings?tab=1&token=session-access"
    })
    void theDefaultHandoverPassesTheTokenInTheQuery(String host, String path, String expected)
            throws IOException, InterruptedException {
        serve(new StoringLogin(discordClient(), host));

        assertEquals(expected, location(callback(path)));
    }

    @Test
    void aMissingSlashAtTheEndOfTheAddressIsAdded() throws IOException, InterruptedException {
        String site = "http://127.0.0.1:" + discord.port() + "/discord";
        DiscordClient prefixed = new DiscordClient(new DiscordOAuth(), URI.create(site));

        String url = prefixed.buildAuthorizeUrl(null).url();
        assertTrue(url.startsWith(site + "/oauth2/authorize?"), url);
        assertEquals("prefixed", prefixed.exchangeCode("code").accessToken());
    }

    @Test
    void theConstructorSetsFixedScopes() {
        DiscordOAuth config =
                new DiscordOAuth("id", "secret", "https://app.example.com/callback", Set.of(OAuthScope.IDENTIFY));

        assertEquals(Set.of(OAuthScope.IDENTIFY), config.scopes());
        assertEquals(10, config.cacheRetentionMinutes());
        String url = new DiscordClient(config).buildAuthorizeUrl(null).url();
        assertTrue(url.contains("scope=identify"), url);
        assertTrue(url.contains("client_id=id"), url);
    }

    @Test
    void theDefaultFailureReturnsABadRequest() throws IOException, InterruptedException {
        serve(new StoringLogin(discordClient()));

        HttpResponse<String> response = get("/callback?state=" + STATE, null);

        assertEquals(400, response.statusCode());
        assertTrue(response.body().contains("Missing code"), response.body());
    }
}
