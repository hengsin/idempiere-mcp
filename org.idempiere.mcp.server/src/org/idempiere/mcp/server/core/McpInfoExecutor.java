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

public class McpInfoExecutor {

    public static String list_info_windows(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Info Windows", () -> {
            String filter = McpExecutorUtils.getOptionalString(args, "filter");
            String path = "/infos"
                    + (!filter.isEmpty() ? "?$filter=" + McpExecutorUtils.encodeQueryValue(filter) : "");
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_info_window_data(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Info Window Data", () -> {
            String infoSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "infoSlug")), "infoSlug");
            String parameters = McpExecutorUtils.getOptionalString(args, "parameters");
            String whereClause = McpExecutorUtils.getOptionalString(args, "where_clause");
            String orderBy = McpExecutorUtils.getOptionalString(args, "order_by");
            int pageNo = McpExecutorUtils.getOptionalInt(args, "page_no", 0);

            StringBuilder sb = new StringBuilder("/infos/").append(infoSlug).append("?");
            sb.append("$page_no=").append(pageNo);

            if (!parameters.isEmpty()) {
                sb.append("&$parameters=").append(McpExecutorUtils.encodeQueryValue(parameters));
            }
            if (!whereClause.isEmpty()) {
                sb.append("&$where_clause=").append(McpExecutorUtils.encodeQueryValue(whereClause));
            }
            if (!orderBy.isEmpty()) {
                sb.append("&$order_by=").append(McpExecutorUtils.encodeQueryValue(orderBy));
            }

            JsonElement response = client.get(sb.toString(), token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_info_window_columns(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Info Window Columns", () -> {
            String infoSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "infoSlug")), "infoSlug");
            String path = "/infos/" + infoSlug + "/columns";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_info_window_processes(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Info Window Processes", () -> {
            String infoSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "infoSlug")), "infoSlug");
            String path = "/infos/" + infoSlug + "/processes";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String get_info_window_related_infos(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Get Info Window Related Infos", () -> {
            String infoSlug = McpExecutorUtils.encodePathSegment(
                    McpExecutorUtils.slugify(McpExecutorUtils.getRequiredString(args, "infoSlug")), "infoSlug");
            String path = "/infos/" + infoSlug + "/relateds";
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
