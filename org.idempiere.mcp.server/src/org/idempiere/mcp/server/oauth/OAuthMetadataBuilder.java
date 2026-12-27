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

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Builds RFC 9728 OAuth 2.0 Protected Resource Metadata and
 * RFC 8414 OAuth 2.0 Authorization Server Metadata JSON payloads.
 */
public class OAuthMetadataBuilder {

    public static final String SCOPE_IDEMPIERE = "idempiere";

    /**
     * Build the {@code resource_metadata} URL for a {@code WWW-Authenticate: Bearer} challenge.
     */
    public static String buildProtectedResourceMetadataUrl(String publicOrigin, boolean ssoAlias, String tenantPrefix) {
        StringBuilder sb = new StringBuilder(publicOrigin);
        sb.append("/mcp/.well-known/oauth-protected-resource");
        boolean hasQuery = false;
        if (ssoAlias) {
            sb.append("?resource=sso");
            hasQuery = true;
        }
        if (tenantPrefix != null && !tenantPrefix.isBlank()) {
            sb.append(hasQuery ? "&" : "?");
            sb.append("tenant=").append(urlEncode(tenantPrefix.trim()));
        }
        return sb.toString();
    }

    /**
     * Build RFC 9728 Protected Resource Metadata JSON.
     */
    public static JsonObject buildProtectedResourceMetadata(String publicOrigin, boolean ssoAlias, String tenantPrefix) {
        JsonObject json = new JsonObject();

        StringBuilder resourceUrl = new StringBuilder(publicOrigin);
        resourceUrl.append(ssoAlias ? "/mcp/sso/" : "/mcp/");
        if (tenantPrefix != null && !tenantPrefix.isBlank()) {
            resourceUrl.append("?tenant=").append(urlEncode(tenantPrefix.trim()));
        }
        json.addProperty("resource", resourceUrl.toString());

        JsonArray authServers = new JsonArray();
        authServers.add(buildIssuerUrl(publicOrigin, tenantPrefix));
        json.add("authorization_servers", authServers);

        JsonArray bearerMethods = new JsonArray();
        bearerMethods.add("header");
        json.add("bearer_methods_supported", bearerMethods);

        JsonArray scopes = new JsonArray();
        scopes.add(SCOPE_IDEMPIERE);
        json.add("scopes_supported", scopes);

        return json;
    }

    /**
     * Build RFC 8414 Authorization Server Metadata JSON.
     */
    public static JsonObject buildAuthorizationServerMetadata(String publicOrigin, String tenantPrefix) {
        JsonObject json = new JsonObject();
        String issuer = buildIssuerUrl(publicOrigin, tenantPrefix);
        json.addProperty("issuer", issuer);

        String authzEndpoint = publicOrigin + "/mcp/oauth/authorize";
        if (tenantPrefix != null && !tenantPrefix.isBlank()) {
            authzEndpoint += "?tenant=" + urlEncode(tenantPrefix.trim());
        }
        json.addProperty("authorization_endpoint", authzEndpoint);
        json.addProperty("token_endpoint", publicOrigin + "/mcp/oauth/token");
        json.addProperty("registration_endpoint", publicOrigin + "/mcp/oauth/register");
        json.addProperty("revocation_endpoint", publicOrigin + "/mcp/oauth/revoke");

        JsonArray responseTypes = new JsonArray();
        responseTypes.add("code");
        json.add("response_types_supported", responseTypes);

        JsonArray responseModes = new JsonArray();
        responseModes.add("query");
        json.add("response_modes_supported", responseModes);

        JsonArray grantTypes = new JsonArray();
        grantTypes.add("authorization_code");
        grantTypes.add("refresh_token");
        json.add("grant_types_supported", grantTypes);

        JsonArray codeChallengeMethods = new JsonArray();
        codeChallengeMethods.add("S256");
        json.add("code_challenge_methods_supported", codeChallengeMethods);

        JsonArray authMethods = new JsonArray();
        authMethods.add("none");
        authMethods.add("client_secret_post");
        authMethods.add("client_secret_basic");
        json.add("token_endpoint_auth_methods_supported", authMethods);

        JsonArray scopes = new JsonArray();
        scopes.add(SCOPE_IDEMPIERE);
        json.add("scopes_supported", scopes);

        return json;
    }

    public static String buildIssuerUrl(String publicOrigin, String tenantPrefix) {
        if (tenantPrefix != null && !tenantPrefix.isBlank()) {
            return publicOrigin + "/mcp/oauth/t/" + urlEncode(tenantPrefix.trim());
        }
        return publicOrigin + "/mcp";
    }

    public static String buildWwwAuthenticateHeader(String publicOrigin, boolean ssoAlias,
            String tenantPrefix, String errorCode, String errorDescription) {
        String metadataUrl = buildProtectedResourceMetadataUrl(publicOrigin, ssoAlias, tenantPrefix);
        StringBuilder sb = new StringBuilder("Bearer ");
        if (errorCode != null && !errorCode.isBlank()) {
            sb.append("error=\"").append(sanitizeHeaderParam(errorCode)).append("\", ");
            if (errorDescription != null && !errorDescription.isBlank()) {
                sb.append("error_description=\"").append(sanitizeHeaderParam(errorDescription)).append("\", ");
            }
        }
        sb.append("resource_metadata=\"").append(sanitizeHeaderParam(metadataUrl)).append("\"");
        return sb.toString();
    }

    private static String sanitizeHeaderParam(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "");
    }

    private static String urlEncode(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8);
    }
}
