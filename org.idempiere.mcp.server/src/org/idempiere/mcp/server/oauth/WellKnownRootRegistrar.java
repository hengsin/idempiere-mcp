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
package org.idempiere.mcp.server.oauth;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.http.HttpURI;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.handler.ContextHandler;
import org.eclipse.jetty.server.handler.ContextHandlerCollection;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.Fields;
import org.idempiere.mcp.server.config.McpConfig;

import com.google.gson.JsonObject;

/**
 * OSGi DS component that mounts narrow Jetty 12 {@link ContextHandler}s at root
 * {@code /.well-known/oauth-protected-resource} and {@code /.well-known/oauth-authorization-server}
 * so MCP clients probing origin-root well-known URIs work out of the box without touching
 * {@code org.adempiere.server} or shadowing other {@code /.well-known/*} paths.
 */
public class WellKnownRootRegistrar {

    private static final CLogger log = CLogger.getCLogger(WellKnownRootRegistrar.class);

    private static final String PROTECTED_RESOURCE_CONTEXT = "/.well-known/oauth-protected-resource";
    private static final String AUTH_SERVER_CONTEXT = "/.well-known/oauth-authorization-server";

    private volatile Server server;
    private volatile ContextHandler protectedResourceHandler;
    private volatile ContextHandler authServerHandler;

    public void activate() {
        registerHandlers();
    }

    public void deactivate() {
        unregisterHandlers();
    }

    public synchronized void bindServer(Server server) {
        this.server = server;
        registerHandlers();
    }

    public synchronized void unbindServer(Server server) {
        if (this.server == server) {
            unregisterHandlers();
            this.server = null;
        }
    }

    private synchronized void registerHandlers() {
        Server srv = this.server;
        if (srv == null || protectedResourceHandler != null) {
            return;
        }
        ContextHandlerCollection contexts = findContextCollection(srv.getHandler());
        if (contexts == null) {
            log.warning("Could not locate Jetty ContextHandlerCollection; root /.well-known handlers not mounted");
            return;
        }

        ContextHandler prHandler = null;
        ContextHandler asHandler = null;
        try {
            prHandler = createContextHandler(PROTECTED_RESOURCE_CONTEXT, new ProtectedResourceHandler());
            asHandler = createContextHandler(AUTH_SERVER_CONTEXT, new AuthServerHandler());

            prHandler.setServer(srv);
            asHandler.setServer(srv);
            contexts.addHandler(prHandler);
            contexts.addHandler(asHandler);
            if (contexts.isStarted()) {
                prHandler.start();
                asHandler.start();
            }
            contexts.mapContexts();

            this.protectedResourceHandler = prHandler;
            this.authServerHandler = asHandler;
            if (log.isLoggable(Level.INFO)) {
                log.info("Mounted root OAuth well-known handlers: "
                        + PROTECTED_RESOURCE_CONTEXT + ", " + AUTH_SERVER_CONTEXT);
            }
        } catch (Exception e) {
            stopAndRemove(contexts, prHandler);
            stopAndRemove(contexts, asHandler);
            contexts.mapContexts();
            log.log(Level.WARNING, "Failed to mount root /.well-known OAuth handlers", e);
        }
    }

    private synchronized void unregisterHandlers() {
        Server srv = this.server;
        ContextHandlerCollection contexts = srv != null ? findContextCollection(srv.getHandler()) : null;
        stopAndRemove(contexts, protectedResourceHandler);
        stopAndRemove(contexts, authServerHandler);
        protectedResourceHandler = null;
        authServerHandler = null;
        if (contexts != null) {
            contexts.mapContexts();
        }
    }

    private static void stopAndRemove(ContextHandlerCollection contexts, ContextHandler handler) {
        if (handler == null) {
            return;
        }
        try {
            if (handler.isStarted()) {
                handler.stop();
            }
        } catch (Exception e) {
            log.log(Level.FINE, "Error stopping well-known handler", e);
        }
        if (contexts != null) {
            try {
                contexts.removeHandler(handler);
            } catch (Exception e) {
                log.log(Level.FINE, "Error removing well-known handler", e);
            }
        }
    }

    private static ContextHandler createContextHandler(String contextPath, Handler inner) {
        ContextHandler ctx = new ContextHandler(inner, contextPath);
        ctx.setAllowNullPathInContext(true);
        return ctx;
    }

    private static ContextHandlerCollection findContextCollection(Handler root) {
        if (root instanceof ContextHandlerCollection chc) {
            return chc;
        }
        if (root instanceof Handler.Container container) {
            for (Handler child : container.getHandlers()) {
                ContextHandlerCollection found = findContextCollection(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String resolveOrigin(Request req) {
        HttpURI uri = req.getHttpURI();
        return McpConfig.resolvePublicOrigin(
                uri != null ? uri.getScheme() : (req.isSecure() ? "https" : "http"),
                Request.getServerName(req),
                Request.getServerPort(req),
                req.getHeaders().get("X-Forwarded-Proto"),
                req.getHeaders().get("X-Forwarded-Host"));
    }

    private static String getQueryParam(Request req, String name) {
        Fields fields = Request.extractQueryParameters(req);
        if (fields == null) {
            return null;
        }
        String val = fields.getValue(name);
        return (val != null && !val.isBlank()) ? val.trim() : null;
    }

    private static boolean handleCorsOrMethodCheck(Request req, Response resp, Callback callback) {
        resp.getHeaders().put("Access-Control-Allow-Origin", McpConfig.getCorsOrigin());
        if (HttpMethod.OPTIONS.is(req.getMethod())) {
            resp.getHeaders().put("Access-Control-Allow-Methods", "GET, OPTIONS");
            resp.getHeaders().put("Access-Control-Allow-Headers",
                    "Content-Type, Authorization, Mcp-Protocol-Version, Mcp-Session-Id");
            resp.setStatus(HttpStatus.OK_200);
            callback.succeeded();
            return true;
        }
        if (!HttpMethod.GET.is(req.getMethod())) {
            resp.setStatus(HttpStatus.METHOD_NOT_ALLOWED_405);
            callback.succeeded();
            return true;
        }
        return false;
    }

    private static void writeJsonResponse(Response resp, JsonObject json, Callback callback) {
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        resp.setStatus(HttpStatus.OK_200);
        resp.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json; charset=UTF-8");
        resp.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-cache, no-store, must-revalidate");
        resp.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
        resp.write(true, ByteBuffer.wrap(bytes), callback);
    }

    private static final class ProtectedResourceHandler extends Handler.Abstract {
        @Override
        public boolean handle(Request req, Response resp, Callback callback) {
            if (handleCorsOrMethodCheck(req, resp, callback)) {
                return true;
            }
            String pathInCtx = Request.getPathInContext(req);
            boolean ssoAlias = "sso".equalsIgnoreCase(getQueryParam(req, "resource"))
                    || (pathInCtx != null && (pathInCtx.equals("/mcp/sso") || pathInCtx.equals("/mcp/sso/")));
            String tenant = getQueryParam(req, "tenant");
            String origin = resolveOrigin(req);
            JsonObject metadata = OAuthMetadataBuilder.buildProtectedResourceMetadata(origin, ssoAlias, tenant);
            writeJsonResponse(resp, metadata, callback);
            return true;
        }
    }

    private static final class AuthServerHandler extends Handler.Abstract {
        @Override
        public boolean handle(Request req, Response resp, Callback callback) {
            if (handleCorsOrMethodCheck(req, resp, callback)) {
                return true;
            }
            String pathInCtx = Request.getPathInContext(req);
            String tenant = extractTenantFromPath(pathInCtx);
            if (tenant == null) {
                tenant = getQueryParam(req, "tenant");
            }
            String origin = resolveOrigin(req);
            JsonObject metadata = OAuthMetadataBuilder.buildAuthorizationServerMetadata(origin, tenant);
            writeJsonResponse(resp, metadata, callback);
            return true;
        }

        private static String extractTenantFromPath(String path) {
            if (path == null) {
                return null;
            }
            String marker = "/oauth/t/";
            int idx = path.indexOf(marker);
            if (idx >= 0) {
                String rest = path.substring(idx + marker.length());
                int slash = rest.indexOf('/');
                String raw = slash >= 0 ? rest.substring(0, slash) : rest;
                if (!raw.isBlank()) {
                    try {
                        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                }
            }
            return null;
        }
    }
}
