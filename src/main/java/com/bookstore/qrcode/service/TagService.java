package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.*;
import com.bookstore.qrcode.repository.*;
import com.bookstore.qrcode.wecom.WecomApiClient;
import com.bookstore.qrcode.wecom.WecomApiException;
import com.bookstore.qrcode.wecom.WecomErrorCodes;
import com.bookstore.qrcode.wecom.WecomRateLimitException;
import com.bookstore.qrcode.wecom.WecomTokenExpiredException;
import com.bookstore.qrcode.wecom.WecomTransientException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 标签管理 + 自动打标服务。
 *
 * <p>核心职责：
 * <ul>
 *   <li>客户扫码后根据活码所属学校，自动打上市 / 区 / 学校 三级地域标签（{@link #autoTag}）</li>
 *   <li>支持活码配置的自定义标签，客户扫码后自动打标（{@link #autoTag}）</li>
 *   <li>标签的获取与创建，自动同步到企业微信（{@link #getOrCreateTag}）</li>
 *   <li>标签组缓存机制（DCL 双重检查锁定，{@link #getGroupIdByKeyword}）</li>
 *   <li>收集表单提交后按 tag_mapping 打标（{@link #applyFormTags}）</li>
 *   <li>手动为指定客户补打标签（{@link #manualTag}）</li>
 * </ul>
 *
 * <p>涉及的实体：{@link Tag}、{@link CustomerTag}、{@link QrCode}、{@link Customer}
 *
 * @author Bookstore Dev
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TagService {

    private final TagRepository tagRepo;
    private final CustomerTagRepository customerTagRepo;
    private final TagInsertService tagInsertService;
    private final CustomerTagInsertService customerTagInsertService;
    private final CustomerRepository customerRepo;
    private final QrCodeRepository qrCodeRepo;
    private final FormTemplateRepository formTemplateRepo;
    private final FormSubmissionRepository formSubmissionRepo;
    private final DocSubmissionRepository docSubmissionRepo;
    private final WecomApiClient wecomApi;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final AlertService alertService;
    private final LeakMetrics leakMetrics;

    /** 文书标签规划器（无状态，直接复用）。 */
    private final DocTagPlanner docTagPlanner = new DocTagPlanner();

    /**
     * 缓存的企微标签组 ID（按 group_name 索引）。
     *
     * <p>使用 {@code volatile} 确保多线程可见性，配合 {@link #getGroupIdByKeyword} 中的
     * DCL（双重检查锁定）模式，避免每次调用都查询企微 API。</p>
     */
    private volatile Map<String, String> cachedGroupIdMap = null;
    /** 缓存的企微标签名 → 标签 ID 映射（用于校验本地 wecomTagId 是否仍有效） */
    private volatile Map<String, String> cachedTagNameToId = null;
    private volatile java.time.LocalDateTime groupCacheTime = null;
    private static final long GROUP_CACHE_MINUTES = 10;

    /** 标签创建锁，防止并发创建同名标签（配合 DB 唯一约束 uk_tag_name 双重保险） */
    private final Object tagCreationLock = new Object();

    /**
     * 自动打标：客户扫码后根据活码配置，自动打地域标签和自定义标签。
     *
     * <p>打标流程：
     * <ol>
     *   <li>从 state（学校ID）反查活码记录</li>
     *   <li>逐级获取 / 创建标签：市标签 → 区标签 → 学校标签（三级层级结构）</li>
     *   <li>同步调用企微 API 在企微侧为客户打上对应标签</li>
     *   <li>在本地数据库写入客户-标签关联记录（{@link CustomerTag}）</li>
     *   <li>若活码配置了自定义标签，同样逐个创建并打上</li>
     * </ol>
     *
     * @param externalUserId 企微客户外部用户ID
     * @param userId         当前接待员工的企微用户ID
     * @param state          自定义参数，即学校ID，用于反查活码和地域标签
     */
    @Transactional
    public void autoTag(String externalUserId, String userId, String state) {
        log.info("自动打标开始: external={}, userid={}, state={}", externalUserId, userId, state);
        try {
            // ===== 根据学校ID反查活码 =====
            QrCode qr = qrCodeRepo.findBySchoolId(state).orElse(null);
            if (qr == null) {
                leakMetrics.tagSkipMissingQrCode();
                log.error("自动打标失败: 未找到学校ID={} 的活码，本次打标被跳过", state);
                return;
            }
            log.info("自动打标 活码信息: school={}, city={}, district={}",
                qr.getSchoolName(), qr.getRegionCity(), qr.getRegionDistrict());

            // ===== 先查客户（快速失败，避免后面 API 调用成功但 DB 写失败）=====
            Customer customer = customerRepo.findByExternalUserid(externalUserId)
                .orElseThrow(() -> new RuntimeException("客户不存在: " + externalUserId));

            // ===== 三级地域标签：市 → 区 → 学校 =====
            Tag cityTag = getOrCreateTag(qr.getRegionCity(), Tag.TagType.system, null, "市州");
            log.info("自动打标 市标签: name={}, id={}, wecomTagId={}",
                cityTag.getName(), cityTag.getId(), cityTag.getWecomTagId());
            Tag districtTag = getOrCreateTag(qr.getRegionDistrict(), Tag.TagType.system, cityTag.getId(), "县区");
            log.info("自动打标 区标签: name={}, id={}, wecomTagId={}",
                districtTag.getName(), districtTag.getId(), districtTag.getWecomTagId());
            Tag schoolTag = getOrCreateTag(qr.getSchoolName(), Tag.TagType.system, districtTag.getId(), "学校-" + qr.getRegionCity());
            log.info("自动打标 学校标签: name={}, id={}, wecomTagId={}",
                schoolTag.getName(), schoolTag.getId(), schoolTag.getWecomTagId());

            // ===== 先写本地关联，再调企微 API（DB 先落盘，API 失败不影响本地一致性）=====
            // 前提：上面三个 getOrCreateTag 对 tag 行的修复都已在独立事务里提交完，
            // 本事务对 tag 行没有任何未提交的写 —— 否则这里插 customer_tag 的外键检查
            // 会在另一个连接上等那把 X 锁，直到 30s 事务超时。
            bindCustomerTag(customer.getId(), cityTag.getId(), "system");
            bindCustomerTag(customer.getId(), districtTag.getId(), "system");
            bindCustomerTag(customer.getId(), schoolTag.getId(), "system");
            log.info("自动打标 本地关联已写入: customerId={}, tags=[{},{},{}]",
                customer.getId(), cityTag.getName(), districtTag.getName(), schoolTag.getName());

            // ===== 同步到企业微信（一次批量调用，避免并发 45035 冲突）=====
            List<String> transientFailures = new ArrayList<>();
            List<String> batchTagIds = new ArrayList<>();
            List<String> batchTagNames = new ArrayList<>();
            for (Tag t : new Tag[]{cityTag, districtTag, schoolTag}) {
                if (t.getWecomTagId() != null) {
                    batchTagIds.add(t.getWecomTagId());
                    batchTagNames.add(t.getName());
                } else {
                    leakMetrics.tagSkipNoWecomTagId();
                    log.warn("企微打标跳过(无wecomTagId): tag={}", t.getName());
                }
            }
            if (!batchTagIds.isEmpty()) {
                try {
                    wecomApi.markTag(externalUserId, userId, batchTagIds);
                    log.info("企微打标成功(批量): tags={}, wecomTagIds={}", batchTagNames, batchTagIds);
                } catch (WecomTokenExpiredException | WecomRateLimitException | WecomTransientException e) {
                    transientFailures.addAll(batchTagNames);
                    log.error("企微打标失败(可重试): tags={}, wecomTagIds={}, errcode={}",
                        batchTagNames, batchTagIds, e.getErrcode(), e);
                } catch (Exception e) {
                    log.error("企微打标失败(永久): tags={}, wecomTagIds={}", batchTagNames, batchTagIds, e);
                    detectAddFailure(userId, externalUserId, state, e);
                    rethrowUnlessCustomerRelationGone(e);
                }
            }

            // ===== 活码自定义标签 =====
            // 支持两种格式：
            //   "标签名"              → 默认归入"学校"标签组（向后兼容）
            //   "标签组名:标签名"      → 归入指定标签组，如 "客户等级:VIP客户"
            List<String> customTagIds = new ArrayList<>();
            List<String> customTagNames = new ArrayList<>();
            if (qr.getCustomTags() != null && !qr.getCustomTags().isBlank()) {
                for (String entry : qr.getCustomTags().split(",")) {
                    String trimmed = entry.trim();
                    if (trimmed.isEmpty()) continue;

                    final String tagName;
                    final String groupKeyword;
                    if (trimmed.contains(":")) {
                        String[] parts = trimmed.split(":", 2);
                        String gk = parts[0].trim();
                        tagName = parts[1].trim();
                        if (tagName.isEmpty()) {
                            log.warn("自动打标 自定义标签格式异常(跳过): entry={}", entry);
                            continue;
                        }
                        // 标签组为空时回退到默认行为（null → createWecomTag 兜底"学校"组）
                        groupKeyword = gk.isEmpty() ? null : gk;
                    } else {
                        groupKeyword = null;  // null → createWecomTag 兜底用"学校"组
                        tagName = trimmed;
                    }

                    Tag customTag = getOrCreateTag(tagName, Tag.TagType.system, null, groupKeyword);
                    bindCustomerTag(customer.getId(), customTag.getId(), "system");
                    if (customTag.getWecomTagId() != null) {
                        customTagIds.add(customTag.getWecomTagId());
                        customTagNames.add(customTag.getName());
                    } else {
                        leakMetrics.tagSkipNoWecomTagId();
                        log.warn("企微打标跳过(无wecomTagId): tag={}", customTag.getName());
                    }
                }
                // 一次性批量同步自定义标签到企微（避免并发 45035 冲突）
                if (!customTagIds.isEmpty()) {
                    try {
                        wecomApi.markTag(externalUserId, userId, customTagIds);
                        log.info("企微打标成功(自定义批量): tags={}, wecomTagIds={}", customTagNames, customTagIds);
                    } catch (WecomTokenExpiredException | WecomRateLimitException | WecomTransientException e) {
                        transientFailures.addAll(customTagNames);
                        log.error("企微打标失败(可重试): tags={}, wecomTagIds={}, errcode={}",
                            customTagNames, customTagIds, e.getErrcode(), e);
                    } catch (Exception e) {
                        log.error("企微打标失败(永久): tags={}, wecomTagIds={}", customTagNames, customTagIds, e);
                        detectAddFailure(userId, externalUserId, state, e);
                        rethrowUnlessCustomerRelationGone(e);
                    }
                }
            }

            // 若有瞬态失败，向外抛出触发 TagWorker 指数退避重试
            // （retry 时 DB 写入和 markTag 都是幂等的，不会产生重复数据）
            if (!transientFailures.isEmpty()) {
                throw new RuntimeException(
                    "部分标签未同步到企微，将重试: " + String.join(",", transientFailures));
            }

            log.info("自动打标完成: external={}, state={}, school={}",
                externalUserId, state, qr.getSchoolName());
        } catch (Exception e) {
            // 异常向外抛出让 TagWorker/MessageGuard 触发重试和死信机制
            log.error("自动打标异常: external={}, state={}", externalUserId, state, e);
            throw e;
        }
    }

    /**
     * 检测「添加客户失败」相关错误码并触发累计告警。
     *
     * <p>打标等下游 API 返回 25002(拒绝)、84073(客户删除)、84061(关系不存在) 时，
     * 说明客户关系已失效或添加未真正完成。通过 {@link AlertService#handleCustomerApiError}
     * 累计计数，达到阈值后自动暂停员工。非目标错误码直接忽略。</p>
     */
    private void detectAddFailure(String userid, String externalUserid, String state, Exception e) {
        if (!(e instanceof WecomApiException wae)) return;
        int errcode = wae.getErrcode();
        if (errcode == WecomErrorCodes.REJECTED
                || errcode == WecomErrorCodes.DELETED_BY_USER
                || errcode == WecomErrorCodes.NOT_EXTERNAL_CONTACT) {
            alertService.handleCustomerApiError(userid, externalUserid, errcode, wae.getErrmsg(), state);
        }
    }

    /**
     * 永久失败分流：客户关系已失效的错误码只告警不重试，其余原样抛出。
     *
     * <p>25002（客户拒收）、84073（客户删除）、84061（关系不存在）表示客户关系已经不存在，
     * 重试永远不会成功，累计到阈值后由 {@link AlertService} 暂停员工；对这三类不再抛出，
     * 保持原有「本地关联保留、只缺企微侧」的语义。
     *
     * <p>其余错误码一律抛出。经 {@link #detectAddFailure} 归类的三类之外的错误码原本会被
     * 静默吞掉，本地与企微两侧都看不到标签，且没有任何信号；抛出后由
     * {@code TagWorker} 依 {@code classifyWecomError} 判为永久故障，直接进死信队列等待人工处理。
     */
    private void rethrowUnlessCustomerRelationGone(Exception e) {
        if (e instanceof WecomApiException wae) {
            int errcode = wae.getErrcode();
            if (errcode == WecomErrorCodes.REJECTED
                    || errcode == WecomErrorCodes.DELETED_BY_USER
                    || errcode == WecomErrorCodes.NOT_EXTERNAL_CONTACT) {
                return;
            }
            leakMetrics.tagPermanentFailure(errcode);
        }
        throw (e instanceof RuntimeException re) ? re : new RuntimeException(e);
    }

    /**
     * 获取或创建标签（自动同步到企业微信）。
     *
     * <p>根据标签名称在本地数据库中查找，若存在则直接返回（如发现缺少企微ID则补同步）；
     * 若不存在则在企微创建对应标签，并持久化到本地数据库。</p>
     *
     * <p><b>事务边界：</b>本方法不加 {@code @Transactional} —— 所有落库动作都走
     * {@link TagInsertService} 的独立已提交事务，企微接口调用则在 DB 事务之外。
     * 调用方（如 {@link #autoTag}）的事务里绝不能留下未提交的 tag 行写入：
     * {@link #bindCustomerTag} 的插入在另一个连接上做外键检查，需要父行 tag(id) 的 S 锁，
     * 与外层未提交的 X 锁互等就是 30s 事务超时（见 {@link TagInsertService#updateWecomTagId}）。
     *
     * @param name         标签名称（如"北京市"、"海淀区"、"XX学校"）
     * @param type         标签类型，见 {@link Tag.TagType#system} 和 {@link Tag.TagType#form}
     * @param parentId     上级标签ID，用于构建标签层级（市 → 区 → 学校），可为 null
     * @param groupKeyword 企微标签组关键词，用于归入正确的分组（如 "学校"、"市"、"区"）
     * @return 已持久化的标签实体（含企微标签ID）
     */
    public Tag getOrCreateTag(String name, Tag.TagType type, Long parentId, String groupKeyword) {
        // normalize: null/blank → ""，与非空值在唯一约束下各自独立
        final String gk = (groupKeyword != null && !groupKeyword.isBlank()) ? groupKeyword : "";

        // ===== Phase 1: 获取或创建本地 DB 记录（同步块防并发重复创建）=====
        Tag tag;
        synchronized (tagCreationLock) {
            Tag existing = tagRepo.findFirstByNameAndGroupKeyword(name, gk).orElse(null);
            if (existing != null) {
                tag = existing;
            } else {
                // 先保存本地记录，再创建企微标签（防止企微创建成功但 DB 保存失败导致孤儿标签）
                // 插入走 REQUIRES_NEW 独立事务：并发撞唯一键时该事务单独回滚，不毒化调用方事务，
                // 下方 catch 里的重查复用才真正生效（见 TagInsertService）。
                try {
                    tag = tagInsertService.insertNew(name, type, parentId, gk);
                } catch (org.springframework.dao.DataIntegrityViolationException e) {
                    // 并发创建保护（JVM 同步块 + DB 唯一约束双重保险）：
                    // 多实例部署时另一个实例可能已抢先创建同名+同组标签
                    Tag concurrent = tagRepo.findFirstByNameAndGroupKeyword(name, gk).orElse(null);
                    if (concurrent != null) {
                        log.info("标签并发创建冲突，复用已有记录: name={}, gk={}, id={}",
                            name, gk, concurrent.getId());
                        tag = concurrent;
                    } else {
                        throw e; // 不应该走到这里，但保持安全
                    }
                }
            }
        }

        // ===== Phase 2: 同步到企业微信（在锁外执行，避免网络 I/O 阻塞其他线程）=====
        // 落库一律走独立已提交事务，禁止在本方法里 tagRepo.save(tag)：改动内存里的
        // 受管实体会让调用方事务在后续自动 flush 时对 tag 行加未提交的 X 锁。
        String storedId = tag.getWecomTagId();
        if (storedId == null || storedId.isBlank()) {
            // 缺少企微 ID：新创建的标签 或 之前同步失败的标签 → 补同步
            tag = syncExistingTagToWecom(tag, gk);
        } else {
            // 校验本地 wecomTagId 在企微当前 Corp 下是否仍有效
            // （Corp ID 切换或标签被删除后，旧 ID 会变成无效的僵尸 ID）
            String currentWecomId = getCachedTagId(name, gk);
            if (currentWecomId == null) {
                // 当前 Corp 企微标签列表中完全找不到该名称 → 需要完整重同步
                log.warn("标签在当前 Corp 企微列表中未找到，触发重同步: name={}, gk={}, oldWecomTagId={}",
                    name, gk, storedId);
                tag = syncExistingTagToWecom(tag, gk);
            } else if (!currentWecomId.equals(storedId)) {
                log.warn("标签 wecomTagId 已过期，更新: name={}, gk={}, old={}, new={}",
                    name, gk, storedId, currentWecomId);
                Tag updated = tagInsertService.updateWecomTagId(tag.getId(), currentWecomId);
                if (updated != null) {
                    tag = updated;
                }
            }
        }
        return tag;
    }

    // ==================== 企微标签同步 ====================

    /**
     * 根据关键词查找企微标签组 ID（带缓存）。
     *
     * <p>匹配策略：先尝试精确匹配（{@code map.get(keyword)}），
     * 例如 {@code keyword="市州"} 精确匹配 "市州" 组，{@code keyword="学校-白银市"} 精确匹配对应城市的学校组；
     * 精确匹配失败时回退到模糊匹配（组名包含关键词），例如 {@code keyword="学校"} 匹配第一个含"学校"的组。</p>
     *
     * <p>缓存策略：首次调用时加载全部标签组到 {@link #cachedGroupIdMap}，
     * 缓存 10 分钟，超时后重新加载。</p>
     *
     * @param keyword 标签组名关键词（如 "市州"、"县区"、"学校-白银市"、"学校"）
     * @return 企微标签组ID，若未找到则返回 null
     */
    private String getGroupIdByKeyword(String keyword) {
        // 检查缓存是否有效
        if (cachedGroupIdMap != null && groupCacheTime != null
            && java.time.Duration.between(groupCacheTime, java.time.LocalDateTime.now())
                .toMinutes() < GROUP_CACHE_MINUTES) {
            return matchGroupByKeyword(keyword);
        }
        synchronized (this) {
            // DCL 双重检查
            if (cachedGroupIdMap != null && groupCacheTime != null
                && java.time.Duration.between(groupCacheTime, java.time.LocalDateTime.now())
                    .toMinutes() < GROUP_CACHE_MINUTES) {
                return matchGroupByKeyword(keyword);
            }
            try {
                JsonNode resp = wecomApi.getCorpTagList();
                Map<String, String> groupMap = new LinkedHashMap<>();
                Map<String, String> tagMap = new LinkedHashMap<>();
                if (resp.has("tag_group")) {
                    for (JsonNode group : resp.get("tag_group")) {
                        String gn = group.has("group_name") ? group.get("group_name").asText().trim() : "";
                        String gid = group.has("group_id") ? group.get("group_id").asText().trim() : "";
                        if (!gn.isEmpty() && !gid.isEmpty()) {
                            groupMap.put(gn, gid);
                        }
                        // 同时缓存所有标签（组名|标签名 → ID），用于后续校验本地 wecomTagId 是否仍有效
                        // 使用复合键 "groupName|tagName" 支持同名标签在不同组下独立存在
                        if (group.has("tag")) {
                            for (JsonNode t : group.get("tag")) {
                                String tn = t.has("name") ? t.get("name").asText().trim() : "";
                                String tid = t.has("id") ? t.get("id").asText().trim() : "";
                                if (!tn.isEmpty() && !tid.isEmpty() && !gn.isEmpty()) {
                                    tagMap.put(gn + "|" + tn, tid);
                                }
                            }
                        }
                    }
                }
                cachedGroupIdMap = groupMap;
                cachedTagNameToId = tagMap;
                groupCacheTime = java.time.LocalDateTime.now();
                log.info("企微标签缓存已刷新: {} 个组, {} 个标签 → 组名: {}",
                    groupMap.size(), tagMap.size(), groupMap.keySet());
                return matchGroupByKeyword(keyword);
            } catch (Exception e) {
                log.warn("查询企微标签组列表失败: {}", e.getMessage());
                return null;
            }
        }
    }

    /**
     * 返回企微当前全部标签组名，复用 {@link #getGroupIdByKeyword} 的 10 分钟缓存。
     * 供后台模板编辑器「指定标签组」的候选提示使用（datalist）。
     * 缓存为空时触发一次加载；企微查询失败返回空列表——调用方缺候选仍可手输，不影响编辑。
     */
    public List<String> listWecomGroupNames() {
        try {
            if (cachedGroupIdMap == null) {
                getGroupIdByKeyword("学校"); // 触发一次加载（与其刷新方式一致）
            }
            Map<String, String> map = cachedGroupIdMap;
            return map == null ? List.of() : new ArrayList<>(map.keySet());
        } catch (Exception e) {
            log.warn("获取企微标签组名失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 从缓存中匹配标签组 ID：先精确匹配，再模糊匹配兜底。
     *
     * <p>精确匹配确保 {@code "学校-白银市"} 只命中对应城市的组，
     * 不会因为 {@code contains("市")} 串到其他城市的学校组或市州组。
     * 模糊匹配作为兜底：{@code "学校"}（年级/班级标签用）匹配第一个包含"学校"的组。</p>
     */
    private String matchGroupByKeyword(String keyword) {
        if (cachedGroupIdMap == null) return null;
        String matched = matchGroupName(cachedGroupIdMap.keySet(), keyword);
        return matched != null ? cachedGroupIdMap.get(matched) : null;
    }

    /**
     * 从候选标签组名中按关键词匹配出组名：先精确匹配，再模糊匹配兜底。
     *
     * <p>抽成共用实现，是为了让「缓存里的组」（{@link #matchGroupByKeyword}）和
     * 「刚拉回来的企微响应里的组」（{@link #findWecomTagId}）用同一套匹配规则，
     * 否则两处会各自漂移，出现「缓存说在 A 组、按响应查到 B 组」的矛盾。</p>
     *
     * <p>精确匹配优先：{@code "学校-白银市"} 只命中对应城市的组，不会因为
     * {@code contains("市")} 串到其他城市的学校组或市州组。模糊匹配作为兜底：
     * {@code "学校"} 匹配第一个包含"学校"的组。</p>
     *
     * @param groupNames 候选组名（保持企微返回顺序，决定模糊匹配的优先级）
     * @param keyword    组名关键词，null/空 时不匹配（防御 String.contains(null) 的 NPE）
     * @return 匹配到的组名，未匹配返回 null
     */
    private static String matchGroupName(Collection<String> groupNames, String keyword) {
        if (keyword == null || keyword.isEmpty()) return null;
        for (String gn : groupNames) {
            if (gn.equals(keyword)) return gn;
        }
        for (String gn : groupNames) {
            if (gn.contains(keyword)) return gn;
        }
        return null;
    }

    /**
     * 从缓存中按标签名和组关键词获取企微标签 ID（不额外调用 API）。
     * 使用复合键 {@code groupKeyword|tagName} 查找，支持同名标签在不同组下独立存在。
     * 若缓存过期或不存在则触发刷新。
     *
     * @param tagName 标签名称
     * @param groupKeyword 企微标签组关键词
     * @return 企微标签 ID，未找到返回 null
     */
    private String getCachedTagId(String tagName, String groupKeyword) {
        String cacheKey = (groupKeyword != null && !groupKeyword.isBlank() ? groupKeyword : "") + "|" + tagName;
        // 缓存有效则直接查询
        if (cachedTagNameToId != null && groupCacheTime != null
            && java.time.Duration.between(groupCacheTime, java.time.LocalDateTime.now())
                .toMinutes() < GROUP_CACHE_MINUTES) {
            return cachedTagNameToId.get(cacheKey);
        }
        // 缓存过期：触发一次刷新（通过 getGroupIdByKeyword 间接刷新两个缓存）
        getGroupIdByKeyword("学校");
        if (cachedTagNameToId != null) {
            return cachedTagNameToId.get(cacheKey);
        }
        return null;
    }

    /**
     * 在企业微信创建标签，返回企微标签 ID。
     *
     * <p>根据 groupKeyword 查找企微已有的标签组（如 "学校" 匹配 "学校" 标签组），
     * 将标签创建到正确的分组下。若找不到匹配组，则以 groupKeyword 作为组名创建新组。</p>
     *
     * @param tagName      标签名称
     * @param groupKeyword 标签组关键词，用于匹配企微已有标签组（如 "学校"、"市"、"区"）。
     *                     null 时默认归入"学校"组
     * @return 企业微信返回的标签 ID
     * @throws RuntimeException 企微接口调用失败或返回数据异常时抛出
     */
    private String createWecomTag(String tagName, String groupKeyword) {
        JsonNode resp;
        try {
            // 按关键词查找企微已有标签组（如 keyword="学校" 匹配 "学校" 标签组）
            String groupId = groupKeyword != null ? getGroupIdByKeyword(groupKeyword) : null;
            if (groupId != null) {
                // 在已有标签组下创建标签
                log.info("标签 '{}' 归入企微标签组 groupId={} (keyword={})", tagName, groupId, groupKeyword);
                resp = wecomApi.addCorpTag(tagName, groupId);
            } else {
                // 未找到匹配组：以 groupKeyword 为组名创建新组 + 标签
                // （如 "学校-白银市" 首次出现时会自动创建该学校组）
                String fallbackGroup = groupKeyword != null ? groupKeyword : "学校";
                log.info("未找到关键词匹配的标签组，标签 '{}' 用 group_name='{}' 创建", tagName, fallbackGroup);
                resp = wecomApi.addCorpTagWithGroup(tagName, fallbackGroup);
            }
        } catch (WecomApiException e) {
            // 检查企微错误码 40071：标签名已存在（并发创建导致）
            if (e.getErrcode() == 40071) {
                log.info("企微标签已存在(40071)，从列表查找: name={}", tagName);
                String existingId = findWecomTagIdByName(tagName, groupKeyword);
                if (existingId != null) {
                    return existingId;
                }
                log.warn("企微标签已存在但列表中未匹配到，暂时跳过: name={}", tagName);
                return null;
            }
            // 其他错误码
            log.warn("创建企微标签返回非零: name={}, errcode={}, errmsg={}",
                tagName, e.getErrcode(), e.getErrmsg());
            String existingId = findWecomTagIdByName(tagName, groupKeyword);
            if (existingId != null) return existingId;
            return null;
        }

        // parseAndCheck 保证 errcode=0，从企微返回中解析标签 ID
        if (resp.has("tag_group")) {
            JsonNode group = resp.get("tag_group");
            if (group.has("tag")) {
                JsonNode tagNode = group.get("tag");
                if (tagNode.isArray() && tagNode.size() > 0) {
                    String wecomTagId = tagNode.get(0).get("id").asText();
                    // 创建成功后同步更新缓存，避免后续请求做无意义的"重同步"
                    if (group.has("group_name") && cachedTagNameToId != null) {
                        String actualGroupName = group.get("group_name").asText().trim();
                        if (!actualGroupName.isEmpty()) {
                            cachedTagNameToId.put(actualGroupName + "|" + tagName, wecomTagId);
                        }
                    }
                    log.info("企微标签已创建: name={}, wecomTagId={}, groupKeyword={}",
                        tagName, wecomTagId, groupKeyword);
                    return wecomTagId;
                }
            }
        }
        throw new RuntimeException("企微返回中未找到 tag id: " + resp);
    }

    /**
     * 从企微标签列表中查找标签 ID（自行拉取标签列表）。
     *
     * @param tagName      标签名称
     * @param groupKeyword 标签组关键词，用于把查找限定在正确的组内；为 null/空 时退化为全局按名查找
     * @return 企微标签 ID，未找到返回 null
     */
    private String findWecomTagIdByName(String tagName, String groupKeyword) {
        try {
            return findWecomTagId(wecomApi.getCorpTagList(), tagName, groupKeyword);
        } catch (Exception e) {
            log.warn("查找企微标签失败: name={}, keyword={}", tagName, groupKeyword, e);
            return null;
        }
    }

    /**
     * 在已拉取的企微标签列表响应中查找标签 ID，优先限定在 {@code groupKeyword} 对应的组内。
     *
     * <p>标签名在不同标签组下可以重复（如"一年级"同时在"学校-白银市"和"学校-兰州市"两组）。
     * 不限定组时只能返回企微返回顺序里的第一条，会把客户打进错误的组。因此先按
     * {@code groupKeyword} 定位组名，再只在该组内按名匹配。</p>
     *
     * <p>只有当关键词匹配不到任何组时，才回退到原有的全局按名查找 —— 保证这次改动
     * 只会纠正「本来能定位到组」的串组问题，不会让原本查得到的标签变成查不到。</p>
     *
     * @param resp         企微 {@code get_corp_tag_list} 响应
     * @param tagName      标签名称
     * @param groupKeyword 标签组关键词
     * @return 企微标签 ID，未找到返回 null
     */
    private String findWecomTagId(JsonNode resp, String tagName, String groupKeyword) {
        if (!resp.has("tag_group")) {
            log.warn("企微返回无 tag_group，查找标签失败: name={}", tagName);
            return null;
        }
        List<JsonNode> groups = new ArrayList<>();
        List<String> groupNames = new ArrayList<>();
        for (JsonNode group : resp.get("tag_group")) {
            groups.add(group);
            groupNames.add(group.has("group_name") ? group.get("group_name").asText().trim() : "");
        }

        String matchedGroupName = matchGroupName(groupNames, groupKeyword);
        if (matchedGroupName == null && groupKeyword != null && !groupKeyword.isBlank()) {
            // 关键词非空却匹配不到组，说明组名与预期不符（可能是组被改名/删除）
            log.info("标签组关键词未匹配到企微标签组，回退全局按名查找: keyword={}, name={}",
                groupKeyword, tagName);
        }

        final String wantedName = tagName.trim();
        List<String> searched = new ArrayList<>();
        for (JsonNode group : groups) {
            String gn = group.has("group_name") ? group.get("group_name").asText().trim() : "";
            if (matchedGroupName != null && !matchedGroupName.equals(gn)) continue;
            if (!group.has("tag")) continue;
            for (JsonNode t : group.get("tag")) {
                String name = t.has("name") ? t.get("name").asText().trim() : "";
                searched.add(gn + "|" + name);
                if (wantedName.equals(name)) {
                    return t.get("id").asText();
                }
            }
        }
        // 未匹配到时输出已查范围，便于排查组定位错误与命名差异
        log.warn("企微标签列表中未找到 '{}'（组关键词={}，匹配组={}），已查: {}",
            tagName, groupKeyword, matchedGroupName, searched);
        return null;
    }

    /**
     * 为已有本地标签补充企业微信 ID。
     *
     * <p>适用场景：标签已在本地数据库存在但 wecomTagId 为空（可能是早期创建或同步遗漏）。
     * 处理策略：
     * <ol>
     *   <li>先从企微标签列表中按名称查找匹配的标签</li>
     *   <li>若找到则以独立事务补填 wecomTagId</li>
     *   <li>若未找到，则在企微创建该标签获取 wecomTagId 后，同样以独立事务补填</li>
     * </ol>
     *
     * <p><b>企微调用在 DB 事务之外，本地落库走独立已提交事务</b>：企微侧的创建没有回滚接口，
     * 本地若挂在调用方事务上等提交，调用方一旦回滚（如网络抖动触发重试）本地就永远补不上
     * 这个 ID，下一轮又走一遍重同步、企微侧再撞一次 40071，形成自我维持的循环。
     *
     * @param tag          需要补同步的标签实体（调用方保证 name 非空）
     * @param groupKeyword 标签组关键词（用于归入正确的企微标签组）
     * @return 补填后的标签实体；补同步失败时原样返回入参
     */
    private Tag syncExistingTagToWecom(Tag tag, String groupKeyword) {
        try {
            // 策略一：从企微标签列表中按名称匹配，避免重复创建。
            // 限定在 groupKeyword 对应的组内查找，避免同名标签存在多个组时补填到错误的组
            String wecomId = findWecomTagId(wecomApi.getCorpTagList(), tag.getName(), groupKeyword);
            if (wecomId == null) {
                // 策略二：企微上不存在该名称的标签，执行创建
                wecomId = createWecomTag(tag.getName(), groupKeyword);
            }
            if (wecomId == null) {
                return tag;
            }
            Tag updated = tagInsertService.updateWecomTagId(tag.getId(), wecomId);
            if (updated == null) {
                return tag;
            }
            log.info("标签已补同步: name={}, wecomTagId={}, keyword={}",
                tag.getName(), wecomId, groupKeyword);
            return updated;
        } catch (Exception e) {
            log.error("补同步标签失败: name={}", tag.getName(), e);
            return tag;
        }
    }

    /**
     * 绑定客户与标签的关联关系（去重）。
     *
     * <p>在 {@link CustomerTag} 表中建立客户与标签的关联。
     * 依赖数据库 UNIQUE 约束防止重复关联，代码层面用 try-catch 忽略重复异常，
     * 避免额外的查询开销。</p>
     *
     * @param customerId 客户主键 ID
     * @param tagId      标签主键 ID
     * @param source     标签来源标记，对应 {@link CustomerTag.TagSource} 枚举
     *                   取值：system（自动打标）、manual（手动打标）、form（表单打标）
     */
    private void bindCustomerTag(Long customerId, Long tagId, String source) {
        // 先检查关联是否已存在，避免 DataIntegrityViolationException
        // 毒化 Spring 事务（JPA 会将重复键异常标记为 rollback-only）
        if (customerTagRepo.existsByCustomerIdAndTagId(customerId, tagId)) {
            return;
        }
        try {
            // 插入走 REQUIRES_NEW 独立事务：即使 existsBy 前置检查漏过的极端并发撞唯一键，
            // 也只回滚该独立事务，不毒化外层打标事务（见 CustomerTagInsertService）
            customerTagInsertService.insert(customerId, tagId, source);
        } catch (Exception ignored) {
            // 极端并发下仍可能冲突（check-then-act 竞态），忽略
        }
    }

    /**
     * 一次性从企微同步所有标签到本地 DB。
     *
     * <p>使用场景：在企微管理后台提前创建好标签（市/区/学校）后，
     * 调用此方法将所有标签导入本地数据库。之后 TagWorker 的
     * {@link #getOrCreateTag} 将直接命中本地 DB，不再调企微创建 API。</p>
     *
     * <p>幂等：已存在的标签（按名称匹配）自动跳过。</p>
     *
     * @return 同步结果，包含已存在数量和新导入数量
     */
    @Transactional
    public Map<String, Integer> syncTagsFromWecom() {
        int skipped = 0;
        int imported = 0;
        try {
            JsonNode resp = wecomApi.getCorpTagList();
            if (!resp.has("tag_group")) {
                log.warn("企微返回无 tag_group");
                return Map.of("skipped", skipped, "imported", imported);
            }
            // 按 group_name → group_id 建立索引，后续创建标签时使用
            Map<String, String> groupIdMap = new LinkedHashMap<>();
            Map<String, String> tagNameToIdMap = new LinkedHashMap<>();  // "groupName|tagName" → wecomTagId，防缓存不一致
            for (JsonNode group : resp.get("tag_group")) {
                String groupName = group.has("group_name") ? group.get("group_name").asText() : "";
                String groupId = group.has("group_id") ? group.get("group_id").asText() : "";
                if (!groupName.isEmpty()) {
                    groupIdMap.put(groupName, groupId);
                }
                if (group.has("tag")) {
                    for (JsonNode t : group.get("tag")) {
                        String tagName = t.get("name").asText();
                        String wecomId = t.get("id").asText();
                        tagNameToIdMap.put(groupName + "|" + tagName, wecomId);  // 复合键
                        // 按 (name, groupKeyword) 查本地 DB
                        Tag existing = tagRepo.findFirstByNameAndGroupKeyword(tagName, groupName).orElse(null);
                        // 兼容旧数据：旧标签 groupKeyword 可能为 ""，升级到正确的组名
                        if (existing == null) {
                            Tag legacy = tagRepo.findFirstByNameAndGroupKeyword(tagName, "").orElse(null);
                            if (legacy != null) {
                                log.info("标签 groupKeyword 升级: name={}, '' → {}", tagName, groupName);
                                legacy.setGroupKeyword(groupName);
                                legacy.setWecomTagId(wecomId);
                                tagRepo.save(legacy);
                                existing = legacy;
                            }
                        }
                        if (existing != null) {
                            // 企微 API 是唯一数据源：若 wecomTagId 与 API 不一致则更新
                            boolean changed = false;
                            if (!wecomId.equals(existing.getWecomTagId())) {
                                String oldId = existing.getWecomTagId();
                                existing.setWecomTagId(wecomId);
                                changed = true;
                                if (oldId != null && !oldId.isBlank()) {
                                    log.info("标签 wecomTagId 已更新: name={}, gk={}, old={}, new={}",
                                        tagName, groupName, oldId, wecomId);
                                }
                            }
                            // 旧标签 groupKeyword 可能为空串，回填正确的值
                            if (!groupName.equals(existing.getGroupKeyword())) {
                                existing.setGroupKeyword(groupName);
                                changed = true;
                            }
                            if (changed) tagRepo.save(existing);
                            skipped++;
                        } else {
                            // 新标签写入本地 DB
                            Tag tag = Tag.builder()
                                .name(tagName)
                                .type(Tag.TagType.system)
                                .groupKeyword(groupName)
                                .wecomTagId(wecomId)
                                .build();
                            tagRepo.save(tag);
                            imported++;
                            log.info("标签已同步: name={}, gk={}, wecomTagId={}", tagName, groupName, wecomId);
                        }
                    }
                }
            }
            // 刷新标签组 ID 缓存 和 标签名→ID 缓存
            if (!groupIdMap.isEmpty()) {
                cachedGroupIdMap = groupIdMap;
                cachedTagNameToId = tagNameToIdMap;  // 保持两个缓存一致，防止 getOrCreateTag 写过期 ID
                groupCacheTime = java.time.LocalDateTime.now();
            }
            log.info("标签同步完成: 跳过{}个, 导入{}个", skipped, imported);
        } catch (Exception e) {
            log.error("同步企微标签失败", e);
            throw new RuntimeException("同步企微标签失败: " + e.getMessage(), e);
        }
        return Map.of("skipped", skipped, "imported", imported);
    }

    /**
     * 使用已获取的企微标签列表响应同步到本地 DB（避免重复调用企微 API）。
     *
     * @param resp 已获取的企微 {@code get_corp_tag_list} 响应
     * @return 同步结果，包含已存在数量和新导入数量
     */
    @Transactional
    public Map<String, Integer> syncTagsFromWecom(JsonNode resp) {
        int skipped = 0;
        int imported = 0;
        try {
            if (!resp.has("tag_group")) {
                log.warn("企微返回无 tag_group");
                return Map.of("skipped", skipped, "imported", imported);
            }
            Map<String, String> groupIdMap = new LinkedHashMap<>();
            Map<String, String> tagNameToIdMap = new LinkedHashMap<>();  // "groupName|tagName" → wecomTagId，防缓存不一致
            for (JsonNode group : resp.get("tag_group")) {
                String groupName = group.has("group_name") ? group.get("group_name").asText() : "";
                String groupId = group.has("group_id") ? group.get("group_id").asText() : "";
                if (!groupName.isEmpty()) {
                    groupIdMap.put(groupName, groupId);
                }
                if (group.has("tag")) {
                    for (JsonNode t : group.get("tag")) {
                        String tagName = t.get("name").asText();
                        String wecomId = t.get("id").asText();
                        tagNameToIdMap.put(groupName + "|" + tagName, wecomId);  // 复合键
                        Tag existing = tagRepo.findFirstByNameAndGroupKeyword(tagName, groupName).orElse(null);
                        if (existing != null) {
                            // 企微 API 是唯一数据源：若 wecomTagId 与 API 不一致则更新
                            // （企业切换 Corp ID 后，旧 ID 需替换为新 ID）
                            boolean changed = false;
                            if (!wecomId.equals(existing.getWecomTagId())) {
                                String oldId = existing.getWecomTagId();
                                existing.setWecomTagId(wecomId);
                                changed = true;
                                if (oldId != null && !oldId.isBlank()) {
                                    log.info("标签 wecomTagId 已更新: name={}, gk={}, old={}, new={}",
                                        tagName, groupName, oldId, wecomId);
                                }
                            }
                            // 旧标签 groupKeyword 可能为空串，回填正确的值
                            if (!groupName.equals(existing.getGroupKeyword())) {
                                existing.setGroupKeyword(groupName);
                                changed = true;
                            }
                            if (changed) tagRepo.save(existing);
                            skipped++;
                        } else {
                            Tag tag = Tag.builder()
                                .name(tagName)
                                .type(Tag.TagType.system)
                                .groupKeyword(groupName)
                                .wecomTagId(wecomId)
                                .build();
                            tagRepo.save(tag);
                            imported++;
                            log.info("标签已同步: name={}, gk={}, wecomTagId={}", tagName, groupName, wecomId);
                        }
                    }
                }
            }
            // 刷新标签组 ID 缓存 和 标签名→ID 缓存
            if (!groupIdMap.isEmpty()) {
                cachedGroupIdMap = groupIdMap;
                cachedTagNameToId = tagNameToIdMap;  // 保持两个缓存一致，防止 getOrCreateTag 写过期 ID
                groupCacheTime = java.time.LocalDateTime.now();
            }
            log.info("标签同步完成: 跳过{}个, 导入{}个", skipped, imported);
        } catch (Exception e) {
            log.error("同步企微标签失败", e);
            throw new RuntimeException("同步企微标签失败: " + e.getMessage(), e);
        }
        return Map.of("skipped", skipped, "imported", imported);
    }

    /**
     * 手动给客户补打标签。
     * 同步在本地数据库和企业微信侧完成打标。</p>
     *
     * @param customerId 客户主键 ID
     * @param tagId      标签主键 ID
     * @param userId     操作员工的企微用户ID（用于企微 API 鉴权）
     * @throws RuntimeException 当标签或客户不存在时抛出
     */
    @Transactional
    public void manualTag(Long customerId, Long tagId, String userId) {
        // 校验标签是否存在
        Tag tag = tagRepo.findById(tagId)
            .orElseThrow(() -> new RuntimeException("标签不存在: " + tagId));
        // 写入本地关联记录，来源标记为 "manual"
        bindCustomerTag(customerId, tagId, "manual");
        // 获取客户信息（用于获取 externalUserId）
        Customer customer = customerRepo.findById(customerId)
            .orElseThrow(() -> new RuntimeException("客户不存在: " + customerId));
        // 同步到企微：使用企微标签 ID 为客户打标
        String wecomTagId = tag.getWecomTagId();
        if (wecomTagId != null && !wecomTagId.isBlank()) {
            wecomApi.markTag(customer.getExternalUserid(), userId, List.of(wecomTagId));
        } else {
            // 标签尚未同步到企微，仅记录警告，不影响本地关联
            log.warn("标签 {} 未同步到企微，跳过企微打标", tag.getName());
        }
    }

    /**
     * 修复指定学校下所有客户的企微标签（批量补打）。
     *
     * <p>场景：当系统异常（如标签重复导致 {@code autoTag} 崩溃）导致本地 DB 已写入
     * 客户标签关联，但企微侧 {@code markTag} API 未调用时，使用此方法批量补打。</p>
     *
     * <p><b>安全性：</b>{@code markTag} 是幂等操作 — 对已有标签的客户重复调用返回
     * {@code errcode=0}，不会产生副作用。每个客户独立 try-catch，一个失败不影响其他。</p>
     *
     * <p><b>限频保护：</b>每 100 次 API 调用后休眠 10 秒，避免触发企微
     * 600 次/分钟的限频阈值。</p>
     *
     * @param schoolId 学校 ID
     * @return 修复结果统计（总数 / 成功 / 跳过 / 失败）
     */
    public java.util.Map<String, Integer> repairMissingWecomTags(String schoolId) {
        List<Customer> customers = customerRepo.findBySchoolId(schoolId);
        if (customers.isEmpty()) {
            log.info("标签修复: schoolId={} 下无客户，跳过", schoolId);
            return java.util.Map.of("total", 0, "success", 0, "skipped", 0, "failed", 0);
        }

        int total = customers.size();
        int success = 0;
        int skipped = 0;
        int failed = 0;
        int apiCalls = 0;

        log.info("标签修复开始: schoolId={}, 客户数={}", schoolId, total);

        // 大批量时提醒管理员：此操作在 HTTP 请求线程中同步执行，客户数过多可能超时
        if (total > 200) {
            log.warn("标签修复: schoolId={} 客户数 {} 超过 200，可能需要较长时间，"
                + "建议分批次执行或改为异步任务", schoolId, total);
        }

        for (Customer c : customers) {
            // 必须有服务员工才能调 markTag
            if (c.getCurrentAgent() == null || c.getCurrentAgent().isBlank()) {
                log.warn("标签修复跳过(无currentAgent): customerId={}, external={}",
                    c.getId(), c.getExternalUserid());
                skipped++;
                continue;
            }

            // 收集该客户的所有标签（必须有企微 tag ID）
            List<CustomerTag> customerTags = customerTagRepo.findByCustomerId(c.getId());
            List<String> wecomTagIds = new java.util.ArrayList<>();
            List<String> tagNames = new java.util.ArrayList<>();
            for (CustomerTag ct : customerTags) {
                Tag t = tagRepo.findById(ct.getTagId()).orElse(null);
                if (t != null && t.getWecomTagId() != null && !t.getWecomTagId().isBlank()) {
                    wecomTagIds.add(t.getWecomTagId());
                    tagNames.add(t.getName());
                }
            }

            if (wecomTagIds.isEmpty()) {
                log.debug("标签修复跳过(无有效企微标签): customerId={}", c.getId());
                skipped++;
                continue;
            }

            // 限频保护：每 100 次 API 调用后休眠 10 秒
            if (apiCalls > 0 && apiCalls % 100 == 0) {
                log.info("标签修复 限频休眠: apiCalls={}", apiCalls);
                try { Thread.sleep(10_000); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }

            try {
                wecomApi.markTag(c.getExternalUserid(), c.getCurrentAgent(), wecomTagIds);
                apiCalls++;
                success++;
                log.info("标签修复成功: customerId={}, external={}, tags={}",
                    c.getId(), c.getExternalUserid(), tagNames);
            } catch (Exception e) {
                apiCalls++;
                failed++;
                log.error("标签修复失败: customerId={}, external={}, tags={}, error={}",
                    c.getId(), c.getExternalUserid(), tagNames, e.getMessage());
            }
        }

        log.info("标签修复完成: schoolId={}, total={}, success={}, skipped={}, failed={}, apiCalls={}",
            schoolId, total, success, skipped, failed, apiCalls);
        return java.util.Map.of("total", total, "success", success, "skipped", skipped, "failed", failed);
    }

    /**
     * 表单提交后异步打标+备注（由 TagWorker 消费 form_submit 事件调用）。
     */
    @Transactional
    public void applyFormTags(String externalUserId, String userId,
                               Long formTemplateId, Long submissionId, String fieldDataJson,
                               String schoolName) {
        try {
            FormTemplate tpl = formTemplateRepo.findById(formTemplateId).orElse(null);
            if (tpl == null) { log.warn("表单模板不存在: {}", formTemplateId); return; }

            Customer customer = customerRepo.findByExternalUserid(externalUserId).orElse(null);
            if (customer == null || customer.getStatus() == Customer.CustomerStatus.deleted) {
                log.warn("客户不存在或已删除: {}", externalUserId);
                return;
            }

            // 解析城市名，确保表单打的学校标签和 autoTag 打的学区分入同一个 "学校-{城市}" 企微标签组
            String schoolGroupKeyword = "学校"; // fallback
            FormSubmission formSub = formSubmissionRepo.findById(submissionId).orElse(null);
            if (formSub != null && formSub.getQrCodeId() != null) {
                QrCode qr = qrCodeRepo.findById(formSub.getQrCodeId()).orElse(null);
                if (qr != null && qr.getRegionCity() != null && !qr.getRegionCity().isBlank()) {
                    schoolGroupKeyword = "学校-" + qr.getRegionCity();
                }
            }

            JsonNode fieldData = objectMapper.readTree(fieldDataJson);
            JsonNode tagMapping = objectMapper.readTree(tpl.getTagMapping());

            List<String> appliedTags = new ArrayList<>();
            final String[] remarkText = { null };
            java.util.List<String> pendingWecomTagIds = new java.util.ArrayList<>();

            // 区域联盟：客户选择的学校也打成标签
            if (schoolName != null && !schoolName.isBlank()) {
                Tag schoolTag = getOrCreateTag(schoolName, Tag.TagType.form, null, schoolGroupKeyword);
                bindCustomerTag(customer.getId(), schoolTag.getId(), "form");
                if (schoolTag.getWecomTagId() != null) {
                    pendingWecomTagIds.add(schoolTag.getWecomTagId());
                    appliedTags.add(schoolTag.getName());
                } else {
                    leakMetrics.tagSkipNoWecomTagId();
                    log.warn("企微打标跳过(无wecomTagId): tag={}", schoolTag.getName());
                }
            }

            java.util.Iterator<String> fn = fieldData.fieldNames();
            while (fn.hasNext()) {
                String fieldName = fn.next();
                String fieldValue = fieldData.get(fieldName).asText();
                if (fieldValue == null || fieldValue.isBlank()) continue;

                String action = tagMapping.has(fieldName)
                    ? tagMapping.get(fieldName).asText() : null;
                if (action == null) continue;

                // 支持 "tag" 和 "tag:标签组名" 两种格式
                //   "tag"           → 默认归入 "学校-{城市}" 标签组（与 autoTag 保持一致）
                //   "tag:客户等级"   → 归入"客户等级"标签组
                if ("tag".equals(action) || action.startsWith("tag:")) {
                    final String groupKeyword;
                    if (action.startsWith("tag:") && action.length() > 4) {
                        String extracted = action.substring(4).trim();
                        groupKeyword = extracted.isEmpty() ? schoolGroupKeyword : extracted;
                    } else {
                        groupKeyword = schoolGroupKeyword;
                    }
                    Tag tag = getOrCreateTag(fieldValue, Tag.TagType.form, null, groupKeyword);
                    bindCustomerTag(customer.getId(), tag.getId(), "form");
                    if (tag.getWecomTagId() != null) {
                        pendingWecomTagIds.add(tag.getWecomTagId());
                        appliedTags.add(tag.getName());
                    } else {
                        leakMetrics.tagSkipNoWecomTagId();
                        log.warn("企微打标跳过(无wecomTagId): tag={}", tag.getName());
                    }
                }
            }

            // 一次性批量同步所有标签到企微（避免并发 45035 冲突）
            if (!pendingWecomTagIds.isEmpty()) {
                wecomApi.markTag(externalUserId, userId, pendingWecomTagIds);
            }

            // 按 remark_template 拼接备注
            if (tpl.getRemarkTemplate() != null && !tpl.getRemarkTemplate().isBlank()) {
                remarkText[0] = tpl.getRemarkTemplate();
                java.util.Iterator<String> fn2 = fieldData.fieldNames();
                while (fn2.hasNext()) {
                    String key = fn2.next();
                    String val = fieldData.get(key).asText();
                    remarkText[0] = remarkText[0].replace("{{" + key + "}}", val != null ? val : "");
                }
                wecomApi.updateRemark(userId, externalUserId, remarkText[0]);
            }

            // 回填 submission 记录
            formSubmissionRepo.findById(submissionId).ifPresent(sub -> {
                sub.setTagsApplied(String.join(",", appliedTags));
                sub.setRemarkUpdated(remarkText[0]);
                formSubmissionRepo.save(sub);
            });

            log.info("表单打标完成: external={}, tags={}, remark={}", externalUserId, appliedTags, remarkText[0]);
        } catch (Exception e) {
            log.error("表单打标异常: external={}", externalUserId, e);
            // 不能把异常包成 RuntimeException：TagWorker 的 classifyWecomError 只看顶层类型，
            // 包装后永久错误会被判成可重试，白走满重试次数才进 DLQ，且 tag_permanent_failure
            // 根本统计不到表单这条路径。这里与 autoTag 对齐：
            if (e instanceof WecomApiException wae) {
                // 客户关系已失效（25002/84073/84061）不重试 —— 重试永远不会成功，
                // 保持「本地关联保留、只缺企微侧」的原语义，直接正常返回
                rethrowUnlessCustomerRelationGone(wae);
                return;
            }
            throw (e instanceof RuntimeException re) ? re : new RuntimeException(e);
        }
    }

    /**
     * 文书提交后异步打标（由 TagWorker 消费 doc_submit 事件调用）。
     *
     * <p>按提交时存档的模板快照中声明的标签字段（{@link DocSchema#tagSpecs()}）逐项打标：
     * 学校 → 年级 / 班级 → 模板勾选的其他回写字段。字段值来自存档的 field_data，
     * 多选逐个取值，空值与超长值跳过。所有本地关联逐项写入，企微同步汇总后一次性批量提交，
     * 避免并发 45035 冲突。</p>
     *
     * <p>与 {@link #applyFormTags} 一样，本方法不更新提交记录（表中无打标结果字段），
     * 且吞掉异常会让 TagWorker 无法按瞬态/永久分类重试，因此异常契约与 applyFormTags 对齐：
     * 瞬时错误（含 {@link WecomApiException}）向上抛出触发重试与永久失败统计，
     * 仅客户关系失效（25002/84073/84061）时正常返回。唯一调用方是异步的 TagWorker，
     * 上抛不影响文书提交主链路。</p>
     *
     * @param externalUserId 企微客户外部用户ID
     * @param userId         当前接待员工的企微用户ID（企微打标 API 鉴权用）
     * @param submissionId   文书提交记录ID
     * @param schoolName     事件携带的学校名，可为空
     */
    @Transactional
    public void applyDocTags(String externalUserId, String userId,
                             Long submissionId, String schoolName) {
        try {
            if (externalUserId == null || userId == null || submissionId == null) {
                log.warn("文书打标缺少关键参数: external={}, userid={}, submissionId={}",
                    externalUserId, userId, submissionId);
                return;
            }

            Customer customer = customerRepo.findByExternalUserid(externalUserId).orElse(null);
            if (customer == null || customer.getStatus() == Customer.CustomerStatus.deleted) {
                log.warn("客户不存在或已删除: {}", externalUserId);
                return;
            }

            DocSubmission submission = docSubmissionRepo.findById(submissionId).orElse(null);
            if (submission == null) {
                log.warn("文书提交不存在: {}", submissionId);
                return;
            }

            Map<String, Object> fieldData = objectMapper.readValue(
                submission.getFieldData(), new TypeReference<Map<String, Object>>() { });
            DocSchema schema = DocPdfService.parseSnapshot(submission.getTemplateSnapshot()).schema();

            List<DocTagPlanner.TagAssignment> assignments = docTagPlanner.plan(
                schema, fieldData, schoolName, submission.getRegionCity());

            List<String> appliedTags = new ArrayList<>();
            java.util.List<String> pendingWecomTagIds = new java.util.ArrayList<>();

            for (DocTagPlanner.TagAssignment assignment : assignments) {
                Tag tag = getOrCreateTag(assignment.name(), Tag.TagType.form, null,
                    assignment.groupKeyword());
                bindCustomerTag(customer.getId(), tag.getId(), "form");
                if (tag.getWecomTagId() != null) {
                    pendingWecomTagIds.add(tag.getWecomTagId());
                    appliedTags.add(tag.getName());
                } else {
                    leakMetrics.tagSkipNoWecomTagId();
                    log.warn("企微打标跳过(无wecomTagId): tag={}", tag.getName());
                }
            }

            // 一次性批量同步所有标签到企微（避免并发 45035 冲突）
            if (!pendingWecomTagIds.isEmpty()) {
                wecomApi.markTag(externalUserId, userId, pendingWecomTagIds);
            }

            log.info("文书打标完成: external={}, submissionId={}, tags={}",
                externalUserId, submissionId, appliedTags);
        } catch (Exception e) {
            log.error("文书打标异常: external={}, submissionId={}",
                externalUserId, submissionId, e);
            // 与 applyFormTags 保持一致：TagWorker → MessageGuardService.classifyWecomError
            // 只看顶层类型，吞掉异常会让瞬态失败不重试、永久失败不进 DLQ 也不计数。
            if (e instanceof WecomApiException wae) {
                // 客户关系已失效（25002/84073/84061）重试永远不会成功，正常返回
                rethrowUnlessCustomerRelationGone(wae);
                return;
            }
            throw (e instanceof RuntimeException re) ? re : new RuntimeException(e);
        }
    }
}
