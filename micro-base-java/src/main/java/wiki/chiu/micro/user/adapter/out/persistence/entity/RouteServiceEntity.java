package wiki.chiu.micro.user.adapter.out.persistence.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "m_service", uniqueConstraints = @UniqueConstraint(columnNames = {"host", "port"}))
public class RouteServiceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(nullable = false)
    private String host;

    @Column(nullable = false)
    private Integer port;

    @Column(nullable = false, columnDefinition = "bigint default 0")
    private long revision;

    protected RouteServiceEntity() {
    }

    public RouteServiceEntity(String name, String host, Integer port) {
        this.name = name;
        this.host = host;
        this.port = port;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getHost() {
        return host;
    }

    public Integer getPort() {
        return port;
    }
}
