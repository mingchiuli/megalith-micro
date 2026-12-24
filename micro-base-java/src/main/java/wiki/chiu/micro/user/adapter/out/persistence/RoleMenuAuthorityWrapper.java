package wiki.chiu.micro.user.adapter.out.persistence;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.common.enums.StatusEnum;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.user.adapter.out.messaging.AuthCacheEvictionOutbox;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuAuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RoleMenuRepository;
import wiki.chiu.micro.user.application.port.out.MenuWriter;
import wiki.chiu.micro.user.domain.Menu;

@Component
public class RoleMenuAuthorityWrapper implements MenuWriter {

    private final MenuRepository menuRepository;

    private final MenuAuthorityRepository menuAuthorityRepository;

    private final RoleMenuRepository roleMenuRepository;
    private final AuthCacheEvictionOutbox cacheEvictions;

    public RoleMenuAuthorityWrapper(
        MenuRepository menuRepository,
        MenuAuthorityRepository menuAuthorityRepository,
        RoleMenuRepository roleMenuRepository,
        AuthCacheEvictionOutbox cacheEvictions) {
        this.menuRepository = menuRepository;
        this.menuAuthorityRepository = menuAuthorityRepository;
        this.roleMenuRepository = roleMenuRepository;
        this.cacheEvictions = cacheEvictions;
    }

    @Transactional
    @Override
    public void saveMenu(Menu menu, List<Long> hideChildren, List<Long> roleIds, List<String> roleCodes) {
        LocalDateTime updated = LocalDateTime.now();
        var entity = UserPersistenceConvertor.toEntity(menu);
        if (menu.id() == null) {
            menuRepository.save(entity);
        } else if (menuRepository.updateDetails(entity, updated) != 1) {
            throw new BaseException(CommonErrorCode.CONFLICT, "menu changed: " + menu.id());
        }
        if (!hideChildren.isEmpty()
            && menuRepository.updateStatus(hideChildren, StatusEnum.HIDE.getCode(), updated) != hideChildren.size()) {
            throw new BaseException(CommonErrorCode.CONFLICT, "menu subtree changed");
        }
        enqueueAllRoleEviction(roleIds, roleCodes);
    }

    @Transactional
    @Override
    public void deleteMenu(Long id, List<Long> roleIds, List<String> roleCodes) {
        menuAuthorityRepository.deleteByMenuId(id);
        roleMenuRepository.deleteByMenuId(id);
        menuRepository.deleteAllByIdInBatch(List.of(id));
        enqueueAllRoleEviction(roleIds, roleCodes);
    }

    private void enqueueAllRoleEviction(List<Long> roleIds, List<String> roleCodes) {
        cacheEvictions.enqueue(List.of(), roleIds, roleCodes, true, false);
    }
}
