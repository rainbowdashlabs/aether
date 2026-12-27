/*
 *     SPDX-License-Identifier: LGPL-3.0-or-later
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */

package dev.chojo.aether.discordoauth.configuration;

import dev.chojo.aether.discordoauth.access.OAuthScope;

import java.util.Set;

/**
 * Configuration for Discord OAuth.
 */
@SuppressWarnings({"FieldMayBeFinal", "FieldCanBeLocal"})
public class DiscordOAuth {
    private String clientId = "";
    private String clientSecret = "";
    private String redirectUri = "";
    private int cacheRetentionMinutes = 10;
    private Set<OAuthScope> scopes = Set.of(OAuthScope.IDENTIFY, OAuthScope.EMAIL, OAuthScope.GUILDS);
    private Prompt prompt = Prompt.NONE;

    /**
     * Creates the configuration with its defaults, for a mapper that fills the fields from a file.
     */
    public DiscordOAuth() {}

    /**
     * Creates the configuration in code, for an app that keeps the settings of its Discord application elsewhere and
     * requests fixed scopes. The cache retention and the prompt keep their defaults.
     *
     * @param clientId     The Discord client ID
     * @param clientSecret The Discord client secret
     * @param redirectUri  The redirect URI registered in the Discord developer portal
     * @param scopes       The OAuth scopes to request
     */
    public DiscordOAuth(String clientId, String clientSecret, String redirectUri, Set<OAuthScope> scopes) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.scopes = Set.copyOf(scopes);
    }

    /**
     * @return The Discord client ID
     */
    public String clientId() {
        return clientId;
    }

    /**
     * @return The Discord client secret
     */
    public String clientSecret() {
        return clientSecret;
    }

    /**
     * @return The redirect URI registered in the Discord developer portal
     */
    public String redirectUri() {
        return redirectUri;
    }

    /**
     * @return The number of minutes to retain user data in cache
     */
    public int cacheRetentionMinutes() {
        return cacheRetentionMinutes;
    }

    /**
     * @return The OAuth scopes to request, space-separated
     */
    public Set<OAuthScope> scopes() {
        return scopes;
    }

    /**
     * @return The prompt type for the authorization page
     */
    public Prompt prompt() {
        return prompt;
    }
}
