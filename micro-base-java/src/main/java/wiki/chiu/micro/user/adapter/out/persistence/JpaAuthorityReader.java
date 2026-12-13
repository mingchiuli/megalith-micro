package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.entity.AuthorityEntity;
import wiki.chiu.micro.user.adapter.out.persistence.repository.AuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.MenuAuthorityRepository;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RouteServiceRepository;
import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.application.port.out.AuthorityReader;
import wiki.chiu.micro.user.domain.Authority;

@Component
public class JpaAuthorityReader implements AuthorityReader {

    private final AuthorityRepository authorities;
    private final RouteServiceRepository services;
    private final MenuAuthorityRepository menuAuthorities;

    public JpaAuthorityReader(AuthorityRepository authorities, RouteServiceRepository services,
        MenuAuthorityRepository menuAuthorities) {
        this.authorities = authorities;
        this.services = services;
        this.menuAuthorities = menuAuthorities;
    }

    @Override
    public List<Authority> findAll() {
        return UserPersistenceConvertor.toAuthorities(authorities.findAll());
    }

    @Override
    public Optional<Authority> findById(Long id) {
        return authorities.findById(id).map(UserPersistenceConvertor::toDomain);
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<ResolvedAuthority> findRoutesByStatus(Integer status) {
        var rows = authorities.findByStatus(status);
        var ids = rows.stream().map(AuthorityEntity::getServiceId).collect(Collectors.toSet());
        return UserPersistenceConvertor.toRoutes(rows, services.findAllById(ids));
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AuthorityExport export() {
        return new AuthorityExport(
            services.findAll().stream().map(UserPersistenceConvertor::toDomain).toList(),
            findAll(),
            UserPersistenceConvertor.toMenuAuthorities(menuAuthorities.findAll()));
    }

    @Override
    public List<Authority> findByStatusAndType(Integer status, Integer type) {
        return UserPersistenceConvertor.toAuthorities(authorities.findByStatusAndType(status, type));
    }

    @Override
    public List<Authority> findByIdInAndStatus(List<Long> ids, Integer status) {
        return UserPersistenceConvertor.toAuthorities(authorities.findByIdInAndStatus(ids, status));
    }
}
