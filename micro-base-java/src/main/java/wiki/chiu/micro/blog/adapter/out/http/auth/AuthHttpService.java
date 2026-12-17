package wiki.chiu.micro.blog.adapter.out.http.auth;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.PostExchange;

import wiki.chiu.micro.common.result.Result;
import wiki.chiu.micro.common.security.InternalHttpHeaders;

public interface AuthHttpService {

    @PostExchange("/token/websocket")
    Result<String> issueWebSocketTicket(
        @RequestBody WebSocketTicketReq req,
        @RequestHeader(value = InternalHttpHeaders.PRINCIPAL, required = false)
        String encodedPrincipal);
}
