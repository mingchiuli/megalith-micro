package wiki.chiu.micro.user.adapter.in.http;

import static wiki.chiu.micro.common.web.FunctionalWeb.ok;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import wiki.chiu.micro.common.result.Result;
import wiki.chiu.micro.user.adapter.in.http.contract.AuthorityHttpService;
import wiki.chiu.micro.user.adapter.in.http.contract.AuthorityRpcVo;
import wiki.chiu.micro.user.application.port.in.AuthorityService;

@Component
public class AuthorityInternalHttpHandler implements AuthorityHttpService {

    private final AuthorityService authorityService;

    public AuthorityInternalHttpHandler(AuthorityService authorityService) {
        this.authorityService = authorityService;
    }

    public ServerResponse getAuthorities(ServerRequest request) {
        return ok(getAuthorities());
    }

    @Override
    public Result<List<AuthorityRpcVo>> getAuthorities() {
        return Result.success(() -> UserViewConvertor.toAuthorityRpcs(authorityService.findAllByService()));
    }
}
