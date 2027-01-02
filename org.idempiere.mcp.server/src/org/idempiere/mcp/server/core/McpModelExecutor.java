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

import org.idempiere.mcp.server.client.RestApiClient;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public class McpModelExecutor {

    public static String search(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Search Records", () -> {
            String model = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "model"), "model");
            String filter = McpExecutorUtils.getOptionalString(args, "filter");

            // Paging Support
            int limit = McpExecutorUtils.getOptionalInt(args, "limit", 10);
            int offset = McpExecutorUtils.getOptionalInt(args, "offset", 0);

            StringBuilder sb = new StringBuilder("/models/").append(model);
            sb.append("?$top=").append(limit);
            sb.append("&$skip=").append(offset);

            if (!filter.isEmpty()) {
                sb.append("&$filter=").append(McpExecutorUtils.encodeQueryValue(filter));
            }

            JsonElement response = client.get(sb.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Record", () -> {
            String model = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "model"), "model");
            JsonElement idEl = args != null ? args.get("id") : null;
            String recordId = McpExecutorUtils.isInteger(idEl)
                    ? String.valueOf(idEl.getAsInt())
                    : McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/models/" + model + "/" + recordId;

            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String create(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Create Record", () -> {
            String model = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "model"), "model");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            JsonElement response = client.post("/models/" + model, data, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String update(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Update Record", () -> {
            String model = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "model"), "model");
            JsonElement idEl = args != null ? args.get("id") : null;
            String recordId = McpExecutorUtils.isInteger(idEl)
                    ? String.valueOf(idEl.getAsInt())
                    : McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");

            String path = "/models/" + model + "/" + recordId;
            JsonElement response = client.put(path, data, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete Record", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/models/" + tableName + "/" + recordId;
            JsonElement response = client.delete(path, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_record_property(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Record Property", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String columnName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "columnName"), "columnName");
            String path = "/models/" + tableName + "/" + recordId + "/" + columnName;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_record_attachments(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Record Attachments", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/models/" + tableName + "/" + recordId + "/attachments";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String add_record_attachment(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Add Record Attachment", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            JsonObject data = McpExecutorUtils.resolveAttachmentPayload(args);
            String path = "/models/" + tableName + "/" + recordId + "/attachments";
            JsonElement response = client.post(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_record_attachments(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete Record Attachments", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/models/" + tableName + "/" + recordId + "/attachments";
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_record_attachments_zip(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Record Attachments Zip", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/models/" + tableName + "/" + recordId + "/attachments/zip";
            byte[] response = client.getBinary(path, token, "application/zip");
            return McpExecutorUtils.wrapBinaryContent(id, response, "application/zip");
        });
    }

    public static String get_record_attachment_by_name(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Record Attachment By Name", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String fileName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "fileName"), "fileName");
            String path = "/models/" + tableName + "/" + recordId + "/attachments/" + fileName;
            RestApiClient.BinaryResponse response = client.getBinaryWithContentType(path, token, "application/octet-stream");
            String mimeType = response.contentType() != null ? response.contentType() : "application/octet-stream";
            return McpExecutorUtils.wrapBinaryContent(id, response.data(), mimeType);
        });
    }

    public static String print_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Print Record", () -> {
            String tableName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "tableName"), "tableName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/models/" + tableName + "/" + recordId + "/print";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String listModelsTool(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Models", () -> {
            StringBuilder path = new StringBuilder("/models");
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            if (!filter.isEmpty()) {
                path.append("?$filter=").append(McpExecutorUtils.encodeQueryValue(filter));
            }
            JsonElement response = client.get(path.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String getModelYamlTool(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Model YAML", () -> {
            String rawModel = McpExecutorUtils.getRequiredString(args, "tableName");
            String model = McpExecutorUtils.encodePathSegment(rawModel, "tableName");
            String path = "/models/" + model + "/yaml";
            String yaml = client.getYaml(path, token);
            JsonObject item = new JsonObject();
            // Use EmbeddedResource for YAML content since TextContent doesn't support mimeType
            item.addProperty("type", "resource");
            JsonObject resource = new JsonObject();
            resource.addProperty("uri", "idempiere://models/" + model + "/yaml");
            resource.addProperty("mimeType", "application/yaml");
            resource.addProperty("text", yaml);
            item.add("resource", resource);
            JsonArray content = new JsonArray();
            content.add(item);
            JsonObject result = new JsonObject();
            result.add("content", content);
            return McpServiceImpl.createSuccess(id, result);
        });
    }
}
