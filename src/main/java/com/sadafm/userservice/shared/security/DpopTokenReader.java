package com.sadafm.userservice.shared.security;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.security.token.bearer.BearerTokenReader;
import io.micronaut.security.token.reader.HttpHeaderTokenReader;
import jakarta.inject.Singleton;

/**
 * Reads the access token from an {@code Authorization: DPoP <token>} header. The built-in {@link BearerTokenReader} only accepts the
 * {@code Bearer} prefix, so without this bean a DPoP token would never reach the validators at all. The default token resolver consults
 * every {@code TokenReader} bean and collects each token found, so this sits next to the Bearer reader: a request carries one scheme or
 * the other, never both, and the {@link DpopProofValidator} rejects anything that arrived as {@code Bearer} anyway.
 */
@Singleton
@Requires(property = "dpop.enabled", value = "true")
class DpopTokenReader extends HttpHeaderTokenReader {

    @Override
    protected String getHeaderName() {
        return HttpHeaders.AUTHORIZATION;
    }

    @Override
    protected String getPrefix() {
        return "DPoP";
    }

    @Override
    public int getOrder() {
        // Before the Bearer reader, so a DPoP token is the one validated first when a request carries one.
        return BearerTokenReader.ORDER - 100;
    }
}
