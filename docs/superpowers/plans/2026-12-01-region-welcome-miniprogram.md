# 地区欢迎语 + 小程序卡 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 按区县配置覆盖新客户欢迎语文案，并在 `send_welcome_msg` 中原生追加一张小程序卡；未配置的区县行为完全不变。

**Architecture:** 新增 `region_welcome_config` 表与 `/admin/region-welcome` 管理页。封面本地文件经 `FileStorageService` 存为「存储键 + 访问地址」，保存配置时预上传企微临时素材并缓存 `media_id`，每日保温任务续期；发送路径只读缓存，命中则覆盖文案并在表单卡后追加小程序卡，带卡发送失败时去卡重试一次。

**Tech Stack:** Spring Boot (Java 17) / Spring Data JPA / Thymeleaf / Flyway / H2（测试）/ JUnit 5 + Mockito + MockMvc + MockRestServiceServer。

**Spec:** `docs/superpowers/specs/2026-12-01-region-welcome-miniprogram-design.md`

## Global Constraints

- 不加 JPA 关系注解，只用显式外键 ID 字段（CLAUDE.md 既定决策）。
- 迁移文件固定为 `V24__region_welcome_config.sql`；同时同步 `src/test/resources/schema-test.sql` 与 `src/main/resources/schema.sql`。
- 发送路径绝不做「读封面字节 + 上传素材」的网络往返，只用行内缓存的 `mp_pic_media_id`。
- 地区匹配：保存与查询都将城市/区县 `trim()` 后严格相等；不做别名、模糊、市级批量。
- 欢迎语文案 ≤500 字符；小程序标题 UTF-8 ≤64 字节；封面仅 jpg/jpeg/png 且 ≤10MB。
- 企微临时素材按 3 天有效；保温任务重传上传时间超过 2 天的启用配置，双节点同一时刻只跑一次。
- 附件顺序固定：表单 link 卡在前、小程序卡在后，最多 2 个。
- 带小程序卡的 `send_welcome_msg` 抛异常 → 去掉小程序卡重试一次；仍失败才进入现有 `sendMessage` / `sendTextCard` 降级路径。
- 只有 `qr_code_id` 非空的扫码添加事件才查询地区配置；手动加好友、名片/群聊推荐等行为不变。
- 生产部署由用户执行；本计划只交付代码与测试，不代为部署/重启。

## Review Focus

1. 配置或活码地区带首尾空格：期望 trim 后仍命中，而不是静默不生效。
2. 同一区县重复保存（含并发）：期望页面给友好错误，唯一约束兜底，不抛 500。
3. 封面文件在存储中丢失（OSS 对象/本地文件被删）：期望保存与发送不受影响，素材状态显示「缺失」，保温计失败并合并为每日一条告警。
4. 标题按 UTF-8 字节限制：22 个汉字（66 字节）必须拒绝，21 个（63 字节）通过。
5. 无活码的添加事件（`qr_code_id` 为空）：期望不查地区配置、不改文案、不加卡。

---

### Task 1: 表结构、实体与仓储

**Files:**
- Create: `src/main/resources/db/migration/V24__region_welcome_config.sql`
- Modify: `src/main/resources/schema.sql`（`district_manager` 建表块附近）
- Modify: `src/test/resources/schema-test.sql`（`district_manager` 块之后）
- Create: `src/main/java/com/bookstore/qrcode/entity/RegionWelcomeConfig.java`
- Create: `src/main/java/com/bookstore/qrcode/repository/RegionWelcomeConfigRepository.java`
- Test: `src/test/java/com/bookstore/qrcode/repository/RegionWelcomeConfigRepositoryTest.java`

**Interfaces:**
- Produces:
  - `RegionWelcomeConfig`（Lombok `@Data @NoArgsConstructor @AllArgsConstructor @Builder`）：`Long id`, `String regionCity`, `String regionDistrict`, `String welcomeText`, `String mpAppid`, `String mpPage`, `String mpTitle`, `String mpCoverUrl`, `String mpCoverKey`, `String mpPicMediaId`, `LocalDateTime mpMediaUploadedAt`, `Boolean enabled`, `LocalDateTime createdAt`, `LocalDateTime updatedAt`；`@PrePersist`/`@PreUpdate` 维护时间戳。
  - `RegionWelcomeConfigRepository extends JpaRepository<RegionWelcomeConfig, Long>`：
    - `Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrict(String regionCity, String regionDistrict)`
    - `Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrictAndEnabledTrue(String regionCity, String regionDistrict)`
    - `List<RegionWelcomeConfig> findByEnabledTrue()`
    - `boolean existsByRegionCityAndRegionDistrict(String regionCity, String regionDistrict)`
    - `boolean existsByRegionCityAndRegionDistrictAndIdNot(String regionCity, String regionDistrict, Long id)`
    - `List<RegionWelcomeConfig> findAllByOrderByRegionCityAscRegionDistrictAsc()`

- [ ] **Step 1: 写失败的仓储测试**

`RegionWelcomeConfigRepositoryTest` 继承 `BaseIntegrationTest`（`com.bookstore.qrcode.integration.BaseIntegrationTest`），`@Autowired` 注入仓储，`@BeforeEach` 执行 `repo.deleteAll()`。至少覆盖：

```java
@Test
void duplicateCityDistrictIsRejectedByUniqueConstraint() {
    repo.save(RegionWelcomeConfig.builder()
        .regionCity("佛山市").regionDistrict("禅城区").enabled(true).build());
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
        () -> repo.saveAndFlush(RegionWelcomeConfig.builder()
            .regionCity("佛山市").regionDistrict("禅城区").enabled(true).build()));
}

@Test
void disabledRowIsNotReturnedByEnabledLookup() {
    repo.save(RegionWelcomeConfig.builder()
        .regionCity("佛山市").regionDistrict("南海区").enabled(false).build());
    assertTrue(repo.findByRegionCityAndRegionDistrictAndEnabledTrue("佛山市", "南海区").isEmpty());
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigRepositoryTest test`
Expected: FAIL —— 实体/仓储不存在或 H2 表不存在。

- [ ] **Step 3: 写迁移与实体、仓储**

`V24__region_welcome_config.sql`（`schema.sql` 使用同样结构与 COMMENT；`schema-test.sql` 用 `TIMESTAMP` 且去掉 MySQL `COMMENT`/`ENGINE`）：

```sql
CREATE TABLE IF NOT EXISTS region_welcome_config (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city         VARCHAR(50)  NOT NULL COMMENT '城市',
    region_district     VARCHAR(50)  NOT NULL COMMENT '区县',
    welcome_text        VARCHAR(500) COMMENT '覆盖用欢迎语文案',
    mp_appid            VARCHAR(64)  COMMENT '小程序 appid',
    mp_page             VARCHAR(512) COMMENT '小程序落地页',
    mp_title            VARCHAR(64)  COMMENT '小程序卡标题',
    mp_cover_url        VARCHAR(512) COMMENT '封面访问地址',
    mp_cover_key        VARCHAR(512) COMMENT '封面存储键',
    mp_pic_media_id     VARCHAR(512) COMMENT '企微临时素材 media_id',
    mp_media_uploaded_at DATETIME    COMMENT '素材上传时间',
    enabled             BOOLEAN      NOT NULL DEFAULT TRUE COMMENT '启用开关',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT uk_region_welcome UNIQUE (region_city, region_district),
    INDEX idx_rwc_city (region_city)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区欢迎语与小程序卡配置';
```

实体按 `DistrictManager.java` 模式；URL 长度 512、文本长度 500、标题 64、appid 64。`schema-test.sql` 版本：

```sql
CREATE TABLE IF NOT EXISTS region_welcome_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL,
    region_district VARCHAR(50) NOT NULL,
    welcome_text VARCHAR(500),
    mp_appid VARCHAR(64),
    mp_page VARCHAR(512),
    mp_title VARCHAR(64),
    mp_cover_url VARCHAR(512),
    mp_cover_key VARCHAR(512),
    mp_pic_media_id VARCHAR(512),
    mp_media_uploaded_at TIMESTAMP,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_region_welcome UNIQUE (region_city, region_district)
);
CREATE INDEX IF NOT EXISTS idx_rwc_city ON region_welcome_config (region_city);
```

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigRepositoryTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/resources/db/migration/V24__region_welcome_config.sql src/main/resources/schema.sql src/test/resources/schema-test.sql src/main/java/com/bookstore/qrcode/entity/RegionWelcomeConfig.java src/main/java/com/bookstore/qrcode/repository/RegionWelcomeConfigRepository.java src/test/java/com/bookstore/qrcode/repository/RegionWelcomeConfigRepositoryTest.java
git commit -m "feat: 地区欢迎语配置表与仓储"
```

---

### Task 2: FileStorageService 存储键 API

**Files:**
- Modify: `src/main/java/com/bookstore/qrcode/service/FileStorageService.java`
- Test: `src/test/java/com/bookstore/qrcode/service/FileStorageServiceKeyTest.java`

**Interfaces:**
- Consumes: 现有 `store(MultipartFile, String)` 的 URL 语义（OSS 绝对 URL / 本地 `/uploads/{dirKey}/{filename}`）。
- Produces:
  - `FileStorageService` 内嵌 `public record StoredImage(String url, String key) {}`
  - `public StoredImage storeWithKey(MultipartFile file, String dirKey)`
  - `public byte[] readBytesByKey(String key)` —— 不存在/空白返回 `null`
  - `public void deleteByKey(String key)` —— 失败只记 `warn`，不抛
  - `localDir` 支持新的 `"mp-covers"`，新增配置 `@Value("${upload.mp-covers-dir:./data/uploads/mp-covers}") private String mpCoverDir;`

**存储键统一为** `dirKey + "/" + filename`；OSS 直接作为 object key，本地由 `localDir(dirKey)` 解析目录。

- [ ] **Step 1: 写失败的存储键测试**

测试关闭 OSS（测试环境无 `oss.*` 配置），用 `@TempDir` + `ReflectionTestUtils.setField(service, "mpCoverDir", tempDir.toString())`：

```java
@Test
void storeReadDeleteByKeyRoundTrips() throws Exception {
    var file = new MockMultipartFile("f", "a.jpg", "image/jpeg", "hello".getBytes());
    var stored = service.storeWithKey(file, "mp-covers");
    assertTrue(stored.key().startsWith("mp-covers/"));
    assertArrayEquals("hello".getBytes(), service.readBytesByKey(stored.key()));
    service.deleteByKey(stored.key());
    assertNull(service.readBytesByKey(stored.key()));
}

@Test
void storeStillWritesUnderMpCoversDir() {
    var file = new MockMultipartFile("f", "b.png", "image/png", "x".getBytes());
    String url = service.store(file, "mp-covers");
    assertTrue(url.startsWith("/uploads/mp-covers/"));
    String filename = url.substring(url.lastIndexOf('/') + 1);
    assertTrue(Files.exists(tempDir.resolve(filename)));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=FileStorageServiceKeyTest test`
Expected: FAIL —— `storeWithKey` 等不存在；第二例证明旧 API 仍可用。

- [ ] **Step 3: 实现**

- `store(file, dirKey)` 改为 `return storeWithKey(file, dirKey).url();`，行为不变。
- `storeWithKey` 复用现有扩展名校验与 UUID 文件名，OSS 存 `objectKey` 并返回 `url=publicBaseUrl()+"/"+objectKey`；本地 `transferTo` 后返回 `url="/uploads/"+objectKey`、`key=objectKey`。
- `readBytesByKey`：OSS 用 `oss.getObject(bucket, key)` 的 `OSSObject#getObjectContent().readAllBytes()`，`finally` 里 `shutdown`；本地按 `key` 的 `dirKey/filename` 定位。空 key 或文件不存在返回 `null`。
- `deleteByKey`：OSS `deleteObject`；本地 `Files.deleteIfExists`；异常吞掉并 `log.warn`。
- `localDir`：`"card-pics"`→`cardPicDir`，`"mp-covers"`→`mpCoverDir`，其余→`gradeCoverDir`。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=FileStorageServiceKeyTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/service/FileStorageService.java src/test/java/com/bookstore/qrcode/service/FileStorageServiceKeyTest.java
git commit -m "feat: 图片存储支持存储键读写与删除"
```

---

### Task 3: WecomApiClient 上传图片素材

**Files:**
- Modify: `src/main/java/com/bookstore/qrcode/wecom/WecomApiClient.java`
- Test: `src/test/java/com/bookstore/qrcode/wecom/WecomApiClientUploadMediaImageTest.java`

**Interfaces:**
- Produces: `public String uploadMediaImage(byte[] bytes, String filename)` —— 返回企微 `media_id`；非零 errcode 走现有 `parseAndCheck` 抛 `WecomApiException` 子类；网络/序列化异常包装为 `WecomTransientException(-1, "上传图片素材失败: ...", null)`。

- [ ] **Step 1: 写失败的客户端测试**

仿 `WecomApiClientTransferResultTest`：预置 `accessToken=test_token`，用反射取 `restTemplate` 并绑定 `MockRestServiceServer`。

```java
@Test
void uploadsImageAsMultipartAndReturnsMediaId() {
    server.expect(requestTo("https://qyapi.weixin.qq.com/cgi-bin/media/upload?access_token=test_token&type=image"))
        .andExpect(MockRestRequestMatchers.header("Content-Type", containsString("multipart/form-data")))
        .andRespond(withSuccess("{\"errcode\":0,\"media_id\":\"MEDIA1\",\"type\":\"image\"}", MediaType.APPLICATION_JSON));
    assertEquals("MEDIA1", client.uploadMediaImage("img".getBytes(), "cover.jpg"));
    server.verify();
}

@Test
void nonZeroErrcodeThrows() {
    server.expect(requestTo("https://qyapi.weixin.qq.com/cgi-bin/media/upload?access_token=test_token&type=image"))
        .andRespond(withSuccess("{\"errcode\":40004,\"errmsg\":\"invalid media type\"}", MediaType.APPLICATION_JSON));
    assertThrows(WecomPermanentException.class,
        () -> client.uploadMediaImage("img".getBytes(), "cover.jpg"));
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=WecomApiClientUploadMediaImageTest test`
Expected: FAIL —— 方法不存在。

- [ ] **Step 3: 实现 `uploadMediaImage`**

`POST {BASE_URL}/media/upload?access_token=...&type=image`，multipart body 字段名 `media`：用 `LinkedMultiValueMap`，值为匿名 `ByteArrayResource` 并覆写 `getFilename()` 返回 `filename`；`HttpHeaders` 设 `MediaType.MULTIPART_FORM_DATA`；`restTemplate.postForObject` 后 `parseAndCheck(resp, "上传图片素材")`，取 `media_id`。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=WecomApiClientUploadMediaImageTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/wecom/WecomApiClient.java src/test/java/com/bookstore/qrcode/wecom/WecomApiClientUploadMediaImageTest.java
git commit -m "feat: 企微图片素材上传"
```

---

### Task 4: 配置服务 — 校验、增删改、保存时预上传素材

**Files:**
- Create: `src/main/java/com/bookstore/qrcode/service/RegionWelcomeConfigService.java`
- Test: `src/test/java/com/bookstore/qrcode/service/RegionWelcomeConfigServiceSaveTest.java`

**Interfaces:**
- Consumes: Task 1 仓储、Task 2 `FileStorageService.storeWithKey/deleteByKey/readBytesByKey`、Task 3 `WecomApiClient.uploadMediaImage`。
- Produces（Task 5/7/8 使用）:
  - `public record ConfigForm(String regionCity, String regionDistrict, String welcomeText, String mpAppid, String mpPage, String mpTitle, Boolean enabled, MultipartFile cover) {}`
  - `public record SaveResult(RegionWelcomeConfig config, boolean mediaUploadFailed) {}`
  - `public SaveResult create(ConfigForm form)`
  - `public SaveResult update(Long id, ConfigForm form)`
  - `public void delete(Long id)`
  - `public boolean reuploadCover(Long id)`
  - `public List<RegionWelcomeConfig> findAll()`
  - `public RegionWelcomeConfig get(Long id)` —— 不存在抛 `IllegalArgumentException("配置不存在")`
  - 常量：`WELCOME_TEXT_MAX = 500`、`TITLE_MAX_BYTES = 64`、`COVER_MAX_BYTES = 10 * 1024 * 1024`、允许扩展名 `jpg/jpeg/png`。

**校验规则（全部抛 `IllegalArgumentException`，消息为页面提示）：**
- 城市/区县 trim 后必填；`(city,district)` 唯一（create 用 exists；update 用 `existsBy...AndIdNot`）。
- 兜底捕获保存时的 `DataIntegrityViolationException`，转成 `IllegalArgumentException("该区县已存在配置")`。
- `welcomeText.length() > 500` → 拒绝。
- `mpTitle.getBytes(StandardCharsets.UTF_8).length > 64` → 拒绝。
- 封面扩展名不在 `jpg/jpeg/png` 或 `cover.getSize() > 10MB` → 拒绝。
- `storeWithKey` 抛异常时包装为 `IllegalArgumentException("封面保存失败: " + 原因)`，不落库（避免页面 500）。

**保存语义：**
- 新建/编辑时选了封面：`storeWithKey(cover, "mp-covers")` → 写入 `mp_cover_url/mp_cover_key` → 旧 key 用 `deleteByKey` 删除（失败只留孤儿）→ 立即 `uploadMedia`。
- 编辑未选封面：保留原封面与 `mp_pic_media_id/mp_media_uploaded_at`，不重传。
- `uploadMedia` 失败：清空 `mp_pic_media_id` 与 `mp_media_uploaded_at` 并保存，`SaveResult.mediaUploadFailed=true`，不抛异常。
- 方法**不加**类级 `@Transactional`：素材上传失败时字段与封面仍需落库（每次 `repository.save` 独立提交）。

- [ ] **Step 1: 写失败的保存测试**

`RegionWelcomeConfigServiceSaveTest` 用 `@ExtendWith(MockitoExtension.class)`，mock 仓储/存储/企微客户端；`@BeforeEach` 里 `when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));`，避免 mock 返回 null；`form(...)` 辅助方法填合法城市/区县。至少：

```java
@Test
void titleOver64Utf8BytesIsRejected() {
    String title22Chinese = "一二三四五六七八九十一二三四五六七八九十一二"; // 22 字 = 66 字节
    var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form(title22Chinese)));
    assertTrue(ex.getMessage().contains("64"));
}

@Test
void mediaUploadFailureKeepsConfigAndClearsMedia() {
    when(storage.storeWithKey(any(), eq("mp-covers")))
        .thenReturn(new FileStorageService.StoredImage("http://x/c.jpg", "mp-covers/c.jpg"));
    when(storage.readBytesByKey("mp-covers/c.jpg")).thenReturn("img".getBytes());
    when(wecomApi.uploadMediaImage(any(), any())).thenThrow(new RuntimeException("boom"));

    var result = service.create(form("标题"));

    assertTrue(result.mediaUploadFailed());
    assertNull(result.config().getMpPicMediaId());
    assertNotNull(result.config().getMpCoverKey());
    verify(repo, atLeastOnce()).save(any());
}
```

（该用例的 `form("标题")` 需带一张 `MockMultipartFile` 封面，才会走 `storeWithKey`。）

其余断言：`create` trim 城市/区县且 `enabled` 默认 true；重复区县拒绝；欢迎语 501 字拒绝；封面错误扩展名/超 10MB 拒绝；存储抛异常时转 `IllegalArgumentException("封面保存失败…")` 且 `verify(repo, never()).save(...)`；`update` 不换封面时 `verify(wecomApi, never()).uploadMediaImage(...)`；换封面时删除旧 key；`repo.save` 抛 `DataIntegrityViolationException` 时转为「该区县已存在配置」。

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigServiceSaveTest test`
Expected: FAIL —— 服务类不存在。

- [ ] **Step 3: 实现服务（本任务范围）**

实现上述签名与语义；`normalize(ConfigForm)` 做 trim 并把空白文本转 `null`；`uploadMedia(cfg)` 私有方法按「读字节 → 上传 → 写回 id/time → save；失败清空并 save」实现。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigServiceSaveTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/service/RegionWelcomeConfigService.java src/test/java/com/bookstore/qrcode/service/RegionWelcomeConfigServiceSaveTest.java
git commit -m "feat: 地区欢迎语配置服务与保存时素材预上传"
```

---

### Task 5: 配置服务 — 发送查询、附件构造、素材状态、保温

**Files:**
- Modify: `src/main/java/com/bookstore/qrcode/service/RegionWelcomeConfigService.java`
- Test: `src/test/java/com/bookstore/qrcode/service/RegionWelcomeConfigServiceSendTest.java`

**Interfaces:**
- Produces:
  - `public Optional<RegionWelcomeConfig> findEnabled(String regionCity, String regionDistrict)` —— 两边 trim；DB 异常按未命中处理并 `log.warn`。
  - `public Map<String, Object> buildMiniProgramAttachment(RegionWelcomeConfig cfg)` —— 不可用时返回 `null` 并 `log.warn("跳过小程序卡: {}-{}, 原因=...")`。
  - `public MediaStatus mediaStatus(RegionWelcomeConfig cfg)`
  - 服务内嵌 `public enum MediaStatus { VALID("有效", "bg-success"), EXPIRING("即将过期", "bg-warning text-dark"), EXPIRED("已过期", "bg-danger"), MISSING("缺失", "bg-secondary"); public final String label; public final String cssClass; }`（构造器赋值）
  - `public int warmExpiredMedia()` —— 返回重传失败条数。
  - 常量：`MINIPROGRAM_MEDIA_TTL = Duration.ofDays(3)`、`MEDIA_WARM_AGE = Duration.ofDays(2)`。

**判定口径：**
- 附件可用 = `enabled` 为 true、`mpAppid/mpPage/mpTitle/mpPicMediaId` 非空、`mpMediaUploadedAt` 非空且 `!uploadedAt.plusDays(3).isBefore(now)`（即 ≤3 天）。
- 附件结构：`{"msgtype":"miniprogram","miniprogram":{"title","appid","page","pic_media_id"}}`（`LinkedHashMap`）。
- 状态：无 media_id 或上传时间为空 → `MISSING`；age `< 2 天` → `VALID`；`≤ 3 天` → `EXPIRING`；`> 3 天` → `EXPIRED`。
- 保温：遍历 `repo.findByEnabledTrue()`，有 `mpCoverKey` 且（上传时间为空 或 早于 `now-2d`）→ `uploadMedia`；失败计数 +1；无 key 跳过。

- [ ] **Step 1: 写失败的发送测试**

`@BeforeEach` 构造的 `cfg` 需填齐 `mpAppid="wx-test"`、`mpPage="pages/index/index"`、`mpTitle="卡片"`、`mpPicMediaId="MEDIA1"`、`enabled=true`，否则用例会因参数不全而「因错误原因通过」。`staleCfg` 的上传时间为 `now-3d`，`freshCfg` 为 `now-1h`。

```java
@Test
void findEnabledTrimsBothSides() {
    when(repo.findByRegionCityAndRegionDistrictAndEnabledTrue("佛山市", "禅城区"))
        .thenReturn(Optional.of(cfg));
    assertTrue(service.findEnabled(" 佛山市 ", "禅城区 ").isPresent());
}

@Test
void attachmentIsSkippedWhenMediaOlderThanThreeDays() {
    cfg.setMpMediaUploadedAt(LocalDateTime.now().minusDays(3).minusHours(1));
    assertNull(service.buildMiniProgramAttachment(cfg));
}

@Test
void warmReuploadsOnlyEnabledRowsOlderThanTwoDays() {
    when(repo.findByEnabledTrue()).thenReturn(List.of(staleCfg, freshCfg));
    when(storage.readBytesByKey(anyString())).thenReturn("img".getBytes());
    when(wecomApi.uploadMediaImage(any(), any())).thenReturn("M2");
    assertEquals(0, service.warmExpiredMedia());
    verify(wecomApi, times(1)).uploadMediaImage(any(), any());
}

@Test
void warmMissingBytesCountsAsFailure() {
    when(repo.findByEnabledTrue()).thenReturn(List.of(staleCfg));
    when(storage.readBytesByKey(anyString())).thenReturn(null);
    assertEquals(1, service.warmExpiredMedia());
}
```

其余断言：`findEnabled` 仓储抛异常时返回 `Optional.empty()` 且不冒泡；完整配置返回 `msgtype=miniprogram` 且四个字段正确；缺 appid/page/title 任一返回 null；media 2.5 天有效；状态四个边界；`warmExpiredMedia` 中未启用的行不会被查（以 `findByEnabledTrue` mock 为准）。

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigServiceSendTest test`
Expected: FAIL —— 方法不存在。

- [ ] **Step 3: 实现**

按上述口径实现四个方法；`warmExpiredMedia` 不抛异常，单行失败只记 `log.error` 并计数。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=RegionWelcomeConfigServiceSendTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/service/RegionWelcomeConfigService.java src/test/java/com/bookstore/qrcode/service/RegionWelcomeConfigServiceSendTest.java
git commit -m "feat: 地区欢迎语发送查询、素材状态与保温"
```

---

### Task 6: OutboundMsgWorker 接入覆盖与小程序卡

**Files:**
- Modify: `src/main/java/com/bookstore/qrcode/worker/OutboundMsgWorker.java`
- Test: `src/test/java/com/bookstore/qrcode/integration/RegionWelcomeSendingTest.java`

**Interfaces:**
- Consumes: `RegionWelcomeConfigService.findEnabled` / `buildMiniProgramAttachment`；现有 `wecomApi.sendWelcomeMsg(String, String, List)`。
- Produces: 无新公开签名。

**改动点（精确位置）：**
- 字段注入 `RegionWelcomeConfigService regionWelcomeService`（类用 `@RequiredArgsConstructor`）。
- `OutboundMsgWorker.java:210-250`：声明 `String regionCity = null; String regionDistrict = null;`，在 `qr != null` 时从活码取值；在 L4 默认文案解析之后、变量替换（`266-268`）之前：
  ```java
  RegionWelcomeConfig regionCfg = null;
  if (qrCodeId != null && regionCity != null && regionDistrict != null) {
      regionCfg = regionWelcomeService.findEnabled(regionCity, regionDistrict).orElse(null);
      if (regionCfg != null && !isBlank(regionCfg.getWelcomeText())) {
          welcomeText = regionCfg.getWelcomeText();
      }
  }
  Map<String, Object> mpAttach = regionWelcomeService.buildMiniProgramAttachment(regionCfg);
  ```
  随后原有 `{{school_name}}` / `{{teacher_name}}` 替换照常执行。
- `OutboundMsgWorker.java:292-330`：附件改为 `ArrayList`，先加 `formAttach` 再加 `mpAttach`，空则传 `null`；发送失败时若 `mpAttach != null`，用「仅表单卡」的附件重试一次 `sendWelcomeMsg`，成功置 `sent=true`，仍失败才走原有降级日志。降级 `sendMessage` / `sendTextCard` 路径（`331-368`）不加小程序卡。

核心发送块：

```java
List<Map<String, Object>> attachments = new ArrayList<>();
if (formAttach != null) attachments.add(formAttach);
if (mpAttach != null) attachments.add(mpAttach);
List<Map<String, Object>> sendAttachments = attachments.isEmpty() ? null : attachments;
...
try {
    wecomApi.sendWelcomeMsg(welcomeCode, welcomeText, sendAttachments);
    sent = true;
} catch (Exception e) {
    if (mpAttach != null) {
        log.warn("带小程序卡的 send_welcome_msg 失败，去掉小程序卡重试一次: external={}", externalUserId, e);
        try {
            wecomApi.sendWelcomeMsg(welcomeCode, welcomeText,
                formAttach != null ? List.of(formAttach) : null);
            sent = true;
        } catch (Exception retryEx) {
            log.warn("去掉小程序卡重试仍失败，降级到 sendMessage: external={}", externalUserId, retryEx);
        }
    } else {
        log.warn("send_welcome_msg 失败，降级到 sendMessage: external={}", externalUserId, e);
    }
}
```

- [ ] **Step 1: 写失败的集成测试**

`RegionWelcomeSendingTest extends BaseIntegrationTest`，`@Import(WecomApiMockConfig.class)`，`@Autowired WecomApiClient wecomApi`、`QrCodeRepository`、`RegionWelcomeConfigRepository`；`@BeforeEach` 执行 `reset(wecomApi)`、`WecomApiMockConfig.reapplyBaseStubs(wecomApi)`、`regionRepo.deleteAll()`；反射调用 `processEvent(String)`（同 `OutboundMsgSendingTest`）。种子数据注意：QrCode 显式设置 `regionCity/regionDistrict` 并保存；`RegionWelcomeConfig.builder().enabled(true)`（DB 非空）；stub `getUserSimplelist` 返回 `{"userlist":[{"userid":"u1","name":"张三"}]}` 以固定老师名；表单模板需存在且活码绑定 `formTemplateId`，才有 link 卡。

```java
@Test
void overridesTextAndAppendsMiniProgramAfterForm() throws Exception {
    // 活码 regionCity=佛山市 regionDistrict=禅城区，绑定表单模板；
    // 配置启用、welcomeText="您好 {{school_name}}的{{teacher_name}}老师"、media 为 1 小时前
    invoke(eventWithQrAndWelcomeCode("wc"));

    ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
    verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("您好 XX学校的张三老师"), captor.capture());
    assertEquals(2, captor.getValue().size());
    assertEquals("link", captor.getValue().get(0).get("msgtype"));
    assertEquals("miniprogram", captor.getValue().get(1).get("msgtype"));
    Map<?, ?> mp = (Map<?, ?>) captor.getValue().get(1).get("miniprogram");
    assertEquals("wx-test", mp.get("appid"));
    assertEquals("MEDIA1", mp.get("pic_media_id"));
}
```

同文件其余用例：
- `enabled=false` 与「区县未配置」→ 文案走原继承链，附件只有 link。
- 配置缺 `mp_appid` → 只有 link。
- `mpMediaUploadedAt = now-4d` → 只有 link。
- `doThrow(new WecomTransientException(-1, "boom", null)).doNothing().when(wecomApi).sendWelcomeMsg(any(), any(), any())`（首个参数匹配带卡调用）→ 共 2 次调用，第二次附件仅 1 个 link；`sendMessage` 未被调用。
- 事件无 `qr_code_id` → 文案为系统默认，`sendWelcomeMsg` 收到 `attachments=null`（无表单模板时），不出现 miniprogram。

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=RegionWelcomeSendingTest test`
Expected: FAIL —— 未接地区配置，附件数量/文案不符。

- [ ] **Step 3: 实现**

按上述改动修改 `OutboundMsgWorker`；新增 `import java.util.ArrayList;` 与实体/服务 import。仅在 `qrCodeId != null` 且活码存在时查询地区配置。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=RegionWelcomeSendingTest test`
Expected: PASS（连同 `OutboundMsgSendingTest` 一起跑：`./mvnw -q -Dtest='OutboundMsgSendingTest,RegionWelcomeSendingTest' test`）。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/worker/OutboundMsgWorker.java src/test/java/com/bookstore/qrcode/integration/RegionWelcomeSendingTest.java
git commit -m "feat: 新客户欢迎语按地区覆盖文案并追加小程序卡"
```

---

### Task 7: 管理页、菜单与上传上限

**Files:**
- Create: `src/main/java/com/bookstore/qrcode/controller/RegionWelcomeController.java`
- Create: `src/main/resources/templates/admin/region-welcome.html`
- Modify: `src/main/resources/templates/layout.html`（系统设置下拉，`/admin/district-managers` 链接之后）
- Modify: `src/main/resources/application.yml`（`spring.servlet.multipart` 上限）
- Test: `src/test/java/com/bookstore/qrcode/controller/RegionWelcomeControllerRenderTest.java`

**Interfaces:**
- Produces:
  - `GET /admin/region-welcome` → 视图 `admin/region-welcome`，模型 `configs`（`List<Row>`）、`cities`（`qrCodeRepo.findDistinctRegionCity()`）、`districts`（`findDistinctRegionDistrict()`）。
  - `public record Row(RegionWelcomeConfig config, RegionWelcomeConfigService.MediaStatus status) {}`
  - `POST /admin/region-welcome/create`（multipart：`regionCity, regionDistrict, welcomeText, mpAppid, mpPage, mpTitle, enabled` + 文件 `cover`）
  - `POST /admin/region-welcome/{id}/update`
  - `POST /admin/region-welcome/{id}/delete`
  - `POST /admin/region-welcome/{id}/reupload-cover`
  - 所有 POST 重定向列表页；成功 `flash.message`，校验失败 `flash.error`。
  - 权限沿用现有 `/admin/**` 策略，不新增角色。

**页面要求（参照 `district-managers.html`）：**
- 顶部卡片写清：仅扫码添加的新客户生效；停用/删除只影响之后的新客户；素材过期会自动停发小程序卡。
- 表格列：城市、区县、启用、欢迎语摘要、小程序标题/页面、封面缩略图（`mpCoverUrl` 非空时显示 40px 高）、素材状态徽章（`th:classappend="${row.status.cssClass}"`）、更新时间、操作。
- 在**表格之后**再用一个 `th:each="row : ${configs}"` 生成每行独立编辑模态框（id 形如 `editModal-${row.config.id}`），避免多行共享 JS 回填；表单 `enctype="multipart/form-data"`；编辑时显示当前封面且封面非必选。
- 新增模态框：城市/区县沿用组合框；欢迎语 `textarea`；appid/page/title；封面 `input type=file accept=".jpg,.jpeg,.png"`（提示：建议 520×416，jpg/png，≤10MB）；启用复选框默认勾选。
- 页面提示（只提示、不校验）：页面路径必须是小程序已发布页面且不能是 tabBar 页面，最终以发送报错为准。
- 每行「重新上传封面」按钮；删除二次确认。
- 提交脚本：当欢迎语、appid、page、title 全空且未选新封面时 `confirm('该配置不会改变任何内容，仍要保存吗？')`。
- 菜单：`layout.html` 系统设置下拉中加 `<a class="dropdown-item" href="/admin/region-welcome">地区欢迎语</a>`。
- 上传上限：Spring 侧放宽到 `spring.servlet.multipart.max-file-size: 15MB`、`max-request-size: 20MB`，由服务校验 10MB 并给友好提示；`enabled` 用 `@RequestParam(defaultValue = "false") boolean enabled` 绑定复选框。

- [ ] **Step 1: 写失败的 Web 测试**

仿 `DistrictManagerControllerRenderTest`：`@WebMvcTest(RegionWelcomeController.class)`、`@Import(SecurityConfig.class)`、`@WithMockUser(roles = "ADMIN")`，mock `RegionWelcomeConfigService`、`QrCodeRepository` 及该测试基类所需的限流/登录 bean。

```java
@Test
void createRedirectsWithFlashMessage() throws Exception {
    when(service.create(any())).thenReturn(new RegionWelcomeConfigService.SaveResult(cfg, false));
    mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
            .param("regionCity", "佛山市").param("regionDistrict", "禅城区")
            .param("mpTitle", "卡片").param("enabled", "on")
            .file(new MockMultipartFile("cover", "a.jpg", "image/jpeg", "img".getBytes())))
        .andExpect(status().is3xxRedirection())
        .andExpect(redirectedUrl("/admin/region-welcome"))
        .andExpect(flash().attribute("message", containsString("已保存")));
}

@Test
void validationErrorGoesToFlashError() throws Exception {
    when(service.create(any())).thenThrow(new IllegalArgumentException("该区县已存在配置"));
    mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
            .param("regionCity", "佛山市").param("regionDistrict", "禅城区"))
        .andExpect(redirectedUrl("/admin/region-welcome"))
        .andExpect(flash().attribute("error", "该区县已存在配置"));
}
```

其余：GET 渲染包含 `configs/cities/districts`；素材上传失败时 flash message 含「素材上传失败」；delete 与 reupload 分别 verify 服务调用；封面文件确实绑定进 `ConfigForm.cover`（用 `ArgumentCaptor<ConfigForm>`）。

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=RegionWelcomeControllerRenderTest test`
Expected: FAIL —— 控制器/模板不存在。

- [ ] **Step 3: 实现控制器、模板、菜单、上传上限**

成功 message 用「地区欢迎语配置已保存」；控制器捕获 `IllegalArgumentException` → `error`；`SaveResult.mediaUploadFailed()` 为 true 时 message 用「封面已保存，但企微素材上传失败，可稍后点『重新上传封面』」。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=RegionWelcomeControllerRenderTest test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/controller/RegionWelcomeController.java src/main/resources/templates/admin/region-welcome.html src/main/resources/templates/layout.html src/main/resources/application.yml src/test/java/com/bookstore/qrcode/controller/RegionWelcomeControllerRenderTest.java
git commit -m "feat: 地区欢迎语管理页与菜单入口"
```

---

### Task 8: 每日保温任务与合并告警

**Files:**
- Create: `src/main/java/com/bookstore/qrcode/job/RegionWelcomeMediaWarmJob.java`
- Modify: `src/main/java/com/bookstore/qrcode/service/AlertService.java`
- Modify: `src/main/java/com/bookstore/qrcode/service/AlertTypeMeta.java`
- Test: `src/test/java/com/bookstore/qrcode/job/RegionWelcomeMediaWarmJobTest.java`
- Test: `src/test/java/com/bookstore/qrcode/service/AlertTypeMetaTest.java`（追加断言）

**Interfaces:**
- Produces:
  - `RegionWelcomeMediaWarmJob`：`@Scheduled(cron = "0 25 3 * * *") public void warm()`；锁键 `job:region-media-warm`，TTL 10 分钟，经 `ScheduledJobGuard.runExclusive`；执行 `int failed = regionWelcomeConfigService.warmExpiredMedia()`，`failed > 0` 时调 `alertService.alertRegionMediaWarmFailed(failed)`。
  - `AlertService.alertRegionMediaWarmFailed(int failedCount)`：`createAlert(null, "region_media_warm_fail", medium, detail, none, null)`，detail 含 `failed_count` 与中文说明。
  - `AlertTypeMeta`：`ALL` 条件类新增 `new AlertTypeMeta("region_media_warm_fail", "地区欢迎语素材保温失败", "去地区欢迎语页重新上传封面", AgentAlert.AlertSeverity.medium, true)`；`GLOBAL_TYPES` 与 `CONDITION_TYPES` 均加入该类型；`linkFor` 返回 `"/admin/region-welcome"`，`linkLabelFor` 返回 `"去重新上传"`。

- [ ] **Step 1: 写失败的任务测试**

```java
@Test
void alertsOnceWhenSomeRowsFail() {
    when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
        ((Runnable) inv.getArgument(2)).run();
        return true;
    });
    when(service.warmExpiredMedia()).thenReturn(2);
    job.warm();
    verify(alertService).alertRegionMediaWarmFailed(2);
}

@Test
void noAlertWhenNothingFailed() {
    when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
        ((Runnable) inv.getArgument(2)).run();
        return true;
    });
    when(service.warmExpiredMedia()).thenReturn(0);
    job.warm();
    verifyNoInteractions(alertService);
}

@Test
void skipsWhenLockBusy() {
    when(guard.runExclusive(anyString(), any(), any())).thenReturn(false);
    job.warm();
    verifyNoInteractions(service, alertService);
}
```

`AlertTypeMetaTest` 追加：

```java
assertTrue(AlertTypeMeta.isConditionType("region_media_warm_fail"));
assertNull(AlertTypeMeta.normalizeAgent("region_media_warm_fail", "u1"));
assertEquals("/admin/region-welcome", AlertTypeMeta.linkFor("region_media_warm_fail", null));
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest='RegionWelcomeMediaWarmJobTest,AlertTypeMetaTest' test`
Expected: FAIL —— 类/方法/类型不存在。

- [ ] **Step 3: 实现**

按 `TransferMonitorWorker` / `ScheduledJobGuard` 既有模式实现任务；`AlertTypeMeta` 三处注册；`AlertService` 新方法放在 `alertWecom48002()` 附近；在 `AlertService.isStale` 增加 `case "region_media_warm_fail" -> before(lastSeen, now.minusDays(7));`（说明性条件类，7 天后归档）。

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest='RegionWelcomeMediaWarmJobTest,AlertTypeMetaTest' test`
Expected: PASS。

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/job/RegionWelcomeMediaWarmJob.java src/main/java/com/bookstore/qrcode/service/AlertService.java src/main/java/com/bookstore/qrcode/service/AlertTypeMeta.java src/test/java/com/bookstore/qrcode/job/RegionWelcomeMediaWarmJobTest.java src/test/java/com/bookstore/qrcode/service/AlertTypeMetaTest.java
git commit -m "feat: 地区欢迎语素材每日保温与合并告警"
```

---

### Task 9: 全量回归与上线前手工验收

**Files:** 无新增；只做验证与核对。

- [ ] **Step 1: 全量测试**

Run: `./mvnw test`
Expected: `BUILD SUCCESS`，无失败/错误。

- [ ] **Step 2: 核对改动范围**

Run: `git status --short` 与 `git log --oneline -12`
Expected: 仅本计划涉及的文件；提交历史对应 Task 1–8；没有误改既有功能。

- [ ] **Step 3: 输出上线前手工验收清单（交给用户执行，不由代理跑生产）**

- 后台配置一个测试区县：欢迎语 + appid/page/title + 封面，确认素材状态显示「有效」。
- 用该区县测试学校活码，真实扫码添加新客户：确认收到「欢迎语（新文案）+ 表单卡 + 小程序卡」三条、顺序正确、小程序可打开。
- 停用该配置，换一个新客户扫码：确认恢复为原欢迎语 + 表单卡。
- 确认该区县接待员工未在企微侧配置个人欢迎语（否则回调无 `welcome_code`）。
- 确认小程序已在企微管理后台关联到本企业。
- 回滚方式：停用或删除地区配置，无需发版/重启。

- [ ] **Step 4: 修复回归问题后提交（仅当 Step 1 暴露问题）**

```bash
git add src/main/java/com/bookstore/qrcode/service/RegionWelcomeConfigService.java src/main/java/com/bookstore/qrcode/worker/OutboundMsgWorker.java
git commit -m "fix: 地区欢迎语回归问题"
```

（按实际修复文件调整 `git add` 列表。）

---

## Self-Review

- Spec 覆盖：数据模型/校验（Task 1、4）、发送覆盖与附件顺序（Task 6）、封面存储与 media 生命周期（Task 2、3、5、8）、失败去卡重试（Task 6）、管理页与菜单（Task 7）、可观测性与合并告警（Task 5、8）、测试与手工验收（各任务 + Task 9）、运维说明（Task 7 模板文案）。非目标未实现：转接欢迎语、降级路径、市级批量、预览。
- Review Focus 测试归属：#1 Task 4/5 的 trim 用例；#2 Task 4 的唯一约束转换用例；#3 Task 5 的 `warmMissingBytesCountsAsFailure` + Task 8 的告警用例；#4 Task 4 的 22/21 汉字标题用例；#5 Task 6 的无 `qr_code_id` 用例。
- 类型一致性：`ConfigForm`、`SaveResult`、`StoredImage`、`MediaStatus` 在各任务中名称/字段一致；`findEnabled` 与 `buildMiniProgramAttachment` 仅在 Task 5 定义、Task 6 消费。
