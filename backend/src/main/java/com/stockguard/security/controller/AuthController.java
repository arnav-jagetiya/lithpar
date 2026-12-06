package com.stockguard.security.controller;

import com.stockguard.audit.service.AuditLogService;
import com.stockguard.security.config.SecurityProperties;
import com.stockguard.security.dto.*;
import com.stockguard.security.exception.*;
import com.stockguard.security.model.LoginCommand;
import com.stockguard.security.model.LoginResult;
import com.stockguard.security.model.RefreshResult;
import com.stockguard.security.model.StockGuardPrincipal;
import com.stockguard.security.service.AuthenticationService;
import com.stockguard.security.service.TenantMembershipValidator;
import com.stockguard.security.service.UserContextQueryService;
import com.stockguard.security.util.RefreshTokenCookieHelper;
import com.stockguard.shared.openapi.StockGuardOpenApiConfig.MessageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * REST controller exposing owner-approved authentication lifecycle endpoints per ADR-010.
 */
@RestController
@RequestMapping("/api/auth")
@Profile("!test")
@Tag(name = "Authentication", description = "Session lifecycle, registration, public demo login, and organization context switching")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private static final Logger securityAuditLog = LoggerFactory.getLogger("com.stockguard.security.audit");

    private final AuthenticationService authenticationService;
    private final UserContextQueryService userContextQueryService;
    private final RefreshTokenCookieHelper cookieHelper;
    private final AuditLogService auditLogService;
    private final TenantMembershipValidator membershipValidator;

    @Autowired(required = false)
    private SecurityProperties securityProperties;

    @Autowired(required = false)
    private com.stockguard.demo.config.DemoProperties demoProperties;

    @Autowired(required = false)
    private Environment environment;

    @Autowired
    public AuthController(
            AuthenticationService authenticationService,
            UserContextQueryService userContextQueryService,
            RefreshTokenCookieHelper cookieHelper,
            AuditLogService auditLogService,
            TenantMembershipValidator membershipValidator
    ) {
        this.authenticationService = authenticationService;
        this.userContextQueryService = userContextQueryService;
        this.cookieHelper = cookieHelper;
        this.auditLogService = auditLogService;
        this.membershipValidator = membershipValidator;
    }

    public AuthController(
            AuthenticationService authenticationService,
            UserContextQueryService userContextQueryService,
            RefreshTokenCookieHelper cookieHelper
    ) {
        this(authenticationService, userContextQueryService, cookieHelper, null, null);
    }

    /**
     * Authenticates user credentials, sets the opaque refresh token in an HttpOnly cookie,
     * and returns the access JWT.
     */
    @PostMapping("/login")
    @Operation(summary = "Authenticate user credentials", responses = {
            @ApiResponse(responseCode = "200", description = "Authenticated session and access JWT returned",
                    content = @Content(schema = @Schema(implementation = AuthTokenResponse.class)))
    })
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest
    ) {
        String clientIp = servletRequest.getRemoteAddr();
        String userAgent = servletRequest.getHeader(HttpHeaders.USER_AGENT);

        LoginResult result;
        try {
            result = authenticationService.login(
                    new LoginCommand(request.email(), request.password(), clientIp, userAgent)
            );
        } catch (AuthenticationFailedException ex) {
            securityAuditLog.warn("Authentication failed for email: {} from IP: {} - reason: {}",
                    request.email(), clientIp, ex.getMessage());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", ex.getMessage()));
        }

        List<OrganizationSummaryDto> organizations =
                userContextQueryService.getUserAvailableOrganizations(result.userId());

        if (organizations.isEmpty()) {
            // Revoke the newly created session and reject login if user has no active memberships
            authenticationService.revokeSession(result.sessionId(), "NO_ACTIVE_MEMBERSHIPS");
            ResponseCookie clearCookie = cookieHelper.buildClearRefreshCookie();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                    .body(Map.of("error", "Forbidden", "message", "No active organization memberships found for this account"));
        }

        ResponseCookie refreshCookie = cookieHelper.buildRefreshCookie(result.rawRefreshToken());

        UserSummaryDto userSummary = new UserSummaryDto(
                result.userId(),
                result.email(),
                deriveFullName(result.email()),
                true
        );

        AuthTokenResponse responseBody = new AuthTokenResponse(
                result.accessToken(),
                result.tokenType(),
                result.expiresInSeconds(),
                userSummary,
                organizations
        );

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookie.toString())
                .body(responseBody);
    }

    /**
     * Self-service organization registration endpoint (Option A — Organization Registration).
     * Creates new user, primary organization, ADMIN membership, session, and returns auth response.
     */
    @PostMapping("/register")
    @Operation(summary = "Self-service organization and admin registration", responses = {
            @ApiResponse(responseCode = "201", description = "Organization, initial admin user, and session created",
                    content = @Content(schema = @Schema(implementation = AuthTokenResponse.class)))
    })
    public ResponseEntity<?> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest servletRequest
    ) {
        if (securityProperties != null && securityProperties.getRegistration() != null && !securityProperties.getRegistration().isEnabled()) {
            securityAuditLog.warn("Registration rejected: public organization registration is disabled in this environment (IP: {})", servletRequest.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden", "message", "Public organization registration is disabled in this environment."));
        }

        String clientIp = servletRequest.getRemoteAddr();
        String userAgent = servletRequest.getHeader(HttpHeaders.USER_AGENT);

        LoginResult result = authenticationService.register(
                new com.stockguard.security.model.RegisterCommand(
                        request.fullName(),
                        request.email(),
                        request.password(),
                        request.organizationName(),
                        clientIp,
                        userAgent
                )
        );

        List<OrganizationSummaryDto> organizations =
                userContextQueryService.getUserAvailableOrganizations(result.userId());

        ResponseCookie refreshCookie = cookieHelper.buildRefreshCookie(result.rawRefreshToken());

        UserSummaryDto userSummary = new UserSummaryDto(
                result.userId(),
                result.email(),
                request.fullName().trim(),
                true
        );

        AuthTokenResponse responseBody = new AuthTokenResponse(
                result.accessToken(),
                result.tokenType(),
                result.expiresInSeconds(),
                userSummary,
                organizations
        );

        securityAuditLog.info("New organization account registered for email: {} with organization: {} from IP: {}",
                request.email(), request.organizationName(), clientIp);

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, refreshCookie.toString())
                .body(responseBody);
    }

    /**
     * Authenticates a public demo visitor without credentials, returning an access token
     * and setting an HttpOnly refresh cookie.
     * Guarded by public-demo.enabled property and rate-limited.
     */
    @PostMapping("/demo-login")
    @Operation(summary = "Authenticate read-only public demo visitor", responses = {
            @ApiResponse(responseCode = "200", description = "Read-only demo session issued",
                    content = @Content(schema = @Schema(implementation = AuthTokenResponse.class)))
    })
    public ResponseEntity<?> demoLogin(HttpServletRequest servletRequest) {
        if (securityProperties == null || securityProperties.getPublicDemo() == null || !securityProperties.getPublicDemo().isEnabled()) {
            securityAuditLog.warn("Demo login rejected: public demo is disabled (IP: {})", servletRequest.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden", "message", "Public demo access is disabled."));
        }

        String clientIp = servletRequest.getRemoteAddr();
        String userAgent = servletRequest.getHeader(HttpHeaders.USER_AGENT);

        LoginResult result;
        try {
            result = authenticationService.loginDemoVisitor(clientIp, userAgent);
        } catch (AccessDeniedException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden", "message", ex.getMessage()));
        } catch (AuthenticationFailedException ex) {
            log.error("Demo visitor login failed: {}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Service Unavailable", "message", "Demo visitor account is currently unavailable."));
        }

        List<OrganizationSummaryDto> organizations =
                userContextQueryService.getUserAvailableOrganizations(result.userId());

        if (organizations.isEmpty()) {
            authenticationService.revokeSession(result.sessionId(), "NO_ACTIVE_MEMBERSHIPS");
            ResponseCookie clearCookie = cookieHelper.buildClearRefreshCookie();
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                    .body(Map.of("error", "Forbidden", "message", "No active organization memberships found for demo visitor"));
        }

        ResponseCookie refreshCookie = cookieHelper.buildRefreshCookie(result.rawRefreshToken());

        String fullName = securityProperties.getPublicDemo().getDemoUserFullName();
        if (fullName == null || fullName.isBlank()) {
            fullName = "Demo Visitor";
        }

        UserSummaryDto userSummary = new UserSummaryDto(
                result.userId(),
                result.email(),
                fullName,
                true
        );

        AuthTokenResponse responseBody = new AuthTokenResponse(
                result.accessToken(),
                result.tokenType(),
                result.expiresInSeconds(),
                userSummary,
                organizations
        );

        securityAuditLog.info("Public demo session established for visitor from IP: {}", clientIp);

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookie.toString())
                .body(responseBody);
    }

    /**
     * Rotates a single-use opaque refresh token read from the HttpOnly cookie.
     */
    @PostMapping("/refresh")
    @Operation(summary = "Rotate single-use refresh cookie and issue new access JWT", responses = {
            @ApiResponse(responseCode = "200", description = "Rotated refresh cookie and new access JWT issued",
                    content = @Content(schema = @Schema(implementation = AuthTokenResponse.class)))
    })
    public ResponseEntity<?> refresh(HttpServletRequest servletRequest) {
        Optional<String> rawTokenOpt = cookieHelper.extractRefreshToken(servletRequest);
        if (rawTokenOpt.isEmpty()) {
            securityAuditLog.warn("Refresh failed: missing or empty cookie from IP: {}", servletRequest.getRemoteAddr());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", "Refresh token cookie is missing or empty"));
        }

        String rawToken = rawTokenOpt.get();
        RefreshResult result;
        try {
            result = authenticationService.refresh(rawToken);
        } catch (TokenReuseException ex) {
            securityAuditLog.warn("Refresh token replay detected from IP: {}", servletRequest.getRemoteAddr());
            log.warn("Refresh token replay detected: {}", ex.getMessage());
            ResponseCookie clearCookie = cookieHelper.buildClearRefreshCookie();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                    .body(Map.of("error", "Unauthorized", "message", "Refresh token replay detected. Session family has been revoked."));
        } catch (SessionRevokedException | SessionExpiredException | TokenExpiredException | InvalidTokenException | AuthenticationFailedException ex) {
            securityAuditLog.warn("Refresh failed from IP: {} - reason: {}", servletRequest.getRemoteAddr(), ex.getMessage());
            log.warn("Refresh failed: {}", ex.getMessage());
            ResponseCookie clearCookie = cookieHelper.buildClearRefreshCookie();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                    .body(Map.of("error", "Unauthorized", "message", ex.getMessage()));
        }

        ResponseCookie newRefreshCookie = cookieHelper.buildRefreshCookie(result.rawRefreshToken());

        List<OrganizationSummaryDto> organizations =
                userContextQueryService.getUserAvailableOrganizations(result.userId());

        UserSummaryDto userSummary = new UserSummaryDto(
                result.userId(),
                result.email(),
                deriveFullName(result.email()),
                true
        );

        AuthTokenResponse responseBody = new AuthTokenResponse(
                result.accessToken(),
                result.tokenType(),
                result.expiresInSeconds(),
                userSummary,
                organizations
        );

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, newRefreshCookie.toString())
                .body(responseBody);
    }

    /**
     * Terminates an active session and clears the refresh cookie.
     */
    @PostMapping("/logout")
    @Operation(summary = "Revoke active session and clear refresh cookie", responses = {
            @ApiResponse(responseCode = "200", description = "Session revoked and refresh cookie cleared",
                    content = @Content(schema = @Schema(implementation = MessageResponse.class)))
    })
    public ResponseEntity<?> logout(
            HttpServletRequest servletRequest,
            @AuthenticationPrincipal StockGuardPrincipal principal
    ) {
        // Attempt revocation by cookie token first
        Optional<String> rawTokenOpt = cookieHelper.extractRefreshToken(servletRequest);
        rawTokenOpt.ifPresent(authenticationService::logout);

        // Also revoke session if principal is authenticated
        if (principal != null) {
            authenticationService.revokeSession(principal.sessionId(), "LOGOUT");

            String orgHeader = servletRequest.getHeader("X-Organization-Id");
            if (orgHeader != null && !orgHeader.isBlank()) {
                try {
                    UUID orgId = UUID.fromString(orgHeader.trim());
                    if (membershipValidator != null && auditLogService != null) {
                        var membershipOpt = membershipValidator.validateMembership(principal.userId(), orgId);
                        if (membershipOpt.isPresent() && membershipOpt.get().active()) {
                            auditLogService.logSessionRevoked(orgId, principal.userId(), principal.sessionId(), "LOGOUT");
                        }
                    }
                } catch (Exception e) {
                    log.warn("Failed to audit session revocation for user {}: {}", principal.userId(), e.getMessage());
                }
            }
        }

        ResponseCookie clearCookie = cookieHelper.buildClearRefreshCookie();

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                .body(Map.of("message", "Successfully logged out"));
    }

    /**
     * Returns the current authenticated user's profile and active organization memberships.
     */
    @GetMapping("/me")
    @Operation(summary = "Get current authenticated user and organization memberships", responses = {
            @ApiResponse(responseCode = "200", description = "Current authenticated user profile",
                    content = @Content(schema = @Schema(implementation = UserMeResponse.class)))
    })
    public ResponseEntity<?> getCurrentUser(@AuthenticationPrincipal StockGuardPrincipal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", "User not authenticated"));
        }

        try {
            UserMeResponse response = userContextQueryService.getUserMe(principal.userId());
            return ResponseEntity.ok(response);
        } catch (AuthenticationFailedException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", ex.getMessage()));
        }
    }

    /**
     * Switches the active organization context for the client tab.
     */
    @PostMapping("/switch-org")
    @Operation(summary = "Switch active tenant organization context", responses = {
            @ApiResponse(responseCode = "200", description = "Active organization role, settings, and permissions returned",
                    content = @Content(schema = @Schema(implementation = SwitchOrgResponse.class)))
    })
    public ResponseEntity<?> switchOrganization(
            @AuthenticationPrincipal StockGuardPrincipal principal,
            @Valid @RequestBody SwitchOrgRequest request
    ) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", "User not authenticated"));
        }

        try {
            SwitchOrgResponse response = userContextQueryService.switchOrganization(
                    principal.userId(),
                    request.targetOrganizationId()
            );
            return ResponseEntity.ok(response);
        } catch (AccessDeniedException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("error", "Forbidden", "message", ex.getMessage()));
        } catch (AuthenticationFailedException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Unauthorized", "message", ex.getMessage()));
        }
    }

    public void setSecurityProperties(SecurityProperties securityProperties) {
        this.securityProperties = securityProperties;
    }

    public void setDemoProperties(com.stockguard.demo.config.DemoProperties demoProperties) {
        this.demoProperties = demoProperties;
    }

    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    private String deriveFullName(String email) {
        if (email == null || !email.contains("@")) {
            return email;
        }
        String local = email.substring(0, email.indexOf('@')).replace('.', ' ').replace('_', ' ');
        return Character.toUpperCase(local.charAt(0)) + local.substring(1);
    }
}
