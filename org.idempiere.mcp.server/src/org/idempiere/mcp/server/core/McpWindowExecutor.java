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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public class McpWindowExecutor {

    public static String list_windows(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Windows", () -> {
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String path = "/windows"
                    + (!filter.isEmpty() ? "?$filter=" + McpExecutorUtils.encodeQueryValue(filter) : "");
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_window_tabs(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Window Tabs", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String path = "/windows/" + windowSlug + "/tabs";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_window_tab_fields(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Window Tab Fields", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/fields";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_window_records(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Window Records", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String sortColumn = McpExecutorUtils.getOptionalString(args, "sort_column");
            int pageNo = McpExecutorUtils.getOptionalInt(args, "page_no", 0);
            StringBuilder path = new StringBuilder("/windows/").append(windowSlug).append("?$page_no=").append(pageNo);
            if (!filter.isEmpty()) {
                path.append("&$filter=").append(McpExecutorUtils.encodeQueryValue(filter));
            }
            if (!sortColumn.isEmpty()) {
                path.append("&$sort_column=").append(McpExecutorUtils.encodeQueryValue(sortColumn));
            }
            JsonElement response = client.get(path.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String create_window_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Create Window Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            boolean save = McpExecutorUtils.getOptionalBoolean(args, "save", true);
            String path = "/windows/" + windowSlug + "?$save=" + save;
            JsonElement response = client.post(path, data, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_window_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Window Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String expand = McpExecutorUtils.getOptionalString(args, "expand");
            String path = "/windows/" + windowSlug + "/" + recordId;
            if (!expand.isEmpty()) {
                path += "?$expand=" + McpExecutorUtils.encodeQueryValue(expand);
            }
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String print_window_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Print Window Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/windows/" + windowSlug + "/" + recordId + "/print";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_window_tab_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Window Tab Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/" + recordId;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String update_window_tab_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Update Window Tab Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            boolean save = McpExecutorUtils.getOptionalBoolean(args, "save", true);
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/" + recordId + "?$save=" + save;
            JsonElement response = client.put(path, data, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String delete_window_tab_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Delete Window Tab Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/" + recordId;
            JsonElement response = client.delete(path, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_child_tab_records(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Child Tab Records", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String childTabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "child_tab_name")), "child_tab_name");
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/" + recordId + "/" + childTabSlug;
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String create_child_tab_record(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Create Child Tab Record", () -> {
            String windowSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "window_name")), "window_name");
            String tabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "tab_name")), "tab_name");
            String recordId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "record_id"), "record_id");
            String childTabSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "child_tab_name")), "child_tab_name");
            JsonObject data = McpExecutorUtils.getRequiredJsonObject(args, "data");
            boolean save = McpExecutorUtils.getOptionalBoolean(args, "save", true);
            String path = "/windows/" + windowSlug + "/tabs/" + tabSlug + "/" + recordId + "/"
                    + childTabSlug + "?$save=" + save;
            JsonElement response = client.post(path, data, token, McpExecutorUtils.extractMigrationHeaders(args));
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
