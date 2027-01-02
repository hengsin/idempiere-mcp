/**********************************************************************
* This file is part of iDempiere ERP Open Source                      *
* http://www.idempiere.org                                            *
*                                                                     *
* Copyright (C) Contributors                                          *
*                                                                     *
* This program is free software; you can redistribute it and/or       *
* modify it under the terms of the GNU General Public License         *
* as published by the Free Software Foundation; either version 2      *
* of the License, or (at your option) any later version.              *
*                                                                     *
* This program is distributed in the hope that it will be useful,     *
* but WITHOUT ANY WARRANTY; without even the implied warranty of      *
* MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the        *
* GNU General Public License for more details.                        *
*                                                                     *
* You should have received a copy of the GNU General Public License   *
* along with this program; if not, write to the Free Software         *
* Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,          *
* MA 02110-1301, USA.                                                 *
*                                                                     *
* Contributors:                                                       *
* - Trek Global Corporation                                           *
* - hengsin                                                           *
**********************************************************************/
package org.idempiere.mcp.server.oauth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.idempiere.mcp.server.config.McpConfig;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.trekglobal.idempiere.rest.api.v1.jwt.TokenUtils;

/**
 * RFC 7591 Dynamic Client Registration using HMAC-SHA256-signed stateless {@code client_id} tokens
 * so dynamically registered MCP clients survive server restarts and work across cluster nodes
 * with zero database tables.
 */
public class OAuthClientRegistry {

    private static final String CLIENT_ID_PREFIX = "mcp1.";
    private static final String DOMAIN_SEPARATOR = "idempiere-mcp-dcr-v1:";
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final int MAX_CLIENT_NAME_LENGTH = 128;
    private static final int MAX_CLIENT_ID_LENGTH = 8192;
    private static final int MAX_REDIRECT_URIS = 10;
    private static final int MAX_REDIRECT_URI_LENGTH = 512;
    private static final Pattern SCHEME_PATTERN = Pattern.compile("^[a-z][a-z0-9+.-]{1,63}$");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u001F\\u007F]");
    private static final Set<String> BLOCKED_SCHEMES = Set.of(
            "javascript", "data", "vbscript", "file", "blob", "about", "mailto", "tel", "ftp", "jar",
            "view-source", "filesystem", "smb", "ldap", "ldaps");
    private static final Base64.Encoder BASE64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DEC = Base64.getUrlDecoder();

    public record RegisteredClient(String clientId, String clientName, List<String> redirectUris, long issuedAt) {
        public boolean isRedirectUriAllowed(String requestedRedirectUri) {
            if (requestedRedirectUri == null || requestedRedirectUri.isBlank()) {
                return false;
            }
            if (!isValidRedirectUri(requestedRedirectUri)) {
                return false;
            }
            for (String registered : redirectUris) {
                if (registered.equals(requestedRedirectUri)) {
                    return true;
                }
                if (matchesLoopbackDynamicPort(registered, requestedRedirectUri)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Register a dynamic OAuth client per RFC 7591 and return the client metadata with a signed {@code client_id}.
     */
    public static RegisteredClient register(JsonObject requestBody) {
        return register(requestBody, TokenUtils.getTokenSecret());
    }

    public static RegisteredClient register(JsonObject requestBody, String signingSecret) {
        if (requestBody == null) {
            throw new IllegalArgumentException("Registration request body is required");
        }
        if (!requestBody.has("redirect_uris") || !requestBody.get("redirect_uris").isJsonArray()) {
            throw new IllegalArgumentException("redirect_uris array is required");
        }

        JsonArray uriArray = requestBody.getAsJsonArray("redirect_uris");
        if (uriArray.isEmpty() || uriArray.size() > MAX_REDIRECT_URIS) {
            throw new IllegalArgumentException("redirect_uris must contain between 1 and " + MAX_REDIRECT_URIS + " entries");
        }

        List<String> redirectUris = new ArrayList<>();
        for (JsonElement el : uriArray) {
            if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("All redirect_uris must be strings");
            }
            String uri = el.getAsString().trim();
            if (!isValidRedirectUri(uri)) {
                throw new IllegalArgumentException("Disallowed or invalid redirect_uri: " + uri);
            }
            if (!redirectUris.contains(uri)) {
                redirectUris.add(uri);
            }
        }

        String clientName = "MCP Client";
        if (requestBody.has("client_name") && requestBody.get("client_name").isJsonPrimitive()) {
            String rawName = CONTROL_CHARS.matcher(requestBody.get("client_name").getAsString()).replaceAll("").trim();
            if (!rawName.isEmpty()) {
                clientName = rawName.length() > MAX_CLIENT_NAME_LENGTH
                        ? rawName.substring(0, MAX_CLIENT_NAME_LENGTH)
                        : rawName;
            }
        }

        long issuedAt = Instant.now().getEpochSecond();

        JsonObject compact = new JsonObject();
        compact.addProperty("n", clientName);
        JsonArray rArr = new JsonArray();
        for (String uri : redirectUris) {
            rArr.add(uri);
        }
        compact.add("r", rArr);
        compact.addProperty("iat", issuedAt);

        String encodedPayload = BASE64_URL_ENC.encodeToString(compact.toString().getBytes(StandardCharsets.UTF_8));
        byte[] sig = computeHmac(encodedPayload, signingSecret);
        String clientId = CLIENT_ID_PREFIX + encodedPayload + "." + BASE64_URL_ENC.encodeToString(sig);

        return new RegisteredClient(clientId, clientName, Collections.unmodifiableList(redirectUris), issuedAt);
    }

    /**
     * Verify and decode a stateless HMAC-signed {@code client_id}.
     */
    public static RegisteredClient resolveClient(String clientId) {
        return resolveClient(clientId, TokenUtils.getTokenSecret());
    }

    public static RegisteredClient resolveClient(String clientId, String signingSecret) {
        if (clientId == null || clientId.length() > MAX_CLIENT_ID_LENGTH || !clientId.startsWith(CLIENT_ID_PREFIX)) {
            return null;
        }
        String remainder = clientId.substring(CLIENT_ID_PREFIX.length());
        int dot = remainder.indexOf('.');
        if (dot <= 0 || dot != remainder.lastIndexOf('.') || dot == remainder.length() - 1) {
            return null;
        }

        String encodedPayload = remainder.substring(0, dot);
        String encodedSig = remainder.substring(dot + 1);
        try {
            byte[] providedSig = BASE64_URL_DEC.decode(encodedSig);
            byte[] expectedSig = computeHmac(encodedPayload, signingSecret);
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                return null;
            }

            String json = new String(BASE64_URL_DEC.decode(encodedPayload), StandardCharsets.UTF_8);
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            String clientName = obj.has("n") && obj.get("n").isJsonPrimitive()
                    ? obj.get("n").getAsString()
                    : "MCP Client";
            long issuedAt = obj.has("iat") && obj.get("iat").isJsonPrimitive()
                    ? obj.get("iat").getAsLong()
                    : 0L;

            List<String> redirectUris = new ArrayList<>();
            if (obj.has("r") && obj.get("r").isJsonArray()) {
                for (JsonElement el : obj.getAsJsonArray("r")) {
                    if (el.isJsonPrimitive()) {
                        String u = el.getAsString();
                        if (isValidRedirectUri(u)) {
                            redirectUris.add(u);
                        }
                    }
                }
            }
            if (redirectUris.isEmpty()) {
                return null;
            }
            return new RegisteredClient(clientId, clientName, Collections.unmodifiableList(redirectUris), issuedAt);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Validate a redirect_uri per OAuth 2.1 / RFC 8252:
     * - Must be an absolute URI with no fragment (#) and no whitespace/control chars
     * - https:// with non-empty host
     * - http:// ONLY for loopback hosts (localhost, 127.0.0.1, [::1])
     * - RFC 8252 private-use native app schemes (excluding blocked schemes, or restricted by MCP_OAUTH_ALLOWED_REDIRECT_SCHEMES)
     */
    public static boolean isValidRedirectUri(String uriStr) {
        if (uriStr == null || uriStr.isBlank() || uriStr.length() > MAX_REDIRECT_URI_LENGTH) {
            return false;
        }
        for (int i = 0; i < uriStr.length(); i++) {
            char c = uriStr.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
        }
        URI uri;
        try {
            uri = URI.create(uriStr);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!uri.isAbsolute() || uri.getRawFragment() != null) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return false;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (BLOCKED_SCHEMES.contains(lowerScheme)) {
            return false;
        }

        if ("https".equals(lowerScheme)) {
            int port = uri.getPort();
            return uri.getHost() != null && !uri.getHost().isBlank()
                    && uri.getUserInfo() == null
                    && (port == -1 || (port >= 1 && port <= 65535));
        }
        if ("http".equals(lowerScheme)) {
            int port = uri.getPort();
            return isLoopbackHost(uri.getHost())
                    && uri.getUserInfo() == null
                    && (port == -1 || (port >= 1 && port <= 65535));
        }

        // Custom desktop / native app scheme (e.g. vscode://, cursor://, claude://, com.example.app:/cb)
        if (!SCHEME_PATTERN.matcher(lowerScheme).matches()) {
            return false;
        }
        Set<String> allowedCustom = getConfiguredAllowedSchemes();
        if (allowedCustom != null && !allowedCustom.contains(lowerScheme)) {
            return false;
        }
        return uri.getSchemeSpecificPart() != null && !uri.getSchemeSpecificPart().isBlank();
    }

    private static Set<String> getConfiguredAllowedSchemes() {
        String configured = McpConfig.get(McpConfig.KEY_ALLOWED_REDIRECT_SCHEMES, null);
        if (configured == null || configured.isBlank()) {
            return null;
        }
        Set<String> allowed = new HashSet<>();
        for (String part : configured.split(",")) {
            String trimmed = part.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                allowed.add(trimmed);
            }
        }
        return allowed.isEmpty() ? null : allowed;
    }

    /**
     * RFC 8252 Section 7.3: For loopback HTTP redirect URIs, clients may bind any ephemeral port.
     */
    private static boolean matchesLoopbackDynamicPort(String registeredStr, String requestedStr) {
        try {
            URI reg = URI.create(registeredStr);
            URI req = URI.create(requestedStr);
            if (!"http".equalsIgnoreCase(reg.getScheme()) || !"http".equalsIgnoreCase(req.getScheme())) {
                return false;
            }
            if (!isLoopbackHost(reg.getHost()) || !isLoopbackHost(req.getHost())) {
                return false;
            }
            if (!reg.getHost().equalsIgnoreCase(req.getHost())) {
                return false;
            }
            String regPath = reg.getRawPath() != null ? reg.getRawPath() : "";
            String reqPath = req.getRawPath() != null ? req.getRawPath() : "";
            if (!regPath.equals(reqPath)) {
                return false;
            }
            String regQuery = reg.getRawQuery();
            String reqQuery = req.getRawQuery();
            return (regQuery == null && reqQuery == null) || (regQuery != null && regQuery.equals(reqQuery));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower) || "127.0.0.1".equals(lower) || "[::1]".equals(lower) || "::1".equals(lower);
    }

    private static byte[] computeHmac(String data, String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Signing secret is not configured");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec((DOMAIN_SEPARATOR + secret).getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", e);
        }
    }
}
