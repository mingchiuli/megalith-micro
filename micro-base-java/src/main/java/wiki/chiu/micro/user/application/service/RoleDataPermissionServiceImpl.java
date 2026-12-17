package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.ROLE_NOT_EXIST;

import java.util.List;

import wiki.chiu.micro.common.enums.DataPermissionEnum;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.port.in.RoleDataPermissionService;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.RoleDataPermissionWriter;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.domain.RoleDataPermission;

public class RoleDataPermissionServiceImpl implements RoleDataPermissionService {

    private final RoleReader roleRepository;
    private final AccountViewReader views;
    private final RoleDataPermissionWriter roleDataPermissionWrapper;

    public RoleDataPermissionServiceImpl(
        RoleReader roleRepository,
        AccountViewReader views,
        RoleDataPermissionWriter roleDataPermissionWrapper) {
        this.roleRepository = roleRepository;
        this.views = views;
        this.roleDataPermissionWrapper = roleDataPermissionWrapper;
    }

    @Override
    public List<DataPermissionEnum> getDataPermissions(Long roleId) {
        return views.role(roleId).orElseThrow(() -> new MissException(ROLE_NOT_EXIST)).dataPermissions().stream()
            .distinct()
            .sorted()
            .toList();
    }

    @Override
    public void saveDataPermissions(Long roleId, List<DataPermissionEnum> dataPermissions) {
        requireRole(roleId);
        List<RoleDataPermission> entities =
            dataPermissions.stream()
                .distinct()
                .sorted()
                .map(permission -> new RoleDataPermission(null, roleId, permission, null, null))
                .toList();
        roleDataPermissionWrapper.saveDataPermissions(roleId, entities);
    }

    private void requireRole(Long roleId) {
        roleRepository.findById(roleId).orElseThrow(() -> new MissException(ROLE_NOT_EXIST));
    }
}
