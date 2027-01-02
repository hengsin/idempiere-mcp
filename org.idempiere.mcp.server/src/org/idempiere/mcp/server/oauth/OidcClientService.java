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

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

import org.adempiere.util.ServerContext;
import org.compiere.model.MSSOPrincipalConfig;
import org.compiere.model.MSysConfig;
import org.compiere.model.X_SSO_PrincipalConfig;
import org.compiere.util.CCache;
import org.compiere.util.CLogger;
import org.compiere.util.Util;
import org.idempiere.mcp.server.config.McpConfig;
import org.idempiere.mcp.server.core.McpExecutorUtils;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Lightweight, standards-compliant OIDC Authorization Code + PKCE (S256) client
 * backed exclusively by iDempiere's {@link MSSOPrincipalConfig} (where {@code SSO_Provider='OIDC'}).
 */
public class OidcClientService {

    private static final CLogger log = CLogger.getCLogger(OidcClientService.class);
    private static final long CLOCK_SKEW_SECONDS = 60L;
    private static final long MAX_OIDC_RESPONSE_BYTES = 1024L * 1024L; // 1 MB
    private static final long JWKS_FORCE_REFRESH_COOLDOWN_SECONDS = 30L;
    private static final Base64.Decoder BASE64_URL_DEC = Base64.getUrlDecoder();

    private static final CCache<String, OidcDiscoveryMetadata> DISCOVERY_CACHE =
            new CCache<>("MCP_OIDC_Discovery_Cache", 20, 60);
    private static final CCache<String, Map<String, JsonObject>> JWKS_CACHE =
            new CCache<>("MCP_OIDC_JWKS_Cache", 20, 60);
    private static final Map<String, Long> JWKS_LAST_FORCED_REFRESH = new ConcurrentHashMap<>();

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public record OidcProviderInfo(String uuid, String name, String iconSrc, int adClientId) {
    }

    public record OidcDiscoveryMetadata(
            String issuer,
            String authorizationEndpoint,
            String tokenEndpoint,
            String jwksUri,
            String userinfoEndpoint) {
    }

    public record OidcUserIdentity(String userName, String locale) {
    }

    /**
     * List active OIDC {@link MSSOPrincipalConfig} providers for System ({@code AD_Client_ID=0})
     * or a specific tenant when {@code scopedClientId >= 0}.
     */
    public static List<OidcProviderInfo> listOidcProviders(int scopedClientId) {
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            int targetClientId = scopedClientId >= 0 ? scopedClientId : 0;
            List<MSSOPrincipalConfig> configs = MSSOPrincipalConfig.getSSOPrincipalConfigByClient(targetClientId);
            List<OidcProviderInfo> providers = new ArrayList<>();
            if (configs != null) {
                for (MSSOPrincipalConfig cfg : configs) {
                    if (cfg.isActive()
                            && X_SSO_PrincipalConfig.SSO_PROVIDER_OpenIDConnect.equals(cfg.getSSO_Provider())
                            && !Util.isEmpty(cfg.getSSO_ApplicationDiscoveryURI(), true)
                            && !Util.isEmpty(cfg.getSSO_ApplicationClientID(), true)) {
                        String iconSrc = sanitizeIconSrc(cfg.getBase64Src());
                        providers.add(new OidcProviderInfo(
                                cfg.getSSO_PrincipalConfig_UU(),
                                !Util.isEmpty(cfg.getName(), true) ? cfg.getName() : "OIDC SSO",
                                iconSrc,
                                cfg.getAD_Client_ID()));
                    }
                }
            }
            return providers;
        } finally {
            restoreContext(prev);
        }
    }

    /**
     * Look up an active OIDC {@link MSSOPrincipalConfig} by UUID and verify it belongs to the expected client scope.
     */
    public static MSSOPrincipalConfig getValidatedConfig(String providerUU, int scopedClientId) {
        if (Util.isEmpty(providerUU, true)) {
            return null;
        }
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            MSSOPrincipalConfig cfg = MSSOPrincipalConfig.getSSOPrincipalConfig(providerUU.trim());
            if (cfg == null || !cfg.isActive()) {
                return null;
            }
            if (!X_SSO_PrincipalConfig.SSO_PROVIDER_OpenIDConnect.equals(cfg.getSSO_Provider())) {
                return null;
            }
            int expectedClientId = scopedClientId >= 0 ? scopedClientId : 0;
            if (cfg.getAD_Client_ID() != expectedClientId) {
                return null;
            }
            return cfg;
        } finally {
            restoreContext(prev);
        }
    }

    /**
     * Build the IdP authorization redirect URL with state, nonce, and PKCE S256.
     */
    public static String buildAuthorizationUrl(MSSOPrincipalConfig config, String callbackUri,
            String state, String nonce, String codeVerifier) throws IOException, InterruptedException {
        OidcDiscoveryMetadata meta = fetchDiscoveryMetadata(config.getSSO_ApplicationDiscoveryURI());
        String codeChallenge = OAuthStateStore.sha256Base64Url(codeVerifier);

        StringBuilder url = new StringBuilder(meta.authorizationEndpoint());
        url.append(meta.authorizationEndpoint().contains("?") ? "&" : "?");
        url.append("response_type=code");
        url.append("&scope=").append(urlEncode("openid profile email"));
        url.append("&client_id=").append(urlEncode(config.getSSO_ApplicationClientID()));
        url.append("&redirect_uri=").append(urlEncode(callbackUri));
        url.append("&state=").append(urlEncode(state));
        url.append("&nonce=").append(urlEncode(nonce));
        url.append("&code_challenge=").append(urlEncode(codeChallenge));
        url.append("&code_challenge_method=S256");
        if (config.isForceLogin()) {
            url.append("&prompt=login");
        }
        return url.toString();
    }

    /**
     * Exchange an OIDC authorization code for tokens, verify the ID Token signature/claims via JWKS,
     * and resolve the iDempiere username/email and locale.
     */
    public static OidcUserIdentity exchangeCodeAndVerify(MSSOPrincipalConfig config, String callbackUri,
            String code, String codeVerifier, String expectedNonce) throws IOException, InterruptedException {
        OidcDiscoveryMetadata meta = fetchDiscoveryMetadata(config.getSSO_ApplicationDiscoveryURI());

        StringBuilder form = new StringBuilder();
        form.append("grant_type=authorization_code");
        form.append("&code=").append(urlEncode(code));
        form.append("&redirect_uri=").append(urlEncode(callbackUri));
        form.append("&code_verifier=").append(urlEncode(codeVerifier));

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(meta.tokenEndpoint()))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded");

        String clientId = config.getSSO_ApplicationClientID();
        String clientSecret = config.getSSO_ApplicationSecretKey();
        if (!Util.isEmpty(clientSecret, false)) {
            String basic = Base64.getEncoder().encodeToString(
                    (urlEncode(clientId) + ":" + urlEncode(clientSecret)).getBytes(StandardCharsets.UTF_8));
            reqBuilder.header("Authorization", "Basic " + basic);
        } else {
            form.append("&client_id=").append(urlEncode(clientId));
        }

        reqBuilder.POST(HttpRequest.BodyPublishers.ofString(form.toString()));
        JsonObject tokenJson = sendAndParseJsonObject(reqBuilder.build(), "OIDC token endpoint");
        String idToken = getString(tokenJson, "id_token");
        String accessToken = getString(tokenJson, "access_token");

        if (Util.isEmpty(idToken, true)) {
            throw new SecurityException("OIDC token response missing required id_token");
        }
        JsonObject claims = verifyIdToken(idToken, meta, clientId, expectedNonce);

        // Fetch UserInfo if available to supplement email/name/locale, verifying subject match per OIDC Core 5.3.4
        JsonObject userInfo = null;
        if (!Util.isEmpty(accessToken, true) && !Util.isEmpty(meta.userinfoEndpoint(), true)) {
            userInfo = fetchUserInfo(meta.userinfoEndpoint(), accessToken);
            if (userInfo != null) {
                String idSub = getString(claims, "sub");
                String uiSub = getString(userInfo, "sub");
                if (Util.isEmpty(uiSub, true) || !uiSub.equals(idSub)) {
                    throw new SecurityException("OIDC userinfo subject does not match id_token subject");
                }
            }
        }

        boolean useEmail = isUseEmailForLogin();
        if (useEmail && isEmailExplicitlyUnverified(claims, userInfo)) {
            throw new SecurityException("OIDC email address is not verified");
        }
        String userName = extractUserName(claims, userInfo, useEmail);
        if (Util.isEmpty(userName, true)) {
            throw new SecurityException("Unable to determine user identity from OIDC claims");
        }

        String locale = firstNonEmpty(getString(userInfo, "locale"), getString(claims, "locale"));
        return new OidcUserIdentity(userName.trim(), locale);
    }

    /**
     * Verify an OIDC ID Token against the provider's JWKS endpoint.
     */
    public static JsonObject verifyIdToken(String idToken, OidcDiscoveryMetadata meta,
            String expectedAudience, String expectedNonce) throws IOException, InterruptedException {
        if (Util.isEmpty(meta.jwksUri(), true)) {
            throw new SecurityException("OIDC discovery metadata missing jwks_uri");
        }
        Map<String, JsonObject> jwks = fetchJwks(meta.jwksUri(), false);
        try {
            return verifyIdTokenWithJwks(idToken, jwks, meta.issuer(), expectedAudience, expectedNonce);
        } catch (KeyNotFoundException e) {
            // Key rotation: refresh JWKS at most once per cooldown interval and retry
            long now = Instant.now().getEpochSecond();
            Long lastRefresh = JWKS_LAST_FORCED_REFRESH.get(meta.jwksUri());
            if (lastRefresh != null && (now - lastRefresh) < JWKS_FORCE_REFRESH_COOLDOWN_SECONDS) {
                throw e;
            }
            JWKS_LAST_FORCED_REFRESH.put(meta.jwksUri(), now);
            jwks = fetchJwks(meta.jwksUri(), true);
            return verifyIdTokenWithJwks(idToken, jwks, meta.issuer(), expectedAudience, expectedNonce);
        }
    }

    /**
     * Pure cryptographic + claims verification of an OIDC ID Token using a pre-fetched JWKS map
     * (exposed package/public for unit testing).
     */
    public static JsonObject verifyIdTokenWithJwks(String idToken, Map<String, JsonObject> jwksByKid,
            String expectedIssuer, String expectedAudience, String expectedNonce) {
        if (Util.isEmpty(idToken, true)) {
            throw new SecurityException("Missing id_token");
        }
        String[] parts = idToken.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new SecurityException("Malformed id_token");
        }

        JsonObject header;
        byte[] sigBytes;
        try {
            JsonElement headerEl = JsonParser.parseString(
                    new String(BASE64_URL_DEC.decode(parts[0]), StandardCharsets.UTF_8));
            if (headerEl == null || !headerEl.isJsonObject()) {
                throw new SecurityException("Malformed id_token header");
            }
            header = headerEl.getAsJsonObject();
            sigBytes = BASE64_URL_DEC.decode(parts[2]);
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Malformed id_token encoding", e);
        }

        String alg = getString(header, "alg");
        String kid = getString(header, "kid");

        if (Util.isEmpty(alg, true) || "none".equalsIgnoreCase(alg) || alg.startsWith("HS")) {
            throw new SecurityException("Disallowed ID Token algorithm: " + alg);
        }

        JsonObject jwk = findJwk(jwksByKid, kid);
        if (jwk == null) {
            throw new KeyNotFoundException("Matching JWK not found for kid=" + kid);
        }

        String use = getString(jwk, "use");
        if (!Util.isEmpty(use, true) && !"sig".equals(use)) {
            throw new SecurityException("JWK is not authorized for signature verification");
        }

        String signingInput = parts[0] + "." + parts[1];
        if (!verifyAsymmetricSignature(alg, jwk, signingInput.getBytes(StandardCharsets.UTF_8), sigBytes)) {
            throw new SecurityException("Invalid ID Token signature");
        }

        JsonObject payload;
        try {
            JsonElement payloadEl = JsonParser.parseString(
                    new String(BASE64_URL_DEC.decode(parts[1]), StandardCharsets.UTF_8));
            if (payloadEl == null || !payloadEl.isJsonObject()) {
                throw new SecurityException("Malformed id_token payload");
            }
            payload = payloadEl.getAsJsonObject();
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Malformed id_token payload", e);
        }

        String iss = getString(payload, "iss");
        if (Util.isEmpty(iss, true) || !iss.equals(expectedIssuer)) {
            throw new SecurityException("ID Token issuer mismatch");
        }

        if (!matchesAudience(payload, expectedAudience)) {
            throw new SecurityException("ID Token audience mismatch");
        }

        long now = Instant.now().getEpochSecond();
        if (!payload.has("exp") || payload.get("exp").isJsonNull() || !payload.get("exp").isJsonPrimitive()) {
            throw new SecurityException("ID Token missing exp claim");
        }
        long exp;
        try {
            exp = payload.get("exp").getAsLong();
        } catch (Exception e) {
            throw new SecurityException("Invalid ID Token exp claim", e);
        }
        if (now - CLOCK_SKEW_SECONDS >= exp) {
            throw new SecurityException("ID Token has expired");
        }

        if (payload.has("nbf") && !payload.get("nbf").isJsonNull()) {
            long nbf;
            try {
                nbf = payload.get("nbf").getAsLong();
            } catch (Exception e) {
                throw new SecurityException("Invalid ID Token nbf claim", e);
            }
            if (now + CLOCK_SKEW_SECONDS < nbf) {
                throw new SecurityException("ID Token is not yet valid (nbf)");
            }
        }

        if (!Util.isEmpty(expectedNonce, true)) {
            String nonce = getString(payload, "nonce");
            if (!OAuthStateStore.constantTimeEquals(expectedNonce, nonce)) {
                throw new SecurityException("ID Token nonce mismatch");
            }
        }

        return payload;
    }

    /**
     * Verify OAuth 2.1 PKCE S256 code_verifier against stored code_challenge.
     */
    public static boolean verifyPkceS256(String codeVerifier, String expectedChallenge) {
        if (codeVerifier == null || expectedChallenge == null) {
            return false;
        }
        if (codeVerifier.length() < 43 || codeVerifier.length() > 128) {
            return false;
        }
        String computed = OAuthStateStore.sha256Base64Url(codeVerifier);
        return OAuthStateStore.constantTimeEquals(computed, expectedChallenge);
    }

    public static OidcDiscoveryMetadata fetchDiscoveryMetadata(String discoveryUri)
            throws IOException, InterruptedException {
        if (Util.isEmpty(discoveryUri, true)) {
            throw new IOException("OIDC discovery URI is empty");
        }
        String normalizedUri = discoveryUri.trim();
        validateOidcEndpointUrl(normalizedUri, "discovery_uri");

        OidcDiscoveryMetadata cached = DISCOVERY_CACHE.get(normalizedUri);
        if (cached != null) {
            return cached;
        }

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(normalizedUri))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .GET()
                .build();
        JsonObject json = sendAndParseJsonObject(req, "OIDC discovery endpoint");
        OidcDiscoveryMetadata meta = new OidcDiscoveryMetadata(
                getString(json, "issuer"),
                getString(json, "authorization_endpoint"),
                getString(json, "token_endpoint"),
                getString(json, "jwks_uri"),
                getString(json, "userinfo_endpoint"));
        if (Util.isEmpty(meta.issuer(), true)
                || Util.isEmpty(meta.authorizationEndpoint(), true)
                || Util.isEmpty(meta.tokenEndpoint(), true)) {
            throw new IOException("Incomplete OIDC discovery document");
        }
        validateOidcEndpointUrl(meta.authorizationEndpoint(), "authorization_endpoint");
        validateOidcEndpointUrl(meta.tokenEndpoint(), "token_endpoint");
        if (!Util.isEmpty(meta.jwksUri(), true)) {
            validateOidcEndpointUrl(meta.jwksUri(), "jwks_uri");
        }
        if (!Util.isEmpty(meta.userinfoEndpoint(), true)) {
            validateOidcEndpointUrl(meta.userinfoEndpoint(), "userinfo_endpoint");
        }
        DISCOVERY_CACHE.put(normalizedUri, meta);
        return meta;
    }

    static void validateOidcEndpointUrl(String urlStr, String fieldName) throws IOException {
        if (Util.isEmpty(urlStr, true)) {
            throw new IOException("Missing OIDC " + fieldName);
        }
        URI uri;
        try {
            uri = URI.create(urlStr.trim());
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid OIDC " + fieldName + " URL", e);
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        String host = uri.getHost();
        if (host == null || host.isBlank() || uri.getUserInfo() != null) {
            throw new IOException("Invalid OIDC " + fieldName + " host");
        }
        if ("https".equals(scheme)) {
            return;
        }
        if ("http".equals(scheme) && ("localhost".equalsIgnoreCase(host) || McpConfig.isLoopbackAddress(host))) {
            return;
        }
        throw new IOException("OIDC " + fieldName + " must use https (or loopback http for development)");
    }

    private static Map<String, JsonObject> fetchJwks(String jwksUri, boolean forceRefresh)
            throws IOException, InterruptedException {
        if (!forceRefresh) {
            Map<String, JsonObject> cached = JWKS_CACHE.get(jwksUri);
            if (cached != null) {
                return cached;
            }
        }
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(jwksUri))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .GET()
                .build();
        JsonObject json = sendAndParseJsonObject(req, "OIDC JWKS endpoint");
        Map<String, JsonObject> map = parseJwks(json);
        JWKS_CACHE.put(jwksUri, map);
        return map;
    }

    private static JsonObject sendAndParseJsonObject(HttpRequest req, String label)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = resp.body()) {
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException(label + " returned HTTP " + resp.statusCode());
            }
            byte[] bytes = McpExecutorUtils.readBoundedBytes(in, MAX_OIDC_RESPONSE_BYTES);
            String body = new String(bytes, StandardCharsets.UTF_8);
            JsonElement el = JsonParser.parseString(body);
            if (el == null || !el.isJsonObject()) {
                throw new IOException(label + " did not return a JSON object");
            }
            return el.getAsJsonObject();
        }
    }

    public static Map<String, JsonObject> parseJwks(JsonObject jwksJson) {
        Map<String, JsonObject> map = new HashMap<>();
        if (jwksJson != null && jwksJson.has("keys") && jwksJson.get("keys").isJsonArray()) {
            JsonArray keys = jwksJson.getAsJsonArray("keys");
            int idx = 0;
            for (JsonElement el : keys) {
                if (el.isJsonObject()) {
                    JsonObject keyObj = el.getAsJsonObject();
                    String use = getString(keyObj, "use");
                    if (!Util.isEmpty(use, true) && !"sig".equals(use)) {
                        continue;
                    }
                    String kid = getString(keyObj, "kid");
                    map.put(!Util.isEmpty(kid, true) ? kid : ("__idx_" + idx), keyObj);
                    idx++;
                }
            }
        }
        return map;
    }

    private static JsonObject fetchUserInfo(String userinfoEndpoint, String accessToken) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(userinfoEndpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + accessToken)
                    .GET()
                    .build();
            return sendAndParseJsonObject(req, "OIDC userinfo endpoint");
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to fetch OIDC userinfo", e);
        }
        return null;
    }

    private static JsonObject findJwk(Map<String, JsonObject> jwksByKid, String kid) {
        if (jwksByKid == null || jwksByKid.isEmpty()) {
            return null;
        }
        if (!Util.isEmpty(kid, true)) {
            return jwksByKid.get(kid);
        }
        if (jwksByKid.size() == 1) {
            return jwksByKid.values().iterator().next();
        }
        return null;
    }

    private static boolean verifyAsymmetricSignature(String alg, JsonObject jwk, byte[] signingInput, byte[] sigBytes) {
        try {
            String kty = getString(jwk, "kty");
            PublicKey publicKey;
            String jcaAlg;
            switch (alg) {
                case "RS256":
                    if (!"RSA".equals(kty)) return false;
                    publicKey = buildRsaPublicKey(jwk);
                    jcaAlg = "SHA256withRSA";
                    break;
                case "RS384":
                    if (!"RSA".equals(kty)) return false;
                    publicKey = buildRsaPublicKey(jwk);
                    jcaAlg = "SHA384withRSA";
                    break;
                case "RS512":
                    if (!"RSA".equals(kty)) return false;
                    publicKey = buildRsaPublicKey(jwk);
                    jcaAlg = "SHA512withRSA";
                    break;
                case "ES256":
                    if (!"EC".equals(kty) || !matchesEcCurve(jwk, "P-256")) return false;
                    publicKey = buildEcPublicKey(jwk, "secp256r1");
                    jcaAlg = "SHA256withECDSAinP1363Format";
                    break;
                case "ES384":
                    if (!"EC".equals(kty) || !matchesEcCurve(jwk, "P-384")) return false;
                    publicKey = buildEcPublicKey(jwk, "secp384r1");
                    jcaAlg = "SHA384withECDSAinP1363Format";
                    break;
                case "ES512":
                    if (!"EC".equals(kty) || !matchesEcCurve(jwk, "P-521")) return false;
                    publicKey = buildEcPublicKey(jwk, "secp521r1");
                    jcaAlg = "SHA512withECDSAinP1363Format";
                    break;
                default:
                    return false;
            }
            Signature sig = Signature.getInstance(jcaAlg);
            sig.initVerify(publicKey);
            sig.update(signingInput);
            return sig.verify(sigBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            log.log(Level.FINE, "OIDC JWS signature verification error", e);
            return false;
        }
    }

    private static boolean matchesEcCurve(JsonObject jwk, String expectedCrv) {
        String crv = getString(jwk, "crv");
        return Util.isEmpty(crv, true) || expectedCrv.equals(crv);
    }

    private static PublicKey buildRsaPublicKey(JsonObject jwk) throws GeneralSecurityException {
        String nStr = getString(jwk, "n");
        String eStr = getString(jwk, "e");
        if (Util.isEmpty(nStr, true) || Util.isEmpty(eStr, true)) {
            throw new IllegalArgumentException("RSA JWK missing n or e");
        }
        BigInteger n = new BigInteger(1, BASE64_URL_DEC.decode(nStr));
        BigInteger e = new BigInteger(1, BASE64_URL_DEC.decode(eStr));
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
    }

    private static PublicKey buildEcPublicKey(JsonObject jwk, String curveName) throws GeneralSecurityException {
        String xStr = getString(jwk, "x");
        String yStr = getString(jwk, "y");
        if (Util.isEmpty(xStr, true) || Util.isEmpty(yStr, true)) {
            throw new IllegalArgumentException("EC JWK missing x or y");
        }
        BigInteger x = new BigInteger(1, BASE64_URL_DEC.decode(xStr));
        BigInteger y = new BigInteger(1, BASE64_URL_DEC.decode(yStr));
        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec(curveName));
        ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), ecSpec));
    }

    private static boolean matchesAudience(JsonObject payload, String expectedAudience) {
        if (Util.isEmpty(expectedAudience, true) || !payload.has("aud") || payload.get("aud").isJsonNull()) {
            return false;
        }
        JsonElement aud = payload.get("aud");
        if (aud.isJsonPrimitive()) {
            return expectedAudience.equals(aud.getAsString());
        }
        if (aud.isJsonArray()) {
            JsonArray arr = aud.getAsJsonArray();
            boolean found = false;
            for (JsonElement el : arr) {
                if (el.isJsonPrimitive() && expectedAudience.equals(el.getAsString())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
            // OIDC Core 1.0 Section 3.1.3.7: if multiple audiences, azp must be present and match client_id
            if (arr.size() > 1) {
                String azp = getString(payload, "azp");
                return expectedAudience.equals(azp);
            }
            return true;
        }
        return false;
    }

    private static boolean isEmailExplicitlyUnverified(JsonObject claims, JsonObject userInfo) {
        Boolean uiVerified = getBoolean(userInfo, "email_verified");
        if (Boolean.FALSE.equals(uiVerified)) {
            return true;
        }
        Boolean idVerified = getBoolean(claims, "email_verified");
        return Boolean.FALSE.equals(idVerified) && !Boolean.TRUE.equals(uiVerified);
    }

    private static Boolean getBoolean(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull() || !obj.get(key).isJsonPrimitive()) {
            return null;
        }
        if (obj.get(key).getAsJsonPrimitive().isBoolean()) {
            return obj.get(key).getAsBoolean();
        }
        String val = obj.get(key).getAsString();
        if ("true".equalsIgnoreCase(val)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(val)) return Boolean.FALSE;
        return null;
    }

    private static String extractUserName(JsonObject claims, JsonObject userInfo, boolean useEmail) {
        if (useEmail) {
            return firstNonEmpty(getString(userInfo, "email"), getString(claims, "email"));
        }
        return firstNonEmpty(
                getString(userInfo, "name"),
                getString(claims, "name"),
                getString(userInfo, "preferred_username"),
                getString(claims, "preferred_username"));
    }

    private static boolean isUseEmailForLogin() {
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            return MSysConfig.getBooleanValue(MSysConfig.USE_EMAIL_FOR_LOGIN, false);
        } finally {
            restoreContext(prev);
        }
    }

    static String sanitizeIconSrc(String src) {
        if (Util.isEmpty(src, true)) {
            return null;
        }
        String trimmed = src.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return null;
            }
        }
        if (trimmed.startsWith("//")) {
            return null;
        }
        if (trimmed.startsWith("data:image/") || trimmed.startsWith("data:image;")
                || trimmed.startsWith("https://") || trimmed.startsWith("/")) {
            return trimmed;
        }
        return null;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (!Util.isEmpty(v, true)) {
                return v;
            }
        }
        return null;
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static void restoreContext(Properties prev) {
        if (prev != null) {
            ServerContext.setCurrentInstance(prev);
        } else {
            ServerContext.dispose();
        }
    }

    private static final class KeyNotFoundException extends SecurityException {
        private static final long serialVersionUID = 1L;

        KeyNotFoundException(String msg) {
            super(msg);
        }
    }
}
