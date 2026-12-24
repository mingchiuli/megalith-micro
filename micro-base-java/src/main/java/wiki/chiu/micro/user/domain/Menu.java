package wiki.chiu.micro.user.domain;

import java.time.LocalDateTime;

/**
 * A navigation entry, without any persistence, delivery, or messaging dependency.
 */
public record Menu(
    Long id,
    Long parentId,
    String title,
    String name,
    String url,
    String component,
    Integer type,
    String icon,
    Integer orderNum,
    Integer status,
    LocalDateTime created,
    LocalDateTime updated) {

    public Menu withStatus(Integer newStatus) {
        return new Menu(
            id, parentId, title, name, url, component, type, icon, orderNum, newStatus, created,
            updated);
    }
}
