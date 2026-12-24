package wiki.chiu.micro.user.application.model;

import java.util.List;

/** Only tree edges, menu types and the keys required by both generations of Auth. */
public record MenuPreparation(List<Node> nodes, List<Long> roleIds, List<String> roleCodes) {
    public record Node(long id, long parentId, int type) {
    }
}
