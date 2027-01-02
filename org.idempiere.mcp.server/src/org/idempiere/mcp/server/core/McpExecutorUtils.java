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
package org.idempiere.mcp.server.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.text.Normalizer.Form;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.logging.Level;
import java.util.regex.Pattern;

import org.compiere.util.CLogger;
import org.compiere.util.Util;
import org.idempiere.mcp.server.client.McpApiException;
import org.idempiere.mcp.server.client.RestApiClient;
import org.idempiere.mcp.server.config.McpConfig;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class McpExecutorUtils {

    private static final CLogger log = CLogger.getCLogger(McpExecutorUtils.class);
    private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern NONLATIN = Pattern.compile("[^\\w_-]");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Punct}&&[^-]&&[^_]]");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\u0000-\\u001F\\u007F]");
    private static final int MAX_MIGRATION_COMMENT_LENGTH = 512;
    private static final ThreadLocal<Boolean> PROPAGATE_UNAUTHORIZED = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private static final HttpClient REMOTE_FETCH_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * Unchecked signal thrown when downstream iDempiere REST returns HTTP 401 for an
     * OAuth/Bearer-authenticated MCP request so {@code McpServlet} can respond with HTTP 401
     * and {@code WWW-Authenticate} to trigger client token refresh.
     */
    public static final class UnauthorizedApiException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public UnauthorizedApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static void setPropagateUnauthorized(boolean propagate) {
        if (propagate) {
            PROPAGATE_UNAUTHORIZED.set(Boolean.TRUE);
        } else {
            PROPAGATE_UNAUTHORIZED.remove();
        }
    }

    public static boolean isPropagateUnauthorized() {
        return Boolean.TRUE.equals(PROPAGATE_UNAUTHORIZED.get());
    }

    public static String execute(String id, String opName, Callable<String> action) {
        try {
            return action.call();
        } catch (McpApiException e) {
            if (e.getStatusCode() == 401 && isPropagateUnauthorized()) {
                throw new UnauthorizedApiException(e.getMessage(), e);
            }
            log.log(Level.SEVERE, e.getMessage(), e);
            // Use tool error format (isError: true) instead of JSON-RPC error for tool execution failures
            return wrapToolError(id, opName + " API Error: " + e.getMessage());
        } catch (UnauthorizedApiException e) {
            throw e;
        } catch (Exception e) {
            log.log(Level.SEVERE, e.getMessage(), e);
            // Use tool error format (isError: true) instead of JSON-RPC error for tool execution failures
            return wrapToolError(id, opName + " Error: " + e.getMessage());
        }
    }

    /**
     * Create a tool error response with isError flag as per MCP spec.
     * Tool errors should return a successful result with isError=true, not a JSON-RPC error.
     */
    public static String wrapToolError(String id, String errorMessage) {
        JsonObject item = new JsonObject();
        item.addProperty("type", "text");
        item.addProperty("text", errorMessage);

        JsonArray content = new JsonArray();
        content.add(item);
        JsonObject result = new JsonObject();
        result.add("content", content);
        result.addProperty("isError", true);
        return McpServiceImpl.createSuccess(id, result);
    }

    public static String wrapJsonContent(String id, JsonElement json) {
        JsonObject item = new JsonObject();
        item.addProperty("type", "text");
        item.addProperty("text", gson.toJson(json)); // Valid JSON string inside text

        JsonArray content = new JsonArray();
        content.add(item);
        JsonObject result = new JsonObject();
        result.add("content", content);
        return McpServiceImpl.createSuccess(id, result);
    }

    public static String wrapBinaryContent(String id, byte[] data, String mimeType) {
        String effectiveMime = (mimeType != null && !mimeType.isBlank()) ? mimeType : "application/octet-stream";
        JsonObject item = new JsonObject();
        // Check if it's an image type - use ImageContent format
        if (effectiveMime.startsWith("image/")) {
            item.addProperty("type", "image");
            item.addProperty("data", Base64.getEncoder().encodeToString(data));
            item.addProperty("mimeType", effectiveMime);
        } else {
            // For other binary types, use EmbeddedResource format
            item.addProperty("type", "resource");
            JsonObject resource = new JsonObject();
            resource.addProperty("uri", "data:" + effectiveMime + ";base64,embedded");
            resource.addProperty("mimeType", effectiveMime);
            resource.addProperty("blob", Base64.getEncoder().encodeToString(data));
            item.add("resource", resource);
        }

        JsonArray content = new JsonArray();
        content.add(item);
        JsonObject result = new JsonObject();
        result.add("content", content);
        return McpServiceImpl.createSuccess(id, result);
    }

    public static boolean isInteger(JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return false;
        }
        try {
            Integer.parseInt(e.getAsString());
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Validate and percent-encode a single URI path segment (rejects path traversal and separators,
     * and encodes spaces as {@code %20} rather than {@code +}).
     */
    public static String encodePathSegment(String value, String paramName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("'" + paramName + "' must not be empty");
        }
        String trimmed = value.trim();
        if (".".equals(trimmed) || "..".equals(trimmed)
                || trimmed.contains("/") || trimmed.contains("\\")
                || trimmed.contains("\0") || CONTROL_CHARS.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Invalid path segment for '" + paramName + "'");
        }
        return URLEncoder.encode(trimmed, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public static String getRequiredString(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull() || !args.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing or invalid required argument: '" + key + "'");
        }
        return args.get(key).getAsString();
    }

    public static String getOptionalString(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return "";
        }
        JsonElement el = args.get(key);
        if (!el.isJsonPrimitive()) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a primitive value");
        }
        return el.getAsString();
    }

    public static int getOptionalInt(JsonObject args, String key, int defaultValue) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return defaultValue;
        }
        JsonElement el = args.get(key);
        if (!el.isJsonPrimitive()) {
            throw new IllegalArgumentException("Argument '" + key + "' must be an integer");
        }
        return el.getAsInt();
    }

    public static int getRequiredInt(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull() || !args.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing or invalid required integer argument: '" + key + "'");
        }
        return args.get(key).getAsInt();
    }

    public static long getRequiredLong(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull() || !args.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException("Missing or invalid required numeric argument: '" + key + "'");
        }
        return args.get(key).getAsLong();
    }

    public static boolean getOptionalBoolean(JsonObject args, String key, boolean defaultValue) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return defaultValue;
        }
        JsonElement el = args.get(key);
        if (!el.isJsonPrimitive()) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a boolean");
        }
        return el.getAsBoolean();
    }

    public static JsonObject getRequiredJsonObject(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull() || !args.get(key).isJsonObject()) {
            throw new IllegalArgumentException("Missing or invalid required object argument: '" + key + "'");
        }
        return args.getAsJsonObject(key);
    }

    public static JsonObject getOptionalJsonObject(JsonObject args, String key) {
        if (args == null || !args.has(key) || args.get(key).isJsonNull()) {
            return null;
        }
        if (!args.get(key).isJsonObject()) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a JSON object");
        }
        return args.getAsJsonObject(key);
    }

    /**
     * convert arbitrary text to slug
     *
     * @param input
     * @return slug
     */
    public static String slugify(String input) {
        if (input == null) {
            return "";
        }
        String noseparators = SEPARATORS.matcher(input).replaceAll("-");
        String normalized = Normalizer.normalize(noseparators, Form.NFD);
        String slug = NONLATIN.matcher(normalized).replaceAll("");
        return slug.toLowerCase(Locale.ENGLISH).replaceAll("-{2,}", "-").replaceAll("^-|-$", "");
    }

    /**
     * Extract dictionary maintenance and migration script headers from tool arguments.
     *
     * @param args tool arguments
     * @return map of HTTP headers
     */
    public static Map<String, String> extractMigrationHeaders(JsonObject args) {
        Map<String, String> headers = new HashMap<>();
        if (args == null) {
            return headers;
        }
        if (args.has("logMigrationScript") && !args.get("logMigrationScript").isJsonNull()) {
            JsonElement el = args.get("logMigrationScript");
            if (el.isJsonPrimitive()) {
                boolean val = (el.getAsJsonPrimitive().isBoolean() && el.getAsBoolean())
                        || "Y".equalsIgnoreCase(el.getAsString())
                        || "true".equalsIgnoreCase(el.getAsString());
                headers.put(RestApiClient.HEADER_LOG_MIGRATION_SCRIPT, val ? "Y" : "N");
            }
        }
        if (args.has("adempiereSys") && !args.get("adempiereSys").isJsonNull()) {
            JsonElement el = args.get("adempiereSys");
            if (el.isJsonPrimitive()) {
                boolean val = (el.getAsJsonPrimitive().isBoolean() && el.getAsBoolean())
                        || "Y".equalsIgnoreCase(el.getAsString())
                        || "true".equalsIgnoreCase(el.getAsString());
                headers.put(RestApiClient.HEADER_ADEMPIERE_SYS, val ? "Y" : "N");
            }
        }
        if (args.has("migrationScriptComment") && !args.get("migrationScriptComment").isJsonNull()) {
            JsonElement el = args.get("migrationScriptComment");
            if (el.isJsonPrimitive()) {
                String comment = el.getAsString();
                if (!Util.isEmpty(comment, true)) {
                    String sanitized = CONTROL_CHARS.matcher(comment).replaceAll(" ").trim();
                    if (sanitized.length() > MAX_MIGRATION_COMMENT_LENGTH) {
                        sanitized = sanitized.substring(0, MAX_MIGRATION_COMMENT_LENGTH);
                    }
                    if (!Util.isEmpty(sanitized, true)) {
                        headers.put(RestApiClient.HEADER_MIGRATION_SCRIPT_COMMENT, sanitized);
                    }
                }
            }
        }
        return headers;
    }

    /**
     * Resolve attachment payload from tool arguments.
     * Supports:
     * - base64 encoded data (with 'name')
     * - local file path or {@code file:} URI within directories allowlisted by {@code MCP_ALLOWED_FILE_DIRS}
     * - remote {@code http:}/{@code https:} URL when {@code MCP_ALLOW_REMOTE_FILE_URLS=true} (with SSRF protection)
     * - optional 'name' or 'fileName' override
     *
     * @param args tool arguments
     * @return JsonObject payload for iDempiere REST API attachments endpoint
     * @throws Exception if data cannot be resolved or read
     */
    public static JsonObject resolveAttachmentPayload(JsonObject args) throws Exception {
        if (args == null || !args.has("data") || args.get("data").isJsonNull()) {
            throw new IllegalArgumentException("'data' argument is required");
        }

        JsonElement dataEl = args.get("data");
        String name = null;
        if (args.has("name") && !args.get("name").isJsonNull() && args.get("name").isJsonPrimitive()) {
            name = args.get("name").getAsString();
        } else if (args.has("fileName") && !args.get("fileName").isJsonNull() && args.get("fileName").isJsonPrimitive()) {
            name = args.get("fileName").getAsString();
        }

        Boolean overwrite = null;
        if (args.has("overwrite") && !args.get("overwrite").isJsonNull() && args.get("overwrite").isJsonPrimitive()) {
            overwrite = args.get("overwrite").getAsBoolean();
        }

        String pathOrUriOrBase64 = null;
        if (dataEl.isJsonObject()) {
            JsonObject obj = dataEl.getAsJsonObject();
            if ((name == null || name.isEmpty()) && obj.has("name") && !obj.get("name").isJsonNull() && obj.get("name").isJsonPrimitive()) {
                name = obj.get("name").getAsString();
            }
            if (overwrite == null && obj.has("overwrite") && !obj.get("overwrite").isJsonNull() && obj.get("overwrite").isJsonPrimitive()) {
                overwrite = obj.get("overwrite").getAsBoolean();
            }
            if (obj.has("data") && !obj.get("data").isJsonNull() && obj.get("data").isJsonPrimitive()) {
                pathOrUriOrBase64 = obj.get("data").getAsString();
            } else {
                throw new IllegalArgumentException("Attachment object must contain 'data' property");
            }
        } else if (dataEl.isJsonPrimitive()) {
            String str = dataEl.getAsString().trim();
            if (str.startsWith("{") && str.endsWith("}")) {
                try {
                    JsonElement parsed = JsonParser.parseString(str);
                    if (parsed.isJsonObject()) {
                        JsonObject obj = parsed.getAsJsonObject();
                        if ((name == null || name.isEmpty()) && obj.has("name") && !obj.get("name").isJsonNull() && obj.get("name").isJsonPrimitive()) {
                            name = obj.get("name").getAsString();
                        }
                        if (overwrite == null && obj.has("overwrite") && !obj.get("overwrite").isJsonNull() && obj.get("overwrite").isJsonPrimitive()) {
                            overwrite = obj.get("overwrite").getAsBoolean();
                        }
                        if (obj.has("data") && !obj.get("data").isJsonNull() && obj.get("data").isJsonPrimitive()) {
                            pathOrUriOrBase64 = obj.get("data").getAsString();
                        }
                    }
                } catch (Exception e) {
                    // Not a valid JSON object, treat as path or URI string
                }
            }
            if (pathOrUriOrBase64 == null) {
                pathOrUriOrBase64 = str;
            }
        } else {
            throw new IllegalArgumentException("Invalid 'data' argument type");
        }

        long maxBytes = McpConfig.getMaxAttachmentBytes();
        byte[] bytes = null;
        String base64Data = null;

        URI uri = parseAbsoluteUri(pathOrUriOrBase64);
        if (uri != null) {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                Path filePath = Path.of(uri);
                bytes = readAllowedLocalFile(filePath, maxBytes);
                if (name == null || name.isEmpty()) {
                    name = filePath.getFileName() != null ? filePath.getFileName().toString() : "attachment";
                }
            } else {
                RemoteFetchResult fetched = fetchRemoteUri(uri, maxBytes);
                bytes = fetched.bytes();
                if (name == null || name.isEmpty()) {
                    name = fetched.suggestedFileName();
                }
            }
        } else {
            // Check base64 first when a filename is supplied so base64 data never touches the filesystem
            if (name != null && !name.isEmpty() && isValidBase64WithinLimit(pathOrUriOrBase64, maxBytes)) {
                base64Data = pathOrUriOrBase64;
            } else {
                Path localPath = null;
                try {
                    localPath = Path.of(pathOrUriOrBase64);
                } catch (Exception e) {
                    // Ignore invalid path syntax
                }
                if (localPath != null) {
                    bytes = readAllowedLocalFile(localPath, maxBytes);
                    if (name == null || name.isEmpty()) {
                        name = localPath.getFileName() != null ? localPath.getFileName().toString() : "attachment";
                    }
                } else {
                    throw new IllegalArgumentException("Cannot resolve attachment file or URI: " + pathOrUriOrBase64);
                }
            }
        }

        if (base64Data == null && bytes != null) {
            base64Data = Base64.getEncoder().encodeToString(bytes);
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("name", sanitizeFileName(name));
        payload.addProperty("data", base64Data);
        if (overwrite != null) {
            payload.addProperty("overwrite", overwrite);
        }
        return payload;
    }

    /**
     * Resolve binary data from a string which can be:
     * - a base64 encoded string
     * - a local file path or {@code file:} URI within directories allowlisted by {@code MCP_ALLOWED_FILE_DIRS}
     * - a remote {@code http:}/{@code https:} URI when {@code MCP_ALLOW_REMOTE_FILE_URLS=true} (with SSRF protection)
     *
     * @param pathOrUriOrBase64 local file path, URI path, or base64 string
     * @return byte[] binary content
     * @throws Exception if reading fails or file/URI cannot be resolved
     */
    public static byte[] resolveBinaryData(String pathOrUriOrBase64) throws Exception {
        if (pathOrUriOrBase64 == null || pathOrUriOrBase64.trim().isEmpty()) {
            throw new IllegalArgumentException("'data' cannot be empty");
        }
        String input = pathOrUriOrBase64.trim();
        long maxBytes = McpConfig.getMaxAttachmentBytes();

        URI uri = parseAbsoluteUri(input);
        if (uri != null) {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                return readAllowedLocalFile(Path.of(uri), maxBytes);
            } else {
                return fetchRemoteUri(uri, maxBytes).bytes();
            }
        }

        // Allow local file reads only when explicitly configured via MCP_ALLOWED_FILE_DIRS
        List<String> allowedDirs = McpConfig.getAllowedFileDirs();
        Path localPath = null;
        try {
            localPath = Path.of(input);
        } catch (Exception e) {
            // Ignore invalid path syntax
        }

        if (localPath != null && !allowedDirs.isEmpty() && Files.exists(localPath)) {
            return readAllowedLocalFile(localPath, maxBytes);
        }

        if (isValidBase64WithinLimit(input, maxBytes)) {
            return Base64.getDecoder().decode(input);
        }

        if (localPath != null) {
            // Trigger the consistent allowlist/missing-file error
            return readAllowedLocalFile(localPath, maxBytes);
        }

        throw new IllegalArgumentException("Cannot resolve data from file path or URI: " + input);
    }

    private static URI parseAbsoluteUri(String input) {
        int colonIdx = input.indexOf(':');
        // Do not treat Windows drive letters (e.g. C:\) as URI schemes
        if (colonIdx > 1) {
            try {
                URI candidate = URI.create(input);
                if (candidate.isAbsolute()) {
                    return candidate;
                }
            } catch (Exception e) {
                // Not a valid URI
            }
        }
        return null;
    }

    /**
     * Read a local file only if it resolves (after following symlinks) inside a directory
     * explicitly allowlisted via {@code MCP_ALLOWED_FILE_DIRS}, is a regular file, and fits within {@code maxBytes}.
     */
    static byte[] readAllowedLocalFile(Path candidatePath, long maxBytes) throws IOException {
        List<String> allowedDirs = McpConfig.getAllowedFileDirs();
        if (allowedDirs.isEmpty()) {
            throw new SecurityException(
                    "Local file access is disabled. Provide base64-encoded data or configure "
                    + McpConfig.KEY_ALLOWED_FILE_DIRS + " with allowed directory paths.");
        }
        if (!Files.exists(candidatePath)) {
            throw new NoSuchFileException(candidatePath.toString());
        }
        Path realFile = candidatePath.toRealPath();
        if (!Files.isRegularFile(realFile)) {
            throw new SecurityException("Path is not a regular file: " + candidatePath.getFileName());
        }
        boolean permitted = false;
        for (String dirSpec : allowedDirs) {
            try {
                Path allowedDir = Path.of(dirSpec).toRealPath();
                if (realFile.startsWith(allowedDir)) {
                    permitted = true;
                    break;
                }
            } catch (IOException ignored) {
                // Skip non-existent or invalid configured directory
            }
        }
        if (!permitted) {
            throw new SecurityException("Access denied: file path is outside " + McpConfig.KEY_ALLOWED_FILE_DIRS);
        }
        long size = Files.size(realFile);
        if (size > maxBytes) {
            throw new IllegalArgumentException("File size (" + size + " bytes) exceeds maximum allowed limit (" + maxBytes + " bytes)");
        }
        return Files.readAllBytes(realFile);
    }

    private record RemoteFetchResult(byte[] bytes, String suggestedFileName) {
    }

    /**
     * Fetch a remote HTTP/HTTPS URI only when {@code MCP_ALLOW_REMOTE_FILE_URLS=true},
     * rejecting non-HTTP(S) schemes, private/loopback/link-local SSRF targets, redirects, and oversized bodies.
     */
    static RemoteFetchResult fetchRemoteUri(URI uri, long maxBytes) throws IOException, InterruptedException {
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new SecurityException("Unsupported URI scheme: " + scheme);
        }
        if (!McpConfig.isRemoteFileUrlsAllowed()) {
            throw new SecurityException(
                    "Remote URL fetching is disabled. Provide base64-encoded data or set "
                    + McpConfig.KEY_ALLOW_REMOTE_FILE_URLS + "=true.");
        }
        validateRemoteUriForSsrf(uri);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<InputStream> response = REMOTE_FETCH_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("Remote URL returned HTTP " + response.statusCode());
            }
            byte[] bytes = readBoundedBytes(in, maxBytes);
            String suggested = null;
            String cd = response.headers().firstValue("Content-Disposition").orElse(null);
            if (cd != null) {
                suggested = extractFilenameFromContentDisposition(cd);
            }
            if (suggested == null || suggested.isEmpty()) {
                String uriPath = uri.getPath();
                if (uriPath != null && !uriPath.isEmpty()) {
                    int lastSlash = uriPath.lastIndexOf('/');
                    String sub = lastSlash >= 0 ? uriPath.substring(lastSlash + 1) : uriPath;
                    if (!sub.isEmpty()) {
                        suggested = sub;
                    }
                }
            }
            return new RemoteFetchResult(bytes, sanitizeFileName(suggested));
        }
    }

    /**
     * Validate that a remote URI resolves only to public unicast IP addresses (blocking SSRF to loopback,
     * link-local/cloud-metadata, RFC1918 private, CGNAT, ULA, and multicast ranges).
     */
    public static void validateRemoteUriForSsrf(URI uri) throws IOException {
        if (uri == null || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new SecurityException("Remote URI must contain a valid host");
        }
        if (uri.getUserInfo() != null) {
            throw new SecurityException("Remote URI must not contain userinfo");
        }
        InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses == null || addresses.length == 0) {
            throw new SecurityException("Unable to resolve host: " + uri.getHost());
        }
        for (InetAddress addr : addresses) {
            if (isDisallowedIpAddress(addr)) {
                throw new SecurityException("Blocked SSRF target address for host: " + uri.getHost());
            }
        }
    }

    public static boolean isDisallowedIpAddress(InetAddress addr) {
        if (addr == null) {
            return true;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 169.254.0.0/16 (link-local/metadata), 192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4
            if (b0 == 0
                    || (b0 == 100 && (b1 & 0xC0) == 64)
                    || (b0 == 169 && b1 == 254)
                    || (b0 == 198 && (b1 == 18 || b1 == 19))
                    || b0 >= 224) {
                return true;
            }
        } else if (raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            // IPv6 Unique Local Address fc00::/7
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    public static byte[] readBoundedBytes(InputStream in, long maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IllegalArgumentException("Payload size exceeds maximum allowed limit (" + maxBytes + " bytes)");
            }
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    static String sanitizeFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "attachment";
        }
        String cleaned = CONTROL_CHARS.matcher(raw).replaceAll("").trim();
        int slash = Math.max(cleaned.lastIndexOf('/'), cleaned.lastIndexOf('\\'));
        if (slash >= 0) {
            cleaned = cleaned.substring(slash + 1);
        }
        cleaned = cleaned.trim();
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "attachment";
        }
        return cleaned;
    }

    private static String extractFilenameFromContentDisposition(String header) {
        if (header == null) return null;
        for (String part : header.split(";")) {
            part = part.trim();
            if (part.toLowerCase(Locale.ROOT).startsWith("filename*=")) {
                String val = part.substring(10).trim();
                int idx = val.indexOf("''");
                if (idx >= 0) {
                    val = val.substring(idx + 2);
                }
                if (val.startsWith("\"") && val.endsWith("\"") && val.length() > 1) {
                    val = val.substring(1, val.length() - 1);
                }
                try {
                    return URLDecoder.decode(val, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return val;
                }
            } else if (part.toLowerCase(Locale.ROOT).startsWith("filename=")) {
                String val = part.substring(9).trim();
                if (val.startsWith("\"") && val.endsWith("\"") && val.length() > 1) {
                    val = val.substring(1, val.length() - 1);
                }
                return val;
            }
        }
        return null;
    }

    private static boolean isValidBase64WithinLimit(String s, long maxBytes) {
        if (s == null || s.length() < 4) return false;
        // Quick upper-bound check before allocating decoded array
        long estimatedDecoded = ((long) s.length() * 3L) / 4L;
        if (estimatedDecoded > maxBytes + 3L) {
            throw new IllegalArgumentException("Base64 payload exceeds maximum allowed limit (" + maxBytes + " bytes)");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(s);
            if (decoded.length > maxBytes) {
                throw new IllegalArgumentException("Base64 payload exceeds maximum allowed limit (" + maxBytes + " bytes)");
            }
            return true;
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("exceeds maximum allowed limit")) {
                throw e;
            }
            return false;
        }
    }
}
