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

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Level;

import org.adempiere.util.ServerContext;
import org.compiere.model.I_AD_Preference;
import org.compiere.model.MClient;
import org.compiere.model.MOrg;
import org.compiere.model.MOrgInfo;
import org.compiere.model.MPreference;
import org.compiere.model.MRole;
import org.compiere.model.MSysConfig;
import org.compiere.model.MTable;
import org.compiere.model.MUser;
import org.compiere.model.Query;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.KeyNamePair;
import org.compiere.util.Language;
import org.compiere.util.Login;
import org.compiere.util.Util;

/**
 * Resolves and validates iDempiere Tenant, Role, Organization, Warehouse, and Language options
 * for the OAuth Context & Consent screen, enforcing {@code idempiere-rest}'s
 * {@link #ROLE_TYPES_WEBSERVICE} policy.
 */
public class IdempiereContextResolver {

    /** Default allowed role types for MCP OAuth (Normal/NULL, Web Service, System Support). */
    public static final String DEFAULT_ROLE_TYPES = "NULL,WS,SS";

    public static String getAllowedRoleTypes() {
        return org.idempiere.mcp.server.config.McpConfig.get("MCP_ALLOWED_ROLE_TYPES", DEFAULT_ROLE_TYPES);
    }

    private static final CLogger log = CLogger.getCLogger(IdempiereContextResolver.class);

    public record Option(int id, String name) {
    }

    public record StringOption(String code, String name) {
    }

    public record ValidatedContext(
            String userName,
            int clientId,
            int userId,
            int roleId,
            int orgId,
            int warehouseId,
            String language) {
    }

    /**
     * Resolve a tenant {@code AD_Client_ID} by login prefix, or {@code -1} if not found.
     */
    public static int resolveTenantClientId(String tenantPrefix) {
        if (Util.isEmpty(tenantPrefix, true)) {
            return -1;
        }
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            MClient client = MClient.getByLoginPrefix(tenantPrefix.trim());
            return (client != null && client.isActive()) ? client.getAD_Client_ID() : -1;
        } finally {
            restoreContext(prev);
        }
    }

    /**
     * Authenticate username + password against iDempiere using {@link #ROLE_TYPES_WEBSERVICE}.
     * Returns the list of accessible clients (empty if invalid credentials or no WS-eligible roles).
     */
    public static List<Option> authenticatePassword(String userName, String password, int scopedClientId) {
        if (Util.isEmpty(userName, true) || Util.isEmpty(password, false)) {
            return List.of();
        }
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Login login = new Login(ctx);
            KeyNamePair[] clients = login.getClients(userName.trim(), password, getAllowedRoleTypes());
            if (clients == null || clients.length == 0) {
                return List.of();
            }
            List<Option> result = new ArrayList<>();
            for (KeyNamePair knp : clients) {
                if (scopedClientId >= 0 && knp.getKey() != scopedClientId) {
                    continue;
                }
                result.add(new Option(knp.getKey(), knp.getName()));
            }
            return result;
        } finally {
            restoreContext(prev);
        }
    }

    /**
     * List accessible clients for an already-authenticated user (OIDC SSO or password),
     * filtered to active tenants where the user has at least one active Web Service / empty RoleType role.
     */
    public static List<Option> getClientsForUser(String userName, int scopedClientId) {
        if (Util.isEmpty(userName, true)) {
            return List.of();
        }
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            boolean useEmail = MSysConfig.getBooleanValue(MSysConfig.USE_EMAIL_FOR_LOGIN, false);
            String userExpr = useEmail ? "u.EMail" : "COALESCE(u.LDAPUser,u.Name)";
            String whereRoleType = MRole.getWhereRoleType(getAllowedRoleTypes(), "r");
            StringBuilder sql = new StringBuilder();
            sql.append("SELECT DISTINCT c.AD_Client_ID, c.Name ")
               .append("FROM AD_Client c ")
               .append("INNER JOIN AD_Role r ON (r.AD_Client_ID=c.AD_Client_ID AND r.IsActive='Y' AND r.IsMasterRole='N'");
            if (!Util.isEmpty(whereRoleType, true)) {
                sql.append(" AND ").append(whereRoleType);
            }
            sql.append(") ")
               .append("INNER JOIN AD_User_Roles ur ON (ur.AD_Role_ID=r.AD_Role_ID AND ur.IsActive='Y') ")
               .append("INNER JOIN AD_User u ON (u.AD_User_ID=ur.AD_User_ID AND u.IsActive='Y' AND u.IsLocked='N') ")
               .append("WHERE c.IsActive='Y' AND ").append(userExpr).append("=? ")
               .append("AND EXISTS (SELECT 1 FROM AD_Client uc WHERE u.AD_Client_ID=uc.AD_Client_ID AND uc.IsActive='Y') ");
            if (scopedClientId >= 0) {
                sql.append("AND c.AD_Client_ID=? ");
            }
            sql.append("ORDER BY c.Name");

            List<Option> clients = new ArrayList<>();
            try (PreparedStatement pstmt = DB.prepareStatement(sql.toString(), null)) {
                pstmt.setString(1, userName.trim());
                if (scopedClientId >= 0) {
                    pstmt.setInt(2, scopedClientId);
                }
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        clients.add(new Option(rs.getInt(1), rs.getString(2)));
                    }
                }
            } catch (Exception e) {
                log.log(Level.WARNING, "Failed to query accessible clients", e);
            }
            return clients;
        } finally {
            restoreContext(prev);
        }
    }

    public static List<Option> getRoles(String userName, int clientId, int scopedClientId) {
        if (scopedClientId >= 0 && clientId != scopedClientId) {
            return List.of();
        }
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            MClient client = MClient.get(ctx, clientId);
            if (client == null || !client.isActive()) {
                return List.of();
            }
            Login login = new Login(ctx);
            KeyNamePair[] roles = login.getRoles(userName, new KeyNamePair(client.getAD_Client_ID(), client.getName()),
                    getAllowedRoleTypes());
            List<Option> result = new ArrayList<>();
            if (roles != null) {
                for (KeyNamePair r : roles) {
                    result.add(new Option(r.getKey(), r.getName()));
                }
            }
            return result;
        } finally {
            restoreContext(prev);
        }
    }

    public static List<Option> getOrganizations(String userName, int clientId, int roleId, int scopedClientId) {
        if (scopedClientId >= 0 && clientId != scopedClientId) {
            return List.of();
        }
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            if (!isRoleAllowed(ctx, userName, clientId, roleId)) {
                return List.of();
            }
            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            MUser user = MUser.get(ctx, userName);
            if (user == null || !user.isActive() || user.isLocked()) {
                return List.of();
            }
            Env.setContext(ctx, Env.AD_USER_ID, user.getAD_User_ID());
            MRole role = MRole.get(ctx, roleId);
            if (role == null || !role.isActive()) {
                return List.of();
            }
            Login login = new Login(ctx);
            KeyNamePair[] orgs = login.getOrgs(new KeyNamePair(role.getAD_Role_ID(), role.getName()));
            List<Option> result = new ArrayList<>();
            if (orgs != null) {
                for (KeyNamePair o : orgs) {
                    result.add(new Option(o.getKey(), o.getName()));
                }
            }
            return result;
        } finally {
            restoreContext(prev);
        }
    }

    public static List<Option> getWarehouses(String userName, int clientId, int roleId, int orgId, int scopedClientId) {
        if (scopedClientId >= 0 && clientId != scopedClientId) {
            return List.of();
        }
        if (orgId <= 0) {
            return List.of();
        }
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            if (!isRoleAllowed(ctx, userName, clientId, roleId)) {
                return List.of();
            }
            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            MUser user = MUser.get(ctx, userName);
            if (user == null || !user.isActive() || user.isLocked()) {
                return List.of();
            }
            Env.setContext(ctx, Env.AD_USER_ID, user.getAD_User_ID());
            MRole role = MRole.get(ctx, roleId);
            if (role == null || !role.isActive()) {
                return List.of();
            }
            Env.setContext(ctx, Env.AD_ROLE_ID, roleId);
            Login login = new Login(ctx);
            if (!isOrgAllowed(login, role, orgId)) {
                return List.of();
            }
            MOrg org = MOrg.get(orgId);
            if (org == null) {
                return List.of();
            }
            KeyNamePair[] warehouses = login.getWarehouses(new KeyNamePair(org.getAD_Org_ID(), org.getName()));
            List<Option> result = new ArrayList<>();
            if (warehouses != null) {
                for (KeyNamePair wh : warehouses) {
                    result.add(new Option(wh.getKey(), wh.getName()));
                }
            }
            return result;
        } finally {
            restoreContext(prev);
        }
    }

    public static int getDefaultWarehouseId(int orgId) {
        if (orgId <= 0) {
            return 0;
        }
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            MOrgInfo info = MOrgInfo.get(orgId);
            return info != null ? Math.max(0, info.getM_Warehouse_ID()) : 0;
        } finally {
            restoreContext(prev);
        }
    }

    public static List<StringOption> getLoginLanguages() {
        Properties prev = ServerContext.getCurrentInstance();
        ServerContext.setCurrentInstance(new Properties());
        try {
            List<StringOption> result = new ArrayList<>();
            ArrayList<String> langs = Env.getLoginLanguages();
            if (langs != null) {
                for (String code : langs) {
                    Language l = Language.getLanguage(code);
                    String display = (l != null && !Util.isEmpty(l.getName(), true)) ? l.getName() : code;
                    result.add(new StringOption(code, display));
                }
            }
            if (result.isEmpty()) {
                result.add(new StringOption(Language.getBaseAD_Language(), Language.getBaseAD_Language()));
            }
            return result;
        } finally {
            restoreContext(prev);
        }
    }

    public static String resolveDefaultLanguage(String userName, int clientId, String oidcLocale) {
        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            ArrayList<String> loginLanguages = Env.getLoginLanguages();

            if (!Util.isEmpty(oidcLocale, true) && loginLanguages != null) {
                Locale locale = Locale.forLanguageTag(oidcLocale.trim().replace('_', '-'));
                if (!Util.isEmpty(locale.getLanguage(), true)) {
                    String candidate = locale.getLanguage()
                            + (!Util.isEmpty(locale.getCountry(), true) ? "_" + locale.getCountry() : "");
                    Language lang = Language.getLanguage(candidate);
                    if (lang != null && loginLanguages.contains(lang.getAD_Language())) {
                        return lang.getAD_Language();
                    }
                    lang = Language.getLanguage(locale.getLanguage());
                    if (lang != null && loginLanguages.contains(lang.getAD_Language())) {
                        return lang.getAD_Language();
                    }
                }
            }

            MUser user = MUser.get(ctx, userName);
            if (user != null) {
                Query query = new Query(ctx, MTable.get(ctx, I_AD_Preference.Table_ID),
                        "Attribute=? AND AD_User_ID=? AND PreferenceFor='W'", null);
                MPreference pref = query.setOnlyActiveRecords(true)
                        .setParameters("Language", user.getAD_User_ID())
                        .first();
                if (pref != null && !Util.isEmpty(pref.getValue(), true)) {
                    return Language.getAD_Language(pref.getValue());
                }
            }

            MClient client = MClient.get(ctx, clientId);
            if (client != null && !Util.isEmpty(client.getAD_Language(), true)) {
                return client.getAD_Language();
            }
            return Language.getBaseAD_Language();
        } finally {
            restoreContext(prev);
        }
    }

    /**
     * Strictly validate user-submitted Tenant/Role/Org/Warehouse/Language selection server-side.
     */
    public static ValidatedContext validateSelection(String userName, int scopedClientId,
            int clientId, int roleId, int orgId, int warehouseId, String language) {
        if (Util.isEmpty(userName, true)) {
            throw new SecurityException("Not authenticated");
        }
        if (scopedClientId >= 0 && clientId != scopedClientId) {
            throw new SecurityException("Selected tenant does not match scoped tenant");
        }

        Properties prev = ServerContext.getCurrentInstance();
        Properties ctx = new Properties();
        ServerContext.setCurrentInstance(ctx);
        try {
            // Verify tenant is accessible to user
            boolean clientAllowed = getClientsForUser(userName, scopedClientId).stream()
                    .anyMatch(c -> c.id() == clientId);
            if (!clientAllowed) {
                throw new SecurityException("Unauthorized tenant selection");
            }

            MClient client = MClient.get(ctx, clientId);
            if (client == null || !client.isActive()) {
                throw new SecurityException("Invalid or inactive tenant");
            }

            Env.setContext(ctx, Env.AD_CLIENT_ID, clientId);
            MUser user = MUser.get(ctx, userName);
            if (user == null || !user.isActive() || user.isLocked()) {
                throw new SecurityException("Invalid, inactive, or locked user");
            }
            Env.setContext(ctx, Env.AD_USER_ID, user.getAD_User_ID());

            if (!isRoleAllowed(ctx, userName, clientId, roleId)) {
                throw new SecurityException("Unauthorized role selection");
            }
            MRole role = MRole.get(ctx, roleId);
            if (role == null || !role.isActive()) {
                throw new SecurityException("Invalid or inactive role");
            }
            Env.setContext(ctx, Env.AD_ROLE_ID, roleId);

            Login login = new Login(ctx);
            if (!isOrgAllowed(login, role, orgId)) {
                throw new SecurityException("Unauthorized organization selection");
            }
            Env.setContext(ctx, Env.AD_ORG_ID, orgId);

            int validatedWarehouseId = 0;
            if (orgId > 0 && warehouseId > 0) {
                MOrg org = MOrg.get(orgId);
                if (org == null) {
                    throw new SecurityException("Invalid organization");
                }
                KeyNamePair[] warehouses = login.getWarehouses(new KeyNamePair(org.getAD_Org_ID(), org.getName()));
                boolean whAllowed = false;
                if (warehouses != null) {
                    for (KeyNamePair wh : warehouses) {
                        if (wh.getKey() == warehouseId) {
                            whAllowed = true;
                            break;
                        }
                    }
                }
                if (!whAllowed) {
                    throw new SecurityException("Unauthorized warehouse selection");
                }
                validatedWarehouseId = warehouseId;
                Env.setContext(ctx, Env.M_WAREHOUSE_ID, validatedWarehouseId);
            }

            String validatedLanguage = resolveDefaultLanguage(userName, clientId, null);
            if (!Util.isEmpty(language, true)) {
                ArrayList<String> allowedLangs = Env.getLoginLanguages();
                if (allowedLangs != null && allowedLangs.contains(language.trim())) {
                    validatedLanguage = language.trim();
                }
            }

            String errorMsg = login.validateLogin(new KeyNamePair(orgId, ""));
            if (!Util.isEmpty(errorMsg, true)) {
                throw new SecurityException(errorMsg);
            }

            return new ValidatedContext(userName, clientId, user.getAD_User_ID(), roleId, orgId,
                    validatedWarehouseId, validatedLanguage);
        } finally {
            restoreContext(prev);
        }
    }

    static boolean isRoleAllowed(Properties ctx, String userName, int clientId, int roleId) {
        MClient client = MClient.get(ctx, clientId);
        if (client == null || !client.isActive()) {
            return false;
        }
        Login login = new Login(ctx);
        KeyNamePair[] roles = login.getRoles(userName, new KeyNamePair(client.getAD_Client_ID(), client.getName()),
                getAllowedRoleTypes());
        if (roles == null) {
            return false;
        }
        for (KeyNamePair r : roles) {
            if (r.getKey() == roleId) {
                return true;
            }
        }
        return false;
    }

    private static boolean isOrgAllowed(Login login, MRole role, int orgId) {
        KeyNamePair[] orgs = login.getOrgs(new KeyNamePair(role.getAD_Role_ID(), role.getName()));
        if (orgs == null) {
            return false;
        }
        for (KeyNamePair o : orgs) {
            if (o.getKey() == orgId) {
                return true;
            }
        }
        return false;
    }

    private static void restoreContext(Properties prev) {
        if (prev != null) {
            ServerContext.setCurrentInstance(prev);
        } else {
            ServerContext.dispose();
        }
    }
}
