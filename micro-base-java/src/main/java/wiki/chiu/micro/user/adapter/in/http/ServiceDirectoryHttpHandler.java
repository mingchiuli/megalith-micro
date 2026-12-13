package wiki.chiu.micro.user.adapter.in.http;

import static wiki.chiu.micro.common.web.FunctionalWeb.ok;
import static wiki.chiu.micro.common.web.FunctionalWeb.pathVariable;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import wiki.chiu.micro.common.result.Result;
import wiki.chiu.micro.common.web.ValidatedRequest;
import wiki.chiu.micro.user.application.port.in.ServiceDirectory;

@Component
public class ServiceDirectoryHttpHandler {

    private final ServiceDirectory directory;
    private final ValidatedRequest validation;

    public ServiceDirectoryHttpHandler(ServiceDirectory directory, ValidatedRequest validation) {
        this.directory = directory;
        this.validation = validation;
    }

    public ServerResponse list(ServerRequest request) {
        return ok(Result.success(() -> UserViewConvertor.toServiceVos(directory.findAll())));
    }

    public ServerResponse save(ServerRequest request) throws Exception {
        var service = UserRequestConvertor.toRouteService(request);
        return ok(Result.success(() -> directory.saveOrUpdate(service)));
    }

    public ServerResponse delete(ServerRequest request) {
        Long id = validation.positive(pathVariable(request, "id", Long::valueOf), "id");
        return ok(Result.success(() -> directory.delete(id)));
    }
}
