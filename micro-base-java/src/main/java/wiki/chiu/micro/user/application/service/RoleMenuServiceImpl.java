package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.ROLE_NOT_EXIST;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.MenuNode;
import wiki.chiu.micro.user.application.model.MenuSelection;
import wiki.chiu.micro.user.application.port.in.RoleMenuService;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.application.port.out.RoleMenuWriter;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.Role;
import wiki.chiu.micro.user.domain.RoleMenu;

/**
 * @author mingchiuli
 * @create 2022-12-04 2:26 am
 */
public class RoleMenuServiceImpl implements RoleMenuService {

    private final MenuReader menuRepository;

    private final RoleMenuWriter roleMenuWrapper;

    private final RoleReader roleRepository;

    public RoleMenuServiceImpl(
        MenuReader menuRepository,
        RoleMenuWriter roleMenuWrapper,
        RoleReader roleRepository) {
        this.menuRepository = menuRepository;
        this.roleMenuWrapper = roleMenuWrapper;
        this.roleRepository = roleRepository;
    }

    @Override
    public List<MenuSelection> getMenusInfo(Long roleId) {
        var snapshot = menuRepository.assignments(roleId);
        List<MenuNode> menusInfo = MenuTree.buildEnabled(snapshot.menus());
        List<Long> menuIdsByRole = snapshot.roleMenus().stream().map(RoleMenu::menuId).toList();
        return UserModelConvertor.toSelections(menusInfo, menuIdsByRole);
    }

    @Override
    public List<Menu> getCurrentRoleNav(String role) {
        return menuRepository.navigation(role);
    }

    @Override
    public Map<String, List<Menu>> navigationByRole() {
        return menuRepository.navigationByRole();
    }

    @Override
    public void saveMenu(Long roleId, List<Long> menuIds) {
        Role role =
            roleRepository.findById(roleId).orElseThrow(() -> new MissException(ROLE_NOT_EXIST));
        List<RoleMenu> roleMenus =
            menuIds.stream()
                .map(menuId -> new RoleMenu(null, roleId, menuId, null, null))
                .toList();

        roleMenuWrapper.saveMenu(roleId, role.code(), new ArrayList<>(roleMenus));
    }
}
