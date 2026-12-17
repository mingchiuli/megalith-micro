package wiki.chiu.micro.user.adapter.out.persistence.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

import org.hibernate.Hibernate;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import wiki.chiu.micro.common.constant.Const;

/**
 * @Author limingjiu @Date 2024/2/21 19:12
 */
@Entity
@DynamicUpdate
@EntityListeners(AuditingEntityListener.class)
@Table(
    name = Const.AUTHORITY_TABLE,
    uniqueConstraints = {@UniqueConstraint(columnNames = "code")},
    indexes = {@Index(name = "idx_authority_service", columnList = "service_id")})
public class AuthorityEntity {

    @Id
    @Column(name = "id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code")
    private String code;

    @Column(name = "remark")
    private String remark;

    @Column(name = "prototype")
    private String protocol;

    @Column(name = "method_type")
    private String methodType;

    @Column(name = "route_pattern")
    private String routePattern;

    @Column(name = "service_id", nullable = false)
    private Long serviceId;

    @Column(name = "created", updatable = false)
    @CreatedDate
    private LocalDateTime created;

    @Column(name = "updated")
    @LastModifiedDate
    private LocalDateTime updated;

    @Column(name = "type")
    private Integer type;

    @Column(name = "status")
    private Integer status;

    public AuthorityEntity(
        Long id,
        String code,
        String remark,
        String protocol,
        String methodType,
        String routePattern,
        Long serviceId,
        LocalDateTime created,
        LocalDateTime updated,
        Integer type,
        Integer status) {
        this.id = id;
        this.code = code;
        this.remark = remark;
        this.protocol = protocol;
        this.methodType = methodType;
        this.routePattern = routePattern;
        this.serviceId = serviceId;
        this.created = created;
        this.updated = updated;
        this.type = type;
        this.status = status;
    }

    public AuthorityEntity() {
    }

    public Long getId() {
        return this.id;
    }

    public String getCode() {
        return this.code;
    }

    public String getRemark() {
        return this.remark;
    }

    public String getProtocol() {
        return this.protocol;
    }

    public String getMethodType() {
        return this.methodType;
    }

    public String getRoutePattern() {
        return this.routePattern;
    }

    public Long getServiceId() {
        return serviceId;
    }

    public LocalDateTime getCreated() {
        return this.created;
    }

    public LocalDateTime getUpdated() {
        return this.updated;
    }

    public Integer getType() {
        return type;
    }

    public Integer getStatus() {
        return this.status;
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) return false;
        AuthorityEntity that = (AuthorityEntity) o;
        return id != null && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return Hibernate.getClass(this).hashCode();
    }
}
