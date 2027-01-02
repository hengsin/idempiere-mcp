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

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.adempiere.base.Service;
import org.idempiere.distributed.ICacheService;
import org.idempiere.mcp.server.config.McpConfig;

import com.google.gson.Gson;

/**
 * Cluster-safe ephemeral store for OAuth 2.1 authorization codes, pending browser login/OIDC flows,
 * and sliding-window rate limiting. Backed by iDempiere's {@link ICacheService} (Hazelcast in clusters)
 * with a local {@link ConcurrentHashMap} fallback.
 */
public class OAuthStateStore {

    private static final String FLOW_MAP_NAME = "org.idempiere.mcp.oauth.flows";
    private static final String OIDC_STATE_MAP_NAME = "org.idempiere.mcp.oauth.oidcStates";
    private static final String AUTH_CODE_MAP_NAME = "org.idempiere.mcp.oauth.authCodes";
    private static final int MAX_RATE_BUCKETS = 10000;
    private static final long RATE_SWEEP_INTERVAL_SECONDS = 10L;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Gson GSON = new Gson();

    private static final Map<String, String> FALLBACK_FLOWS = new ConcurrentHashMap<>();
    private static final Map<String, String> FALLBACK_OIDC_STATES = new ConcurrentHashMap<>();
    private static final Map<String, String> FALLBACK_AUTH_CODES = new ConcurrentHashMap<>();
    private static final Map<String, RateBucket> RATE_BUCKETS = new ConcurrentHashMap<>();
    private static final AtomicInteger WRITE_COUNTER = new AtomicInteger(0);
    private static final AtomicLong LAST_RATE_SWEEP_EPOCH_SEC = new AtomicLong(0L);

    public static final class PendingAuthFlow implements Serializable {
        private static final long serialVersionUID = 1L;

        public String flowId;
        public long expiresAtEpochSec;

        // MCP OAuth 2.1 parameters
        public String clientId;
        public String clientName;
        public String redirectUri;
        public String state;
        public String codeChallenge;
        public String resource;
        public String scope;
        public String tenantPrefix;

        // CSRF and browser binding
        public String csrfToken;
        public String browserCookieHash;

        // Active OIDC leg
        public String oidcState;
        public String oidcNonce;
        public String oidcCodeVerifier;
        public String providerUU;
        public int providerClientId = -1;

        // Post-authentication state
        public String authenticatedUserName;
        public String authMethod; // "OIDC" or "PASSWORD"
        public int scopedClientId = -1;
        public String oidcLocale;

        public boolean isExpired() {
            return Instant.now().getEpochSecond() >= expiresAtEpochSec;
        }
    }

    public static final class AuthorizationCodeRecord implements Serializable {
        private static final long serialVersionUID = 1L;

        public String code;
        public long expiresAtEpochSec;
        public String clientId;
        public String redirectUri;
        public String codeChallenge;
        public String resource;

        public String userName;
        public int adClientId;
        public int adUserId;
        public int adRoleId;
        public int adOrgId;
        public int mWarehouseId;
        public String adLanguage;

        public boolean isExpired() {
            return Instant.now().getEpochSecond() >= expiresAtEpochSec;
        }
    }

    private static final class RateBucket {
        final long expiresAtEpochSec;
        final AtomicInteger count = new AtomicInteger(0);

        RateBucket(long expiresAtEpochSec) {
            this.expiresAtEpochSec = expiresAtEpochSec;
        }
    }

    private static Map<String, String> flowMap() {
        try {
            ICacheService cache = Service.locator().locate(ICacheService.class).getService();
            if (cache != null) {
                return cache.getMap(FLOW_MAP_NAME);
            }
        } catch (Throwable ignored) {
            // Standalone unit test or OSGi not started
        }
        return FALLBACK_FLOWS;
    }

    private static Map<String, String> oidcStateMap() {
        try {
            ICacheService cache = Service.locator().locate(ICacheService.class).getService();
            if (cache != null) {
                return cache.getMap(OIDC_STATE_MAP_NAME);
            }
        } catch (Throwable ignored) {
        }
        return FALLBACK_OIDC_STATES;
    }

    private static Map<String, String> authCodeMap() {
        try {
            ICacheService cache = Service.locator().locate(ICacheService.class).getService();
            if (cache != null) {
                return cache.getMap(AUTH_CODE_MAP_NAME);
            }
        } catch (Throwable ignored) {
        }
        return FALLBACK_AUTH_CODES;
    }

    public static String generateRandomToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return BASE64_URL_ENC.encodeToString(bytes);
    }

    public static String sha256Base64Url(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return BASE64_URL_ENC.encodeToString(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    public static void saveFlow(PendingAuthFlow flow) {
        if (flow.expiresAtEpochSec <= 0) {
            flow.expiresAtEpochSec = Instant.now().getEpochSecond() + McpConfig.getFlowTtlSeconds();
        }
        flowMap().put(flow.flowId, GSON.toJson(flow));
        if (flow.oidcState != null) {
            oidcStateMap().put(flow.oidcState, flow.flowId);
        }
        maybeSweep();
    }

    public static PendingAuthFlow getFlow(String flowId) {
        if (flowId == null || flowId.isBlank()) {
            return null;
        }
        String raw = flowMap().get(flowId);
        if (raw == null) {
            return null;
        }
        PendingAuthFlow flow;
        try {
            flow = GSON.fromJson(raw, PendingAuthFlow.class);
        } catch (Exception e) {
            flowMap().remove(flowId);
            return null;
        }
        if (flow == null || flow.isExpired()) {
            removeFlow(flow);
            flowMap().remove(flowId);
            return null;
        }
        return flow;
    }

    /**
     * Look up a pending flow by its OIDC state without consuming the state entry.
     */
    public static PendingAuthFlow peekOidcState(String oidcState) {
        if (oidcState == null || oidcState.isBlank()) {
            return null;
        }
        String flowId = oidcStateMap().get(oidcState);
        if (flowId == null) {
            return null;
        }
        PendingAuthFlow flow = getFlow(flowId);
        if (flow == null) {
            oidcStateMap().remove(oidcState);
            return null;
        }
        return flow;
    }

    public static void removeOidcState(String oidcState) {
        if (oidcState != null && !oidcState.isBlank()) {
            oidcStateMap().remove(oidcState);
        }
    }

    public static PendingAuthFlow consumeOidcState(String oidcState) {
        if (oidcState == null || oidcState.isBlank()) {
            return null;
        }
        String flowId = oidcStateMap().remove(oidcState);
        if (flowId == null) {
            return null;
        }
        PendingAuthFlow flow = getFlow(flowId);
        if (flow != null) {
            flow.oidcState = null;
        }
        return flow;
    }

    public static void removeFlow(PendingAuthFlow flow) {
        if (flow == null) {
            return;
        }
        if (flow.flowId != null) {
            flowMap().remove(flow.flowId);
        }
        if (flow.oidcState != null) {
            oidcStateMap().remove(flow.oidcState);
        }
    }

    public static String createAuthorizationCode(AuthorizationCodeRecord record) {
        String code = generateRandomToken(32);
        record.code = code;
        record.expiresAtEpochSec = Instant.now().getEpochSecond() + McpConfig.getAuthCodeTtlSeconds();
        authCodeMap().put(code, GSON.toJson(record));
        maybeSweep();
        return code;
    }

    /**
     * Atomically consume a single-use authorization code. Returns null if missing or expired.
     */
    public static AuthorizationCodeRecord consumeAuthorizationCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String raw = authCodeMap().remove(code);
        if (raw == null) {
            return null;
        }
        try {
            AuthorizationCodeRecord rec = GSON.fromJson(raw, AuthorizationCodeRecord.class);
            if (rec == null || rec.isExpired()) {
                return null;
            }
            return rec;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Per-key fixed-window rate limiter with per-bucket expiration and bounded memory footprint.
     */
    public static boolean allowRequest(String bucketKey, int maxRequestsPerWindow, int windowSeconds) {
        long now = Instant.now().getEpochSecond();
        if (RATE_BUCKETS.size() > MAX_RATE_BUCKETS) {
            long lastSweep = LAST_RATE_SWEEP_EPOCH_SEC.get();
            if (now - lastSweep >= RATE_SWEEP_INTERVAL_SECONDS
                    && LAST_RATE_SWEEP_EPOCH_SEC.compareAndSet(lastSweep, now)) {
                RATE_BUCKETS.entrySet().removeIf(e -> now >= e.getValue().expiresAtEpochSec);
            }
            // If still over cap after sweeping expired buckets, reject unknown keys to bound memory
            if (RATE_BUCKETS.size() > MAX_RATE_BUCKETS && !RATE_BUCKETS.containsKey(bucketKey)) {
                return false;
            }
        }
        RateBucket bucket = RATE_BUCKETS.compute(bucketKey, (k, existing) -> {
            if (existing == null || now >= existing.expiresAtEpochSec) {
                return new RateBucket(now + windowSeconds);
            }
            return existing;
        });
        return bucket.count.incrementAndGet() <= maxRequestsPerWindow;
    }

    private static void maybeSweep() {
        if (WRITE_COUNTER.incrementAndGet() % 64 != 0) {
            return;
        }
        Map<String, String> flows = flowMap();
        flows.entrySet().removeIf(e -> {
            try {
                PendingAuthFlow f = GSON.fromJson(e.getValue(), PendingAuthFlow.class);
                return f == null || f.isExpired();
            } catch (Exception ex) {
                return true;
            }
        });
        Map<String, String> oidcStates = oidcStateMap();
        oidcStates.entrySet().removeIf(e -> e.getValue() == null || !flows.containsKey(e.getValue()));

        Map<String, String> codes = authCodeMap();
        codes.entrySet().removeIf(e -> {
            try {
                AuthorizationCodeRecord r = GSON.fromJson(e.getValue(), AuthorizationCodeRecord.class);
                return r == null || r.isExpired();
            } catch (Exception ex) {
                return true;
            }
        });
    }
}
