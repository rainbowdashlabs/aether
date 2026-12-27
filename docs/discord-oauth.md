---
title: Discord OAuth
sidebar_position: 6
---

# Discord OAuth

The `discord-oauth` module logs users in with Discord in a [Javalin](https://javalin.io) web app. It runs the OAuth2
authorization code flow, refreshes tokens before they expire and calls the Discord API on the user's behalf.

```kotlin
implementation("dev.chojo.aether:discord-oauth:2.0.0")
```

## Configuration

`DiscordOAuth` holds the settings of your Discord application:

| Key | Default | Meaning |
|---|---|---|
| `clientId` | `""` | The client id of your Discord application. |
| `clientSecret` | `""` | Its client secret. |
| `redirectUri` | `""` | The callback URL. It must be listed as a redirect in the Discord developer portal. |
| `cacheRetentionMinutes` | `10` | How long user, guild and connection data stays cached. |
| `scopes` | `IDENTIFY`, `EMAIL`, `GUILDS` | The scopes to ask for. |
| `prompt` | `NONE` | `NONE` skips the consent screen for users who agreed before, `CONSENT` always shows it. |

```yaml
discordOAuth:
  clientId: "1234567890123456789"
  clientSecret: secret
  redirectUri: https://api.example.com/auth/callback
  scopes: [IDENTIFY, EMAIL, GUILDS]
```

The class keeps its values in private fields. Read it with a mapper that can see private fields, for example
[Ocular](/ocular).

To set it up in code instead, for example with fixed scopes, use the constructor:

```java
DiscordOAuth config = new DiscordOAuth(
        clientId, clientSecret, redirectUri, Set.of(OAuthScope.IDENTIFY, OAuthScope.GUILDS));
```

The cache retention and the prompt keep their defaults then.

## Your service

Extend `ADiscordOAuthService`. You implement two methods:

| Method | What it should do |
|---|---|
| `storeToken(user, token)` | Store the Discord token for the user and return a session token of your own. The user is sent back to your web app with it. |
| `getExpiringTokens(instant)` | Return the stored tokens that expire before the given time. |

Your stored token implements `IOAuthToken`: user id, access token, refresh token, scopes and expiry, plus
`update(TokenResponse)` to save a refreshed token and `delete()` to remove it.

```java
public class LoginService extends ADiscordOAuthService {
    private final TokenRepository tokens;

    public LoginService(DiscordOAuth config, TokenRepository tokens) {
        super(config, "https://dashboard.example.com");
        this.tokens = tokens;
    }

    @Override
    public String storeToken(DiscordUser user, TokenResponse token) {
        return tokens.save(user.id(), token).sessionToken();
    }

    @Override
    protected List<? extends IOAuthToken> getExpiringTokens(Instant instant) {
        return tokens.expiringBefore(instant);
    }
}

LoginService loginService = new LoginService(config, tokens);
loginService.start();
```

The second constructor argument is the base URL of your web app, where users land after the login.

`start()` starts the token refresh: two minutes later and then every 60 minutes, every token that expires within the
next hour is refreshed and saved with `update`. A token that can not be refreshed is deleted. The service does not
call `start()` itself.

## Routes

Register the two handlers on your own routes. The callback route must match `redirectUri`:

```java
app.get("/auth/login", loginService::startDiscordLogin);
app.get("/auth/callback", loginService::handleDiscordCallback);
```

1. Your web app sends the user to `/auth/login?state=/settings`. The `state` parameter is the path to return to.
2. `startDiscordLogin` sets an `oauth_state` cookie (HttpOnly, five minutes) and redirects to Discord.
3. Discord sends the user to the callback. `handleDiscordCallback` checks the cookie, exchanges the code for a token,
   loads the user and calls `storeToken`.
4. The user is redirected to your web app at the requested path with `?token=<your session token>`.

By default, any error in the callback returns status 400 and an `ErrorResponseWrapper` (see
[Common web](./common-web.md)); the next section shows how to change this.

### Handing the session over another way

The token in the query string ends up in the browser history. Override `completeLogin` to hand the session over
another way, for example as an HttpOnly cookie, and `failLogin` to send the user back to the frontend instead of
returning JSON. `frontendUrl(path)` builds the address of a frontend path:

```java
@Override
protected void completeLogin(Context ctx, String sessionToken, String nextPath) {
    ctx.cookie(new Cookie("session", sessionToken, "/", 30 * 24 * 3600, true, true, null, SameSite.LAX));
    ctx.redirect(frontendUrl(nextPath));
}

@Override
protected void failLogin(Context ctx, String error, String message) {
    ctx.redirect(frontendUrl("/?login=failed"));
}
```

`nextPath` always starts with a single slash: a `state` that does not, or starts with `//` or `/\`, is replaced by
`/`. Always build the redirect with `frontendUrl(nextPath)`, never with `nextPath` alone, so the login cannot send users
to another site. An exception thrown in `completeLogin` is passed to `failLogin`.

### Your own flow

`DiscordClient` offers the steps of the flow on their own, for routes of your own: `buildAuthorizeUrl(state)`,
`exchangeCode(code)` and `refreshToken(refreshToken)`. Pass the client to the `ADiscordOAuthService(DiscordClient,
String)` constructor to share it.

`new DiscordClient(config, URI.create("http://127.0.0.1:8081/"))` connects to another address than
`https://discord.com/`, such as a stand-in in tests. The API is expected below `api/`, the consent page at
`oauth2/authorize`.

## Calling Discord

`client()` returns the `DiscordClient`. Each call takes the user's `IOAuthToken`:

| Method | Needs scope | Returns |
|---|---|---|
| `user(token)` | `IDENTIFY` (`EMAIL` for the address) | `DiscordUser` with id and mail address. |
| `guilds(token)` | `GUILDS` | The user's guilds as `DiscordGuild`. Empty without the scope. |
| `connections(token)` | `CONNECTIONS` | Linked accounts as `Connection`. Empty without the scope. |
| `guildMember(token, guildId)` | `GUILDS_MEMBERS_READ` | The user's `Member` in a guild, or `null`. |
| `joinGuild(data, token, botToken, guildId)` | `GUILDS_JOIN` | Adds the user to a guild your bot is in. Returns the new `Member`, or empty when the user is a member already. |
| `revokeToken(token)` | | Revokes the token at Discord and drops its cached data. |

`user`, `guilds` and `connections` are cached per access token for `cacheRetentionMinutes`. `user`, `guilds`,
`connections` and `joinGuild` throw when Discord answers with an error.
