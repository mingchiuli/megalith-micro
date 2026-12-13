package wiki.chiu.micro.user.adapter.out.persistence;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.common.enums.AuthTypeEnum;
import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.user.adapter.out.messaging.AuthCacheEvictionOutbox;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.AuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuAuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RouteServiceRepository;
import wiki.chiu.micro.user.application.port.out.AuthorityWriter;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.MenuAuthority;

@Component
public class MenuAuthorityWrapper implements AuthorityWriter {

    private final MenuAuthorityRepository menuAuthorityRepository;

    private final AuthorityRepository authorityRepository;
    private final RouteServiceRepository services;
    private final AuthCacheEvictionOutbox cacheEvictions;

    public MenuAuthorityWrapper(
        MenuAuthorityRepository menuAuthorityRepository,
        AuthorityRepository authorityRepository,
        RouteServiceRepository services,
        AuthCacheEvictionOutbox cacheEvictions) {
        this.menuAuthorityRepository = menuAuthorityRepository;
        this.authorityRepository = authorityRepository;
        this.services = services;
        this.cacheEvictions = cacheEvictions;
    }

    @Transactional
    @Override
    public void saveAuthority(
        Long menuId, List<MenuAuthority> menuAuthorities, List<Long> roleIds) {
        menuAuthorityRepository.deleteByMenuId(menuId);
        menuAuthorityRepository.saveAll(
            menuAuthorities.stream()
                .map(authority -> UserPersistenceConvertor.toEntity(authority.onMenu(menuId)))
                .toList());
        enqueueRoleEviction(roleIds, false);
    }

    @Transactional
    @Override
    public void deleteAuthorities(List<Long> ids, List<Long> roleIds) {
        menuAuthorityRepository.deleteByAuthorityIdIn(ids);
        authorityRepository.deleteAllByIdInBatch(ids);
        enqueueRoleEviction(roleIds, true);
    }

    @Transactional
    @Override
    public void saveAuthorityEntity(Authority authority, List<Long> roleIds) {
        if (services.guardReference(authority.serviceId()) != 1) {
            throw new BaseException(CommonErrorCode.CONFLICT, "服务不存在，请重新选择");
        }
        Long authorityId = authority.id();
        if (authorityId != null && AuthTypeEnum.WHITE_LIST.getCode().equals(authority.type())) {
            menuAuthorityRepository.deleteByAuthorityId(authorityId);
        }
        var entity = UserPersistenceConvertor.toEntity(authority);
        if (authorityId == null) {
            authorityRepository.save(entity);
        } else if (authorityRepository.updateDetails(entity, LocalDateTime.now()) != 1) {
            throw new BaseException(CommonErrorCode.CONFLICT, "authority changed: " + authorityId);
        }
        enqueueRoleEviction(roleIds, true);
    }

    private void enqueueRoleEviction(List<Long> roleIds, boolean evictRoutes) {
        cacheEvictions.enqueue(List.of(), roleIds, List.of(), false, evictRoutes);
    }
}
