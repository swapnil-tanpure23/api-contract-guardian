package com.example.apiguardian.identity.infrastructure;

import com.example.apiguardian.shared.tenant.Role;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Users and organization memberships. Every membership query is keyed by organization or user. */
@Repository
public class IdentityStore {

    public static final String GITHUB = "GITHUB";

    public record UserRow(UUID id, String provider, String externalUserId, String login, String displayName,
                          String avatarUrl, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    public record MembershipRow(UUID organizationId, String organizationName, Role role) {
    }

    public record MemberRow(UUID userId, String login, String displayName, String avatarUrl, Role role,
                            Instant createdAt) {
    }

    private final JdbcTemplate jdbc;

    public IdentityStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates or refreshes the user identified by the provider's immutable ID; returns it. */
    public UserRow upsertUser(String provider, String externalUserId, String login, String displayName,
                              String avatarUrl) {
        return jdbc.queryForObject("""
                INSERT INTO app_user (id, provider, external_user_id, login, display_name, avatar_url, last_login_at)
                VALUES (?, ?, ?, ?, ?, ?, now())
                ON CONFLICT (provider, external_user_id) DO UPDATE
                   SET login = EXCLUDED.login, display_name = EXCLUDED.display_name,
                       avatar_url = EXCLUDED.avatar_url, last_login_at = now()
                RETURNING id, provider, external_user_id, login, display_name, avatar_url, status
                """, IdentityStore::user, UUID.randomUUID(), provider, externalUserId, login, displayName, avatarUrl);
    }

    public Optional<UserRow> findUser(UUID id) {
        return jdbc.query("SELECT id, provider, external_user_id, login, display_name, avatar_url, status "
                + "FROM app_user WHERE id = ?", IdentityStore::user, id).stream().findFirst();
    }

    /** Logins are unique on GitHub at any moment; the most recent sign-in wins if one was re-registered. */
    public Optional<UserRow> findUserByLogin(String provider, String login) {
        return jdbc.query("SELECT id, provider, external_user_id, login, display_name, avatar_url, status "
                        + "FROM app_user WHERE provider = ? AND lower(login) = lower(?) "
                        + "ORDER BY last_login_at DESC NULLS LAST LIMIT 1",
                IdentityStore::user, provider, login).stream().findFirst();
    }

    public List<MembershipRow> memberships(UUID userId) {
        return jdbc.query("""
                SELECT m.organization_id, o.name, m.role FROM organization_membership m
                  JOIN organization o ON o.id = m.organization_id
                 WHERE m.user_id = ? ORDER BY o.name, o.id
                """, (rs, i) -> new MembershipRow(rs.getObject(1, UUID.class), rs.getString(2),
                Role.valueOf(rs.getString(3))), userId);
    }

    public Optional<Role> role(UUID organizationId, UUID userId) {
        return jdbc.query("SELECT role FROM organization_membership WHERE organization_id = ? AND user_id = ?",
                (rs, i) -> Role.valueOf(rs.getString(1)), organizationId, userId).stream().findFirst();
    }

    public List<MemberRow> members(UUID organizationId) {
        return jdbc.query("""
                SELECT u.id, u.login, u.display_name, u.avatar_url, m.role, m.created_at
                  FROM organization_membership m JOIN app_user u ON u.id = m.user_id
                 WHERE m.organization_id = ? ORDER BY lower(u.login)
                """, (rs, i) -> new MemberRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getString(4), Role.valueOf(rs.getString(5)), rs.getTimestamp(6).toInstant()), organizationId);
    }

    /** @return false if the user was already a member */
    public boolean insertMembership(UUID organizationId, UUID userId, Role role) {
        return jdbc.update("INSERT INTO organization_membership (organization_id, user_id, role) VALUES (?, ?, ?) "
                + "ON CONFLICT DO NOTHING", organizationId, userId, role.name()) == 1;
    }

    /** Locks the organization's memberships so "at least one admin" checks cannot race. */
    public List<Role> lockRoles(UUID organizationId) {
        return jdbc.query("SELECT role FROM organization_membership WHERE organization_id = ? FOR UPDATE",
                (rs, i) -> Role.valueOf(rs.getString(1)), organizationId);
    }

    public boolean updateRole(UUID organizationId, UUID userId, Role role) {
        return jdbc.update("UPDATE organization_membership SET role = ?, updated_at = now() "
                + "WHERE organization_id = ? AND user_id = ?", role.name(), organizationId, userId) == 1;
    }

    public boolean deleteMembership(UUID organizationId, UUID userId) {
        return jdbc.update("DELETE FROM organization_membership WHERE organization_id = ? AND user_id = ?",
                organizationId, userId) == 1;
    }

    private static UserRow user(ResultSet rs, int i) throws SQLException {
        return new UserRow(rs.getObject("id", UUID.class), rs.getString("provider"), rs.getString("external_user_id"),
                rs.getString("login"), rs.getString("display_name"), rs.getString("avatar_url"), rs.getString("status"));
    }
}
