package com.example.apiguardian.specification.domain;

import java.util.Collections;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Security scheme definition: only the fields that affect how clients authenticate.
 *
 * @param flows OAuth2 flows keyed by flow name (implicit, password, clientCredentials, authorizationCode)
 */
public record SecurityScheme(String name, String type, String scheme, String in, String parameterName,
                             String openIdConnectUrl, SortedMap<String, OAuthFlow> flows, String pointer) {

    public SecurityScheme {
        flows = Collections.unmodifiableSortedMap(new TreeMap<>(flows));
    }

    public record OAuthFlow(String authorizationUrl, String tokenUrl, SortedSet<String> scopes) {
        public OAuthFlow {
            scopes = Collections.unmodifiableSortedSet(new TreeSet<>(scopes));
        }
    }

    /** Everything except flows and pointer: a change here means existing credentials stop working. */
    public String definition() {
        return "type=" + type + ",scheme=" + scheme + ",in=" + in + ",name=" + parameterName
                + ",openIdConnectUrl=" + openIdConnectUrl;
    }
}
