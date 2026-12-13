package wiki.chiu.micro.user.application.port.in;

import java.util.List;

import wiki.chiu.micro.user.domain.RouteService;

public interface ServiceDirectory {
    List<RouteService> findAll();

    void saveOrUpdate(RouteService service);

    void delete(Long id);
}
