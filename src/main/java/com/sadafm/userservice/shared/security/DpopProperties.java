package com.sadafm.userservice.shared.security;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.bind.annotation.Bindable;

import java.time.Duration;
import java.util.List;

/** Tunables for DPoP (RFC 9449) proof verification, bound from the {@code dpop.*} properties. */
@ConfigurationProperties("dpop")
public record DpopProperties(
        @Bindable(defaultValue = "false") boolean enabled,
        /* A proof older than this is rejected: proofs are minted per request, so a minute is generous and bounds replay. */
        @Bindable(defaultValue = "PT60S") Duration maxProofAge,
        /* How far in the future a proof's {@code iat} may be, for clock skew between the browser and this service. */
        @Bindable(defaultValue = "PT30S") Duration futureLeeway,
        /* How long a proof's {@code jti} stays claimed in Redis. Longer than {@code maxProofAge}: a proof older than that is rejected
           by its {@code iat} before Redis is ever consulted, so the claim only has to outlive a fresh proof. */
        @Bindable(defaultValue = "PT300S") Duration jtiTtl,
        /* Proof signature algorithms accepted, by JOSE name. Only asymmetric algorithms: a symmetric proof could be minted by anyone
           holding the shared secret, which would prove nothing about the key the token is bound to. */
        @Bindable(defaultValue = "ES256") List<String> allowedAlgorithms) {
}
