package wiki.chiu.micro.user.adapter.out.persistence;

import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import wiki.chiu.micro.common.error.CommonErrorCode;
import wiki.chiu.micro.common.exception.BaseException;
import wiki.chiu.micro.user.adapter.out.messaging.AuthCacheEvictionOutbox;
import wiki.chiu.micro.user.adapter.out.persistence.convertor.UserPersistenceConvertor;
import wiki.chiu.micro.user.adapter.out.persistence.repository.RouteServiceRepository;
import wiki.chiu.micro.user.application.port.out.ServiceStore;
import wiki.chiu.micro.user.domain.RouteService;

@Component
public class JpaServiceStore implements ServiceStore {

    private final RouteServiceRepository services;
    private final AuthCacheEvictionOutbox evictions;

    public JpaServiceStore(RouteServiceRepository services, AuthCacheEvictionOutbox evictions) {
        this.services = services;
        this.evictions = evictions;
    }

    @Override
    public List<RouteService> findAll() {
        return services.findAll(Sort.by("name")).stream()
            .map(UserPersistenceConvertor::toDomain)
            .toList();
    }

    @Override
    @Transactional
    public void saveOrUpdate(RouteService service) {
        try {
            if (service.id() == null) {
                services.save(UserPersistenceConvertor.toNewEntity(service));
            } else if (services.updateDetails(
                service.id(), service.name(), service.host(), service.port()) != 1) {
                throw new BaseException(CommonErrorCode.CONFLICT, "服务已不存在");
            }
        } catch (DataIntegrityViolationException ex) {
            throw new BaseException(CommonErrorCode.CONFLICT, "服务名称或地址与端口组合重复");
        }
        evictRoutes();
    }

    @Override
    @Transactional
    public void deleteUnused(Long id) {
        if (services.guardReference(id) != 1 || services.deleteUnused(id) != 1) {
            throw new BaseException(CommonErrorCode.CONFLICT, "服务不存在或仍有关联权限");
        }
        evictRoutes();
    }

    private void evictRoutes() {
        evictions.enqueue(List.of(), List.of(), List.of(), false, true);
    }
}
