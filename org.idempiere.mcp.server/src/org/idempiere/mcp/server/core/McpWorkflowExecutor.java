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

public class McpWorkflowExecutor {

    public static String list_workflow_activities(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "List Workflow Activities", () -> {
            String userId = McpExecutorUtils.getOptionalString(args, "userId");
            String path = "/workflow"
                    + (!userId.isEmpty() ? "/" + McpExecutorUtils.encodePathSegment(userId, "userId") : "");
            JsonElement response = client.get(path, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String approve_workflow_activity(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Approve Workflow Activity", () -> {
            String activityId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/workflow/approve/" + activityId;
            JsonObject data = new JsonObject();
            String message = McpExecutorUtils.getOptionalString(args, "message");
            if (!message.isEmpty()) {
                data.addProperty("message", message);
            }
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String reject_workflow_activity(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Reject Workflow Activity", () -> {
            String activityId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/workflow/reject/" + activityId;
            JsonObject data = new JsonObject();
            String message = McpExecutorUtils.getOptionalString(args, "message");
            if (!message.isEmpty()) {
                data.addProperty("message", message);
            }
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String forward_workflow_activity(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Forward Workflow Activity", () -> {
            String activityId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/workflow/forward/" + activityId;
            JsonObject data = new JsonObject();
            data.addProperty("userTo", McpExecutorUtils.getRequiredString(args, "userTo"));
            String message = McpExecutorUtils.getOptionalString(args, "message");
            if (!message.isEmpty()) {
                data.addProperty("message", message);
            }
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String acknowledge_workflow_activity(String id, JsonObject args, String token, RestApiClient client) {
        return McpExecutorUtils.execute(id, "Acknowledge Workflow Activity", () -> {
            String activityId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/workflow/acknowledge/" + activityId;
            JsonObject data = new JsonObject();
            String message = McpExecutorUtils.getOptionalString(args, "message");
            if (!message.isEmpty()) {
                data.addProperty("message", message);
            }
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }

    public static String set_workflow_activity_user_choice(String id, JsonObject args, String token,
            RestApiClient client) {
        return McpExecutorUtils.execute(id, "Set Workflow Activity User Choice", () -> {
            String activityId = McpExecutorUtils.encodePathSegment(McpExecutorUtils.getRequiredString(args, "id"), "id");
            String path = "/workflow/setuserchoice/" + activityId;
            JsonObject data = new JsonObject();
            data.addProperty("value", McpExecutorUtils.getRequiredString(args, "value"));
            JsonElement response = client.put(path, data, token);
            return McpExecutorUtils.wrapJsonContent(id, response);
        });
    }
}
