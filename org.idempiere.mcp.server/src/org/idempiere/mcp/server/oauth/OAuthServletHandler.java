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

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.regex.Pattern;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.adempiere.util.LogAuthFailure;
import org.compiere.model.MSSOPrincipalConfig;
import org.compiere.util.CLogger;
import org.compiere.util.Util;
import org.idempiere.mcp.server.config.McpConfig;
import org.idempiere.mcp.server.oauth.IdempiereContextResolver.Option;
import org.idempiere.mcp.server.oauth.IdempiereContextResolver.StringOption;
import org.idempiere.mcp.server.oauth.IdempiereContextResolver.ValidatedContext;
import org.idempiere.mcp.server.oauth.OAuthClientRegistry.RegisteredClient;
import org.idempiere.mcp.server.oauth.OAuthStateStore.AuthorizationCodeRecord;
import org.idempiere.mcp.server.oauth.OAuthStateStore.PendingAuthFlow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Handles all MCP OAuth 2.1, RFC 9728 / RFC 8414 discovery, RFC 7591 DCR,
 * RFC 7009 revocation, and OIDC SSO browser login endpoints under {@code /mcp}.
 */
public class OAuthServletHandler {

    private static final CLogger log = CLogger.getCLogger(OAuthServletHandler.class);
    private static final LogAuthFailure LOG_AUTH_FAILURE = new LogAuthFailure();
    private static final int MAX_OAUTH_BODY_BYTES = 65536;
    private static final Pattern PKCE_S256_CHALLENGE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private static final String FLOW_COOKIE_NAME = "MCP_OAUTH_FLOW";
    private static final String SECURE_FLOW_COOKIE_NAME = "__Host-MCP_OAUTH_FLOW";

    private static final String PATH_PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource";
    private static final String PATH_AUTH_SERVER = "/.well-known/oauth-authorization-server";
    private static final String PATH_OAUTH_REGISTER = "/oauth/register";
    private static final String PATH_OAUTH_AUTHORIZE = "/oauth/authorize";
    private static final String PATH_OAUTH_LOGIN_OIDC = "/oauth/login/oidc";
    private static final String PATH_OAUTH_LOGIN_PASSWORD = "/oauth/login/password";
    private static final String PATH_OAUTH_CALLBACK = "/oauth/callback";
    private static final String PATH_OAUTH_CONTEXT = "/oauth/context";
    private static final String PATH_OAUTH_CONSENT = "/oauth/consent";
    private static final String PATH_OAUTH_TOKEN = "/oauth/token";
    private static final String PATH_OAUTH_REVOKE = "/oauth/revoke";

    private static final class PayloadTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;

        PayloadTooLargeException(String message) {
            super(message);
        }
    }

    public static boolean isOAuthPath(String pathInfo) {
        if (pathInfo == null) {
            return false;
        }
        return pathInfo.startsWith("/.well-known/") || pathInfo.startsWith("/oauth/");
    }

    public static void handleGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = req.getPathInfo();
        if (path == null) {
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        if (PATH_PROTECTED_RESOURCE.equals(path) || path.startsWith(PATH_PROTECTED_RESOURCE + "/")) {
            handleProtectedResourceMetadata(req, resp, path);
            return;
        }
        if (PATH_AUTH_SERVER.equals(path) || path.endsWith(PATH_AUTH_SERVER)) {
            handleAuthorizationServerMetadata(req, resp, path);
            return;
        }
        if (PATH_OAUTH_AUTHORIZE.equals(path)) {
            handleAuthorizeGet(req, resp);
            return;
        }
        if (PATH_OAUTH_CALLBACK.equals(path)) {
            handleOidcCallback(req, resp);
            return;
        }
        if (PATH_OAUTH_CONTEXT.equals(path)) {
            handleContextJson(req, resp);
            return;
        }

        resp.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    public static void handlePost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = req.getPathInfo();
        if (path == null) {
            resp.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        if (PATH_OAUTH_REGISTER.equals(path)) {
            handleRegister(req, resp);
            return;
        }
        if (PATH_OAUTH_LOGIN_OIDC.equals(path)) {
            handleLoginOidc(req, resp);
            return;
        }
        if (PATH_OAUTH_LOGIN_PASSWORD.equals(path)) {
            handleLoginPassword(req, resp);
            return;
        }
        if (PATH_OAUTH_CONSENT.equals(path)) {
            handleConsent(req, resp);
            return;
        }
        if (PATH_OAUTH_TOKEN.equals(path)) {
            handleToken(req, resp);
            return;
        }
        if (PATH_OAUTH_REVOKE.equals(path)) {
            handleRevoke(req, resp);
            return;
        }

        resp.sendError(HttpServletResponse.SC_NOT_FOUND);
    }

    public static void handleOptions(HttpServletRequest req, HttpServletResponse resp) {
        setCorsHeaders(resp);
        resp.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        resp.setHeader("Access-Control-Allow-Headers",
                "Content-Type, Authorization, Mcp-Protocol-Version, Mcp-Method, Mcp-Name, Mcp-Session-Id, Last-Event-ID, x-mcp-header");
        resp.setStatus(HttpServletResponse.SC_OK);
    }

    // --- Discovery Endpoints ---

    private static void handleProtectedResourceMetadata(HttpServletRequest req, HttpServletResponse resp, String path)
            throws IOException {
        String origin = McpConfig.resolvePublicOrigin(req);
        boolean ssoAlias = "sso".equalsIgnoreCase(req.getParameter("resource"))
                || path.endsWith("/sso") || path.endsWith("/sso/");
        String tenant = trimToNull(req.getParameter("tenant"));
        JsonObject metadata = OAuthMetadataBuilder.buildProtectedResourceMetadata(origin, ssoAlias, tenant);
        writeJson(resp, HttpServletResponse.SC_OK, metadata);
    }

    private static void handleAuthorizationServerMetadata(HttpServletRequest req, HttpServletResponse resp, String path)
            throws IOException {
        String origin = McpConfig.resolvePublicOrigin(req);
        String tenant = extractTenantFromAsMetadataPath(path);
        if (tenant == null) {
            tenant = trimToNull(req.getParameter("tenant"));
        }
        JsonObject metadata = OAuthMetadataBuilder.buildAuthorizationServerMetadata(origin, tenant);
        writeJson(resp, HttpServletResponse.SC_OK, metadata);
    }

    private static String extractTenantFromAsMetadataPath(String path) {
        // Matches /oauth/t/<prefix>/.well-known/oauth-authorization-server
        String marker = "/oauth/t/";
        int idx = path.indexOf(marker);
        if (idx >= 0) {
            int start = idx + marker.length();
            int end = path.indexOf('/', start);
            if (end > start) {
                try {
                    return URLDecoder.decode(path.substring(start, end), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    // --- RFC 7591 Dynamic Client Registration ---

    private static void handleRegister(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String ip = getClientIp(req);
        if (!OAuthStateStore.allowRequest("dcr:" + ip, 30, 60)) {
            writeOAuthError(resp, 429, "too_many_requests", "Rate limit exceeded");
            return;
        }

        String body;
        try {
            body = readBody(req, MAX_OAUTH_BODY_BYTES);
        } catch (PayloadTooLargeException e) {
            writeOAuthError(resp, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "invalid_client_metadata", e.getMessage());
            return;
        }
        JsonObject json;
        try {
            JsonElement el = JsonParser.parseString(body);
            if (!el.isJsonObject()) {
                writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_client_metadata", "Expected JSON object");
                return;
            }
            json = el.getAsJsonObject();
        } catch (Exception e) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_client_metadata", "Invalid JSON payload");
            return;
        }

        try {
            RegisteredClient client = OAuthClientRegistry.register(json);
            JsonObject response = new JsonObject();
            response.addProperty("client_id", client.clientId());
            response.addProperty("client_id_issued_at", client.issuedAt());
            response.addProperty("client_name", client.clientName());
            JsonArray uris = new JsonArray();
            for (String uri : client.redirectUris()) {
                uris.add(uri);
            }
            response.add("redirect_uris", uris);

            JsonArray grantTypes = new JsonArray();
            grantTypes.add("authorization_code");
            grantTypes.add("refresh_token");
            response.add("grant_types", grantTypes);

            JsonArray responseTypes = new JsonArray();
            responseTypes.add("code");
            response.add("response_types", responseTypes);
            response.addProperty("token_endpoint_auth_method", "none");

            writeJson(resp, HttpServletResponse.SC_CREATED, response);
        } catch (IllegalArgumentException e) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_redirect_uri", e.getMessage());
        }
    }

    // --- Authorization Endpoint (GET /mcp/oauth/authorize) ---

    private static void handleAuthorizeGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String ip = getClientIp(req);
        if (!OAuthStateStore.allowRequest("authz:" + ip, 60, 60)) {
            renderError(resp, 429, "Too Many Requests", "Too many authorization requests. Please wait a minute and try again.");
            return;
        }

        String clientId = trimToNull(req.getParameter("client_id"));
        String redirectUri = trimToNull(req.getParameter("redirect_uri"));
        String responseType = trimToNull(req.getParameter("response_type"));
        String codeChallenge = trimToNull(req.getParameter("code_challenge"));
        String codeChallengeMethod = trimToNull(req.getParameter("code_challenge_method"));
        String state = trimToNull(req.getParameter("state"));
        String resource = trimToNull(req.getParameter("resource"));
        String scope = trimToNull(req.getParameter("scope"));
        String tenantPrefix = trimToNull(req.getParameter("tenant"));

        // Never redirect if client_id or redirect_uri is unverified (prevents open redirect!)
        RegisteredClient client = OAuthClientRegistry.resolveClient(clientId);
        if (client == null) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid Client",
                    "The requesting MCP client is not registered or has an invalid client_id.");
            return;
        }
        if (redirectUri == null || !client.isRedirectUriAllowed(redirectUri)) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid Redirect URI",
                    "The redirect_uri is missing or does not match the registered client.");
            return;
        }

        if (!"code".equals(responseType)) {
            redirectWithError(resp, redirectUri, "unsupported_response_type", "Only response_type=code is supported", state);
            return;
        }
        if (codeChallenge == null || !"S256".equals(codeChallengeMethod)
                || !PKCE_S256_CHALLENGE_PATTERN.matcher(codeChallenge).matches()) {
            redirectWithError(resp, redirectUri, "invalid_request", "Valid PKCE S256 code_challenge is required", state);
            return;
        }

        int scopedClientId = -1;
        if (tenantPrefix != null) {
            scopedClientId = IdempiereContextResolver.resolveTenantClientId(tenantPrefix);
            if (scopedClientId < 0) {
                renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Unknown Tenant",
                        "The specified tenant login prefix was not found.");
                return;
            }
        }

        PendingAuthFlow flow = new PendingAuthFlow();
        flow.flowId = OAuthStateStore.generateRandomToken(24);
        flow.clientId = client.clientId();
        flow.clientName = client.clientName();
        flow.redirectUri = redirectUri;
        flow.state = state;
        flow.codeChallenge = codeChallenge;
        flow.resource = resource;
        flow.scope = scope != null ? scope : OAuthMetadataBuilder.SCOPE_IDEMPIERE;
        flow.tenantPrefix = tenantPrefix;
        flow.scopedClientId = scopedClientId;
        flow.csrfToken = OAuthStateStore.generateRandomToken(24);

        String cookieSecret = OAuthStateStore.generateRandomToken(24);
        flow.browserCookieHash = OAuthStateStore.sha256Base64Url(cookieSecret);
        OAuthStateStore.saveFlow(flow);

        setFlowCookie(req, resp, flow.flowId, cookieSecret);
        renderLoginPage(resp, flow, null);
    }

    // --- OIDC Login Initiation (POST /mcp/oauth/login/oidc) ---

    private static void handleLoginOidc(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        PendingAuthFlow flow = validateFlowAndCsrf(req);
        if (flow == null) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Session Expired",
                    "Your authorization session has expired or is invalid. Please retry from your MCP client.");
            return;
        }

        String providerUU = trimToNull(req.getParameter("provider_uu"));
        MSSOPrincipalConfig config = OidcClientService.getValidatedConfig(providerUU, flow.scopedClientId);
        if (config == null) {
            renderLoginPage(resp, flow, "Selected SSO provider is not available.");
            return;
        }

        try {
            String origin = McpConfig.resolvePublicOrigin(req);
            String callbackUri = origin + "/mcp" + PATH_OAUTH_CALLBACK;

            // Remove any prior unconsumed OIDC state to avoid orphaned entries
            if (flow.oidcState != null) {
                OAuthStateStore.removeOidcState(flow.oidcState);
            }
            flow.oidcState = OAuthStateStore.generateRandomToken(24);
            flow.oidcNonce = OAuthStateStore.generateRandomToken(24);
            flow.oidcCodeVerifier = OAuthStateStore.generateRandomToken(32);
            flow.providerUU = config.getSSO_PrincipalConfig_UU();
            flow.providerClientId = config.getAD_Client_ID();
            OAuthStateStore.saveFlow(flow);

            String authUrl = OidcClientService.buildAuthorizationUrl(
                    config, callbackUri, flow.oidcState, flow.oidcNonce, flow.oidcCodeVerifier);
            resp.sendRedirect(authUrl);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to initiate OIDC login", e);
            renderLoginPage(resp, flow, "Unable to contact the identity provider. Please try again.");
        }
    }

    // --- OIDC Callback (GET /mcp/oauth/callback) ---

    private static void handleOidcCallback(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String idpError = trimToNull(req.getParameter("error"));
        String oidcState = trimToNull(req.getParameter("state"));
        String code = trimToNull(req.getParameter("code"));

        // Verify browser flow cookie before consuming oidcState so unauthenticated third parties cannot DoS the flow
        PendingAuthFlow peeked = OAuthStateStore.peekOidcState(oidcState);
        if (peeked == null || !verifyFlowCookie(req, peeked)) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Authentication Failed",
                    "Invalid or expired SSO login session. Please retry from your MCP client.");
            return;
        }

        PendingAuthFlow flow = OAuthStateStore.consumeOidcState(oidcState);
        if (flow == null) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Authentication Failed",
                    "Invalid or expired SSO login session. Please retry from your MCP client.");
            return;
        }

        String expectedNonce = flow.oidcNonce;
        String codeVerifier = flow.oidcCodeVerifier;
        // Clear one-time OIDC leg secrets immediately so subsequent saveFlow() never re-inserts consumed oidcState
        flow.oidcState = null;
        flow.oidcNonce = null;
        flow.oidcCodeVerifier = null;
        OAuthStateStore.saveFlow(flow);

        if (idpError != null) {
            renderLoginPage(resp, flow, "Identity provider authentication was cancelled or failed.");
            return;
        }
        if (code == null) {
            renderLoginPage(resp, flow, "Missing authorization code from identity provider.");
            return;
        }

        MSSOPrincipalConfig config = OidcClientService.getValidatedConfig(flow.providerUU, flow.scopedClientId);
        if (config == null) {
            renderLoginPage(resp, flow, "SSO provider configuration is no longer active.");
            return;
        }

        try {
            String origin = McpConfig.resolvePublicOrigin(req);
            String callbackUri = origin + "/mcp" + PATH_OAUTH_CALLBACK;
            OidcClientService.OidcUserIdentity identity = OidcClientService.exchangeCodeAndVerify(
                    config, callbackUri, code, codeVerifier, expectedNonce);

            List<Option> clients = IdempiereContextResolver.getClientsForUser(identity.userName(), flow.scopedClientId);
            if (clients.isEmpty()) {
                LOG_AUTH_FAILURE.log(getClientIp(req), "/mcp/oauth", identity.userName(),
                        "No active iDempiere Web Service role for OIDC user");
                renderLoginPage(resp, flow, "No active iDempiere account with Web Service role access was found.");
                return;
            }

            flow.authenticatedUserName = identity.userName();
            flow.authMethod = "OIDC";
            flow.oidcLocale = identity.locale();
            // Rotate CSRF token on privilege elevation (post-authentication)
            flow.csrfToken = OAuthStateStore.generateRandomToken(24);
            OAuthStateStore.saveFlow(flow);

            renderContextConsentPage(resp, flow, clients, -1, -1, -1, -1, null, null);
        } catch (Exception e) {
            log.log(Level.WARNING, "OIDC callback verification failed", e);
            renderLoginPage(resp, flow, "SSO verification failed. Please try again.");
        }
    }

    // --- Password Login (POST /mcp/oauth/login/password) ---

    private static void handleLoginPassword(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String ip = getClientIp(req);
        if (!OAuthStateStore.allowRequest("login:" + ip, 20, 60)) {
            renderError(resp, 429, "Too Many Attempts", "Too many login attempts. Please wait a minute and try again.");
            return;
        }

        PendingAuthFlow flow = validateFlowAndCsrf(req);
        if (flow == null) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Session Expired",
                    "Your authorization session has expired or is invalid. Please retry from your MCP client.");
            return;
        }

        String userName = trimToNull(req.getParameter("username"));
        String password = req.getParameter("password");
        if (userName == null || password == null || password.isEmpty()) {
            renderLoginPage(resp, flow, "Username and password are required.");
            return;
        }

        // Per-account rate limit defends against distributed brute-force attacks across IPs
        if (!OAuthStateStore.allowRequest("login-user:" + userName.toLowerCase(Locale.ROOT), 20, 60)) {
            renderError(resp, 429, "Too Many Attempts", "Too many login attempts for this account. Please wait a minute and try again.");
            return;
        }

        List<Option> clients = IdempiereContextResolver.authenticatePassword(userName, password, flow.scopedClientId);
        if (clients.isEmpty()) {
            LOG_AUTH_FAILURE.log(ip, "/mcp/oauth", userName, "Invalid credentials or no Web Service role access");
            renderLoginPage(resp, flow, "Invalid credentials or no Web Service role access.");
            return;
        }

        flow.authenticatedUserName = userName;
        flow.authMethod = "PASSWORD";
        // Rotate CSRF token on privilege elevation
        flow.csrfToken = OAuthStateStore.generateRandomToken(24);
        OAuthStateStore.saveFlow(flow);

        renderContextConsentPage(resp, flow, clients, -1, -1, -1, -1, null, null);
    }

    // --- Context Dropdown JSON API (GET /mcp/oauth/context) ---

    private static void handleContextJson(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String flowId = trimToNull(req.getParameter("flow_id"));
        PendingAuthFlow flow = OAuthStateStore.getFlow(flowId);
        if (flow == null || !verifyFlowCookie(req, flow) || Util.isEmpty(flow.authenticatedUserName, true)) {
            resp.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        int clientId = parseInt(req.getParameter("ad_client_id"), -1);
        int requestedRoleId = parseInt(req.getParameter("ad_role_id"), -1);
        int requestedOrgId = parseInt(req.getParameter("ad_org_id"), -1);

        List<Option> roles = clientId >= 0
                ? IdempiereContextResolver.getRoles(flow.authenticatedUserName, clientId, flow.scopedClientId)
                : List.of();
        int selectedRoleId = pickOptionId(roles, requestedRoleId);

        List<Option> orgs = (clientId >= 0 && selectedRoleId >= 0)
                ? IdempiereContextResolver.getOrganizations(flow.authenticatedUserName, clientId, selectedRoleId, flow.scopedClientId)
                : List.of();
        int selectedOrgId = pickOptionId(orgs, requestedOrgId);

        List<Option> warehouses = (clientId >= 0 && selectedRoleId >= 0 && selectedOrgId > 0)
                ? IdempiereContextResolver.getWarehouses(flow.authenticatedUserName, clientId, selectedRoleId, selectedOrgId, flow.scopedClientId)
                : List.of();
        int defaultWh = IdempiereContextResolver.getDefaultWarehouseId(selectedOrgId);
        int selectedWhId = pickWarehouseId(warehouses, defaultWh);
        String selectedLang = clientId >= 0
                ? IdempiereContextResolver.resolveDefaultLanguage(flow.authenticatedUserName, clientId, flow.oidcLocale)
                : "";

        JsonObject json = new JsonObject();
        json.add("roles", toJsonArray(roles));
        json.addProperty("selectedRoleId", selectedRoleId);
        json.add("organizations", toJsonArray(orgs));
        json.addProperty("selectedOrgId", selectedOrgId);
        json.add("warehouses", toJsonArray(warehouses));
        json.addProperty("selectedWarehouseId", selectedWhId);
        json.addProperty("selectedLanguage", selectedLang);

        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        // Strictly same-origin cookie-authenticated endpoint: omit CORS Access-Control-Allow-Origin
        writeJson(resp, HttpServletResponse.SC_OK, json, false);
    }

    // --- Consent Submission (POST /mcp/oauth/consent) ---

    private static void handleConsent(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        PendingAuthFlow flow = validateFlowAndCsrf(req);
        if (flow == null) {
            renderError(resp, HttpServletResponse.SC_BAD_REQUEST, "Session Expired",
                    "Your authorization session has expired or is invalid. Please retry from your MCP client.");
            return;
        }

        String decision = trimToNull(req.getParameter("decision"));
        if (!"approve".equalsIgnoreCase(decision)) {
            OAuthStateStore.removeFlow(flow);
            clearFlowCookie(req, resp, flow.flowId);
            redirectWithError(resp, flow.redirectUri, "access_denied", "The user denied the authorization request", flow.state);
            return;
        }

        if (Util.isEmpty(flow.authenticatedUserName, true)) {
            renderLoginPage(resp, flow, "Please sign in first.");
            return;
        }

        int clientId = parseInt(req.getParameter("ad_client_id"), -1);
        int roleId = parseInt(req.getParameter("ad_role_id"), -1);
        int orgId = parseInt(req.getParameter("ad_org_id"), -1);
        int warehouseId = parseInt(req.getParameter("m_warehouse_id"), 0);
        String language = trimToNull(req.getParameter("ad_language"));

        try {
            ValidatedContext validated = IdempiereContextResolver.validateSelection(
                    flow.authenticatedUserName, flow.scopedClientId, clientId, roleId, orgId, warehouseId, language);

            AuthorizationCodeRecord codeRecord = new AuthorizationCodeRecord();
            codeRecord.clientId = flow.clientId;
            codeRecord.redirectUri = flow.redirectUri;
            codeRecord.codeChallenge = flow.codeChallenge;
            codeRecord.resource = flow.resource;
            codeRecord.userName = validated.userName();
            codeRecord.adClientId = validated.clientId();
            codeRecord.adUserId = validated.userId();
            codeRecord.adRoleId = validated.roleId();
            codeRecord.adOrgId = validated.orgId();
            codeRecord.mWarehouseId = validated.warehouseId();
            codeRecord.adLanguage = validated.language();

            String authCode = OAuthStateStore.createAuthorizationCode(codeRecord);
            OAuthStateStore.removeFlow(flow);
            clearFlowCookie(req, resp, flow.flowId);

            StringBuilder target = new StringBuilder(flow.redirectUri);
            target.append(flow.redirectUri.contains("?") ? "&" : "?");
            target.append("code=").append(urlEncode(authCode));
            if (flow.state != null) {
                target.append("&state=").append(urlEncode(flow.state));
            }
            resp.sendRedirect(target.toString());
        } catch (SecurityException e) {
            List<Option> clients = IdempiereContextResolver.getClientsForUser(flow.authenticatedUserName, flow.scopedClientId);
            renderContextConsentPage(resp, flow, clients, clientId, roleId, orgId, warehouseId, language,
                    "Selected context is not valid: " + e.getMessage());
        }
    }

    // --- Token Endpoint (POST /mcp/oauth/token) ---

    private static void handleToken(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String ip = getClientIp(req);
        if (!OAuthStateStore.allowRequest("token:" + ip, 60, 60)) {
            writeOAuthError(resp, 429, "too_many_requests", "Rate limit exceeded");
            return;
        }

        Map<String, String> params;
        try {
            params = parseFormParams(req);
        } catch (PayloadTooLargeException e) {
            writeOAuthError(resp, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "invalid_request", e.getMessage());
            return;
        } catch (IllegalArgumentException e) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_request", e.getMessage());
            return;
        }
        String grantType = trimToNull(params.get("grant_type"));
        if ("authorization_code".equals(grantType)) {
            handleAuthorizationCodeGrant(req, resp, params);
        } else if ("refresh_token".equals(grantType)) {
            handleRefreshTokenGrant(resp, params);
        } else {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "unsupported_grant_type",
                    "Supported grant types: authorization_code, refresh_token");
        }
    }

    private static void handleAuthorizationCodeGrant(HttpServletRequest req, HttpServletResponse resp,
            Map<String, String> params) throws IOException {
        String code = trimToNull(params.get("code"));
        String codeVerifier = trimToNull(params.get("code_verifier"));
        String redirectUri = trimToNull(params.get("redirect_uri"));
        String clientId = resolveTokenClientId(req, params);

        if (code == null || codeVerifier == null || redirectUri == null || clientId == null) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_request",
                    "code, code_verifier, redirect_uri, and client_id are required");
            return;
        }

        AuthorizationCodeRecord rec = OAuthStateStore.consumeAuthorizationCode(code);
        if (rec == null) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_grant", "Invalid or expired authorization code");
            return;
        }
        if (!OAuthStateStore.constantTimeEquals(rec.clientId, clientId)
                || !OAuthStateStore.constantTimeEquals(rec.redirectUri, redirectUri)) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_grant", "Client or redirect_uri mismatch");
            return;
        }
        if (!OidcClientService.verifyPkceS256(codeVerifier, rec.codeChallenge)) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_grant", "PKCE verification failed");
            return;
        }

        try {
            RestTokenIssuer.IssuedTokens tokens = RestTokenIssuer.issueTokens(
                    rec.userName, rec.adClientId, rec.adUserId, rec.adRoleId,
                    rec.adOrgId, rec.mWarehouseId, rec.adLanguage);
            writeTokenSuccess(resp, tokens);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to issue REST token for OAuth grant", e);
            writeOAuthError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "server_error", "Failed to issue token");
        }
    }

    private static void handleRefreshTokenGrant(HttpServletResponse resp, Map<String, String> params)
            throws IOException {
        String refreshToken = trimToNull(params.get("refresh_token"));
        if (refreshToken == null) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_request", "refresh_token is required");
            return;
        }
        try {
            RestTokenIssuer.IssuedTokens tokens = RestTokenIssuer.refreshTokens(refreshToken);
            writeTokenSuccess(resp, tokens);
        } catch (SecurityException e) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_grant", "Invalid or expired refresh token");
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to refresh token", e);
            writeOAuthError(resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "server_error", "Failed to refresh token");
        }
    }

    // --- Revocation Endpoint (POST /mcp/oauth/revoke, RFC 7009) ---

    private static void handleRevoke(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String ip = getClientIp(req);
        if (!OAuthStateStore.allowRequest("revoke:" + ip, 60, 60)) {
            writeOAuthError(resp, 429, "too_many_requests", "Rate limit exceeded");
            return;
        }
        Map<String, String> params;
        try {
            params = parseFormParams(req);
        } catch (PayloadTooLargeException e) {
            writeOAuthError(resp, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "invalid_request", e.getMessage());
            return;
        } catch (IllegalArgumentException e) {
            writeOAuthError(resp, HttpServletResponse.SC_BAD_REQUEST, "invalid_request", e.getMessage());
            return;
        }
        String token = trimToNull(params.get("token"));
        if (token != null) {
            RestTokenIssuer.revokeToken(token);
        }
        setCorsHeaders(resp);
        resp.setHeader("Cache-Control", "no-store");
        resp.setStatus(HttpServletResponse.SC_OK);
    }

    // --- Helpers ---

    private static void renderLoginPage(HttpServletResponse resp, PendingAuthFlow flow, String errorMessage)
            throws IOException {
        List<OidcClientService.OidcProviderInfo> providers = OidcClientService.listOidcProviders(flow.scopedClientId);
        String nonce = OAuthStateStore.generateRandomToken(16);
        String html = OAuthHtmlRenderer.renderLoginPage(flow, providers, errorMessage, nonce);
        OAuthHtmlRenderer.writeHtml(resp, HttpServletResponse.SC_OK, html, nonce);
    }

    private static void renderContextConsentPage(HttpServletResponse resp, PendingAuthFlow flow,
            List<Option> clients, int reqClientId, int reqRoleId, int reqOrgId, int reqWhId,
            String reqLang, String errorMessage) throws IOException {
        int selectedClientId = pickOptionId(clients, reqClientId);
        List<Option> roles = selectedClientId >= 0
                ? IdempiereContextResolver.getRoles(flow.authenticatedUserName, selectedClientId, flow.scopedClientId)
                : List.of();
        int selectedRoleId = pickOptionId(roles, reqRoleId);
        List<Option> orgs = selectedRoleId >= 0
                ? IdempiereContextResolver.getOrganizations(flow.authenticatedUserName, selectedClientId, selectedRoleId, flow.scopedClientId)
                : List.of();
        int selectedOrgId = pickOptionId(orgs, reqOrgId);
        List<Option> warehouses = (selectedRoleId >= 0 && selectedOrgId > 0)
                ? IdempiereContextResolver.getWarehouses(flow.authenticatedUserName, selectedClientId, selectedRoleId, selectedOrgId, flow.scopedClientId)
                : List.of();
        int defaultWh = reqWhId > 0 ? reqWhId : IdempiereContextResolver.getDefaultWarehouseId(selectedOrgId);
        int selectedWhId = pickWarehouseId(warehouses, defaultWh);
        List<StringOption> languages = IdempiereContextResolver.getLoginLanguages();
        String selectedLang = reqLang != null
                ? reqLang
                : IdempiereContextResolver.resolveDefaultLanguage(flow.authenticatedUserName, selectedClientId, flow.oidcLocale);

        String nonce = OAuthStateStore.generateRandomToken(16);
        String html = OAuthHtmlRenderer.renderContextConsentPage(
                flow, clients, selectedClientId, roles, selectedRoleId, orgs, selectedOrgId,
                warehouses, selectedWhId, languages, selectedLang, errorMessage, nonce);
        OAuthHtmlRenderer.writeHtml(resp, HttpServletResponse.SC_OK, html, nonce);
    }

    private static void renderError(HttpServletResponse resp, int status, String title, String message)
            throws IOException {
        String nonce = OAuthStateStore.generateRandomToken(16);
        String html = OAuthHtmlRenderer.renderErrorPage(title, message, nonce);
        OAuthHtmlRenderer.writeHtml(resp, status, html, nonce);
    }

    private static PendingAuthFlow validateFlowAndCsrf(HttpServletRequest req) {
        String flowId = trimToNull(req.getParameter("flow_id"));
        String csrf = trimToNull(req.getParameter("csrf_token"));
        if (flowId == null || csrf == null) {
            log.warning("OAuth flow validation failed: missing flow_id or csrf_token on " + req.getPathInfo());
            return null;
        }
        PendingAuthFlow flow = OAuthStateStore.getFlow(flowId);
        if (flow == null) {
            log.warning("OAuth flow validation failed: flow not found or expired on " + req.getPathInfo());
            return null;
        }
        if (!OAuthStateStore.constantTimeEquals(flow.csrfToken, csrf)) {
            log.warning("OAuth flow validation failed: csrf_token mismatch on " + req.getPathInfo());
            return null;
        }
        if (!verifyFlowCookie(req, flow)) {
            log.warning("OAuth flow validation failed: flow cookie missing or mismatch on " + req.getPathInfo());
            return null;
        }
        return flow;
    }

    private static String getFlowCookieName(HttpServletRequest req, String flowId) {
        String prefix = isHttpsRequest(req) ? SECURE_FLOW_COOKIE_NAME : FLOW_COOKIE_NAME;
        if (flowId != null && flowId.length() >= 8) {
            return prefix + "_" + flowId.substring(0, 8);
        }
        return prefix;
    }

    private static boolean verifyFlowCookie(HttpServletRequest req, PendingAuthFlow flow) {
        if (flow == null || flow.browserCookieHash == null) {
            return false;
        }
        Cookie[] cookies = req.getCookies();
        if (cookies == null) {
            return false;
        }
        String scopedHttp = (flow.flowId != null && flow.flowId.length() >= 8)
                ? FLOW_COOKIE_NAME + "_" + flow.flowId.substring(0, 8) : FLOW_COOKIE_NAME;
        String scopedHttps = (flow.flowId != null && flow.flowId.length() >= 8)
                ? SECURE_FLOW_COOKIE_NAME + "_" + flow.flowId.substring(0, 8) : SECURE_FLOW_COOKIE_NAME;
        for (Cookie c : cookies) {
            String name = c.getName();
            if (scopedHttp.equals(name) || scopedHttps.equals(name)
                    || FLOW_COOKIE_NAME.equals(name) || SECURE_FLOW_COOKIE_NAME.equals(name)) {
                String val = c.getValue();
                if (val != null && OAuthStateStore.constantTimeEquals(
                        flow.browserCookieHash, OAuthStateStore.sha256Base64Url(val))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void setFlowCookie(HttpServletRequest req, HttpServletResponse resp, String flowId, String cookieSecret) {
        boolean https = isHttpsRequest(req);
        String name = getFlowCookieName(req, flowId);
        StringBuilder header = new StringBuilder();
        header.append(name).append("=").append(cookieSecret);
        header.append("; Path=/");
        header.append("; HttpOnly; SameSite=Lax; Max-Age=").append(McpConfig.getFlowTtlSeconds());
        if (https) {
            header.append("; Secure");
        }
        resp.addHeader("Set-Cookie", header.toString());
    }

    private static void clearFlowCookie(HttpServletRequest req, HttpServletResponse resp, String flowId) {
        boolean https = isHttpsRequest(req);
        String name = getFlowCookieName(req, flowId);
        StringBuilder header = new StringBuilder();
        header.append(name).append("=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0");
        if (https) {
            header.append("; Secure");
        }
        resp.addHeader("Set-Cookie", header.toString());
    }

    private static boolean isHttpsRequest(HttpServletRequest req) {
        if (req.isSecure()) {
            return true;
        }
        String proto = req.getHeader("X-Forwarded-Proto");
        if (proto != null && "https".equalsIgnoreCase(proto.split(",")[0].trim())) {
            return true;
        }
        String pub = McpConfig.getPublicUrl();
        return pub != null && pub.startsWith("https://");
    }

    private static void redirectWithError(HttpServletResponse resp, String redirectUri,
            String error, String description, String state) throws IOException {
        StringBuilder sb = new StringBuilder(redirectUri);
        sb.append(redirectUri.contains("?") ? "&" : "?");
        sb.append("error=").append(urlEncode(error));
        if (description != null) {
            sb.append("&error_description=").append(urlEncode(description));
        }
        if (state != null) {
            sb.append("&state=").append(urlEncode(state));
        }
        resp.sendRedirect(sb.toString());
    }

    private static void writeTokenSuccess(HttpServletResponse resp, RestTokenIssuer.IssuedTokens tokens)
            throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("access_token", tokens.accessToken());
        json.addProperty("token_type", "Bearer");
        json.addProperty("expires_in", tokens.expiresInSeconds());
        if (tokens.refreshToken() != null) {
            json.addProperty("refresh_token", tokens.refreshToken());
        }
        json.addProperty("scope", OAuthMetadataBuilder.SCOPE_IDEMPIERE);
        resp.setHeader("Cache-Control", "no-store");
        resp.setHeader("Pragma", "no-cache");
        writeJson(resp, HttpServletResponse.SC_OK, json);
    }

    private static void writeOAuthError(HttpServletResponse resp, int status, String error, String description)
            throws IOException {
        log.warning("MCP OAuth error response: status=" + status + ", error=" + error + ", desc=" + description);
        JsonObject json = new JsonObject();
        json.addProperty("error", error);
        if (description != null) {
            json.addProperty("error_description", description);
        }
        resp.setHeader("Cache-Control", "no-store");
        writeJson(resp, status, json);
    }

    private static void writeJson(HttpServletResponse resp, int status, JsonObject json) throws IOException {
        writeJson(resp, status, json, true);
    }

    private static void writeJson(HttpServletResponse resp, int status, JsonObject json, boolean includeCors)
            throws IOException {
        if (includeCors) {
            setCorsHeaders(resp);
        }
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setCharacterEncoding("UTF-8");
        resp.setContentType("application/json; charset=UTF-8");
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        resp.setContentLength(bytes.length);
        resp.setStatus(status);
        resp.getOutputStream().write(bytes);
        resp.getOutputStream().flush();
    }

    private static void setCorsHeaders(HttpServletResponse resp) {
        resp.setHeader("Access-Control-Allow-Origin", McpConfig.getCorsOrigin());
    }

    private static String resolveTokenClientId(HttpServletRequest req, Map<String, String> params) {
        String fromForm = trimToNull(params.get("client_id"));
        if (fromForm != null) {
            return fromForm;
        }
        String auth = req.getHeader("Authorization");
        if (auth != null && auth.length() > 6 && auth.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(auth.substring(6).trim()), StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                if (colon > 0) {
                    return URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static Map<String, String> parseFormParams(HttpServletRequest req) throws IOException {
        Map<String, String> result = new HashMap<>();
        String contentType = req.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("application/json")) {
            String body = readBody(req, MAX_OAUTH_BODY_BYTES);
            if (!body.isBlank()) {
                try {
                    JsonElement parsed = JsonParser.parseString(body);
                    if (parsed == null || !parsed.isJsonObject()) {
                        throw new IllegalArgumentException("Expected JSON object payload");
                    }
                    JsonObject obj = parsed.getAsJsonObject();
                    for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                        if (entry.getValue().isJsonPrimitive()) {
                            result.put(entry.getKey(), entry.getValue().getAsString());
                        }
                    }
                } catch (IllegalArgumentException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalArgumentException("Malformed JSON payload", e);
                }
            }
            return result;
        }

        // First try standard servlet parameters
        Map<String, String[]> paramMap = req.getParameterMap();
        if (paramMap != null && !paramMap.isEmpty()) {
            for (Map.Entry<String, String[]> entry : paramMap.entrySet()) {
                if (entry.getValue() != null && entry.getValue().length > 0) {
                    result.put(entry.getKey(), entry.getValue()[0]);
                }
            }
            return result;
        }

        // Fallback: parse raw form body directly
        String body = readBody(req, MAX_OAUTH_BODY_BYTES);
        if (!body.isBlank()) {
            for (String pair : body.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    try {
                        String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                        String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                        result.put(k, v);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("Malformed form encoding", e);
                    }
                }
            }
        }
        return result;
    }

    private static String readBody(HttpServletRequest req, long maxBytes) throws IOException {
        long contentLength = req.getContentLengthLong();
        if (contentLength > maxBytes) {
            throw new PayloadTooLargeException("Request body exceeds maximum allowed size (" + maxBytes + " bytes)");
        }
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        BufferedReader reader = req.getReader();
        long totalChars = 0;
        int read;
        while ((read = reader.read(buf)) != -1) {
            totalChars += read;
            if (totalChars > maxBytes) {
                throw new PayloadTooLargeException("Request body exceeds maximum allowed size (" + maxBytes + " bytes)");
            }
            sb.append(buf, 0, read);
        }
        return sb.toString();
    }

    private static int pickOptionId(List<Option> options, int preferred) {
        if (options == null || options.isEmpty()) {
            return -1;
        }
        for (Option opt : options) {
            if (opt.id() == preferred) {
                return opt.id();
            }
        }
        return options.get(0).id();
    }

    private static int pickWarehouseId(List<Option> warehouses, int preferred) {
        if (warehouses == null || warehouses.isEmpty()) {
            return 0;
        }
        for (Option wh : warehouses) {
            if (wh.id() == preferred) {
                return wh.id();
            }
        }
        return 0;
    }

    private static JsonArray toJsonArray(List<Option> options) {
        JsonArray arr = new JsonArray();
        for (Option opt : options) {
            JsonObject o = new JsonObject();
            o.addProperty("id", opt.id());
            o.addProperty("name", opt.name());
            arr.add(o);
        }
        return arr;
    }

    private static int parseInt(String val, int defaultVal) {
        if (val == null || val.isBlank()) {
            return defaultVal;
        }
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    static String getClientIp(HttpServletRequest req) {
        String remoteAddr = req.getRemoteAddr();
        if (McpConfig.isTrustProxyHeaders(remoteAddr)) {
            String forwarded = req.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String candidate = forwarded.split(",")[0].trim();
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return remoteAddr != null ? remoteAddr : "unknown";
    }

    private static String trimToNull(String val) {
        if (val == null) {
            return null;
        }
        String t = val.trim();
        return t.isEmpty() ? null : t;
    }

    private static String urlEncode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }
}
