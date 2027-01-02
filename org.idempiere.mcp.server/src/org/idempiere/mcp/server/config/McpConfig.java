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
package org.idempiere.mcp.server.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

import javax.servlet.http.HttpServletRequest;

import org.compiere.model.MSysConfig;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.idempiere.mcp.server.web.McpServlet;

public class McpConfig {

    public static final String KEY_DISABLE_LEGACY_AUTH = "MCP_DISABLE_LEGACY_AUTH";
    public static final String KEY_PUBLIC_URL = "MCP_PUBLIC_URL";
    public static final String KEY_REST_BASE_URL = "MCP_REST_BASE_URL";
    public static final String KEY_AUTH_CODE_TTL_SECONDS = "MCP_OAUTH_AUTH_CODE_TTL_SECONDS";
    public static final String KEY_FLOW_TTL_SECONDS = "MCP_OAUTH_FLOW_TTL_SECONDS";
    public static final String KEY_ALLOWED_REDIRECT_SCHEMES = "MCP_OAUTH_ALLOWED_REDIRECT_SCHEMES";
    public static final String KEY_CORS_ORIGIN = "MCP_CORS_ORIGIN";
    public static final String KEY_REST_TIMEOUT_SECONDS = "MCP_REST_TIMEOUT_SECONDS";
    public static final String KEY_MAX_REQUEST_BODY_BYTES = "MCP_MAX_REQUEST_BODY_BYTES";
    public static final String KEY_MAX_ATTACHMENT_BYTES = "MCP_MAX_ATTACHMENT_BYTES";
    public static final String KEY_ALLOWED_FILE_DIRS = "MCP_ALLOWED_FILE_DIRS";
    public static final String KEY_ALLOW_REMOTE_FILE_URLS = "MCP_ALLOW_REMOTE_FILE_URLS";
    public static final String KEY_TRUST_PROXY_HEADERS = "MCP_TRUST_PROXY_HEADERS";

    private static final int DEFAULT_AUTH_CODE_TTL_SECONDS = 120;
    private static final int DEFAULT_FLOW_TTL_SECONDS = 600;
    private static final int DEFAULT_REST_TIMEOUT_SECONDS = 120;
    private static final long DEFAULT_MAX_REQUEST_BODY_BYTES = 10L * 1024L * 1024L; // 10 MB
    private static final long DEFAULT_MAX_ATTACHMENT_BYTES = 25L * 1024L * 1024L; // 25 MB

    private static final CLogger log = CLogger.getCLogger(McpConfig.class);

    public static String get(String key, String defaultValue) {
        String sysConfigVal = getFromSysConfig(key);
        if (sysConfigVal != null && !sysConfigVal.isBlank()) {
            return sysConfigVal.trim();
        }
        String val = System.getenv(key);
        if (val != null && !val.isBlank()) {
            return val.trim();
        }
        val = System.getProperty(key);
        if (val != null && !val.isBlank()) {
            return val.trim();
        }
        return defaultValue;
    }

    private static String getFromSysConfig(String key) {
        try {
            if (DB.isConnected()) {
                return MSysConfig.getValue(key, null, 0);
            }
        } catch (Throwable t) {
            // DB or iDempiere runtime may not be initialized (e.g. unit tests)
            if (log.isLoggable(Level.FINEST)) {
                log.log(Level.FINEST, "Skipping AD_SysConfig lookup for " + key, t);
            }
        }
        return null;
    }

    public static boolean getBoolean(String key, boolean defaultValue) {
        String val = get(key, null);
        if (val == null) {
            return defaultValue;
        }
        if ("Y".equalsIgnoreCase(val) || "true".equalsIgnoreCase(val) || "1".equals(val)) {
            return true;
        }
        if ("N".equalsIgnoreCase(val) || "false".equalsIgnoreCase(val) || "0".equals(val)) {
            return false;
        }
        return defaultValue;
    }

    public static int getInt(String key, int defaultValue) {
        String val = get(key, null);
        if (val == null) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(val);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public static long getLong(String key, long defaultValue) {
        String val = get(key, null);
        if (val == null) {
            return defaultValue;
        }
        try {
            long parsed = Long.parseLong(val);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * When false (default), /mcp/ allows legacy unauthenticated initialize/tools/list/create_token
     * and _authorization_bearer alongside OAuth 2.1. When true, /mcp/ enforces strict OAuth 2.1 / Bearer header.
     */
    public static boolean isLegacyAuthDisabled() {
        return getBoolean(KEY_DISABLE_LEGACY_AUTH, false);
    }

    public static String getPublicUrl() {
        String url = get(KEY_PUBLIC_URL, null);
        if (url == null || url.isBlank()) {
            return null;
        }
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    public static int getAuthCodeTtlSeconds() {
        return getInt(KEY_AUTH_CODE_TTL_SECONDS, DEFAULT_AUTH_CODE_TTL_SECONDS);
    }

    public static int getFlowTtlSeconds() {
        return getInt(KEY_FLOW_TTL_SECONDS, DEFAULT_FLOW_TTL_SECONDS);
    }

    public static String getCorsOrigin() {
        return get(KEY_CORS_ORIGIN, "*");
    }

    public static int getRestTimeoutSeconds() {
        return getInt(KEY_REST_TIMEOUT_SECONDS, DEFAULT_REST_TIMEOUT_SECONDS);
    }

    public static long getMaxRequestBodyBytes() {
        return getLong(KEY_MAX_REQUEST_BODY_BYTES, DEFAULT_MAX_REQUEST_BODY_BYTES);
    }

    public static long getMaxAttachmentBytes() {
        return getLong(KEY_MAX_ATTACHMENT_BYTES, DEFAULT_MAX_ATTACHMENT_BYTES);
    }

    public static List<String> getAllowedFileDirs() {
        String raw = get(KEY_ALLOWED_FILE_DIRS, null);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> dirs = new ArrayList<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                dirs.add(trimmed);
            }
        }
        return dirs;
    }

    public static boolean isRemoteFileUrlsAllowed() {
        return getBoolean(KEY_ALLOW_REMOTE_FILE_URLS, false);
    }

    /**
     * Whether X-Forwarded-For should be trusted for the given peer remote address.
     * Defaults to trusting only loopback reverse proxies unless MCP_TRUST_PROXY_HEADERS is explicitly set.
     */
    public static boolean isTrustProxyHeaders(String remoteAddr) {
        String configured = get(KEY_TRUST_PROXY_HEADERS, null);
        if (configured != null) {
            return getBoolean(KEY_TRUST_PROXY_HEADERS, false);
        }
        return isLoopbackAddress(remoteAddr);
    }

    public static boolean isLoopbackAddress(String addr) {
        if (addr == null || addr.isBlank()) {
            return false;
        }
        String trimmed = addr.trim().toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(trimmed)
                || "::1".equals(trimmed)
                || "0:0:0:0:0:0:0:1".equals(trimmed)
                || "[::1]".equals(trimmed);
    }

    public static String getBaseUrl() {
        String configured = get(KEY_REST_BASE_URL, null);
        if (configured != null && !configured.isBlank()) {
            while (configured.endsWith("/")) {
                configured = configured.substring(0, configured.length() - 1);
            }
            return configured;
        }
        return McpServlet.getRestBaseURL();
    }

    /**
     * Resolve the public origin (scheme://host[:port]) for OAuth metadata and callback URLs.
     * Explicit MCP_PUBLIC_URL takes precedence to prevent Host header spoofing.
     */
    public static String resolvePublicOrigin(HttpServletRequest req) {
        String configured = getPublicUrl();
        if (configured != null) {
            return configured;
        }
        String trustConfigured = get(KEY_TRUST_PROXY_HEADERS, null);
        boolean allowForwarded = trustConfigured == null || getBoolean(KEY_TRUST_PROXY_HEADERS, true);
        return resolvePublicOrigin(
                req.getScheme(),
                req.getServerName(),
                req.getServerPort(),
                allowForwarded ? req.getHeader("X-Forwarded-Proto") : null,
                allowForwarded ? req.getHeader("X-Forwarded-Host") : null);
    }

    public static String resolvePublicOrigin(String scheme, String serverName, int serverPort,
            String forwardedProto, String forwardedHost) {
        String configured = getPublicUrl();
        if (configured != null) {
            return configured;
        }

        String candidateProto = null;
        if (forwardedProto != null && !forwardedProto.isBlank()) {
            candidateProto = forwardedProto.split(",")[0].trim().toLowerCase(Locale.ROOT);
        }
        String resolvedScheme = ("https".equals(candidateProto) || "http".equals(candidateProto))
                ? candidateProto
                : (scheme != null && !scheme.isBlank() ? scheme.toLowerCase(Locale.ROOT) : "http");

        if (forwardedHost != null && !forwardedHost.isBlank()) {
            String candidateHost = forwardedHost.split(",")[0].trim();
            if (isSafeAuthority(candidateHost)) {
                return resolvedScheme + "://" + candidateHost;
            }
        }

        String host = (serverName != null && !serverName.isBlank()) ? serverName : "localhost";
        if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(resolvedScheme).append("://").append(host);
        if (serverPort > 0
                && !("http".equals(resolvedScheme) && serverPort == 80)
                && !("https".equals(resolvedScheme) && serverPort == 443)) {
            sb.append(":").append(serverPort);
        }
        return sb.toString();
    }

    private static boolean isSafeAuthority(String authority) {
        if (authority.isEmpty() || authority.length() > 255) {
            return false;
        }
        if (authority.contains("/") || authority.contains("\\") || authority.contains("@")
                || authority.contains("?") || authority.contains("#")
                || authority.contains(" ") || authority.contains("\r") || authority.contains("\n")) {
            return false;
        }
        for (int i = 0; i < authority.length(); i++) {
            char c = authority.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return false;
            }
        }
        try {
            URI uri = URI.create("https://" + authority);
            int port = uri.getPort();
            return uri.getHost() != null
                    && !uri.getHost().isBlank()
                    && uri.getUserInfo() == null
                    && (uri.getRawPath() == null || uri.getRawPath().isEmpty())
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && (port == -1 || (port >= 1 && port <= 65535));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
