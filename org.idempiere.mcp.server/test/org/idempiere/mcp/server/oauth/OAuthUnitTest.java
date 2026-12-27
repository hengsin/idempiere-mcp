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

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.idempiere.mcp.server.config.McpConfig;
import org.idempiere.mcp.server.oauth.OAuthClientRegistry.RegisteredClient;
import org.idempiere.mcp.server.oauth.OAuthStateStore.AuthorizationCodeRecord;
import org.idempiere.mcp.server.oauth.OAuthStateStore.PendingAuthFlow;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

public class OAuthUnitTest {

    private static final String TEST_SECRET = "unit-test-secret-key-with-sufficient-entropy-1234567890";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    // --- RestTokenIssuer JWT tests ---

    @Test
    void testHs512JwtSignAndVerify() {
        Timestamp exp = Timestamp.from(Instant.now().plusSeconds(3600));
        String jwt = RestTokenIssuer.signAccessJwt(
                "GardenAdmin", 11, 101, 102, 11, 103, "en_US", 999,
                "idempiere.org", "key-1", exp, TEST_SECRET);

        JsonObject claims = RestTokenIssuer.verifyHs512Jwt(jwt, TEST_SECRET, "idempiere.org", true);
        assertEquals("GardenAdmin", claims.get("sub").getAsString());
        assertEquals(11, claims.get("AD_Client_ID").getAsInt());
        assertEquals(101, claims.get("AD_User_ID").getAsInt());
        assertEquals(102, claims.get("AD_Role_ID").getAsInt());
        assertEquals(11, claims.get("AD_Org_ID").getAsInt());
        assertEquals(103, claims.get("M_Warehouse_ID").getAsInt());
        assertEquals("en_US", claims.get("AD_Language").getAsString());
        assertEquals(999, claims.get("AD_Session_ID").getAsInt());
    }

    @Test
    void testHs512JwtRejectsNoneAlgTamperingWrongSecretAndExpired() {
        // alg: none
        String header = B64.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String payload = B64.encodeToString("{\"sub\":\"admin\",\"iss\":\"idempiere.org\"}".getBytes(StandardCharsets.UTF_8));
        String noneJwt = header + "." + payload + ".";
        assertThrows(SecurityException.class, () -> RestTokenIssuer.verifyHs512Jwt(noneJwt, TEST_SECRET, "idempiere.org", false));

        // wrong secret
        Timestamp exp = Timestamp.from(Instant.now().plusSeconds(300));
        String validJwt = RestTokenIssuer.signAccessJwt("GardenAdmin", 11, 101, 102, 0, 0, "en_US", 1,
                "idempiere.org", "k1", exp, TEST_SECRET);
        assertThrows(SecurityException.class, () -> RestTokenIssuer.verifyHs512Jwt(validJwt, "wrong-secret", "idempiere.org", true));

        // wrong issuer
        assertThrows(SecurityException.class, () -> RestTokenIssuer.verifyHs512Jwt(validJwt, TEST_SECRET, "other.org", true));

        // expired
        Timestamp past = Timestamp.from(Instant.now().minusSeconds(10));
        String expiredJwt = RestTokenIssuer.signAccessJwt("GardenAdmin", 11, 101, 102, 0, 0, "en_US", 1,
                "idempiere.org", "k1", past, TEST_SECRET);
        assertThrows(SecurityException.class, () -> RestTokenIssuer.verifyHs512Jwt(expiredJwt, TEST_SECRET, "idempiere.org", true));
    }

    // --- OAuthClientRegistry DCR tests ---

    @Test
    void testDcrRegistrationAndStatelessVerification() {
        JsonObject req = new JsonObject();
        req.addProperty("client_name", "Antigravity MCP");
        JsonArray uris = new JsonArray();
        uris.add("http://127.0.0.1:4321/callback");
        uris.add("https://client.example.com/oauth/cb");
        uris.add("vscode://mcp.client/auth");
        req.add("redirect_uris", uris);

        RegisteredClient registered = OAuthClientRegistry.register(req, TEST_SECRET);
        assertTrue(registered.clientId().startsWith("mcp1."));
        assertEquals("Antigravity MCP", registered.clientName());

        RegisteredClient resolved = OAuthClientRegistry.resolveClient(registered.clientId(), TEST_SECRET);
        assertNotNull(resolved);
        assertEquals("Antigravity MCP", resolved.clientName());
        assertTrue(resolved.isRedirectUriAllowed("http://127.0.0.1:4321/callback"));
        // RFC 8252 dynamic loopback port match
        assertTrue(resolved.isRedirectUriAllowed("http://127.0.0.1:59999/callback"));
        assertTrue(resolved.isRedirectUriAllowed("https://client.example.com/oauth/cb"));
        assertTrue(resolved.isRedirectUriAllowed("vscode://mcp.client/auth"));
        assertFalse(resolved.isRedirectUriAllowed("https://evil.example.com/oauth/cb"));

        // Tampered client_id rejected
        assertNull(OAuthClientRegistry.resolveClient(registered.clientId() + "x", TEST_SECRET));
        assertNull(OAuthClientRegistry.resolveClient(registered.clientId(), "different-secret"));
    }

    @Test
    void testRedirectUriValidationRejectsDangerousUris() {
        assertTrue(OAuthClientRegistry.isValidRedirectUri("http://localhost:8080/cb"));
        assertTrue(OAuthClientRegistry.isValidRedirectUri("http://127.0.0.1:3000/cb"));
        assertTrue(OAuthClientRegistry.isValidRedirectUri("http://[::1]:3000/cb"));
        assertTrue(OAuthClientRegistry.isValidRedirectUri("https://example.com/cb"));
        assertTrue(OAuthClientRegistry.isValidRedirectUri("claude://callback"));

        assertFalse(OAuthClientRegistry.isValidRedirectUri("http://evil.com/cb"));
        assertFalse(OAuthClientRegistry.isValidRedirectUri("javascript:alert(1)"));
        assertFalse(OAuthClientRegistry.isValidRedirectUri("data:text/html,<script>alert(1)</script>"));
        assertFalse(OAuthClientRegistry.isValidRedirectUri("https://example.com/cb#fragment"));
        assertFalse(OAuthClientRegistry.isValidRedirectUri("https://user:pass@example.com/cb"));
        assertFalse(OAuthClientRegistry.isValidRedirectUri("file:///etc/passwd"));
    }

    // --- OidcClientService PKCE & JWKS tests ---

    @Test
    void testPkceS256Verification() {
        String verifier = OAuthStateStore.generateRandomToken(32);
        String challenge = OAuthStateStore.sha256Base64Url(verifier);
        assertTrue(OidcClientService.verifyPkceS256(verifier, challenge));
        assertFalse(OidcClientService.verifyPkceS256(verifier + "a", challenge));
        assertFalse(OidcClientService.verifyPkceS256("short", OAuthStateStore.sha256Base64Url("short")));
    }

    @Test
    void testOidcIdTokenRsaAndEcJwksVerification() throws Exception {
        // 1. RSA RS256
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaKp = rsaGen.generateKeyPair();
        RSAPublicKey rsaPub = (RSAPublicKey) rsaKp.getPublic();

        JsonObject rsaJwk = new JsonObject();
        rsaJwk.addProperty("kty", "RSA");
        rsaJwk.addProperty("kid", "rsa-1");
        rsaJwk.addProperty("n", unsignedBase64Url(rsaPub.getModulus()));
        rsaJwk.addProperty("e", unsignedBase64Url(rsaPub.getPublicExponent()));

        String rsaJwt = signAsymmetricJwt("RS256", "rsa-1", "https://idp.example.com", "mcp-client", "nonce-123",
                Instant.now().plusSeconds(300).getEpochSecond(), rsaKp.getPrivate(), "SHA256withRSA");

        JsonObject rsaClaims = OidcClientService.verifyIdTokenWithJwks(
                rsaJwt, Map.of("rsa-1", rsaJwk), "https://idp.example.com", "mcp-client", "nonce-123");
        assertEquals("user@example.com", rsaClaims.get("email").getAsString());

        // Reject wrong nonce, wrong issuer, wrong audience
        assertThrows(SecurityException.class, () -> OidcClientService.verifyIdTokenWithJwks(
                rsaJwt, Map.of("rsa-1", rsaJwk), "https://idp.example.com", "mcp-client", "wrong-nonce"));
        assertThrows(SecurityException.class, () -> OidcClientService.verifyIdTokenWithJwks(
                rsaJwt, Map.of("rsa-1", rsaJwk), "https://evil.example.com", "mcp-client", "nonce-123"));
        assertThrows(SecurityException.class, () -> OidcClientService.verifyIdTokenWithJwks(
                rsaJwt, Map.of("rsa-1", rsaJwk), "https://idp.example.com", "other-client", "nonce-123"));

        // 2. EC ES256
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecKp = ecGen.generateKeyPair();
        ECPublicKey ecPub = (ECPublicKey) ecKp.getPublic();

        JsonObject ecJwk = new JsonObject();
        ecJwk.addProperty("kty", "EC");
        ecJwk.addProperty("crv", "P-256");
        ecJwk.addProperty("kid", "ec-1");
        ecJwk.addProperty("x", unsignedBase64Url(ecPub.getW().getAffineX()));
        ecJwk.addProperty("y", unsignedBase64Url(ecPub.getW().getAffineY()));

        String ecJwt = signAsymmetricJwt("ES256", "ec-1", "https://idp.example.com", "mcp-client", "nonce-ec",
                Instant.now().plusSeconds(300).getEpochSecond(), ecKp.getPrivate(), "SHA256withECDSAinP1363Format");

        JsonObject ecClaims = OidcClientService.verifyIdTokenWithJwks(
                ecJwt, Map.of("ec-1", ecJwk), "https://idp.example.com", "mcp-client", "nonce-ec");
        assertEquals("user@example.com", ecClaims.get("email").getAsString());

        // Reject symmetric algorithm confusion (HS256)
        String hsHeader = B64.encodeToString("{\"alg\":\"HS256\",\"kid\":\"rsa-1\"}".getBytes(StandardCharsets.UTF_8));
        String hsPayload = B64.encodeToString("{\"iss\":\"https://idp.example.com\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(SecurityException.class, () -> OidcClientService.verifyIdTokenWithJwks(
                hsHeader + "." + hsPayload + ".sig", Map.of("rsa-1", rsaJwk),
                "https://idp.example.com", "mcp-client", "nonce-123"));
    }

    // --- Metadata & Config tests ---

    @Test
    void testMetadataBuilderDefaultSsoAndTenantScoped() {
        JsonObject pr = OAuthMetadataBuilder.buildProtectedResourceMetadata("https://erp.example.com", false, null);
        assertEquals("https://erp.example.com/mcp/", pr.get("resource").getAsString());
        assertEquals("https://erp.example.com/mcp", pr.getAsJsonArray("authorization_servers").get(0).getAsString());

        JsonObject prSsoTenant = OAuthMetadataBuilder.buildProtectedResourceMetadata("https://erp.example.com", true, "acme");
        assertEquals("https://erp.example.com/mcp/sso/?tenant=acme", prSsoTenant.get("resource").getAsString());
        assertEquals("https://erp.example.com/mcp/oauth/t/acme", prSsoTenant.getAsJsonArray("authorization_servers").get(0).getAsString());

        JsonObject asTenant = OAuthMetadataBuilder.buildAuthorizationServerMetadata("https://erp.example.com", "acme");
        assertEquals("https://erp.example.com/mcp/oauth/authorize?tenant=acme", asTenant.get("authorization_endpoint").getAsString());
        assertEquals("S256", asTenant.getAsJsonArray("code_challenge_methods_supported").get(0).getAsString());

        assertEquals("https://erp.example.com", McpConfig.resolvePublicOrigin("http", "localhost", 8080, "https", "erp.example.com"));
        // Reject malicious forwarded host
        assertEquals("http://localhost:8080", McpConfig.resolvePublicOrigin("http", "localhost", 8080, "http", "evil.com/path"));
    }

    // --- HTML XSS & PII Masking tests ---

    @Test
    void testHtmlRendererEscapesXssAndUsesNonceWithoutInnerHtml() {
        PendingAuthFlow flow = new PendingAuthFlow();
        flow.flowId = "flow-123";
        flow.clientName = "<script>alert('xss')</script>";
        flow.redirectUri = "http://127.0.0.1:8080/cb";
        flow.csrfToken = "csrf-abc";
        flow.authenticatedUserName = "alice@example.com";

        String loginHtml = OAuthHtmlRenderer.renderLoginPage(flow, List.of(), "<img src=x onerror=alert(1)>", "nonceXYZ");
        assertFalse(loginHtml.contains("<script>alert"));
        assertFalse(loginHtml.contains("<img src=x"));
        assertTrue(loginHtml.contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;"));
        assertTrue(loginHtml.contains("nonce=\"nonceXYZ\""));

        String consentHtml = OAuthHtmlRenderer.renderContextConsentPage(
                flow,
                List.of(new IdempiereContextResolver.Option(11, "GardenWorld")), 11,
                List.of(new IdempiereContextResolver.Option(102, "GardenWorld Admin")), 102,
                List.of(new IdempiereContextResolver.Option(11, "HQ")), 11,
                List.of(), 0,
                List.of(new IdempiereContextResolver.StringOption("en_US", "English")), "en_US",
                null, "nonceABC");
        assertFalse(consentHtml.contains("innerHTML"));
        assertFalse(consentHtml.contains("document.write"));
        assertFalse(consentHtml.contains("alice@example.com"));
        assertTrue(consentHtml.contains("a***e@example.com"));
    }

    // --- State Store tests ---

    @Test
    void testAuthCodeSingleUseAndRateLimit() {
        AuthorizationCodeRecord rec = new AuthorizationCodeRecord();
        rec.clientId = "c1";
        rec.redirectUri = "http://127.0.0.1:1234/cb";
        rec.codeChallenge = "ch";
        String code = OAuthStateStore.createAuthorizationCode(rec);

        assertNotNull(OAuthStateStore.consumeAuthorizationCode(code));
        // Second consumption must fail (single-use)
        assertNull(OAuthStateStore.consumeAuthorizationCode(code));

        String bucket = "test-rl-" + System.nanoTime();
        assertTrue(OAuthStateStore.allowRequest(bucket, 2, 60));
        assertTrue(OAuthStateStore.allowRequest(bucket, 2, 60));
        assertFalse(OAuthStateStore.allowRequest(bucket, 2, 60));
    }

    private static String signAsymmetricJwt(String alg, String kid, String iss, String aud, String nonce,
            long exp, java.security.PrivateKey key, String jcaAlg) throws Exception {
        JsonObject header = new JsonObject();
        header.addProperty("alg", alg);
        header.addProperty("typ", "JWT");
        header.addProperty("kid", kid);

        JsonObject payload = new JsonObject();
        payload.addProperty("iss", iss);
        payload.addProperty("aud", aud);
        payload.addProperty("sub", "user-1");
        payload.addProperty("email", "user@example.com");
        payload.addProperty("nonce", nonce);
        payload.addProperty("exp", exp);

        String signingInput = B64.encodeToString(header.toString().getBytes(StandardCharsets.UTF_8))
                + "." + B64.encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        Signature sig = Signature.getInstance(jcaAlg);
        sig.initSign(key);
        sig.update(signingInput.getBytes(StandardCharsets.UTF_8));
        return signingInput + "." + B64.encodeToString(sig.sign());
    }

    private static String unsignedBase64Url(BigInteger val) {
        byte[] bytes = val.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] stripped = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, stripped, 0, stripped.length);
            bytes = stripped;
        }
        return B64.encodeToString(bytes);
    }
}
