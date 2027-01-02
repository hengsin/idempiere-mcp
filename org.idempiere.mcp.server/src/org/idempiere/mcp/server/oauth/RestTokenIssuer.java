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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.adempiere.util.ServerContext;
import org.compiere.model.MClient;
import org.compiere.model.MRole;
import org.compiere.model.MSession;
import org.compiere.model.MUser;
import org.compiere.model.PO;
import org.compiere.util.CLogger;
import org.compiere.util.CacheMgt;
import org.compiere.util.Env;
import org.compiere.util.KeyNamePair;
import org.compiere.util.Login;
import org.compiere.util.Util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.trekglobal.idempiere.rest.api.json.RestUtils;
import com.trekglobal.idempiere.rest.api.model.MAuthToken;
import com.trekglobal.idempiere.rest.api.model.MRefreshToken;
import com.trekglobal.idempiere.rest.api.v1.jwt.LoginClaims;
import com.trekglobal.idempiere.rest.api.v1.jwt.TokenUtils;

/**
 * Mints, validates, refreshes, and revokes iDempiere REST-compatible HS512 JWTs
 * and {@link MRefreshToken} records using pure JDK cryptography and idempiere-rest's
 * {@link TokenUtils}.
 */
public class RestTokenIssuer {

    private static final CLogger log = CLogger.getCLogger(RestTokenIssuer.class);
    private static final String HMAC_SHA512 = "HmacSHA512";
    private static final Set<String> ALLOWED_EXTERNAL_OIDC_ALGS = Set.of(
            "RS256", "RS384", "RS512",
            "ES256", "ES384", "ES512",
            "PS256", "PS384", "PS512",
            "EdDSA");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DEC = Base64.getUrlDecoder();

    public record IssuedTokens(String accessToken, String refreshToken, long expiresInSeconds) {
    }

    public enum BearerStatus {
        VALID,
        EXTERNAL_OIDC,
        INVALID
    }

    /**
     * Issue a new iDempiere REST access JWT + persisted {@link MRefreshToken} for an authenticated context.
     */
    public static IssuedTokens issueTokens(String userName, int clientId, int userId, int roleId,
            int orgId, int warehouseId, String language) {
        Properties previousCtx = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            Env.setContext(ctx, Env.AD_USER_ID, userId);
            Env.setContext(ctx, Env.AD_ROLE_ID, roleId);
            Env.setContext(ctx, Env.AD_ORG_ID, orgId);
            if (orgId > 0 && warehouseId > 0) {
                Env.setContext(ctx, Env.M_WAREHOUSE_ID, warehouseId);
            }
            if (!Util.isEmpty(language, true)) {
                Env.setContext(ctx, Env.LANGUAGE, language);
            }

            MSession session = MSession.create(ctx);
            session.setWebSession("idempiere-mcp-oauth");
            session.saveEx();
            int sessionId = session.getAD_Session_ID();
            Env.setContext(ctx, Env.AD_SESSION_ID, sessionId);

            String secret = TokenUtils.getTokenSecret();
            String issuer = TokenUtils.getTokenIssuer();
            String keyId = TokenUtils.getTokenKeyId();
            Timestamp expiresAt = TokenUtils.getTokenExpiresAt();
            Timestamp absoluteExpiresAt = TokenUtils.getTokenAbsoluteExpiresAt();

            String accessToken = signAccessJwt(userName, clientId, userId, roleId, orgId, warehouseId,
                    language, sessionId, issuer, keyId, expiresAt, secret);
            String refreshToken = createAndPersistRefreshToken(accessToken, null, absoluteExpiresAt,
                    issuer, keyId, secret);

            long expiresIn = computeExpiresInSeconds(expiresAt);
            return new IssuedTokens(accessToken, refreshToken, expiresIn);
        } finally {
            restoreContext(previousCtx);
        }
    }

    /**
     * Rotate a refresh token and issue a fresh REST access JWT, matching idempiere-rest's
     * {@code AuthServiceImpl.tokenRefresh} semantics including breach detection.
     */
    public static IssuedTokens refreshTokens(String refreshToken) {
        if (Util.isEmpty(refreshToken, true)) {
            throw new IllegalArgumentException("Missing refresh_token");
        }
        Properties previousCtx = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Env.setContext(ctx, Env.AD_CLIENT_ID, 0);

            if (MRefreshToken.isParent(refreshToken)) {
                MRefreshToken.breachDetected(refreshToken);
                CacheMgt.get().reset(MRefreshToken.Table_Name);
                throw new SecurityException("Refresh token reuse detected");
            }

            String secret = TokenUtils.getTokenSecret();
            String issuer = TokenUtils.getTokenIssuer();
            String keyId = TokenUtils.getTokenKeyId();

            verifyHs512Jwt(refreshToken, secret, issuer, false);

            MRefreshToken refreshInDb = MRefreshToken.getValidForRefresh(refreshToken);
            if (refreshInDb == null) {
                throw new SecurityException("Invalid or expired refresh token");
            }

            String priorAccessToken = refreshInDb.getToken();
            JsonObject claims = verifyHs512Jwt(priorAccessToken, secret, issuer, false);

            String userName = getStringClaim(claims, "sub");
            int clientId = getIntClaim(claims, LoginClaims.AD_Client_ID.name(), -1);
            int userId = getIntClaim(claims, LoginClaims.AD_User_ID.name(), -1);
            int roleId = getIntClaim(claims, LoginClaims.AD_Role_ID.name(), -1);
            int orgId = getIntClaim(claims, LoginClaims.AD_Org_ID.name(), -1);
            int warehouseId = getIntClaim(claims, LoginClaims.M_Warehouse_ID.name(), -1);
            String language = getStringClaim(claims, LoginClaims.AD_Language.name());
            int sessionId = getIntClaim(claims, LoginClaims.AD_Session_ID.name(), -1);

            if (Util.isEmpty(userName, true) || clientId < 0 || userId < 0 || roleId < 0 || orgId < 0) {
                throw new SecurityException("Incomplete claims in token");
            }

            // Re-validate active tenant, user, role assignment, session before issuing fresh token
            MClient client = MClient.get(clientId);
            if (client == null || !client.isActive()) {
                throw new SecurityException("Client is inactive");
            }
            MUser user = MUser.get(userId);
            if (user == null || !user.isActive() || user.isLocked()) {
                throw new SecurityException("User is inactive or locked");
            }
            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            Env.setContext(ctx, Env.AD_USER_ID, userId);
            Env.setContext(ctx, Env.AD_ROLE_ID, roleId);
            Env.setContext(ctx, Env.AD_ORG_ID, orgId);
            if (orgId > 0 && warehouseId > 0) {
                Env.setContext(ctx, Env.M_WAREHOUSE_ID, warehouseId);
            }
            if (!Util.isEmpty(language, true)) {
                Env.setContext(ctx, Env.LANGUAGE, language);
            }
            MRole role = MRole.get(ctx, roleId);
            if (role == null || !role.isActive()) {
                throw new SecurityException("Role is inactive");
            }
            if (!IdempiereContextResolver.isRoleAllowed(ctx, userName, clientId, roleId)) {
                throw new SecurityException("Role is no longer authorized for user");
            }
            if (sessionId > 0) {
                Env.setContext(ctx, Env.AD_SESSION_ID, sessionId);
                MSession session = MSession.get(ctx);
                if (session == null || (session.isProcessed()
                        && session.getWebSession() != null
                        && session.getWebSession().endsWith("-logout"))) {
                    throw new SecurityException("Session has been logged out");
                }
            }
            String loginError = new Login(ctx).validateLogin(new KeyNamePair(orgId, ""));
            if (!Util.isEmpty(loginError, true)) {
                throw new SecurityException(loginError);
            }

            Timestamp expiresAt = TokenUtils.getTokenExpiresAt();
            String newAccessToken = signAccessJwt(userName, clientId, userId, roleId, orgId, warehouseId,
                    language, sessionId, issuer, keyId, expiresAt, secret);
            String newRefreshToken = createAndPersistRefreshToken(newAccessToken, refreshToken,
                    refreshInDb.getAbsoluteExpiresAt(), issuer, keyId, secret);

            return new IssuedTokens(newAccessToken, newRefreshToken, computeExpiresInSeconds(expiresAt));
        } finally {
            restoreContext(previousCtx);
        }
    }

    /**
     * Revoke an access token or refresh token per RFC 7009.
     */
    public static void revokeToken(String token) {
        if (Util.isEmpty(token, true)) {
            return;
        }
        Properties previousCtx = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Env.setContext(ctx, Env.AD_CLIENT_ID, 0);
            String secret = TokenUtils.getTokenSecret();
            String issuer = TokenUtils.getTokenIssuer();

            String accessToken = null;
            MRefreshToken rt = MRefreshToken.get(token);
            if (rt != null) {
                accessToken = rt.getToken();
            } else {
                // Treat as access token if it verifies under our secret
                try {
                    verifyHs512Jwt(token, secret, issuer, false);
                    accessToken = token;
                } catch (Exception e) {
                    // RFC 7009: invalid/unknown tokens succeed silently
                    return;
                }
            }

            if (Util.isEmpty(accessToken, true)) {
                return;
            }

            JsonObject claims = verifyHs512Jwt(accessToken, secret, issuer, false);
            int clientId = getIntClaim(claims, LoginClaims.AD_Client_ID.name(), 0);
            int userId = getIntClaim(claims, LoginClaims.AD_User_ID.name(), -1);
            int sessionId = getIntClaim(claims, LoginClaims.AD_Session_ID.name(), -1);

            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            if (userId >= 0) {
                Env.setContext(ctx, Env.AD_USER_ID, userId);
            }
            if (sessionId > 0) {
                Env.setContext(ctx, Env.AD_SESSION_ID, sessionId);
                MSession session = new MSession(ctx, sessionId, null);
                if (session.get_ID() > 0) {
                    String webSession = session.getWebSession();
                    if (webSession == null || !webSession.endsWith("-logout")) {
                        session.setWebSession((webSession != null ? webSession : "idempiere-mcp-oauth") + "-logout");
                    }
                    session.logout();
                }
                RestUtils.removeSavedCtx(sessionId);
            }

            MRefreshToken existing = MRefreshToken.getFromToken(accessToken);
            if (existing != null) {
                MRefreshToken.logout(accessToken);
                CacheMgt.get().reset(MRefreshToken.Table_Name);
            }
        } catch (Exception e) {
            log.log(Level.WARNING, "Error during token revocation", e);
        } finally {
            restoreContext(previousCtx);
        }
    }

    /**
     * Validate a Bearer token presented to {@code McpServlet}.
     * External OIDC JWTs (asymmetric algorithms such as RS256/ES256) are structurally
     * and expiration-checked here and passed through for {@code idempiere-rest}'s {@code MOIDCService}
     * to cryptographically verify.
     */
    public static BearerStatus validateBearerToken(String token) {
        if (Util.isEmpty(token, true)) {
            return BearerStatus.INVALID;
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            return BearerStatus.INVALID;
        }

        JsonObject header;
        try {
            String headerJson = new String(BASE64_URL_DEC.decode(parts[0]), StandardCharsets.UTF_8);
            JsonElement headerEl = JsonParser.parseString(headerJson);
            if (headerEl == null || !headerEl.isJsonObject()) {
                return BearerStatus.INVALID;
            }
            header = headerEl.getAsJsonObject();
        } catch (Exception e) {
            return BearerStatus.INVALID;
        }

        String alg = getStringClaim(header, "alg");
        if (Util.isEmpty(alg, true) || "none".equalsIgnoreCase(alg)) {
            return BearerStatus.INVALID;
        }

        // External OIDC tokens use asymmetric algorithms (RS256/ES256/etc.);
        // reject non-HS512 symmetric algorithms (HS256/HS384) and malformed/expired payloads early.
        if (!"HS512".equals(alg)) {
            if (!ALLOWED_EXTERNAL_OIDC_ALGS.contains(alg)) {
                return BearerStatus.INVALID;
            }
            try {
                byte[] sig = BASE64_URL_DEC.decode(parts[2]);
                if (sig.length == 0) {
                    return BearerStatus.INVALID;
                }
                String payloadJson = new String(BASE64_URL_DEC.decode(parts[1]), StandardCharsets.UTF_8);
                JsonElement payloadEl = JsonParser.parseString(payloadJson);
                if (payloadEl == null || !payloadEl.isJsonObject()) {
                    return BearerStatus.INVALID;
                }
                JsonObject payload = payloadEl.getAsJsonObject();
                if (payload.has("exp") && !payload.get("exp").isJsonNull()) {
                    long exp = payload.get("exp").getAsLong();
                    if (Instant.now().getEpochSecond() >= exp) {
                        return BearerStatus.INVALID;
                    }
                }
                return BearerStatus.EXTERNAL_OIDC;
            } catch (Exception e) {
                return BearerStatus.INVALID;
            }
        }

        Properties previousCtx = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Env.setContext(ctx, Env.AD_CLIENT_ID, 0);
            if (MAuthToken.isBlocked(token) || MRefreshToken.isRevoked(token)) {
                return BearerStatus.INVALID;
            }
            String secret = TokenUtils.getTokenSecret();
            String issuer = TokenUtils.getTokenIssuer();
            JsonObject claims = verifyHs512Jwt(token, secret, issuer, true);
            // Reject refresh tokens (which only carry jti/iss and no sub/AD_Client_ID) used as Bearer access tokens
            if (Util.isEmpty(getStringClaim(claims, "sub"), true)
                    || !claims.has(LoginClaims.AD_Client_ID.name())
                    || claims.get(LoginClaims.AD_Client_ID.name()).isJsonNull()) {
                return BearerStatus.INVALID;
            }
            return BearerStatus.VALID;
        } catch (Exception e) {
            if (log.isLoggable(Level.FINE)) {
                log.fine("Bearer token validation failed: " + e.getMessage());
            }
            return BearerStatus.INVALID;
        } finally {
            restoreContext(previousCtx);
        }
    }

    public static String signAccessJwt(String userName, int clientId, int userId, int roleId,
            int orgId, int warehouseId, String language, int sessionId,
            String issuer, String keyId, Timestamp expiresAt, String secret) {
        JsonObject payload = new JsonObject();
        payload.addProperty("sub", userName);
        payload.addProperty(LoginClaims.AD_Client_ID.name(), clientId);
        payload.addProperty(LoginClaims.AD_User_ID.name(), userId);
        payload.addProperty(LoginClaims.AD_Role_ID.name(), roleId);
        payload.addProperty(LoginClaims.AD_Org_ID.name(), orgId);
        if (orgId > 0 && warehouseId > 0) {
            payload.addProperty(LoginClaims.M_Warehouse_ID.name(), warehouseId);
        }
        if (!Util.isEmpty(language, true)) {
            payload.addProperty(LoginClaims.AD_Language.name(), language);
        }
        if (sessionId > 0) {
            payload.addProperty(LoginClaims.AD_Session_ID.name(), sessionId);
        }
        if (!Util.isEmpty(issuer, true)) {
            payload.addProperty("iss", issuer);
        }
        if (expiresAt != null) {
            payload.addProperty("exp", expiresAt.toInstant().getEpochSecond());
        }
        return signHs512Jwt(payload, keyId, secret);
    }

    public static String signHs512Jwt(JsonObject payload, String keyId, String secret) {
        if (Util.isEmpty(secret, true)) {
            throw new IllegalStateException("Token secret is not configured");
        }
        JsonObject header = new JsonObject();
        header.addProperty("alg", "HS512");
        header.addProperty("typ", "JWT");
        if (!Util.isEmpty(keyId, true)) {
            header.addProperty("kid", keyId);
        }

        String encodedHeader = BASE64_URL_ENC.encodeToString(header.toString().getBytes(StandardCharsets.UTF_8));
        String encodedPayload = BASE64_URL_ENC.encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        String signingInput = encodedHeader + "." + encodedPayload;
        byte[] sig = hmacSha512(signingInput, secret);
        return signingInput + "." + BASE64_URL_ENC.encodeToString(sig);
    }

    public static JsonObject verifyHs512Jwt(String token, String secret, String expectedIssuer, boolean validateExp) {
        if (Util.isEmpty(token, true) || Util.isEmpty(secret, true)) {
            throw new SecurityException("Missing token or secret");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw new SecurityException("Malformed JWT");
        }

        JsonObject header;
        byte[] providedSig;
        try {
            JsonElement headerEl = JsonParser.parseString(
                    new String(BASE64_URL_DEC.decode(parts[0]), StandardCharsets.UTF_8));
            if (headerEl == null || !headerEl.isJsonObject()) {
                throw new SecurityException("Malformed JWT header");
            }
            header = headerEl.getAsJsonObject();
            providedSig = BASE64_URL_DEC.decode(parts[2]);
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Malformed JWT encoding", e);
        }

        String alg = getStringClaim(header, "alg");
        if (!"HS512".equals(alg)) {
            throw new SecurityException("Unsupported JWT algorithm: " + alg);
        }

        String signingInput = parts[0] + "." + parts[1];
        byte[] expectedSig = hmacSha512(signingInput, secret);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            throw new SecurityException("Invalid JWT signature");
        }

        JsonObject payload;
        try {
            JsonElement payloadEl = JsonParser.parseString(
                    new String(BASE64_URL_DEC.decode(parts[1]), StandardCharsets.UTF_8));
            if (payloadEl == null || !payloadEl.isJsonObject()) {
                throw new SecurityException("Malformed JWT payload");
            }
            payload = payloadEl.getAsJsonObject();
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Malformed JWT payload", e);
        }

        if (!Util.isEmpty(expectedIssuer, true)) {
            String iss = getStringClaim(payload, "iss");
            if (!expectedIssuer.equals(iss)) {
                throw new SecurityException("Invalid JWT issuer");
            }
        }

        if (validateExp && payload.has("exp") && !payload.get("exp").isJsonNull()) {
            long exp;
            try {
                exp = payload.get("exp").getAsLong();
            } catch (Exception e) {
                throw new SecurityException("Invalid JWT exp claim", e);
            }
            if (Instant.now().getEpochSecond() >= exp) {
                throw new SecurityException("JWT has expired");
            }
        }
        return payload;
    }

    private static String createAndPersistRefreshToken(String accessToken, String previousRefreshToken,
            Timestamp absoluteExpiresAt, String issuer, String keyId, String secret) {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        StringBuilder hex = new StringBuilder(64);
        for (byte b : randomBytes) {
            hex.append(String.format("%02x", b));
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("jti", hex.toString());
        if (!Util.isEmpty(issuer, true)) {
            payload.addProperty("iss", issuer);
        }
        String refreshToken = signHs512Jwt(payload, keyId, secret);

        Timestamp inactiveExpiresAt = TokenUtils.getRefreshTokenExpiresAt();
        MRefreshToken refreshInDb = new MRefreshToken(Env.getCtx(), PO.UUID_NEW_RECORD, null);
        refreshInDb.setToken(accessToken);
        refreshInDb.setRefreshToken(refreshToken);
        refreshInDb.setParentToken(previousRefreshToken);
        refreshInDb.setExpiresAt(inactiveExpiresAt);
        refreshInDb.setAbsoluteExpiresAt(absoluteExpiresAt);
        if (previousRefreshToken != null && absoluteExpiresAt == null) {
            MRefreshToken parent = MRefreshToken.get(previousRefreshToken);
            if (parent != null) {
                refreshInDb.setAbsoluteExpiresAt(parent.getAbsoluteExpiresAt());
            }
        }
        refreshInDb.saveEx();
        return refreshToken;
    }

    private static byte[] hmacSha512(String data, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA512);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA512));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA512", e);
        }
    }

    private static long computeExpiresInSeconds(Timestamp expiresAt) {
        if (expiresAt == null) {
            return 3600L;
        }
        long diff = expiresAt.toInstant().getEpochSecond() - Instant.now().getEpochSecond();
        return Math.max(60L, diff);
    }

    private static String getStringClaim(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : null;
    }

    private static int getIntClaim(JsonObject obj, String key, int defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static void restoreContext(Properties previousCtx) {
        if (previousCtx != null) {
            ServerContext.setCurrentInstance(previousCtx);
        } else {
            ServerContext.dispose();
        }
    }
}
