package wiki.chiu.micro.user.adapter.in.http;

import static wiki.chiu.micro.common.web.FunctionalWeb.ok;
import static wiki.chiu.micro.common.web.FunctionalWeb.requiredParam;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import wiki.chiu.micro.common.result.Result;
import wiki.chiu.micro.user.adapter.in.http.contract.MenuHttpService;
import wiki.chiu.micro.user.adapter.in.http.contract.MenuRpcVo;
import wiki.chiu.micro.user.application.port.in.RoleMenuService;

@Component
public class MenuInternalHttpHandler implements MenuHttpService {

    private final RoleMenuService roleMenuService;

    public MenuInternalHttpHandler(RoleMenuService roleMenuService) {
        this.roleMenuService = roleMenuService;
    }

    public ServerResponse getCurrentUserNav(ServerRequest request) {
        return ok(getCurrentUserNav(requiredParam(request, "role")));
    }

    public ServerResponse navigationByRole(ServerRequest request) {
        return ok(navigationByRole());
    }

    @Override
    public Result<Map<String, List<MenuRpcVo>>> navigationByRole() {
        return Result.success(() -> UserViewConvertor.toNavigation(roleMenuService.navigationByRole()));
    }

    @Override
    public Result<List<MenuRpcVo>> getCurrentUserNav(String role) {
        return Result.success(() -> UserViewConvertor.toMenuRpcs(roleMenuService.getCurrentRoleNav(role)));
    }
}
