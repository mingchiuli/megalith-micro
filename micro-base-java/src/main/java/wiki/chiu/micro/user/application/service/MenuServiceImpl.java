package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.BUTTON_MUST_NOT_PARENT;
import static wiki.chiu.micro.common.error.ExceptionMessage.CATALOGUE_CHILD_MUST_NOT_BUTTON;
import static wiki.chiu.micro.common.error.ExceptionMessage.CATALOGUE_PARENT_MUST_PARENT;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_CHILDREN_MUST_BE_BUTTON;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_INVALID_OPERATE;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_NOT_EXIST;
import static wiki.chiu.micro.common.error.ExceptionMessage.NO_FOUND;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.enums.TypeEnum;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.MenuDraft;
import wiki.chiu.micro.user.application.model.MenuExport;
import wiki.chiu.micro.user.application.model.MenuNode;
import wiki.chiu.micro.user.application.port.in.MenuService;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.application.port.out.MenuWriter;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.Role;

/**
 * @author mingchiuli
 * @create 2022-12-04 2:25 am
 */
public class MenuServiceImpl implements MenuService {

    private static final Integer HIDE_STATUS = StatusEnum.HIDE.getCode();

    private final MenuReader menuRepository;

    private final MenuWriter roleMenuAuthorityWrapper;
    private final RoleReader roleRepository;

    public MenuServiceImpl(
        MenuReader menuRepository,
        MenuWriter roleMenuAuthorityWrapper,
        RoleReader roleRepository) {
        this.menuRepository = menuRepository;
        this.roleMenuAuthorityWrapper = roleMenuAuthorityWrapper;
        this.roleRepository = roleRepository;
    }

    @Override
    public List<Menu> findAll() {
        return menuRepository.findAll();
    }

    @Override
    public Menu findById(Long id) {
        return menuRepository.findById(id).orElseThrow(() -> new MissException(MENU_NOT_EXIST.getMsg()));
    }

    @Override
    public List<MenuNode> tree() {
        return MenuTree.build(menuRepository.findAllByOrderByOrderNumDesc());
    }

    @Override
    public void saveOrUpdate(MenuDraft menu) {
        validateMenuHierarchy(menu);
        Menu dealMenu =
            menu.id() == null
                ? Menu.blank()
                : menuRepository.findById(menu.id()).orElseGet(Menu::blank);
        Menu menuEntity = UserModelConvertor.mergeInto(menu, dealMenu);
        List<Role> roles = roleRepository.findAll();

        if (HIDE_STATUS.equals(menu.status()) && menu.id() != null) {
            List<Menu> menuEntities = new ArrayList<>();
            menuEntities.add(menuEntity);
            findTargetChildrenMenuId(menu.id(), menuEntities);
            roleMenuAuthorityWrapper.saveMenus(menuEntities, roleIds(roles), roleCodes(roles));
        } else {
            roleMenuAuthorityWrapper.saveMenus(List.of(menuEntity), roleIds(roles), roleCodes(roles));
        }
    }

    @Override
    public MenuExport export() {
        return menuRepository.export();
    }

    @Override
    public void delete(Long id) {
        if (menuRepository.existsByParentId(id)) {
            throw new BaseException(MENU_INVALID_OPERATE);
        }
        List<Role> roles = roleRepository.findAll();
        roleMenuAuthorityWrapper.deleteMenu(id, roleIds(roles), roleCodes(roles));
    }

    private List<Long> roleIds(List<Role> roles) {
        return roles.stream().map(Role::id).toList();
    }

    private List<String> roleCodes(List<Role> roles) {
        return roles.stream().map(Role::code).toList();
    }

    private void findTargetChildrenMenuId(Long menuId, List<Menu> menuEntities) {
        var children = menuRepository.findAll().stream().collect(Collectors.groupingBy(Menu::parentId));
        var pending = new ArrayDeque<Long>();
        var visited = new HashSet<Long>();
        pending.add(menuId);
        visited.add(menuId);
        while (!pending.isEmpty()) {
            for (Menu child : children.getOrDefault(pending.remove(), List.of())) {
                if (visited.add(child.id())) {
                    menuEntities.add(child.withUpdated(LocalDateTime.now()).withStatus(HIDE_STATUS));
                    pending.add(child.id());
                }
            }
        }
    }

    private void validateMenuHierarchy(MenuDraft menu) {
        TypeEnum type = TypeEnum.getInstance(menu.type());
        TypeEnum parentType = getParentType(menu.parentId());

        if (TypeEnum.BUTTON.equals(parentType)) {
            throw new BaseException(BUTTON_MUST_NOT_PARENT);
        }
        if (TypeEnum.MENU.equals(parentType) && !TypeEnum.BUTTON.equals(type)) {
            throw new BaseException(MENU_CHILDREN_MUST_BE_BUTTON);
        }
        if (TypeEnum.CATALOGUE.equals(parentType) && TypeEnum.BUTTON.equals(type)) {
            throw new BaseException(CATALOGUE_CHILD_MUST_NOT_BUTTON);
        }
        if (TypeEnum.CATALOGUE.equals(type) && !TypeEnum.CATALOGUE.equals(parentType)) {
            throw new BaseException(CATALOGUE_PARENT_MUST_PARENT);
        }
    }

    private TypeEnum getParentType(Long parentId) {
        if (Long.valueOf(0).equals(parentId)) {
            return TypeEnum.CATALOGUE;
        }
        Menu parent =
            menuRepository.findById(parentId).orElseThrow(() -> new MissException(NO_FOUND));
        return TypeEnum.getInstance(parent.type());
    }
}
