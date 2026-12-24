package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.BUTTON_MUST_NOT_PARENT;
import static wiki.chiu.micro.common.error.ExceptionMessage.CATALOGUE_CHILD_MUST_NOT_BUTTON;
import static wiki.chiu.micro.common.error.ExceptionMessage.CATALOGUE_PARENT_MUST_PARENT;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_CHILDREN_MUST_BE_BUTTON;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_INVALID_OPERATE;
import static wiki.chiu.micro.common.error.ExceptionMessage.MENU_NOT_EXIST;
import static wiki.chiu.micro.common.error.ExceptionMessage.NO_FOUND;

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
import wiki.chiu.micro.user.application.model.MenuPreparation;
import wiki.chiu.micro.user.application.port.in.MenuService;
import wiki.chiu.micro.user.application.port.out.MenuReader;
import wiki.chiu.micro.user.application.port.out.MenuWriter;
import wiki.chiu.micro.user.domain.Menu;

/**
 * @author mingchiuli
 * @create 2022-12-04 2:25 am
 */
public class MenuServiceImpl implements MenuService {

    private static final Integer HIDE_STATUS = StatusEnum.HIDE.getCode();

    private final MenuReader menuRepository;

    private final MenuWriter roleMenuAuthorityWrapper;

    public MenuServiceImpl(MenuReader menuRepository, MenuWriter roleMenuAuthorityWrapper) {
        this.menuRepository = menuRepository;
        this.roleMenuAuthorityWrapper = roleMenuAuthorityWrapper;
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
        var snapshot = menuRepository.prepare();
        validateMenuHierarchy(menu, snapshot);
        List<Long> children = menu.id() == null ? List.of() : descendants(menu.id(), snapshot);
        if (menu.parentId().equals(menu.id()) || children.contains(menu.parentId())) {
            throw new BaseException(MENU_INVALID_OPERATE);
        }
        roleMenuAuthorityWrapper.saveMenu(UserModelConvertor.toMenu(menu),
            HIDE_STATUS.equals(menu.status()) ? children : List.of(), snapshot.roleIds(), snapshot.roleCodes());
    }

    @Override
    public MenuExport export() {
        return menuRepository.export();
    }

    @Override
    public void delete(Long id) {
        var snapshot = menuRepository.prepare();
        if (snapshot.nodes().stream().anyMatch(node -> node.parentId() == id)) {
            throw new BaseException(MENU_INVALID_OPERATE);
        }
        roleMenuAuthorityWrapper.deleteMenu(id, snapshot.roleIds(), snapshot.roleCodes());
    }

    private List<Long> descendants(Long menuId, MenuPreparation snapshot) {
        var children = snapshot.nodes().stream().collect(Collectors.groupingBy(MenuPreparation.Node::parentId));
        List<Long> ids = new ArrayList<>();
        var pending = new ArrayDeque<Long>();
        var visited = new HashSet<Long>();
        pending.add(menuId);
        visited.add(menuId);
        while (!pending.isEmpty()) {
            for (var child : children.getOrDefault(pending.remove(), List.of())) {
                if (visited.add(child.id())) {
                    ids.add(child.id());
                    pending.add(child.id());
                }
            }
        }
        return ids;
    }

    private void validateMenuHierarchy(MenuDraft menu, MenuPreparation snapshot) {
        TypeEnum type = TypeEnum.getInstance(menu.type());
        TypeEnum parentType = menu.parentId() == 0L ? TypeEnum.CATALOGUE : snapshot.nodes().stream()
            .filter(node -> node.id() == menu.parentId())
            .map(node -> TypeEnum.getInstance(node.type()))
            .findFirst().orElseThrow(() -> new MissException(NO_FOUND));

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
}
