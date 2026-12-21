package wiki.chiu.micro.user.application.port.out;

import java.util.List;
import java.util.Optional;

import wiki.chiu.micro.user.application.model.AuthorityExport;
import wiki.chiu.micro.user.application.model.MenuAuthorityView;
import wiki.chiu.micro.user.application.model.ResolvedAuthority;
import wiki.chiu.micro.user.domain.Authority;

public interface AuthorityReader {

    List<Authority> findAll();

    AuthorityExport listWithServices();

    Optional<Authority> findById(Long id);

    List<ResolvedAuthority> findRoutesByStatus(Integer status);

    AuthorityExport export();

    List<MenuAuthorityView> assignments(Long menuId, Integer status, Integer type);
}
