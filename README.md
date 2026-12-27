# iDempiere MCP Server
This project implements a stateless [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) server for [iDempiere ERP](https://www.idempiere.org/). It bridges the gap between AI assistants (like Google Antigravity, Anthropic Claude and Opencode) and iDempiere, enabling autonomous interaction with the ERP system to retrieve data, execute processes, and manage records.
# Supported Protocol Versions
- 2025-11-25
- 2026-07-28

# Tools Reference
- See [MCP_TOOLS.md](MCP_TOOLS.md) for the complete reference of all 88 MCP tools categorized by module.

# Dependency
- [iDempiere REST](https://github.com/bxservice/idempiere-rest)

# To Test from Eclipse
- Import idempiere-rest project into your Eclipse workspace.
- Import the org.idempiere.mcp.server project into your Eclipse workspace.
- Create a launch configuration from your existing launch configuration and add both idempiere-rest and org.idempiere.mcp.server project.
- Run the launch configuration.

# Authentication
- **OAuth 2.1 & OIDC SSO (Recommended for MCP clients)**:
  - `idempiere-mcp` includes a built-in OAuth 2.1 Authorization Server (PKCE `S256`, RFC 9728 Protected Resource Metadata, RFC 8414 Authorization Server Metadata, RFC 7591 Dynamic Client Registration, RFC 7009 Token Revocation) and OIDC SSO Broker.
  - To enable OIDC SSO buttons on the MCP login page, configure active `SSO_PrincipalConfig` (`SSO_Provider = OIDC`) records in iDempiere and add `<publicBaseUrl>/mcp/oauth/callback` (e.g., `https://erp.example.com/mcp/oauth/callback`) to your IdP's Allowed Redirect URIs.
  - Tenant-specific `SSO_PrincipalConfig` records (`AD_Client_ID > 0`) are supported via `?tenant=<LoginPrefix>` on the MCP endpoint URL (e.g., `https://erp.example.com/mcp/sso/?tenant=acme`).
  - After authenticating (via OIDC SSO or iDempiere username/password), the user selects their iDempiere Tenant, Role (default `NULL,WS,SS` — Normal, Web Service, and System Support role types), Organization, Warehouse, and Language on an explicit consent page, and receives an iDempiere REST JWT + rotating refresh token.
  - **Coexistence with Legacy Auth**:
    - By default (`MCP_DISABLE_LEGACY_AUTH=false`), `/mcp/` supports OAuth 2.1, static `Authorization: Bearer <Token>` headers, **and** legacy `idempiere_auth_create_token` + `_authorization_bearer` side by side (returning HTTP `401` + `WWW-Authenticate` on unauthenticated protected tool/resource calls or expired Bearer tokens).
    - Use **`/mcp/sso/`** for MCP clients that require HTTP `401` on the initial `initialize` handshake while legacy auth remains enabled on `/mcp/`.
    - Set `MCP_DISABLE_LEGACY_AUTH=true` (in `AD_SysConfig`, env var, or JVM system property) to enforce strict OAuth 2.1 / `Authorization: Bearer` header authentication on `/mcp/` and disable `_authorization_bearer`.
- **Static REST Auth Token**:
  - Create a new Rest Auth Token record. Copy the auto generated Token and use as HTTP Authorization Header (`Bearer <Token>`).
- **Legacy Tool-based Authentication** (when `MCP_DISABLE_LEGACY_AUTH=false`):
  - Use the `idempiere_auth_create_token` tool to create an authentication token and pass it as `params.arguments["_authorization_bearer"]`.

# Testing with https://github.com/modelcontextprotocol/inspector
- npx @modelcontextprotocol/inspector
- use http://localhost:8080/mcp/ for Stremable HTTP Transport Type
- Authentication: Enable Authorization and enter Bearer `<Token>`

# Testing with https://antigravity.google/download
- Edit ~/.gemini/config/mcp_config.json
- Streamable HTTP:
```
"mcpServers": {
  "idempiere-mcp-server": {
    "url": "http://localhost:8080/mcp/",
    "timeout": 30000,
    "trust": true,
    "headers": {
      "Authorization": "Bearer <Token>"
    }
  }
}
```
- Multiple token for different tenant:
```
"mcpServers": {
    "iDempiere-System": {
      "url": "http://localhost:8080/mcp/",
      "timeout": 30000,
      "trust": true,
      "headers": {
        "Authorization": "Bearer <Token for System Tenant>"
      }
    },
    "iDempiere-GardenWorld": {
      "url": "http://localhost:8080/mcp/",
      "timeout": 30000,
      "trust": true,
      "headers": {
        "Authorization": "Bearer <Token for GardenWorld tenant>"
      }
    }
  }
}
```
- Authentication with the create_auth_token tool:
   - Remove the "headers" property
   - Example: authenticate idempiere with GardenAdmin, GardenAdmin, clientId:GardenWorld, organizationId:HQ, roleId:GardenWorld Admin, warehouseId:HQ Warehouse
   - In subsequent request, specify using the return token as HTTP Authorization Bearer Token. This work as all method takes an optional argument `_authorization_bearer` as alternative to HTTP Authorization header.
   - Note that out of the box, you can't authenticate with SuperUser,System, clientId:0, roleId:0 due to the role type of the System Administrator role. You need to change the role type value of System Administrator role to empty or create a new System tenant role for REST API with role type = Web Service.
- Note that the trailing "/" in the URL is significant, "http://localhost:8080/mcp/" work but "http://localhost:8080/mcp" doesn't. For some reason, the servlet container will redirect (HTTP 301) "/mcp" to "/mcp/" and that breaks the initialization flow.

# Demo Video
- Search for Business Partner Contact: https://youtu.be/TyNPor3M_pY
- Run process: https://youtu.be/jFjkPRrlzLU
- Create record with Message window: https://youtu.be/dutEDBLrbNg
- Working with server jobs: https://youtu.be/d5yXvsTKSk4

# Environment Variables & SysConfig
(OAuth settings check `AD_SysConfig` at client 0 first, then environment variables, then JVM system properties.)
- `MCP_DISABLE_LEGACY_AUTH`: Disable legacy unauthenticated `initialize`/`tools/list`/`idempiere_auth_create_token` and `_authorization_bearer` on `/mcp/`, enforcing strict OAuth 2.1 / Bearer header auth. Default: `false`.
- `MCP_PUBLIC_URL`: Optional explicit public origin (e.g., `https://erp.example.com`) used in OAuth metadata and OIDC callback URLs behind reverse proxies. Default: derived from request / forwarded headers.
- `MCP_OAUTH_AUTH_CODE_TTL_SECONDS`: Authorization code lifetime in seconds. Default: `120`.
- `MCP_OAUTH_FLOW_TTL_SECONDS`: Pending browser login/OIDC flow lifetime in seconds. Default: `600`.
- `MCP_ALLOWED_ROLE_TYPES`: Comma-separated `AD_Role.RoleType` values selectable during OAuth login (`NULL` allows empty role type). Default: `NULL,WS,SS`.
- `MCP_OAUTH_ALLOWED_REDIRECT_SCHEMES`: Optional comma-separated allow-list for custom native client URI schemes (in addition to `https` and loopback `http`).
- `MCP_CORS_ORIGIN`: Access-Control-Allow-Origin header value. Default: `*`.
- `MCP_HEARTBEAT_INTERVAL_MS`: Interval in milliseconds to send heartbeat (ping) messages. Default: `15000` (15 seconds).
- `MCP_THREAD_POOL_SIZE`: Size of the thread pool for handling requests. Default: `100`.

# Status
- A proof of concept prototype, use with care.

# Build
- With the following layout:
```
idempiere-workspace/
├── idempiere-rest
└── idempiere
```
- At idempiere-workspace, `git clone https://github.com/hengsin/idempiere-mcp.git`.
- At idempiere-workspace/idempiere-mcp, `mvn verify`.
- Build artifact - idempiere-workspace/idempiere-mcp/target/org.idempiere.mcp.server-1.0.0-SNAPSHOT.jar .
- For testing, install org.idempiere.mcp.server-1.0.0-SNAPSHOT.jar using OSGi console of Felix Web Console (Must have install idempiere-rest before this).
