"use client";

import Keycloak from "keycloak-js";

let keycloak: Keycloak | undefined;
let initialization: Promise<boolean> | undefined;

export function getKeycloak() {
  keycloak ??= new Keycloak({
    url: process.env.NEXT_PUBLIC_KEYCLOAK_URL ?? "http://localhost:8180",
    realm: process.env.NEXT_PUBLIC_KEYCLOAK_REALM ?? "dentsuite",
    clientId: process.env.NEXT_PUBLIC_KEYCLOAK_CLIENT_ID ?? "dentsuite-web",
  });
  return keycloak;
}

export function initializeKeycloak() {
  if (!initialization) {
    const instance = getKeycloak();

    if (instance.didInitialize) {
      return Promise.resolve(instance.authenticated ?? false);
    }

    initialization = instance
      .init({
        onLoad: "check-sso",
        pkceMethod: "S256",
        checkLoginIframe: false,
        silentCheckSsoRedirectUri: `${window.location.origin}/silent-check-sso.html`,
      })
      .catch((error: unknown) => {
        initialization = undefined;
        keycloak = undefined;
        throw error;
      });
  }
  return initialization;
}

export function hasAnyRealmRole(...roles: string[]) {
  const keycloak = getKeycloak();
  const normalizedRoles = roles.map((role) => role.toUpperCase());
  const token = keycloak.tokenParsed ?? {};
  const realmRoles = Array.isArray((token as { realm_access?: { roles?: string[] } }).realm_access?.roles)
    ? (token as { realm_access?: { roles?: string[] } }).realm_access!.roles!.map((role) => role.toUpperCase())
    : [];
  const clientRoles = Object.values((token as { resource_access?: Record<string, { roles?: string[] }> }).resource_access ?? {})
    .flatMap((resource) => resource.roles ?? [])
    .map((role) => role.toUpperCase());

  return normalizedRoles.some(
    (role) => keycloak.hasRealmRole(role) || realmRoles.includes(role) || clientRoles.includes(role),
  );
}

export function hasPracticeOwnerRole() {
  return hasAnyRealmRole("EMPLOYER");
}

export function hasPracticeManagerAccess() {
  return hasAnyRealmRole("EMPLOYER", "PRACTICE_MANAGER");
}
