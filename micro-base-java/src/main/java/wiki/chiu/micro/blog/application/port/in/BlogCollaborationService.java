package wiki.chiu.micro.blog.application.port.in;

import java.util.List;

import wiki.chiu.micro.blog.application.model.CollaborationTicket;
import wiki.chiu.micro.blog.application.model.EditorBootstrap;
import wiki.chiu.micro.blog.domain.BlogIdentity;
import wiki.chiu.micro.common.enums.DataPermissionEnum;

public interface BlogCollaborationService {

    String issueReadToken(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions);

    EditorBootstrap openEditor(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions, long expiresAt);

    EditorBootstrap openCreatedDraft(
        BlogIdentity created, Long userId, List<DataPermissionEnum> dataPermissions, long expiresAt);

    CollaborationTicket issueWebSocketTicket(Long blogId, Long userId, List<DataPermissionEnum> dataPermissions,
        long expiresAt, boolean renewal);
}
