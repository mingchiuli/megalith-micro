package wiki.chiu.micro.user.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.domain.Authority;

public interface AuthorityReader {

    List<Authority> findAll();

    Optional<Authority> findById(Long id);

    List<ResolvedAuthority> findRoutesByStatus(Integer status);

    AuthorityExport export();

    List<Authority> findByStatusAndType(Integer status, Integer type);

    List<Authority> findByIdInAndStatus(List<Long> ids, Integer status);
}
