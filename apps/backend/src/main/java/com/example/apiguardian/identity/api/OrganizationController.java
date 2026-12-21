package com.example.apiguardian.identity.api;

import com.example.apiguardian.identity.application.CurrentActor;
import com.example.apiguardian.identity.application.GuardianUser;
import com.example.apiguardian.identity.application.IdentityService;
import com.example.apiguardian.identity.infrastructure.IdentityStore.MemberRow;
import com.example.apiguardian.organization.infrastructure.OrganizationEntity;
import com.example.apiguardian.shared.error.ForbiddenException;
import com.example.apiguardian.shared.tenant.RequireRole;
import com.example.apiguardian.shared.tenant.Role;
import com.example.apiguardian.shared.tenant.TenantId;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Organizations and their members. Member endpoints act on the organization the request names. */
@RestController
public class OrganizationController {

    public record CreateOrganizationRequest(@NotBlank @Size(max = 200) String name) {
    }

    public record OrganizationResponse(UUID id, String name, Role role) {
    }

    /** {@code login}: a GitHub login of someone who has signed in at least once. */
    public record AddMemberRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})", message = "must be a GitHub login")
            String login,
            @NotNull Role role) {
    }

    public record ChangeRoleRequest(@NotNull Role role) {
    }

    public record MemberResponse(UUID userId, String login, String displayName, String avatarUrl, Role role,
                                 Instant memberSince) {
        static MemberResponse from(MemberRow m) {
            return new MemberResponse(m.userId(), m.login(), m.displayName(), m.avatarUrl(), m.role(), m.createdAt());
        }
    }

    private final IdentityService identity;

    public OrganizationController(IdentityService identity) {
        this.identity = identity;
    }

    /** Creates an organization; the caller becomes its ADMIN. Requires a signed-in user. */
    @PostMapping("/api/v1/organizations")
    public ResponseEntity<OrganizationResponse> create(@Valid @RequestBody CreateOrganizationRequest body) {
        GuardianUser user = CurrentActor.user().orElseThrow(() -> new ForbiddenException("SIGNED_IN_USER_REQUIRED",
                "Only a signed-in user can create an organization"));
        OrganizationEntity org = identity.createOrganization(user, body.name());
        return ResponseEntity.created(URI.create("/api/v1/organizations/" + org.getId()))
                .body(new OrganizationResponse(org.getId(), org.getName(), Role.ADMIN));
    }

    @GetMapping("/api/v1/members")
    public List<MemberResponse> members(TenantId tenant) {
        return identity.members(tenant).stream().map(MemberResponse::from).toList();
    }

    @PostMapping("/api/v1/members")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<MemberResponse> add(TenantId tenant, @Valid @RequestBody AddMemberRequest body) {
        MemberResponse member = MemberResponse.from(identity.addMember(tenant, body.login(), body.role()));
        return ResponseEntity.created(URI.create("/api/v1/members/" + member.userId())).body(member);
    }

    @PatchMapping("/api/v1/members/{userId}")
    @RequireRole(Role.ADMIN)
    public MemberResponse changeRole(TenantId tenant, @PathVariable UUID userId,
                                     @Valid @RequestBody ChangeRoleRequest body) {
        return MemberResponse.from(identity.changeRole(tenant, userId, body.role()));
    }

    @DeleteMapping("/api/v1/members/{userId}")
    @RequireRole(Role.ADMIN)
    public ResponseEntity<Void> remove(TenantId tenant, @PathVariable UUID userId) {
        identity.removeMember(tenant, userId);
        return ResponseEntity.noContent().build();
    }
}
