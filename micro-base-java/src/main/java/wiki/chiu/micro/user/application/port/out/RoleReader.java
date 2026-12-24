package wiki.chiu.micro.user.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.user.application.model.RoleExport;
import wiki.chiu.micro.user.domain.Role;

public interface RoleReader {

    Optional<Role> findById(Long id);

    List<Long> findAllIds();

    List<Role> findAllById(Iterable<Long> ids);

    List<Role> findByStatus(Integer status);

    RoleExport export();
}
