package wiki.chiu.micro.user.adapter.in.http.contract;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

import wiki.chiu.micro.common.result.Result;

public interface MenuHttpService {

    @GetExchange("/menu/navigation")
    Result<Map<String, List<MenuRpcVo>>> navigationByRole();

    @GetExchange("/menu/nav")
    Result<List<MenuRpcVo>> getCurrentUserNav(@RequestParam String role);
}
