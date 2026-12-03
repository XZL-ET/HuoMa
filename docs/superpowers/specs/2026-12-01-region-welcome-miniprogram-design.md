# 地区欢迎语 + 小程序卡 设计

日期：2026-12-01
状态：待评审

## 背景与意图

新客户扫码加好友后，系统通过企微 `send_welcome_msg` 发送「欢迎语文本 + 表单链接卡」。
业务上，**部分区县**的新客户还需要额外收到一张已开发好的小程序卡，并且这些区县要统一改用新的欢迎语文案。
其他区县的新客户体验保持现状，不做任何变化。

结论：按**区县（regionCity + regionDistrict）**维度增加一份欢迎语配置，命中配置的区县在发送欢迎语时：
- 欢迎语文案被配置文案覆盖；
- attachments 追加一张小程序卡（表单卡保持原样）。

配置由运营在后台新增的管理页维护（可增删、启用/停用、改文案）。

## 非目标

- 不按活码/学校单独配置；地区配置覆盖该区县全部活码的欢迎语（含活码自己设过的欢迎语）。
- 不改变表单链接卡的生成逻辑。
- 不给转接/交接欢迎语（`TransferService`）加小程序。
- 降级路径（`welcome_code` 失效 → `sendMessage` / `sendTextCard`）不带小程序卡——该路径 `sendMessage` 自 2026-07-21 起 48002 全量失败，无法承载。
- 不做地区改名/别名/模糊匹配，严格按字符串相等匹配。

## 现状（代码依据）

- 回调 `add_external_contact` → `CallbackWorker`（约 `CallbackWorker.java:461-492`）投递 outbound 事件，携带 `welcome_code`。
- `OutboundMsgWorker.handleAddContact`（`OutboundMsgWorker.java:208-374`）：
  - 欢迎语继承链：QrCode → QrCodeGroup → SchoolCategory → SystemConfig 默认（`208-250`）；
  - 主路径 `wecomApi.sendWelcomeMsg(welcomeCode, welcomeText, attachments)`（`313-321`），attachments 目前最多一张表单 link 卡；
  - 降级 `sendMessage`（`331-347`）+ `sendTextCard`（`351-368`）。
- `QrCode.regionCity/regionDistrict` 均必填（`QrCode.java:43-48`），地区匹配以活码自身的地区为准。
- 已有同构先例：`district_manager` 表（市+区县唯一）+ `DistrictManagerController` + `admin/district-managers.html`，下拉/组合框取 `qrCodeRepo.findDistinctRegionCity()/findDistinctRegionDistrict()`。
- `WecomApiClient` 当前没有素材上传（`media/upload`）代码。

## 方案对比

1. **地区配置表 + 管理页 + 发送时注入（选定）**
   新增 `region_welcome_config` 表与 `/admin/region-welcome` 管理页；发送时按活码地区查表覆盖文案并追加小程序卡。
   优点：地区级统一维护，活动增减只动一行配置；与 `district_manager` 模式一致。
2. system_config 存 JSON（弃）
   开发量小，但运营无法结构化维护，且用户已选择要管理页。
3. 活码表加字段 + 批量编辑（弃）
   每个活码各有一份，地区级统一改要反复批量操作，易漏；活动结束后清理麻烦。

## 设计

### 数据模型

新表 `region_welcome_config`（Flyway `V24__region_welcome_config.sql`，并同步 `schema-test.sql`）：

| 列 | 类型 | 说明 |
|---|---|---|
| id | BIGINT PK | |
| region_city | VARCHAR(50) NOT NULL | 城市 |
| region_district | VARCHAR(50) NOT NULL | 区县 |
| welcome_text | VARCHAR(500) | 覆盖用欢迎语文案 |
| mp_appid | VARCHAR(64) | 小程序 appid |
| mp_page | VARCHAR(512) | 落地页路径（如 `pages/index/index`） |
| mp_title | VARCHAR(64) | 小程序卡标题 |
| mp_cover_url | VARCHAR(512) | 封面图访问地址（OSS 绝对 URL 或本地 `/uploads/...`），用于列表预览 |
| mp_cover_key | VARCHAR(512) | 封面图存储键（OSS object key / 本地相对路径），读取字节与删除均用它，不从 URL 反解 |
| mp_pic_media_id | VARCHAR(512) | 企微临时素材 media_id 缓存 |
| mp_media_uploaded_at | DATETIME | 上次上传时间 |
| enabled | BOOLEAN NOT NULL DEFAULT TRUE | 启用开关 |
| created_at / updated_at | DATETIME | |

唯一索引 `(region_city, region_district)`。

`enabled=false` 或该行不存在 = 该区县不生效。

### 保存校验（管理页）

- 城市、区县必填，保存时去除首尾空格；`(city, district)` 唯一，重复拒绝并提示。匹配时同样按去除空格后的值严格相等比较。
- 文案与小程序四项参数全部留空时，保存前提示「该配置不会改变任何内容」，确认后仍允许保存。
- 欢迎语：**≤ 500 字**（与 `qr_code.welcome_text` 列宽一致）。企微对该字段的限制是 4000 字节，500 个汉字约 1500 字节，安全裕度充足，无需再按字节校验。允许留空——留空表示只加小程序卡、不改文案。
- 小程序标题：**UTF-8 ≤ 64 字节**（企微限制，中文约 21 字），超限拒绝并提示。
- appid / page / title 允许留空；发送时缺任一项则本次跳过小程序卡（见失败处理）。
- **封面图用本地上传**：管理页文件选择框（`MultipartFile`），经现有 `FileStorageService.store(file, "mp-covers")` 存入 OSS/本地，不使用外链 URL。格式限 jpg/jpeg/png，≤10MB，建议 **520×416**（企微推荐尺寸）。编辑时不再选文件则沿用旧封面。
- 页面路径必须是小程序已发布的页面，**不能是 tabBar 页面**（企微限制），保存时仅做格式提示，最终以发送报错为准。

### 发送逻辑（OutboundMsgWorker）

在现有继承链解析完成、模板变量替换之前：

1. 用当前活码的 `regionCity + regionDistrict` 查启用中的地区配置。
2. 命中且 `welcome_text` 非空 → 用它覆盖继承链解析出的文案；随后仍执行 `{{school_name}}` / `{{teacher_name}}` 替换。
3. 未命中、未启用或 `welcome_text` 为空 → 文案逻辑与现在完全一致。
4. 小程序卡：命中配置、appid/page/title/cover_url 齐全且封面 media_id 缓存有效时构造
   `{"msgtype":"miniprogram","miniprogram":{"title":...,"appid":...,"page":...,"pic_media_id":...}}`，
   追加在表单卡之后（顺序：文本 → 表单卡 → 小程序卡）。
   注：`send_welcome_msg` 附件上限为 9 个，本方案最多 2 个；`appid` 必须是已关联到本企业的小程序。
5. 无 `qrCodeId` 或查不到活码时不查地区配置，行为不变——即只有**通过活码扫码添加**的新客户才会命中地区配置；员工手动加好友、名片/群聊推荐等添加方式没有活码上下文，不生效。

### 封面图与 media_id（关键决策：不在发送路径上传）

`welcome_code` 只有约 20 秒且只能使用一次，发送路径里绝不做「拉取封面图 + 上传素材」这种额外网络往返，否则首次发送就超时，且双节点并发会同时重复上传。

- 新增 `WecomApiClient.uploadMediaImage(byte[] bytes, String filename)`：`POST /cgi-bin/media/upload?type=image`，返回 media_id。
- 封面字节来源是**我方存储**，不是外链：`FileStorageService` 增加 `storeWithKey(file, dirKey)`（返回「存储键 + 访问地址」）与 `readBytesByKey(String key)`（OSS 用 SDK 按 key 读，本地按相对路径读），上传与保温都走存储键，不去解析 URL。
- **保存配置时同步上传**：管理页保存（新增/编辑）→ 若选了新封面则 `storeWithKey` 落盘并替换 `mp_cover_url/mp_cover_key`（旧图按旧 key 删除，删除失败只留孤儿文件、不影响功能）→ 立即按 key 读字节上传企微 → 把 `mp_pic_media_id` / `mp_media_uploaded_at` 写回本行。
  - **只改文案/参数、不换封面时不重传**，保留现有 media_id，避免无谓失效。
  - 上传失败不阻塞保存：保留封面与其余字段，清空 `mp_pic_media_id`，页面提示「封面已保存，但企微素材上传失败，可稍后点『重新上传封面』」。
- **每日保温任务**：每天重传所有启用且 `mp_media_uploaded_at` 超过 2 天的行（临时素材有效期 3 天），按存储键读字节重传。沿用现有定时任务的分布式锁模式，双节点只跑一次。
  - 保温失败记 error 日志并在管理页展示素材状态；若存在启用配置重传失败，按系统级「每日一条」模式发一条运维告警（同一错误合并，避免刷屏）。
  - 双节点/管理页并发写回同一行时按最后写入的 media_id 生效，两者都是有效素材，无需加锁。
- 删除地区配置时同步删除已存储的封面文件。
- **发送路径只用缓存**：`mp_pic_media_id` 存在且未超过 3 天 → 直接构造小程序卡；否则本次不带小程序卡，记 warn（附地区与 media 状态），欢迎语与表单卡照常发送。

### 发送失败处理

- **请求不可拆分**：欢迎语文本、表单卡、小程序卡必须在同一次 `send_welcome_msg` 调用中提交（`welcome_code` 一次性），因此小程序卡参数错误会连累整条欢迎语。这是方案固有风险，靠「保存时即上传素材 + 每日保温 + 上线前核查素材状态」来规避，无法在协议层先保文本再补卡。
- 企微无法可靠区分「小程序卡导致失败」与「welcome_code 过期/已被使用」，因此不做错误码判断，只用一条有界规则：**本次带过小程序卡且 `send_welcome_msg` 抛异常 → 去掉小程序卡重试一次**；仍失败进入现有降级路径，行为与今天一致。
- `welcome_code` 一次性：若首次失败已消耗，重试会立即失败，不会放大调用量。
- 小程序卡风险兜底：上线前在管理页确认素材状态为「有效」，可最大限度避免首条失败。

### 管理页 `/admin/region-welcome`

参照 `DistrictManagerController` + `admin/district-managers.html` 实现：

- 列表：城市、区县、启用状态、欢迎语摘要、小程序标题/页面、封面缩略图、素材状态、更新时间。
- 新增 / 编辑（模态框）：城市、区县（沿用组合框，可输入）、欢迎语 textarea、appid、page、title、**封面文件选择**（编辑时显示当前封面并可替换）、启用开关。
- 每行提供「重新上传封面」按钮（素材过期/上传失败时手动补）。
- 素材状态口径：**有效**（media_id 存在且上传不足 2 天）、**即将过期**（2～3 天）、**已过期**（超过 3 天）、**缺失**（无 media_id）。已过期/缺失即意味着当前在停发小程序卡。
- 删除（二次确认，同时删除存储的封面文件）。
- 顶部菜单「系统设置」下增加入口「地区欢迎语」。
- 仅展示，不做预览功能。

### 权限

沿用现有后台权限模型（与 district-managers 页面一致），不新增角色。

## 失败与可观测性

- 地区配置查询失败（DB 异常）按未命中处理，不影响欢迎语发送，记 warn。
- 关键日志：命中地区配置、跳过小程序卡的原因、media 上传成功/失败、去小程序重试。
- 告警只有一条：每日保温任务存在启用配置重传失败时，按系统级「每日一条」合并告警（与 48002 告警同模式），不按地区逐条刷屏；其余异常只记日志。

## 测试

- 单测（OutboundMsgWorker / 新 service）：
  - 命中配置 → 文案被覆盖且变量替换生效；
  - 未命中 / enabled=false → 行为与现状一致；
  - 附件顺序：表单卡在前、小程序卡在后；
  - 配置不全 → 不带小程序卡；
  - media_id 缓存复用与过期重传；
  - `send_welcome_msg` 失败 → 去小程序卡重试一次。
- 控制器测试：管理页 GET 渲染、增删改、唯一性校验、欢迎语 500 字校验、标题 64 字节校验、保存失败时的素材状态。
- 集成测试：沿用 `OutboundMsgSendingTest` 模式，验证 attachments 内容。
- **手工验收（上线前必做）**：配置一个测试区县 → 用该区县的测试学校活码，真实扫码添加 → 确认收到且仅收到「欢迎语 + 表单卡 + 小程序卡」三条、顺序正确、小程序能打开；再停用配置，用另一个新客户扫码确认恢复两条。
- **回滚方式**：停用或删除对应地区配置即恢复原行为，无需发版、无需重启；已发出的卡片无法撤回。

## 运营注意事项与已知限制（写进管理页说明）

1. **封面图在后台直接上传**，保存在系统存储（OSS/本地），运营不需要维护外链。若存储或企微素材上传失败，素材过期后该区县会自动停发小程序卡（欢迎语与表单卡不受影响），管理页的素材状态会显示异常，可点「重新上传封面」补。
2. **删除/停用配置只影响之后的新客户**，已经发到客户聊天里的卡片无法撤回。
3. **员工若在企微侧手动配置了欢迎语，添加客户回调不会返回 `welcome_code`**，此时该员工这条链路连欢迎语文本都发不出（现状限制），地区文案与小程序卡同样不生效。上线前需确认这些区县的接待员工没有配置个人欢迎语。
4. 配置按区县逐行维护；若要让某个市全部区县生效，需要逐个区县录入（本次不做市级批量）。
5. 本方案的文案覆盖只作用于「新客户欢迎语」，不影响活码 H5 页面、转接欢迎语和表单卡内容。
6. **只有通过学校活码扫码添加的新客户才会命中地区配置**；员工手动加好友、名片/群聊推荐等方式添加的客户没有活码来源，不会收到地区文案与小程序卡（仍按原继承规则发欢迎语）。

## 上线时需要的输入（非代码）

- 需要生效的区县清单、统一欢迎语文案；
- 小程序 appid、页面路径、卡片标题、封面图片文件（后台直接上传，建议 520×416，jpg/png）；
- 确认该小程序已在企微管理后台「关联微信小程序」绑定到本企业（否则卡片发送会失败，日志可见）。

以上内容通过管理页录入，无需重新部署。上线前按「手工验收」步骤真实扫码验证，回滚仅需停用地区配置。
