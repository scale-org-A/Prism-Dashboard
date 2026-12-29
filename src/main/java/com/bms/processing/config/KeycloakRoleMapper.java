package com.bms.processing.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;

/** JWT flavour of the shared Keycloak claim mapping (used if the application is also a resource server). */
public class KeycloakRoleMapper implements Converter<Jwt, Collection<GrantedAuthority>> {

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        return KeycloakAuthorityMapper.fromClaims(jwt.getClaims());
    }
}
