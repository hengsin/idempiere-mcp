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
package org.idempiere.mcp.server.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.Util;
import org.idempiere.mcp.server.config.McpConfig;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class RestApiClient {

    public static final String HEADER_LOG_MIGRATION_SCRIPT = "X-ID-LogMigrationScript";
    public static final String HEADER_ADEMPIERE_SYS = "X-ID-AdempiereSys";
    public static final String HEADER_MIGRATION_SCRIPT_COMMENT = "X-ID-MigrationScriptComment";

    public record BinaryResponse(byte[] data, String contentType) {
    }

    private final CLogger log = CLogger.getCLogger(RestApiClient.class);
    private final HttpClient client;
    private final Gson gson;

    public RestApiClient() {
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.gson = new Gson();
    }

    public JsonElement get(String path, String token) throws Exception {
        return execute("GET", path, null, token);
    }

    public JsonElement post(String path, JsonObject data, String token) throws Exception {
        return post(path, data, token, null);
    }

    public JsonElement post(String path, JsonObject data, String token, Map<String, String> headers) throws Exception {
        return execute("POST", path, data, token, headers);
    }

    public JsonElement put(String path, JsonObject data, String token) throws Exception {
        return put(path, data, token, null);
    }

    public JsonElement put(String path, JsonObject data, String token, Map<String, String> headers) throws Exception {
        return execute("PUT", path, data, token, headers);
    }

    public JsonElement delete(String path, String token) throws Exception {
        return delete(path, token, null);
    }

    public JsonElement delete(String path, String token, Map<String, String> headers) throws Exception {
        return execute("DELETE", path, null, token, headers);
    }

    public String getYaml(String path, String token) throws Exception {
        return executeRaw("GET", path, null, token, "application/yaml");
    }

    public byte[] getBinary(String path, String token, String accept) throws Exception {
        return executeBinary("GET", path, null, token, accept).data();
    }

    public BinaryResponse getBinaryWithContentType(String path, String token, String accept) throws Exception {
        return executeBinary("GET", path, null, token, accept);
    }

    private String resolveUrl(String path) {
        String baseUrl = McpConfig.getBaseUrl();
        if (Util.isEmpty(baseUrl, true)) {
            throw new IllegalStateException("REST API base URL is not initialized");
        }
        return baseUrl + (path.startsWith("/") ? path : "/" + path);
    }

    private HttpRequest.Builder createBuilder(String path, String token, String accept) {
        return createBuilder(path, token, accept, null);
    }

    private HttpRequest.Builder createBuilder(String path, String token, String accept, Map<String, String> headers) {
        String url = resolveUrl(path);

        if (log.isLoggable(Level.FINE)) {
            log.fine("Creating request for URL: " + url);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(McpConfig.getRestTimeoutSeconds()))
                .setHeader("Accept", accept != null ? accept : "application/json");

        if (!Util.isEmpty(token, true)) {
            builder.setHeader("Authorization", "Bearer " + token);
        }

        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (!Util.isEmpty(entry.getKey(), true) && !Util.isEmpty(entry.getValue(), true)) {
                    builder.setHeader(entry.getKey(), entry.getValue());
                }
            }
        }

        return builder;
    }

    private JsonElement execute(String method, String path, JsonObject body, String token) throws Exception {
        return execute(method, path, body, token, null);
    }

    private JsonElement execute(String method, String path, JsonObject body, String token, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = createBuilder(path, token, "application/json", headers);
        if ("POST".equals(method) || "PUT".equals(method)) {
            builder.setHeader("Content-Type", "application/json");
        }
        setRequestMethod(builder, method, body);

        if (log.isLoggable(Level.FINE)) {
            log.fine("Executing " + method + " " + path);
        }

        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return handleResponse(response);
    }

    private String executeRaw(String method, String path, JsonObject body, String token, String accept)
            throws Exception {
        HttpRequest.Builder builder = createBuilder(path, token, accept);
        if ("POST".equals(method) || "PUT".equals(method)) {
            builder.setHeader("Content-Type", "application/json");
        }
        setRequestMethod(builder, method, body);

        if (log.isLoggable(Level.FINE)) {
            log.fine("Executing Raw " + method + " " + path);
        }

        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        checkResponse(response);
        return response.body();
    }

    private BinaryResponse executeBinary(String method, String path, JsonObject body, String token, String accept)
            throws Exception {
        HttpRequest.Builder builder = createBuilder(path, token, accept);
        if ("POST".equals(method) || "PUT".equals(method)) {
            builder.setHeader("Content-Type", "application/json");
        }
        setRequestMethod(builder, method, body);

        if (log.isLoggable(Level.FINE)) {
            log.fine("Executing Binary " + method + " " + path);
        }

        HttpResponse<byte[]> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());

        if (response.statusCode() >= 300) {
            String errorBody = response.body() != null
                    ? new String(response.body(), StandardCharsets.UTF_8) : "";
            throw new McpApiException(response.statusCode(), errorBody);
        }
        String contentType = response.headers().firstValue("Content-Type")
                .map(ct -> {
                    int semi = ct.indexOf(';');
                    return (semi >= 0 ? ct.substring(0, semi) : ct).trim();
                })
                .filter(ct -> !ct.isEmpty())
                .orElse(null);
        return new BinaryResponse(response.body(), contentType);
    }

    public JsonElement putBinary(String path, byte[] data, String token, Map<String, String> headers)
            throws Exception {
        HttpRequest.Builder builder = createBuilder(path, token, "application/json", headers);

        boolean hasContentType = false;
        if (headers != null) {
            for (String key : headers.keySet()) {
                if ("Content-Type".equalsIgnoreCase(key)) {
                    hasContentType = true;
                    break;
                }
            }
        }
        if (!hasContentType) {
            builder.setHeader("Content-Type", "application/octet-stream");
        }

        builder.PUT(BodyPublishers.ofByteArray(data));

        if (log.isLoggable(Level.FINE)) {
            log.fine("Executing PUT Binary " + path);
        }

        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return handleResponse(response);
    }

    public String login(String userName, String password) throws Exception {
        String url = resolveUrl("/auth/tokens");
        JsonObject body = new JsonObject();
        body.addProperty("userName", userName);
        body.addProperty("password", password);

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(McpConfig.getRestTimeoutSeconds()))
                .setHeader("Accept", "application/json")
                .setHeader("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8));

        if (log.isLoggable(Level.FINE)) {
            log.fine("Logging in user: " + userName);
        }

        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (response.statusCode() >= 300) {
            throw new McpApiException(response.statusCode(), response.body());
        }

        JsonElement parsed = JsonParser.parseString(response.body());
        if (parsed != null && parsed.isJsonObject()) {
            JsonObject json = parsed.getAsJsonObject();
            if (json.has("token") && json.get("token").isJsonPrimitive()) {
                return json.get("token").getAsString();
            }
        }
        throw new McpApiException(response.statusCode(), "Token not found in login response");
    }

    private void setRequestMethod(HttpRequest.Builder builder, String method, JsonObject body) {
        if ("POST".equals(method)) {
            builder.POST(BodyPublishers.ofString(gson.toJson(body != null ? body : new JsonObject()), StandardCharsets.UTF_8));
        } else if ("PUT".equals(method)) {
            builder.PUT(BodyPublishers.ofString(gson.toJson(body != null ? body : new JsonObject()), StandardCharsets.UTF_8));
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.GET();
        }
    }

    private void checkResponse(HttpResponse<?> response) throws McpApiException {
        if (response.statusCode() >= 300) {
            String bodyStr = "";
            if (response.body() instanceof String) {
                bodyStr = (String) response.body();
            } else if (response.body() instanceof byte[]) {
                bodyStr = new String((byte[]) response.body(), StandardCharsets.UTF_8);
            } else if (response.body() != null) {
                bodyStr = String.valueOf(response.body());
            }
            throw new McpApiException(response.statusCode(), bodyStr);
        }
    }

    private JsonElement handleResponse(HttpResponse<String> response) throws McpApiException {
        checkResponse(response);
        String body = response.body();
        if (body == null || body.isBlank()) {
            return JsonNull.INSTANCE;
        }
        return JsonParser.parseString(body);
    }
}