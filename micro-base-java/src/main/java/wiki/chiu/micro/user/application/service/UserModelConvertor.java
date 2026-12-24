package wiki.chiu.micro.user.application.service;

import java.util.List;

import wiki.chiu.micro.user.application.model.AuthorityDraft;
import wiki.chiu.micro.user.application.model.MenuDraft;
import wiki.chiu.micro.user.application.model.MenuNode;
import wiki.chiu.micro.user.application.model.MenuSelection;
import wiki.chiu.micro.user.application.model.RegistrationDraft;
import wiki.chiu.micro.user.application.model.RoleDraft;
import wiki.chiu.micro.user.application.model.UserDraft;
import wiki.chiu.micro.user.domain.Authority;
import wiki.chiu.micro.user.domain.Menu;
import wiki.chiu.micro.user.domain.Role;
import wiki.chiu.micro.user.domain.User;

public final class UserModelConvertor {

    private UserModelConvertor() {
    }

    public static User toUser(UserDraft draft) {
        return new User(
            draft.id(),
            draft.username(),
            draft.nickname(),
            draft.avatar(),
            draft.email(),
            draft.phone(),
            draft.password(),
            draft.status(),
            null,
            null,
            null,
            null);
    }

    public static Role mergeInto(RoleDraft draft, Role dealRole) {
        return new Role(
            draft.id(), draft.name(), draft.code(), draft.remark(), dealRole.created(), dealRole.updated(), draft.status());
    }

    public static Menu toMenu(MenuDraft draft) {
        return new Menu(
            draft.id(),
            draft.parentId(),
            draft.title(),
            draft.name(),
            draft.url(),
            draft.component(),
            draft.type(),
            draft.icon(),
            draft.orderNum(),
            draft.status(),
            null,
            null);
    }

    public static Authority toAuthority(AuthorityDraft draft) {
        return new Authority(
            draft.id(),
            draft.code(),
            draft.remark(),
            draft.protocol(),
            draft.methodType(),
            draft.routePattern(),
            draft.serviceId(),
            null,
            null,
            draft.type(),
            draft.status());
    }

    public static UserDraft toUserDraft(
        RegistrationDraft request,
        Long existingId,
        Integer status,
        List<String> roles) {
        return new UserDraft(
            existingId, request.username(), request.nickname(), request.avatar(), request.password(), request.email(), request.phone(), status, roles);
    }

    public static List<MenuSelection> toSelections(
        List<MenuNode> nodes, List<Long> menuIdsByRole) {
        return nodes.stream()
            .map(
                node ->
                    new MenuSelection(
                        node.menu().id(),
                        node.menu().title(),
                        menuIdsByRole.contains(node.menu().id()),
                        toSelections(node.children(), menuIdsByRole)))
            .toList();
    }
}
