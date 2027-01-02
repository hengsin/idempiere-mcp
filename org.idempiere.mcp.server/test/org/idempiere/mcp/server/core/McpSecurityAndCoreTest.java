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

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;

import org.idempiere.mcp.server.client.McpApiException;
import org.idempiere.mcp.server.client.RestApiClient;
import org.idempiere.mcp.server.config.McpConfig;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class McpSecurityAndCoreTest {

    @Test
    void testEncodePathSegmentRejectsTraversalAndUsesPercent20() {
        assertEquals("C_Order", McpExecutorUtils.encodePathSegment("C_Order", "model"));
        assertEquals("my%20report.pdf", McpExecutorUtils.encodePathSegment("my report.pdf", "fileName"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("", "id"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment(".", "id"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("..", "id"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("../auth/tokens", "model"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("a/b", "id"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("a\\b", "id"));
        assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.encodePathSegment("a\nb", "id"));
    }

    @Test
    void testLocalFileAttachmentDeniedByDefaultAndAllowlistEnforced() throws Exception {
        Path allowedDir = Files.createTempDirectory("mcp-allowed");
        Path outsideDir = Files.createTempDirectory("mcp-outside");
        Path allowedFile = allowedDir.resolve("sample.txt");
        Path outsideFile = outsideDir.resolve("secret.properties");
        Files.writeString(allowedFile, "hello world", StandardCharsets.UTF_8);
        Files.writeString(outsideFile, "db.password=topsecret", StandardCharsets.UTF_8);

        String prevAllowed = System.getProperty(McpConfig.KEY_ALLOWED_FILE_DIRS);
        String prevMax = System.getProperty(McpConfig.KEY_MAX_ATTACHMENT_BYTES);
        try {
            // 1. Local file reads disabled by default
            System.clearProperty(McpConfig.KEY_ALLOWED_FILE_DIRS);
            JsonObject args = new JsonObject();
            args.addProperty("data", outsideFile.toString());
            assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveAttachmentPayload(args));
            assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveBinaryData(outsideFile.toUri().toString()));

            // 2. Allowlist permits files inside allowedDir, rejects outsideDir and symlinks escaping allowedDir
            System.setProperty(McpConfig.KEY_ALLOWED_FILE_DIRS, allowedDir.toString());
            JsonObject okArgs = new JsonObject();
            okArgs.addProperty("data", allowedFile.toString());
            JsonObject payload = McpExecutorUtils.resolveAttachmentPayload(okArgs);
            assertEquals("sample.txt", payload.get("name").getAsString());
            assertEquals("hello world", new String(Base64.getDecoder().decode(payload.get("data").getAsString()), StandardCharsets.UTF_8));

            assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveAttachmentPayload(args));

            // Symlink escape test
            Path symlink = allowedDir.resolve("escape.txt");
            try {
                Files.createSymbolicLink(symlink, outsideFile);
                JsonObject symArgs = new JsonObject();
                symArgs.addProperty("data", symlink.toString());
                assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveAttachmentPayload(symArgs));
            } catch (UnsupportedOperationException ignored) {
                // Skip symlink test on filesystems without symlink support
            }

            // 3. Size cap enforcement
            System.setProperty(McpConfig.KEY_MAX_ATTACHMENT_BYTES, "5");
            assertThrows(IllegalArgumentException.class, () -> McpExecutorUtils.resolveAttachmentPayload(okArgs));
        } finally {
            restoreProp(McpConfig.KEY_ALLOWED_FILE_DIRS, prevAllowed);
            restoreProp(McpConfig.KEY_MAX_ATTACHMENT_BYTES, prevMax);
            Files.deleteIfExists(allowedDir.resolve("escape.txt"));
            Files.deleteIfExists(allowedFile);
            Files.deleteIfExists(outsideFile);
            Files.deleteIfExists(allowedDir);
            Files.deleteIfExists(outsideDir);
        }
    }

    @Test
    void testRemoteUrlDisabledByDefaultAndSsrfAddressBlocking() throws Exception {
        String prevRemote = System.getProperty(McpConfig.KEY_ALLOW_REMOTE_FILE_URLS);
        try {
            System.clearProperty(McpConfig.KEY_ALLOW_REMOTE_FILE_URLS);
            JsonObject urlArgs = new JsonObject();
            urlArgs.addProperty("data", "https://example.com/file.zip");
            assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveAttachmentPayload(urlArgs));

            // Non-HTTP(S) schemes always rejected
            System.setProperty(McpConfig.KEY_ALLOW_REMOTE_FILE_URLS, "true");
            JsonObject ftpArgs = new JsonObject();
            ftpArgs.addProperty("data", "ftp://example.com/file.zip");
            assertThrows(SecurityException.class, () -> McpExecutorUtils.resolveAttachmentPayload(ftpArgs));

            // Direct SSRF targets rejected
            assertThrows(SecurityException.class, () -> McpExecutorUtils.validateRemoteUriForSsrf(URI.create("http://127.0.0.1:8080/api/v1")));
            assertThrows(SecurityException.class, () -> McpExecutorUtils.validateRemoteUriForSsrf(URI.create("http://169.254.169.254/latest/meta-data/")));

            // IP range checks
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("127.0.0.1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("10.0.0.1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("172.16.5.1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("192.168.1.1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("169.254.169.254")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("100.64.0.1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("0.0.0.0")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("::1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("fc00::1")));
            assertTrue(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("fe80::1")));
            assertFalse(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("8.8.8.8")));
            assertFalse(McpExecutorUtils.isDisallowedIpAddress(InetAddress.getByName("93.184.216.34")));
        } finally {
            restoreProp(McpConfig.KEY_ALLOW_REMOTE_FILE_URLS, prevRemote);
        }
    }

    @Test
    void testBase64AttachmentWorksWithoutLocalDirAndSanitizesFilename() throws Exception {
        String prevAllowed = System.getProperty(McpConfig.KEY_ALLOWED_FILE_DIRS);
        try {
            System.clearProperty(McpConfig.KEY_ALLOWED_FILE_DIRS);
            String b64 = Base64.getEncoder().encodeToString("test-bytes".getBytes(StandardCharsets.UTF_8));
            JsonObject args = new JsonObject();
            args.addProperty("name", "../../evil/report.pdf");
            args.addProperty("data", b64);
            JsonObject payload = McpExecutorUtils.resolveAttachmentPayload(args);
            assertEquals("report.pdf", payload.get("name").getAsString());
            assertEquals(b64, payload.get("data").getAsString());
        } finally {
            restoreProp(McpConfig.KEY_ALLOWED_FILE_DIRS, prevAllowed);
        }
    }

    @Test
    void testMcpServiceImplIdPreservationCachingAndValidation() {
        McpServiceImpl service = new McpServiceImpl();

        // Numeric request ID preserved without re-parsing
        JsonObject req1 = new JsonObject();
        req1.addProperty("jsonrpc", "2.0");
        req1.addProperty("id", 42);
        req1.addProperty("method", "tools/list");
        String resp1 = service.processRequest(req1, null);
        JsonObject parsed1 = JsonParser.parseString(resp1).getAsJsonObject();
        assertEquals(42, parsed1.get("id").getAsInt());
        assertTrue(parsed1.get("id").getAsJsonPrimitive().isNumber());
        int toolCount = parsed1.getAsJsonObject("result").getAsJsonArray("tools").size();
        assertTrue(toolCount >= 80);

        // Second call returns same cached list with different string ID
        JsonObject req2 = new JsonObject();
        req2.addProperty("jsonrpc", "2.0");
        req2.addProperty("id", "req-str-2");
        req2.addProperty("method", "tools/list");
        String resp2 = service.processRequest(req2, null);
        JsonObject parsed2 = JsonParser.parseString(resp2).getAsJsonObject();
        assertEquals("req-str-2", parsed2.get("id").getAsString());
        assertEquals(toolCount, parsed2.getAsJsonObject("result").getAsJsonArray("tools").size());

        // Non-primitive ID rejected with -32600
        JsonObject badIdReq = new JsonObject();
        badIdReq.add("id", new JsonObject());
        badIdReq.addProperty("method", "tools/list");
        JsonObject badIdResp = JsonParser.parseString(service.processRequest(badIdReq, null)).getAsJsonObject();
        assertEquals(-32600, badIdResp.getAsJsonObject("error").get("code").getAsInt());

        // Missing name on tools/call returns -32602
        JsonObject badToolReq = new JsonObject();
        badToolReq.addProperty("id", 3);
        badToolReq.addProperty("method", "tools/call");
        badToolReq.add("params", new JsonObject());
        JsonObject badToolResp = JsonParser.parseString(service.processRequest(badToolReq, null)).getAsJsonObject();
        assertEquals(-32602, badToolResp.getAsJsonObject("error").get("code").getAsInt());
    }

    @Test
    void testUnauthorized401PropagatesAcrossAllPreviouslyBypassingExecutors() {
        RestApiClient unauthorizedClient = new RestApiClient() {
            @Override
            public JsonElement get(String path, String token) throws Exception {
                throw new McpApiException(401, "Unauthorized");
            }

            @Override
            public JsonElement post(String path, JsonObject data, String token, Map<String, String> headers) throws Exception {
                throw new McpApiException(401, "Unauthorized");
            }

            @Override
            public JsonElement put(String path, JsonObject data, String token, Map<String, String> headers) throws Exception {
                throw new McpApiException(401, "Unauthorized");
            }

            @Override
            public JsonElement delete(String path, String token, Map<String, String> headers) throws Exception {
                throw new McpApiException(401, "Unauthorized");
            }
        };

        McpExecutorUtils.setPropagateUnauthorized(true);
        try {
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpInfoExecutor.list_info_windows("1", new JsonObject(), "tok", unauthorizedClient));
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpWindowExecutor.list_windows("1", new JsonObject(), "tok", unauthorizedClient));
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpWorkflowExecutor.list_workflow_activities("1", new JsonObject(), "tok", unauthorizedClient));
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpMiscExecutor.list_status_lines("1", new JsonObject(), "tok", unauthorizedClient));
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpResourceExecutor.listModels("1", "tok", unauthorizedClient));

            JsonObject printArgs = new JsonObject();
            printArgs.addProperty("tableName", "C_Order");
            printArgs.addProperty("record_id", "100");
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpModelExecutor.print_record("1", printArgs, "tok", unauthorizedClient));

            JsonObject schedArgs = new JsonObject();
            schedArgs.addProperty("scheduler_id", "100");
            assertThrows(McpExecutorUtils.UnauthorizedApiException.class,
                    () -> McpProcessExecutor.delete_scheduler_job("1", schedArgs, "tok", unauthorizedClient));
        } finally {
            McpExecutorUtils.setPropagateUnauthorized(false);
        }

        // When propagateUnauthorized is false, workflow errors return MCP isError=true tool format
        String wfResp = McpWorkflowExecutor.list_workflow_activities("1", new JsonObject(), "tok", unauthorizedClient);
        JsonObject wfJson = JsonParser.parseString(wfResp).getAsJsonObject();
        assertTrue(wfJson.getAsJsonObject("result").get("isError").getAsBoolean());
    }

    @Test
    void testChartUsesActualContentTypeAndProcessRunDoesNotMutateInput() {
        RestApiClient mockClient = new RestApiClient() {
            @Override
            public BinaryResponse getBinaryWithContentType(String path, String token, String accept) {
                return new BinaryResponse(new byte[] { 1, 2, 3 }, "image/png");
            }

            @Override
            public JsonElement post(String path, JsonObject data, String token, Map<String, String> headers) {
                return data;
            }
        };

        JsonObject chartArgs = new JsonObject();
        chartArgs.addProperty("id", "100");
        String chartResp = McpMiscExecutor.get_chart("1", chartArgs, "tok", mockClient);
        JsonObject chartItem = JsonParser.parseString(chartResp).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonArray("content").get(0).getAsJsonObject();
        assertEquals("image", chartItem.get("type").getAsString());
        assertEquals("image/png", chartItem.get("mimeType").getAsString());

        JsonObject inputParams = new JsonObject();
        inputParams.addProperty("AD_Org_ID", 11);
        JsonObject procArgs = new JsonObject();
        procArgs.addProperty("process_value", "PackIn");
        procArgs.add("parameters", inputParams);
        procArgs.addProperty("record_id", 555);
        McpProcessExecutor.runProcess("2", procArgs, "tok", mockClient);
        assertFalse(inputParams.has("record-id"));
    }

    private static void restoreProp(String key, String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }
}
