package com.example.apiguardian.shared.tenant;

/** Organization roles, ordered: each role includes everything the ones before it can do. */
public enum Role {
    /** Read everything in the organization. */
    VIEWER,
    /** Also upload snapshots, validate specifications, request and reprocess analyses. */
    MEMBER,
    /** Also register and change repositories and specifications, manage members, read the audit log. */
    ADMIN;

    public boolean includes(Role required) {
        return ordinal() >= required.ordinal();
    }
}
