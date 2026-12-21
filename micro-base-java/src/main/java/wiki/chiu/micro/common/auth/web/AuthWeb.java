package wiki.chiu.micro.common.auth.web;

import org.springframework.web.servlet.function.ServerRequest;

import wiki.chiu.micro.common.security.AuthPrincipal;

public final class AuthWeb {

    private AuthWeb() {
    }

    /** A query flag opts into a response shape; only Auth can grant the additional GET. */
    public static boolean includes(ServerRequest request, AuthPrincipal principal, String read) {
        return read.equals(principal.includedRead()) && request.param("bootstrap").map(Boolean::parseBoolean).orElse(false);
    }

    public static AuthPrincipal authPrincipal(ServerRequest request) {
        return AuthPrincipalCodec.decode(request.headers().firstHeader(AuthPrincipalCodec.HEADER_NAME));
    }
}
