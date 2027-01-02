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

public class McpAuthExecutor {

    /**
     * Create auth token (POST /auth/tokens)
     * 
     * @param id
     * @param args
     * @param token
     * @param client
     * @return MCP success/error response
     */
    public static String create(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Create Auth Token", () -> {
            JsonObject body = new JsonObject();
            body.addProperty("userName", McpExecutorUtils.getRequiredString(args, "userName"));
            body.addProperty("password", McpExecutorUtils.getRequiredString(args, "password"));
            JsonObject parameters = McpExecutorUtils.getOptionalJsonObject(args, "parameters");
            if (parameters != null) {
                body.add("parameters", parameters);
            }

            JsonElement response = client.post("/auth/tokens", body, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    /**
     * Update auth token (PUT /auth/tokens)
     * 
     * @param id
     * @param args
     * @param token
     * @param client
     * @return MCP success/error response
     */
    public static String update(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Update Auth Token", () -> {
            JsonObject body = new JsonObject();
            String clientId = McpExecutorUtils.getOptionalString(args, "clientId");
            if (!clientId.isEmpty()) {
                body.addProperty("clientId", clientId);
            }
            String roleId = McpExecutorUtils.getOptionalString(args, "roleId");
            if (!roleId.isEmpty()) {
                body.addProperty("roleId", roleId);
            }
            String organizationId = McpExecutorUtils.getOptionalString(args, "organizationId");
            if (!organizationId.isEmpty()) {
                body.addProperty("organizationId", organizationId);
            }
            String warehouseId = McpExecutorUtils.getOptionalString(args, "warehouseId");
            if (!warehouseId.isEmpty()) {
                body.addProperty("warehouseId", warehouseId);
            }
            String language = McpExecutorUtils.getOptionalString(args, "language");
            if (!language.isEmpty()) {
                body.addProperty("language", language);
            }

            JsonElement response = client.put("/auth/tokens", body, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    /**
     * Logout (POST /auth/logout)
     * 
     * @param id
     * @param args
     * @param token
     * @param client
     * @return MCP success/error response
     */
    public static String logout(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "idempiere_auth_logout", () -> {
            JsonObject body = new JsonObject();
            body.addProperty("token", token);

            JsonElement response = client.post("/auth/logout", body, null);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
