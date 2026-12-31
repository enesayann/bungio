package com.villagov.auth;

public interface GoogleTokenVerifier {

    record VerifiedGoogleUser(String subject, String email, String fullName, boolean emailVerified) {}

    boolean isConfigured();

    VerifiedGoogleUser verify(String idToken);
}
