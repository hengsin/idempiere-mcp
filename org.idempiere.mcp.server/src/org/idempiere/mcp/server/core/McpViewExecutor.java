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

public class McpViewExecutor {

    public static String list_views(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Views", () -> {
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String path = "/views"
                    + (!filter.isEmpty() ? "?$filter=" + McpExecutorUtils.encodeQueryValue(filter) : "");
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_view_yaml(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View YAML", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String path = "/views/" + viewName + "/yaml";
            String yaml = client.getYaml(path, token);
            JsonObject item = new JsonObject();
            // Use EmbeddedResource for YAML content since TextContent doesn't support mimeType
            item.addProperty("type", "resource");
            JsonObject resource = new JsonObject();
            resource.addProperty("uri", "idempiere://views/" + viewName + "/yaml");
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

    public static String search_view_records(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Search View Records", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String sortColumn = McpExecutorUtils.getOptionalString(args, "sort_column");
            int limit = McpExecutorUtils.getOptionalInt(args, "limit", 10);
            int offset = McpExecutorUtils.getOptionalInt(args, "offset", 0);

            StringBuilder sb = new StringBuilder("/views/").append(viewName);
            sb.append("?$top=").append(limit);
            sb.append("&$skip=").append(offset);

            if (!filter.isEmpty()) {
                sb.append("&$filter=").append(McpExecutorUtils.encodeQueryValue(filter));
            }
            if (!sortColumn.isEmpty()) {
                sb.append("&$orderby=").append(McpExecutorUtils.encodeQueryValue(sortColumn));
            }

            JsonElement response = client.get(sb.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String create_view_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Create View Record", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            String path = "/views/" + viewName;
            JsonElement response = client.post(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_view_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View Record", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String update_view_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Update View Record", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            String path = "/views/" + viewName + "/" + recordId;
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_view_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete View Record", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId;
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_view_record_property(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View Record Property", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String columnName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "columnName"), "columnName");
            String path = "/views/" + viewName + "/" + recordId + "/" + columnName;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_view_record_attachments(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View Record Attachments", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId + "/attachments";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String add_view_record_attachment(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Add View Record Attachment", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            String path = "/views/" + viewName + "/" + recordId + "/attachments";
            JsonElement response = client.post(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_view_record_attachments(String id, JsonObject args, String token,
            RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete View Record Attachments", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId + "/attachments";
            JsonElement response = client.delete(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_view_record_attachments_zip(String id, JsonObject args, String token,
            RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View Record Attachments ZIP", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId + "/attachments/zip";
            byte[] response = client.getBinary(path, token, "application/zip");
            return McpExecutorUtils.wrapBinaryContent(id, response, "application/zip");
        });
    }

    public static String get_view_record_attachment_by_name(String id, JsonObject args, String token,
            RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get View Record Attachment By Name", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String fileName = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "fileName"), "fileName");
            String path = "/views/" + viewName + "/" + recordId + "/attachments/" + fileName;
            RestApiClient.BinaryResponse response = client.getBinaryWithContentType(path, token, "application/octet-stream");
            String mimeType = response.contentType() != null ? response.contentType() : "application/octet-stream";
            return McpExecutorUtils.wrapBinaryContent(id, response.data(), mimeType);
        });
    }

    public static String print_view_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Print View Record", () -> {
            String viewName = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "viewName")), "viewName");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/views/" + viewName + "/" + recordId + "/print";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
