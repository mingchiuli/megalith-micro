package wiki.chiu.micro.user.adapter.in.http.contract;

import java.util.List;

import org.springframework.web.service.annotation.GetExchange;

import wiki.chiu.micro.common.result.Result;

public interface AuthorityHttpService {

    @GetExchange("/authority/list")
    Result<List<AuthorityRpcVo>> getAuthorities();
}
