package wiki.chiu.micro.user.application.service;

import static wiki.chiu.micro.common.error.ExceptionMessage.ROLE_NOT_EXIST;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.exception.MissException;
import wiki.chiu.micro.user.application.model.Page;
import wiki.chiu.micro.user.application.model.RoleAuthorization;
import wiki.chiu.micro.user.application.model.RoleDraft;
import wiki.chiu.micro.user.application.model.RoleExport;
import wiki.chiu.micro.user.application.model.RoleView;
import wiki.chiu.micro.user.application.port.in.RoleService;
import wiki.chiu.micro.user.application.port.out.AccountViewReader;
import wiki.chiu.micro.user.application.port.out.AuthorizationReader;
import wiki.chiu.micro.user.application.port.out.RoleReader;
import wiki.chiu.micro.user.application.port.out.RoleWriter;
import wiki.chiu.micro.user.domain.Role;

public class RoleServiceImpl implements RoleService {
    private final RoleReader roleRepository;
    private final AccountViewReader views;
    private final RoleWriter roleWrapper;
    private final AuthorizationReader authorizationQueries;

    public RoleServiceImpl(RoleReader roleRepository, AccountViewReader views,
        RoleWriter roleWrapper, AuthorizationReader authorizationQueries) {
        this.roleRepository = roleRepository;
        this.views = views;
        this.roleWrapper = roleWrapper;
        this.authorizationQueries = authorizationQueries;
    }

    @Override
    public RoleView info(Long id) {
        return views.role(id).orElseThrow(() -> new MissException(ROLE_NOT_EXIST));
    }

    @Override
    public Page<RoleView> getPage(Integer currentPage, Integer size) {
        return views.roles(currentPage, size);
    }

    @Override
    public void saveOrUpdate(RoleDraft role) {
        Role dealRole =
            role.id() == null
                ? Role.blank()
                : roleRepository.findById(role.id()).orElseGet(Role::blank);
        String previousCode = dealRole.code();
        Role merged = UserModelConvertor.mergeInto(role, dealRole);
        List<String> affectedCodes =
            Stream.of(previousCode, merged.code())
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        roleWrapper.saveOrUpdate(merged, previousCode, affectedCodes);
    }

    @Override
    public void delete(List<Long> ids) {
        List<String> roles =
            roleRepository.findAllById(ids).stream().map(Role::code).distinct().toList();
        roleWrapper.delete(ids, roles);
    }

    @Override
    public RoleExport export() {
        return roleRepository.export();
    }

    @Override
    public List<Role> getValidAll() {
        return roleRepository.findByStatus(StatusEnum.NORMAL.getCode());
    }

    @Override
    public List<RoleAuthorization> findAllRoleAuthorizations() {
        return authorizationQueries.findAllRoleAuthorizations();
    }

    @Override
    public List<RoleAuthorization> findRoleAuthorizations(List<Long> roleIds) {
        return authorizationQueries.findRoleAuthorizations(roleIds);
    }
}
