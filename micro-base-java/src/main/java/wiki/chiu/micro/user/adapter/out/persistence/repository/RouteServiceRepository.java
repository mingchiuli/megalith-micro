package wiki.chiu.micro.user.adapter.out.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import wiki.chiu.micro.user.adapter.out.persistence.entity.RouteServiceEntity;

public interface RouteServiceRepository extends JpaRepository<RouteServiceEntity, Long> {

    // 与删除串行化；真实写入使返回行数不依赖 JDBC 的 matched/changed rows 设置。
    @Modifying
    @Query("update RouteServiceEntity s set s.revision = s.revision + 1 where s.id = :id")
    int guardReference(@Param("id") Long id);

    @Modifying
    @Query("""
        update RouteServiceEntity s
        set s.name = :name, s.host = :host, s.port = :port, s.revision = s.revision + 1
        where s.id = :id
        """)
    int updateDetails(@Param("id") Long id, @Param("name") String name,
        @Param("host") String host, @Param("port") Integer port);

    @Modifying
    @Query("""
        delete from RouteServiceEntity s where s.id = :id
        and not exists (select a.id from AuthorityEntity a where a.serviceId = s.id)
        """)
    int deleteUnused(@Param("id") Long id);
}
