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

import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

import org.idempiere.mcp.server.client.RestApiClient;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public class McpMiscExecutor {

    // --- References ---

    public static String get_reference(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Reference", () -> {
            String refId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/reference/" + refId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Caches ---

    public static String list_caches(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Caches", () -> {
            String tableName = McpExecutorUtils.getOptionalString(args, "table_name");
            String name = McpExecutorUtils.getOptionalString(args, "name");

            StringBuilder sb = new StringBuilder("/caches");
            boolean first = true;
            if (!tableName.isEmpty()) {
                sb.append("?table_name=").append(McpExecutorUtils.encodeQueryValue(tableName));
                first = false;
            }
            if (!name.isEmpty()) {
                sb.append(first ? "?" : "&").append("name=").append(McpExecutorUtils.encodeQueryValue(name));
            }

            JsonElement response = client.get(sb.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String reset_cache(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Reset Cache", () -> {
            String path = "/caches";
            if (args != null && args.has("record_id") && !args.get("record_id").isJsonNull()) {
                int recordId = McpExecutorUtils.getRequiredInt(args, "record_id");
                path += "?record_id=" + recordId;
            }
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Nodes ---

    public static String list_nodes(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Nodes", () -> {
            JsonElement response = client.get("/nodes", token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_node(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Node", () -> {
            String nodeId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/nodes/" + nodeId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_node_logs(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Node Logs", () -> {
            String nodeId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/nodes/" + nodeId + "/logs";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_node_logs(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete Node Logs", () -> {
            String nodeId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/nodes/" + nodeId + "/logs";
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_node_log_file(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Node Log File", () -> {
            String nodeId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String fileName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "fileName"), "fileName");
            String path = "/nodes/" + nodeId + "/logs/" + fileName;

            RestApiClient.BinaryResponse response = client.getBinaryWithContentType(path, token, "application/octet-stream");
            String mimeType = response.contentType() != null ? response.contentType() : "application/octet-stream";
            return McpExecutorUtils.wrapBinaryContent(id, response.data(), mimeType);
        });
    }

    public static String rotate_node_log(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Rotate Node Log", () -> {
            String nodeId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/nodes/" + nodeId + "/logs/rotate";
            JsonElement response = client.post(path, new JsonObject(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Status Lines ---

    public static String list_status_lines(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Status Lines", () -> {
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            boolean withMessages = McpExecutorUtils.getOptionalBoolean(args, "with_messages", false);
            StringBuilder sb = new StringBuilder("/statuslines");
            boolean first = true;
            if (!filter.isEmpty()) {
                sb.append("?$filter=").append(McpExecutorUtils.encodeQueryValue(filter));
                first = false;
            }
            if (withMessages) {
                sb.append(first ? "?" : "&").append("with_messages=true");
            }
            JsonElement response = client.get(sb.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_status_line(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Status Line", () -> {
            String statusLineId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/statuslines/" + statusLineId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Charts ---

    public static String get_charts_data(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Charts Data", () -> {
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String path = "/charts/data"
                    + (!filter.isEmpty() ? "?$filter=" + McpExecutorUtils.encodeQueryValue(filter) : "");
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_chart(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Chart", () -> {
            String chartId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            StringBuilder sb = new StringBuilder("/charts/").append(chartId);

            boolean first = true;
            if (args != null && args.has("width") && !args.get("width").isJsonNull()) {
                sb.append("?width=").append(McpExecutorUtils.getRequiredInt(args, "width"));
                first = false;
            }
            if (args != null && args.has("height") && !args.get("height").isJsonNull()) {
                sb.append(first ? "?" : "&").append("height=").append(McpExecutorUtils.getRequiredInt(args, "height"));
                first = false;
            }
            String jsonParam = McpExecutorUtils.getOptionalString(args, "json");
            if (!jsonParam.isEmpty()) {
                sb.append(first ? "?" : "&").append("json=").append(McpExecutorUtils.encodeQueryValue(jsonParam));
            }

            // Check if asking for JSON or Image
            if (!jsonParam.isEmpty()) {
                JsonElement response = client.get(sb.toString(), token);
                return McpExecutorUtils.wrapJsonContent(id, response);
            } else {
                RestApiClient.BinaryResponse response = client.getBinaryWithContentType(sb.toString(), token, "*/*");
                String mimeType = response.contentType() != null ? response.contentType() : "image/png";
                return McpExecutorUtils.wrapBinaryContent(id, response.data(), mimeType);
            }
        });
    }

    public static String get_chart_data(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Chart Data", () -> {
            String chartId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/charts/" + chartId + "/data";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- MenuTree ---

    public static String get_menu_tree(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Menu Tree", () -> {
            String menuId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/menutree/" + menuId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Uploads ---

    public static String initiate_upload(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Initiate Upload", () -> {
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            JsonElement response = client.post("/uploads", data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String list_pending_uploads(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Pending Uploads", () -> {
            JsonElement response = client.get("/uploads", token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String upload_chunk(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Upload Chunk", () -> {
            String uploadId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "uploadId"), "uploadId");
            int chunkOrder = McpExecutorUtils.getRequiredInt(args, "chunkOrder");
            long totalChunks = McpExecutorUtils.getRequiredLong(args, "totalChunks");
            String data = McpExecutorUtils.getRequiredString(args, "data");
            byte[] dataBytes = McpExecutorUtils.resolveBinaryData(data);

            // Calculate SHA-256
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(dataBytes);
            StringBuilder hexString = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1)
                    hexString.append('0');
                hexString.append(hex);
            }
            String sha256 = hexString.toString();

            String path = "/uploads/" + uploadId + "/chunks/" + chunkOrder;

            Map<String, String> headers = new HashMap<>();
            headers.put("X-Total-Chunks", String.valueOf(totalChunks));
            headers.put("X-Content-SHA256", sha256);
            headers.put("Content-Type", "application/octet-stream");

            JsonElement response = client.putBinary(path, dataBytes, token, headers);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_upload_status(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Upload Status", () -> {
            String uploadId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "uploadId"), "uploadId");
            String path = "/uploads/" + uploadId;
            if (args != null && args.has("expiresInSeconds") && !args.get("expiresInSeconds").isJsonNull()) {
                path += "?expiresInSeconds=" + McpExecutorUtils.getRequiredInt(args, "expiresInSeconds");
            }
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String cancel_upload(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Cancel Upload", () -> {
            String uploadId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "uploadId"), "uploadId");
            String path = "/uploads/" + uploadId;
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_uploaded_file(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Uploaded File", () -> {
            String uploadId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "uploadId"), "uploadId");
            String path = "/uploads/" + uploadId + "/file";
            String jsonParam = McpExecutorUtils.getOptionalString(args, "json");
            if (!jsonParam.isEmpty()) {
                path += "?json=" + McpExecutorUtils.encodeQueryValue(jsonParam);
                JsonElement response = client.get(path, token);
                return McpExecutorUtils.wrapJsonContent(id, response);
            } else {
                RestApiClient.BinaryResponse response = client.getBinaryWithContentType(path, token, "application/octet-stream");
                String mimeType = response.contentType() != null ? response.contentType() : "application/octet-stream";
                return McpExecutorUtils.wrapBinaryContent(id, response.data(), mimeType);
            }
        });
    }

    public static String copy_uploaded_file(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Copy Uploaded File", () -> {
            String uploadId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "uploadId"), "uploadId");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            String path = "/uploads/" + uploadId + "/copy";
            JsonElement response = client.post(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    // --- Batch ---

    public static String execute_batch(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Execute Batch", () -> {
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            String path = "/batch";
            if (args != null && args.has("transaction") && !args.get("transaction").isJsonNull()) {
                path += "?transaction=" + McpExecutorUtils.getOptionalBoolean(args, "transaction", true);
            }
            JsonElement response = client.post(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
