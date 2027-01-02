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

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.servlet.http.HttpServletResponse;

/**
 * Renders self-contained, XSS-hardened HTML5 pages for the MCP OAuth 2.1 browser flow:
 * Login Page (OIDC SSO buttons + username/password), Context & Consent Page, and Error Page.
 */
public class OAuthHtmlRenderer {

    private static final String BASE_CSS =
            "*{box-sizing:border-box}"
            + "body{margin:0;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;"
            + "background:#f4f6f9;color:#1e293b;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px}"
            + ".card{background:#fff;border:1px solid #e2e8f0;border-radius:12px;max-width:440px;width:100%;"
            + "padding:28px;box-shadow:0 4px 24px rgba(15,23,42,.08)}"
            + "h1{margin:0 0 6px;font-size:20px;font-weight:600;color:#0f172a}"
            + ".sub{margin:0 0 18px;font-size:13px;color:#475569;line-height:1.5}"
            + ".client-box{background:#f8fafc;border:1px solid #e2e8f0;border-radius:8px;padding:12px 14px;margin-bottom:18px;font-size:13px}"
            + ".client-name{font-weight:600;color:#0f172a}"
            + ".client-uri{color:#64748b;font-size:12px;word-break:break-all;margin-top:2px}"
            + ".alert{background:#fef2f2;border:1px solid #fecaca;color:#991b1b;border-radius:8px;padding:10px 12px;font-size:13px;margin-bottom:16px}"
            + ".sso-list{display:flex;flex-direction:column;gap:10px;margin-bottom:16px}"
            + ".btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;width:100%;padding:10px 14px;"
            + "border-radius:8px;font-size:14px;font-weight:500;cursor:pointer;border:1px solid transparent;text-decoration:none}"
            + ".btn-sso{background:#fff;color:#0f172a;border-color:#cbd5e1}"
            + ".btn-sso:hover{background:#f8fafc}"
            + ".btn-sso img{width:18px;height:18px;object-fit:contain}"
            + ".btn-primary{background:#2563eb;color:#fff}"
            + ".btn-primary:hover{background:#1d4ed8}"
            + ".btn-secondary{background:#fff;color:#475569;border-color:#cbd5e1}"
            + ".btn-secondary:hover{background:#f8fafc}"
            + ".divider{display:flex;align-items:center;text-align:center;color:#94a3b8;font-size:12px;margin:16px 0}"
            + ".divider::before,.divider::after{content:'';flex:1;border-bottom:1px solid #e2e8f0}"
            + ".divider span{padding:0 10px}"
            + "label{display:block;font-size:13px;font-weight:500;color:#334155;margin:0 0 4px}"
            + "input[type=text],input[type=password],select{width:100%;padding:9px 11px;border:1px solid #cbd5e1;"
            + "border-radius:8px;font-size:14px;background:#fff;color:#0f172a;margin-bottom:12px}"
            + "input:focus,select:focus{outline:2px solid #93c5fd;border-color:#2563eb}"
            + ".actions{display:flex;gap:10px;margin-top:8px}"
            + ".actions .btn{flex:1}"
            + ".user-pill{font-size:12px;color:#334155;background:#eff6ff;border:1px solid #bfdbfe;border-radius:6px;"
            + "padding:6px 10px;margin-bottom:14px}"
            + ".cancel-form{margin-top:10px}";

    public static void writeHtml(HttpServletResponse resp, int statusCode, String html, String nonce) throws IOException {
        resp.setStatus(statusCode);
        resp.setContentType("text/html; charset=UTF-8");
        resp.setCharacterEncoding("UTF-8");
        // TODO(security): form-action is intentionally omitted from CSP on OAuth authorize/consent pages
        // because Chromium enforces form-action against 302 redirects returned from POST forms, which
        // blocks legitimate cross-origin redirects to verified OAuth client redirect_uris (e.g. loopback
        // ephemeral ports or custom desktop schemes) and external OIDC IdP authorization endpoints.
        resp.setHeader("Content-Security-Policy",
                "default-src 'self'; script-src 'nonce-" + nonce + "'; style-src 'nonce-" + nonce + "'; "
                + "img-src 'self' data:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'");
        resp.setHeader("X-Frame-Options", "DENY");
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Cache-Control", "no-store, no-cache, must-revalidate");
        resp.setHeader("Pragma", "no-cache");
        resp.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");

        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        resp.setContentLength(bytes.length);
        resp.getOutputStream().write(bytes);
        resp.getOutputStream().flush();
    }

    public static String renderLoginPage(
            OAuthStateStore.PendingAuthFlow flow,
            List<OidcClientService.OidcProviderInfo> providers,
            String errorMessage,
            String nonce) {
        StringBuilder sb = new StringBuilder(2048);
        appendHeader(sb, "Sign in to iDempiere MCP", nonce);
        sb.append("<div class=\"card\">");
        sb.append("<h1>Sign in to iDempiere</h1>");
        sb.append("<p class=\"sub\">An application is requesting access to your iDempiere account via MCP.</p>");

        appendClientBox(sb, flow);

        if (errorMessage != null && !errorMessage.isBlank()) {
            sb.append("<div class=\"alert\" role=\"alert\">").append(escapeHtml(errorMessage)).append("</div>");
        }

        if (providers != null && !providers.isEmpty()) {
            sb.append("<div class=\"sso-list\">");
            for (OidcClientService.OidcProviderInfo provider : providers) {
                sb.append("<form method=\"post\" action=\"/mcp/oauth/login/oidc\">");
                sb.append("<input type=\"hidden\" name=\"flow_id\" value=\"").append(escapeHtml(flow.flowId)).append("\">");
                sb.append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(escapeHtml(flow.csrfToken)).append("\">");
                sb.append("<input type=\"hidden\" name=\"provider_uu\" value=\"").append(escapeHtml(provider.uuid())).append("\">");
                sb.append("<button type=\"submit\" class=\"btn btn-sso\">");
                if (provider.iconSrc() != null) {
                    sb.append("<img src=\"").append(escapeHtml(provider.iconSrc())).append("\" alt=\"\">");
                }
                sb.append("<span>Continue with ").append(escapeHtml(provider.name())).append("</span>");
                sb.append("</button></form>");
            }
            sb.append("</div>");
            sb.append("<div class=\"divider\"><span>or sign in with iDempiere credentials</span></div>");
        }

        sb.append("<form method=\"post\" action=\"/mcp/oauth/login/password\" autocomplete=\"on\">");
        sb.append("<input type=\"hidden\" name=\"flow_id\" value=\"").append(escapeHtml(flow.flowId)).append("\">");
        sb.append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(escapeHtml(flow.csrfToken)).append("\">");
        sb.append("<label for=\"username\">Username</label>");
        sb.append("<input id=\"username\" name=\"username\" type=\"text\" required autocomplete=\"username\">");
        sb.append("<label for=\"password\">Password</label>");
        sb.append("<input id=\"password\" name=\"password\" type=\"password\" required autocomplete=\"current-password\">");
        sb.append("<div class=\"actions\">");
        sb.append("<button type=\"submit\" class=\"btn btn-primary\">Sign In</button>");
        sb.append("</div>");
        sb.append("</form>");

        sb.append("<form method=\"post\" action=\"/mcp/oauth/consent\" class=\"cancel-form\">");
        sb.append("<input type=\"hidden\" name=\"flow_id\" value=\"").append(escapeHtml(flow.flowId)).append("\">");
        sb.append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(escapeHtml(flow.csrfToken)).append("\">");
        sb.append("<input type=\"hidden\" name=\"decision\" value=\"deny\">");
        sb.append("<button type=\"submit\" class=\"btn btn-secondary\">Cancel</button>");
        sb.append("</form>");

        sb.append("</div>");
        appendFooter(sb);
        return sb.toString();
    }

    public static String renderContextConsentPage(
            OAuthStateStore.PendingAuthFlow flow,
            List<IdempiereContextResolver.Option> clients,
            int selectedClientId,
            List<IdempiereContextResolver.Option> roles,
            int selectedRoleId,
            List<IdempiereContextResolver.Option> orgs,
            int selectedOrgId,
            List<IdempiereContextResolver.Option> warehouses,
            int selectedWarehouseId,
            List<IdempiereContextResolver.StringOption> languages,
            String selectedLanguage,
            String errorMessage,
            String nonce) {
        StringBuilder sb = new StringBuilder(4096);
        appendHeader(sb, "Authorize iDempiere MCP Access", nonce);
        sb.append("<div class=\"card\">");
        sb.append("<h1>Authorize Access</h1>");
        sb.append("<p class=\"sub\">Select the iDempiere context to grant to this MCP client.</p>");

        appendClientBox(sb, flow);

        sb.append("<div class=\"user-pill\">Signed in as: <strong>")
          .append(escapeHtml(maskIdentity(flow.authenticatedUserName)))
          .append("</strong></div>");

        if (errorMessage != null && !errorMessage.isBlank()) {
            sb.append("<div class=\"alert\" role=\"alert\">").append(escapeHtml(errorMessage)).append("</div>");
        }

        sb.append("<form id=\"consent-form\" method=\"post\" action=\"/mcp/oauth/consent\">");
        sb.append("<input type=\"hidden\" id=\"flow_id\" name=\"flow_id\" value=\"").append(escapeHtml(flow.flowId)).append("\">");
        sb.append("<input type=\"hidden\" name=\"csrf_token\" value=\"").append(escapeHtml(flow.csrfToken)).append("\">");

        sb.append("<label for=\"client_id_ad\">Tenant</label>");
        sb.append("<select id=\"client_id_ad\" name=\"ad_client_id\" required>");
        appendOptions(sb, clients, selectedClientId, false);
        sb.append("</select>");

        sb.append("<label for=\"role_id\">Role</label>");
        sb.append("<select id=\"role_id\" name=\"ad_role_id\" required>");
        appendOptions(sb, roles, selectedRoleId, false);
        sb.append("</select>");

        sb.append("<label for=\"org_id\">Organization</label>");
        sb.append("<select id=\"org_id\" name=\"ad_org_id\" required>");
        appendOptions(sb, orgs, selectedOrgId, false);
        sb.append("</select>");

        sb.append("<label for=\"warehouse_id\">Warehouse</label>");
        sb.append("<select id=\"warehouse_id\" name=\"m_warehouse_id\">");
        appendOptions(sb, warehouses, selectedWarehouseId, true);
        sb.append("</select>");

        sb.append("<label for=\"language\">Language</label>");
        sb.append("<select id=\"language\" name=\"ad_language\">");
        if (languages != null) {
            for (IdempiereContextResolver.StringOption lang : languages) {
                sb.append("<option value=\"").append(escapeHtml(lang.code())).append("\"");
                if (lang.code().equals(selectedLanguage)) {
                    sb.append(" selected");
                }
                sb.append(">").append(escapeHtml(lang.name())).append("</option>");
            }
        }
        sb.append("</select>");

        sb.append("<div class=\"actions\">");
        sb.append("<button type=\"submit\" name=\"decision\" value=\"deny\" class=\"btn btn-secondary\">Deny</button>");
        sb.append("<button type=\"submit\" name=\"decision\" value=\"approve\" class=\"btn btn-primary\">Authorize</button>");
        sb.append("</div>");
        sb.append("</form>");
        sb.append("</div>");

        // Safe vanilla JS using createElement / textContent / replaceChildren (zero innerHTML)
        sb.append("<script nonce=\"").append(escapeHtml(nonce)).append("\">")
          .append("(function(){")
          .append("var flowId=document.getElementById('flow_id').value;")
          .append("var cSel=document.getElementById('client_id_ad');")
          .append("var rSel=document.getElementById('role_id');")
          .append("var oSel=document.getElementById('org_id');")
          .append("var wSel=document.getElementById('warehouse_id');")
          .append("var lSel=document.getElementById('language');")
          .append("function populate(sel,items,selectedVal,includeNone){")
          .append("sel.replaceChildren();")
          .append("if(includeNone){var none=document.createElement('option');none.value='0';none.textContent='(None)';sel.appendChild(none);}")
          .append("for(var i=0;i<items.length;i++){")
          .append("var opt=document.createElement('option');")
          .append("opt.value=String(items[i].id);")
          .append("opt.textContent=items[i].name;")
          .append("if(String(items[i].id)===String(selectedVal)){opt.selected=true;}")
          .append("sel.appendChild(opt);")
          .append("}}")
          .append("function refresh(params){")
          .append("var qs=new URLSearchParams(params);")
          .append("qs.set('flow_id',flowId);")
          .append("fetch('/mcp/oauth/context?'+qs.toString(),{credentials:'same-origin'})")
          .append(".then(function(r){return r.ok?r.json():null;})")
          .append(".then(function(d){")
          .append("if(!d){return;}")
          .append("if(d.roles){populate(rSel,d.roles,d.selectedRoleId,false);}")
          .append("if(d.organizations){populate(oSel,d.organizations,d.selectedOrgId,false);}")
          .append("if(d.warehouses){populate(wSel,d.warehouses,d.selectedWarehouseId,true);}")
          .append("if(d.selectedLanguage){lSel.value=d.selectedLanguage;}")
          .append("});}")
          .append("cSel.addEventListener('change',function(){refresh({ad_client_id:cSel.value});});")
          .append("rSel.addEventListener('change',function(){refresh({ad_client_id:cSel.value,ad_role_id:rSel.value});});")
          .append("oSel.addEventListener('change',function(){refresh({ad_client_id:cSel.value,ad_role_id:rSel.value,ad_org_id:oSel.value});});")
          .append("})();")
          .append("</script>");

        appendFooter(sb);
        return sb.toString();
    }

    public static String renderErrorPage(String title, String message, String nonce) {
        StringBuilder sb = new StringBuilder(1024);
        appendHeader(sb, title, nonce);
        sb.append("<div class=\"card\">");
        sb.append("<h1>").append(escapeHtml(title)).append("</h1>");
        sb.append("<div class=\"alert\" role=\"alert\">").append(escapeHtml(message)).append("</div>");
        sb.append("<p class=\"sub\">You can close this window and retry from your MCP client.</p>");
        sb.append("</div>");
        appendFooter(sb);
        return sb.toString();
    }

    private static void appendHeader(StringBuilder sb, String title, String nonce) {
        sb.append("<!DOCTYPE html><html lang=\"en\"><head>")
          .append("<meta charset=\"UTF-8\">")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<title>").append(escapeHtml(title)).append("</title>")
          .append("<style nonce=\"").append(escapeHtml(nonce)).append("\">").append(BASE_CSS).append("</style>")
          .append("</head><body>");
    }

    private static void appendFooter(StringBuilder sb) {
        sb.append("</body></html>");
    }

    private static void appendClientBox(StringBuilder sb, OAuthStateStore.PendingAuthFlow flow) {
        sb.append("<div class=\"client-box\">");
        sb.append("<div class=\"client-name\">").append(escapeHtml(flow.clientName)).append("</div>");
        sb.append("<div class=\"client-uri\">Redirect: ").append(escapeHtml(summarizeRedirectUri(flow.redirectUri))).append("</div>");
        if (flow.tenantPrefix != null && !flow.tenantPrefix.isBlank()) {
            sb.append("<div class=\"client-uri\">Tenant scope: ").append(escapeHtml(flow.tenantPrefix)).append("</div>");
        }
        sb.append("</div>");
    }

    private static void appendOptions(StringBuilder sb, List<IdempiereContextResolver.Option> options,
            int selectedId, boolean includeNone) {
        if (includeNone) {
            sb.append("<option value=\"0\"").append(selectedId <= 0 ? " selected" : "").append(">(None)</option>");
        }
        if (options != null) {
            for (IdempiereContextResolver.Option opt : options) {
                sb.append("<option value=\"").append(opt.id()).append("\"");
                if (opt.id() == selectedId) {
                    sb.append(" selected");
                }
                sb.append(">").append(escapeHtml(opt.name())).append("</option>");
            }
        }
    }

    private static String summarizeRedirectUri(String redirectUri) {
        try {
            URI uri = URI.create(redirectUri);
            if (uri.getHost() != null) {
                return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                        + (uri.getPath() != null ? uri.getPath() : "");
            }
            return uri.getScheme() + "://...";
        } catch (Exception e) {
            return redirectUri;
        }
    }

    /**
     * Mask email addresses when displayed in UI labels to avoid surfacing full PII directly.
     */
    public static String maskIdentity(String identity) {
        if (identity == null || identity.isBlank()) {
            return "";
        }
        int at = identity.indexOf('@');
        if (at > 1) {
            String local = identity.substring(0, at);
            String domain = identity.substring(at);
            return local.charAt(0) + "***" + (local.length() > 2 ? local.charAt(local.length() - 1) : "") + domain;
        }
        return identity;
    }

    public static String escapeHtml(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&#39;"); break;
                default: out.append(c); break;
            }
        }
        return out.toString();
    }
}
