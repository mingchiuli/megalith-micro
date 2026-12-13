package wiki.chiu.micro.user.application.service;

import java.util.List;
import java.util.regex.Pattern;

import wiki.chiu.micro.user.application.port.in.ServiceDirectory;
import wiki.chiu.micro.user.application.port.out.ServiceStore;
import wiki.chiu.micro.user.domain.RouteService;

public class ServiceDirectoryImpl implements ServiceDirectory {

    // 网关会向目标传递可信身份，只允许应用网络中的服务别名。
    private static final Pattern SERVICE_HOST =
        Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.svc\\.chiu\\.wiki");
    private final ServiceStore services;

    public ServiceDirectoryImpl(ServiceStore services) {
        this.services = services;
    }

    @Override
    public List<RouteService> findAll() {
        return services.findAll();
    }

    @Override
    public void saveOrUpdate(RouteService service) {
        if (!SERVICE_HOST.matcher(service.host()).matches()
            || service.host().equals("gateway.svc.chiu.wiki")) {
            throw new IllegalArgumentException("请使用非网关的内部应用域名 *.svc.chiu.wiki");
        }
        services.saveOrUpdate(service);
    }

    @Override
    public void delete(Long id) {
        services.deleteUnused(id);
    }
}
