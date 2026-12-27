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
import java.util.Map;
import java.util.Properties;
import java.util.logging.Level;

import org.adempiere.util.ServerContext;
import org.compiere.model.MSSOPrincipalConfig;
import org.compiere.model.MSysConfig;
import org.compiere.model.X_SSO_PrincipalConfig;
import org.compiere.util.CCache;
import org.compiere.util.CLogger;
import org.compiere.util.Util;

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
    private static final Base64.Decoder BASE64_URL_DEC = Base64.getUrlDecoder();

    private static final CCache<String, OidcDiscoveryMetadata> DISCOVERY_CACHE =
            new CCache<>("MCP_OIDC_Discovery_Cache", 20, 60);
    private static final CCache<String, Map<String, JsonObject>> JWKS_CACHE =
            new CCache<>("MCP_OIDC_JWKS_Cache", 20, 60);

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
        HttpResponse<String> tokenResp = HTTP_CLIENT.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (tokenResp.statusCode() < 200 || tokenResp.statusCode() >= 300) {
            throw new SecurityException("OIDC token endpoint returned HTTP " + tokenResp.statusCode());
        }

        JsonObject tokenJson = JsonParser.parseString(tokenResp.body()).getAsJsonObject();
        String idToken = getString(tokenJson, "id_token");
        String accessToken = getString(tokenJson, "access_token");

        JsonObject claims = null;
        if (!Util.isEmpty(idToken, true)) {
            claims = verifyIdToken(idToken, meta, clientId, expectedNonce);
        }

        // Fetch UserInfo if available and needed (or to supplement email/name/locale)
        JsonObject userInfo = null;
        if (!Util.isEmpty(accessToken, true) && !Util.isEmpty(meta.userinfoEndpoint(), true)) {
            userInfo = fetchUserInfo(meta.userinfoEndpoint(), accessToken);
        }

        if (claims == null && userInfo == null) {
            throw new SecurityException("OIDC provider returned neither a valid id_token nor userinfo");
        }

        boolean useEmail = isUseEmailForLogin();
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
            // Key rotation: refresh JWKS once and retry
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
        String[] parts = idToken.split("\\.");
        if (parts.length != 3) {
            throw new SecurityException("Malformed id_token");
        }

        JsonObject header = JsonParser.parseString(
                new String(BASE64_URL_DEC.decode(parts[0]), StandardCharsets.UTF_8)).getAsJsonObject();
        String alg = getString(header, "alg");
        String kid = getString(header, "kid");

        if (Util.isEmpty(alg, true) || "none".equalsIgnoreCase(alg) || alg.startsWith("HS")) {
            throw new SecurityException("Disallowed ID Token algorithm: " + alg);
        }

        JsonObject jwk = findJwk(jwksByKid, kid);
        if (jwk == null) {
            throw new KeyNotFoundException("Matching JWK not found for kid=" + kid);
        }

        String signingInput = parts[0] + "." + parts[1];
        byte[] sigBytes = BASE64_URL_DEC.decode(parts[2]);
        if (!verifyAsymmetricSignature(alg, jwk, signingInput.getBytes(StandardCharsets.UTF_8), sigBytes)) {
            throw new SecurityException("Invalid ID Token signature");
        }

        JsonObject payload = JsonParser.parseString(
                new String(BASE64_URL_DEC.decode(parts[1]), StandardCharsets.UTF_8)).getAsJsonObject();

        String iss = getString(payload, "iss");
        if (Util.isEmpty(iss, true) || !iss.equals(expectedIssuer)) {
            throw new SecurityException("ID Token issuer mismatch");
        }

        if (!matchesAudience(payload, expectedAudience)) {
            throw new SecurityException("ID Token audience mismatch");
        }

        if (!payload.has("exp") || payload.get("exp").isJsonNull()) {
            throw new SecurityException("ID Token missing exp claim");
        }
        long exp = payload.get("exp").getAsLong();
        if (Instant.now().getEpochSecond() - CLOCK_SKEW_SECONDS >= exp) {
            throw new SecurityException("ID Token has expired");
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
        OidcDiscoveryMetadata cached = DISCOVERY_CACHE.get(discoveryUri);
        if (cached != null) {
            return cached;
        }

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(discoveryUri.trim()))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("OIDC discovery endpoint returned HTTP " + resp.statusCode());
        }
        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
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
        DISCOVERY_CACHE.put(discoveryUri, meta);
        return meta;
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
        HttpResponse<String> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("OIDC JWKS endpoint returned HTTP " + resp.statusCode());
        }
        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
        Map<String, JsonObject> map = parseJwks(json);
        JWKS_CACHE.put(jwksUri, map);
        return map;
    }

    public static Map<String, JsonObject> parseJwks(JsonObject jwksJson) {
        Map<String, JsonObject> map = new HashMap<>();
        if (jwksJson != null && jwksJson.has("keys") && jwksJson.get("keys").isJsonArray()) {
            JsonArray keys = jwksJson.getAsJsonArray("keys");
            int idx = 0;
            for (JsonElement el : keys) {
                if (el.isJsonObject()) {
                    JsonObject keyObj = el.getAsJsonObject();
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
            HttpResponse<String> resp = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                JsonElement el = JsonParser.parseString(resp.body());
                if (el.isJsonObject()) {
                    return el.getAsJsonObject();
                }
            }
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
                    if (!"EC".equals(kty)) return false;
                    publicKey = buildEcPublicKey(jwk, "secp256r1");
                    jcaAlg = "SHA256withECDSAinP1363Format";
                    break;
                case "ES384":
                    if (!"EC".equals(kty)) return false;
                    publicKey = buildEcPublicKey(jwk, "secp384r1");
                    jcaAlg = "SHA384withECDSAinP1363Format";
                    break;
                case "ES512":
                    if (!"EC".equals(kty)) return false;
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

    private static PublicKey buildRsaPublicKey(JsonObject jwk) throws GeneralSecurityException {
        BigInteger n = new BigInteger(1, BASE64_URL_DEC.decode(getString(jwk, "n")));
        BigInteger e = new BigInteger(1, BASE64_URL_DEC.decode(getString(jwk, "e")));
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
    }

    private static PublicKey buildEcPublicKey(JsonObject jwk, String curveName) throws GeneralSecurityException {
        BigInteger x = new BigInteger(1, BASE64_URL_DEC.decode(getString(jwk, "x")));
        BigInteger y = new BigInteger(1, BASE64_URL_DEC.decode(getString(jwk, "y")));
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
            for (JsonElement el : aud.getAsJsonArray()) {
                if (el.isJsonPrimitive() && expectedAudience.equals(el.getAsString())) {
                    return true;
                }
            }
        }
        return false;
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

    private static String sanitizeIconSrc(String src) {
        if (Util.isEmpty(src, true)) {
            return null;
        }
        String trimmed = src.trim();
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
