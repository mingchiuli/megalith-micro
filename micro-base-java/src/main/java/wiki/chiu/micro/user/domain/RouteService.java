package wiki.chiu.micro.user.domain;

/** 网关可转发的内部服务。 */
public record RouteService(Long id, String name, String host, Integer port) {
}
