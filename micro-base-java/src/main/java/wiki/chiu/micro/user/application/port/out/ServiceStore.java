package wiki.chiu.micro.user.application.port.out;

import java.util.List;

import wiki.chiu.micro.user.domain.RouteService;

public interface ServiceStore {
    List<RouteService> findAll();

    void saveOrUpdate(RouteService service);

    void deleteUnused(Long id);
}
