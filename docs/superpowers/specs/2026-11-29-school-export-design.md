# 学校管理导出 Excel — 设计（短）

日期：2026-11-29

## 意图与背景

运营需要把「学校管理」里的学校清单导出成 Excel，目前后台没有导出入口，只能由开发直连生产库临时导出。目标是在页面上提供自助导出，必须对生产系统轻量。

现状：`AdminSchoolController#list` 每次都执行 `findSchoolAccessStats()`（school ⨝ qr_code ⨝ qr_access_log 聚合）。生产量级：school 4,000 行、qr_code 3,704 行、qr_access_log 10,260 行。

## 目标

- 在学校管理页提供「导出 Excel」按钮。
- 导出**当前筛选条件下**的全部未删除学校，筛选口径与列表页一致（keyword/city/district/categoryId）。
- 列：序号、学校ID、学校名称、市州、区县、分类、有活码。
- 对生产负担最小：单次查询、流式写盘、常量内存、无异步任务。

## 非目标

- 不导出「查看/下载次数」两列（不触碰 `qr_access_log`）。
- 不导出已软删除的学校（与列表页口径一致）。
- 不做导出预览弹窗、异步任务、分页截断、导出历史。

## 方案对比

- **A. 导出列与列表页一致（含查看/下载次数）**：需复用访问统计聚合。虽然当前量级很轻，但导出与列表的负载类型相同，且用户不需要这两列。
- **B. 仅学校主数据（选定）**：只查 `school` + `school_category`，不碰访问日志表，最轻。

选择 B，原因：满足导出需求，同时彻底避开日志聚合。

## 设计

### 后端（`AdminSchoolController`）

新增 `GET /admin/schools/export`，参数 `keyword / city / district / categoryId`：

- 空串归一化为 null，与 `list` 完全一致（JPQL 的 `IS NULL` 依赖 null）。
- 数据复用现有 `schoolRepository.search(keyword, city, district, categoryId, Pageable.unpaged()).getContent()`，保证 WHERE/ORDER 与列表页不漂移，不新增重复 JPQL。
- 分类名来自 `categoryRepo.findAllByOrderBySortOrderAscName()`，构建 id→name 映射，`categoryId` 为空显示「未分类」。
- 用 `SXSSFWorkbook(200)` 写 7 列；`try/finally` 中调用 `dispose()` 删除临时文件，`close()` 释放资源。
- 文件名 `学校数据_yyyyMMdd_HHmmss.xlsx`，`Content-Disposition` 用 RFC 5987 编码（与现有导出一致）。
- `log.info` 记录操作人、筛选条件、导出行数。
- 权限：`/admin/schools/**` 已配置 `hasRole("ADMIN")`，无需改动。

### 前端（`admin/schools.html`）

在筛选表单「搜索/重置」旁加一个 `th:href` 导出链接，携带当前**已生效**的筛选值（来自 model 的 keyword/city/district/categoryId），样式与客户列表导出一致。

## 约束

- 单次点击只产生一次有索引的 `school` 查询（`idx_school_city_district` / `idx_school_name` 等已覆盖），4,000 行量级。
- 不使用 `XSSFWorkbook` 全量内存写，使用 `SXSSFWorkbook` 流式；必须 `dispose()` 清理临时文件。
- 不新增定时任务、缓存或后台线程。

## 验证

- MockMvc 测试：无筛选导出返回 200、`Content-Disposition` 含中文文件名、行数 = 未删除学校数 + 1；带 `city` 筛选时仅导出该市学校。
- 手工验证：页面上按市州筛选后点导出，文件与列表一致。
