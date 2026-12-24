package wiki.chiu.micro.user.application.port.out;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import wiki.chiu.micro.user.application.model.MenuExport;
import wiki.chiu.micro.user.application.model.MenuPreparation;
import wiki.chiu.micro.user.domain.Menu;

public interface MenuReader {

    Optional<Menu> findById(Long id);

    List<Menu> findAll();

    List<Menu> findAllByOrderByOrderNumDesc();

    Map<String, List<Menu>> navigationByRole();

    MenuExport export();

    MenuExport assignments(Long roleId);

    MenuPreparation prepare();
}
