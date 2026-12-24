package wiki.chiu.micro.user.application.port.out;

import java.util.List;

import wiki.chiu.micro.user.domain.Menu;

public interface MenuWriter {

    void saveMenu(Menu menu, List<Long> hideChildren, List<Long> roleIds, List<String> roleCodes);

    void deleteMenu(Long id, List<Long> roleIds, List<String> roleCodes);
}
