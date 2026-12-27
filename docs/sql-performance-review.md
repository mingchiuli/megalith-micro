# SQL / JPA 审查记录

本文记录生产代码中 SQL、JPA 仓库、持久化调用链、实体索引和事务边界的审查结果。
`micro-base-java` 负责用户、博客和 outbox 的关系库访问。结论来自代码检查和隔离 MariaDB 集成测试，未对生产数据库做压测或变更。

## 已处理的问题

| 优先级 | 位置与问题 | 处理结果 |
| --- | --- | --- |
| 高 | 博客删除准备逐篇读取发布版本、敏感片段或草稿 | 一条 SQL 读取目标；每 100 篇合并四类子表删除，保留逐篇版本校验及两条事件 |
| 高 | 博客导出逐篇读取身份和全部版本 | 每 20 篇一次搜索取 ID，再用一次 SQL 读取获准导出的版本，保持搜索顺序 |
| 高 | 菜单、账号、注册和权限变更重复读取 | 每次写前一次准备查询；写后刷新列表或注册后登录另计一次读取 |
| 高 | 博客草稿、版本及片段的派生删除先加载实体再逐条删除 | 改成 JPQL 批量 DELETE，保留博客版本校验和同事务 outbox；新版本直接插入片段 |
| 高 | 每次保存都删除并逐行重写敏感区间 | 对比原草稿与提交的区间集合，未变不写，清空只删除。草稿、版本与恢复共用每批最多 256 个区间的参数化多值 INSERT |
| 高 | 用户、角色、菜单和权限对已有 ID 使用 `save`，经 `merge` 隐式读取 | 新增仍使用 JPA 持久化；更新使用 JPQL，显式维护更新时间，目标消失时整单回滚 |
| 高 | 用户更新可能回写准备数据时的旧登录时间 | 资料更新不修改 `lastLogin`，保留原创建时间 |
| 高 | 博客恢复把已删除的自增 ID 当作 detached entity 合并 | 用 HQL INSERT 保留原 ID，再关联发布版本；重复恢复冲突并整体回滚 |
| 中 | 用户、角色分页只按创建时间排序 | 增加 ID 排序，复用现有索引 |
| 中 | 密码锁定使用原生 MariaDB UPDATE | 改为实体 HQL，仍由数据库计算截止时间，保留微秒精度及并发条件 |
| 中 | 草稿、版本的普通索引与唯一索引重复 | 实体只声明唯一索引；提供检查唯一索引后才删除普通索引的部署脚本 |
| 低 | 简单 ID 投影手写查询、版本映射重复扫描片段 | 改为派生 record 投影，补 AOT hints；按版本 ID 一次分组片段 |

发布内容与删除事件保留已经读取的敏感片段，防止删除后恢复时丢失片段数据。

## 保留的实现与限制

文章写入预算按操作前的一条读取和写事务内的 DML 分开统计。`BlogIndexQueriesIntegrationTest`
使用 MariaDB 会话计数器覆盖 JDBC 和 JPA：未变化的草稿区间对应 3 条写 SQL；替换 100 个
区间并创建版本为 7 条；替换 257 个并创建版本为 9 条。事务控制、异步消费和返回列表另计。

- 禁止显式连表，覆盖 Spring Data、`JdbcClient` 和迁移 SQL。允许标量子查询、`EXISTS`、
  `IN` 和 `UNION ALL`；多组结果在持久化转换层组装，不按行回源。
  批量 DELETE、原子计数、乐观版本条件更新、复杂 outbox 查询主要使用 JPQL；
  恢复指定 ID 使用 HQL INSERT，角色编码并发校验使用 MariaDB 原生 SQL。
- outbox 的轮询、聚合顺序和管理索引已有 MariaDB EXPLAIN 验证，保留原实现。
- 现有 ID 游标扫描与 `List + Pageable` 保留，不改成需要额外 COUNT 的 Page 查询。
- 自增主键保持不变；不宣称 `saveAll` 是单条 INSERT，也不通过单独开启 JDBC batch 参数承诺批量插入收益。
- 完整导出中博客按 20 篇分批，每篇导出完整版本历史；用户等 SQL 导出读取完整集合。
- SQL 导出文本、测试造数和部署 DDL 是有明确用途的 SQL，继续保留。

## 部署索引清理

对仍存在冗余普通索引的博客数据库，先部署当前实体映射，再执行
[索引清理脚本](sql/drop-redundant-blog-indexes.sql)。
脚本可重复执行；如果没有等价的唯一索引，就跳过删除。Hibernate `hbm2ddl update` 不会代替这一步。
DDL 独立提交；集成测试在隔离数据库中验证脚本行为，不代表业务数据库已执行清理。

## 验证

```bash
./gradlew :micro-base-java:check :micro-base-java:integrationTest
SPRING_JPA_PROPERTIES_HIBERNATE_HBM2DDL_AUTO=none \
SPRING_JPA_DATABASE_PLATFORM=org.hibernate.dialect.MariaDBDialect \
  ./gradlew :micro-base-java:compileAotJava
```

MariaDB 持久化集成测试覆盖实际 SELECT 数量、无 SELECT 的更新和删除、
缺失发布版本回退、版本冲突及 outbox 失败回滚、密码并发锁定与过期解锁、原 ID 恢复与重复恢复。
索引脚本测试覆盖重复执行及缺少唯一索引时跳过删除，并用每表 20,000 行数据验证唯一索引查询计划。
单测还覆盖导出搜索顺序和权限范围、record 投影的 AOT hints。上述命令运行 ArchUnit、
Spring 测试 AOT、主应用 AOT 生成和编译；它们不构建 Native Image。
