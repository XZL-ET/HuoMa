package com.bookstore.qrcode.wecom;

import com.bookstore.qrcode.config.WecomConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 企业微信 API 客户端。
 * <p>
 * 封装 access_token 自动管理及企微服务端 API 调用，涵盖以下模块：
 * <ul>
 *   <li><b>access_token</b> — 自动获取/缓存/刷新，线程安全</li>
 *   <li><b>活码（联系我）</b> — 创建/更新/删除「联系我」二维码</li>
 *   <li><b>标签</b> — 创建企业标签（含标签组）、获取标签列表、客户打标签</li>
 *   <li><b>在职继承</b> — 发起客户转移、查询转移结果</li>
 *   <li><b>客户</b> — 获取客户详情/列表</li>
 *   <li><b>部门成员</b> — 递归获取部门成员</li>
 *   <li><b>消息</b> — 发送文本消息给客户</li>
 * </ul>
 * <p>
 * <b>API 调用规范：</b><br>
 * 所有 API 调用使用 {@link RestTemplate}（HTTP POST/GET），
 * 请求时自动拼接 access_token 参数（通过 {@link #getAccessToken()}），
 * 响应统一经 {@link #parseAndCheck(String, String)} 解析，
 * 非零 errcode 抛出对应的 {@link WecomApiException} 子类异常。
 * <p>
 * 参考企微文档：<a href="https://developer.work.weixin.qq.com/document/path/90600">服务端 API 文档</a>
 *
 * @author bookstore
 * @since 1.0.0
 */
@Slf4j
@Component
public class WecomApiClient {

    private final WecomConfig config;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper; // @RequiredArgsConstructor 注入 Spring 管理的单例

    /** 企微根部门 ID，用于递归拉取成员列表，可通过 app.wecom.root-department-id 配置 */
    @Value("${app.wecom.root-department-id:1}")
    private int rootDepartmentId;

    public WecomApiClient(WecomConfig config,
                          @Value("${app.wecom.connect-timeout:3}") int connectTimeoutSec,
                          @Value("${app.wecom.read-timeout:10}") int readTimeoutSec,
                          RestTemplateBuilder builder,
                          ObjectMapper objectMapper) {
        this.config = config;
        this.restTemplate = builder
            .setConnectTimeout(Duration.ofSeconds(connectTimeoutSec))
            .setReadTimeout(Duration.ofSeconds(readTimeoutSec))
            .build();
        this.objectMapper = objectMapper;
    }

    /** access_token 获取接口: GET https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=ID&corpsecret=SECRET */
    private static final String TOKEN_URL =
        "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=%s&corpsecret=%s";
    /** 企微 API 基础路径 */
    private static final String BASE_URL = "https://qyapi.weixin.qq.com/cgi-bin";

    /** access_token 读写锁：缓存命中时多线程并发读，刷新时排他写 */
    private final ReentrantReadWriteLock tokenLock = new ReentrantReadWriteLock();

    // ========================================================================
    //  access_token 管理
    //  文档: https://developer.work.weixin.qq.com/document/path/91039
    // ========================================================================

    /**
     * 获取 access_token（自动缓存与刷新，线程安全）。
     * <p>
     * 首次调用或 token 即将过期时自动向企微服务器请求新 token。
     * 缓存提前 200 秒过期，为网络延迟和时钟偏差留出缓冲。
     * <p>
     * <b>企微接口：</b>{@code GET /cgi-bin/gettoken?corpid=ID&corpsecret=SECRET}
     * <pre>
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "access_token": "xxxxxx",
     *   "expires_in": 7200
     * }
     * </pre>
     *
     * @return 有效的 access_token 字符串
     * @throws WecomApiException 获取失败时抛出（网络超时、corpid/corpsecret 无效等）
     */
    public String getAccessToken() {
        // 读锁：缓存命中时多线程并发，不互斥
        tokenLock.readLock().lock();
        try {
            if (config.getAccessToken() != null
                    && Instant.now().getEpochSecond() < config.getAccessTokenExpireAt()) {
                return config.getAccessToken();
            }
        } finally {
            tokenLock.readLock().unlock();
        }

        // 写锁：缓存过期/缺失时排他刷新，防止多线程同时调企微 API
        tokenLock.writeLock().lock();
        try {
            // Double-check：可能其他线程已刷新
            if (config.getAccessToken() != null
                    && Instant.now().getEpochSecond() < config.getAccessTokenExpireAt()) {
                return config.getAccessToken();
            }

            String url = String.format(TOKEN_URL, config.getCorpId(), config.getCorpSecret());
            String resp = restTemplate.getForObject(url, String.class);
            JsonNode node = objectMapper.readTree(resp);

            int errcode = node.has("errcode") ? node.get("errcode").asInt() : -1;
            if (errcode != 0) {
                String errmsg = node.has("errmsg") ? node.get("errmsg").asText() : "";
                throwWecomException(errcode, errmsg, resp);
            }

            String token = node.get("access_token").asText();
            long expiresIn = node.get("expires_in").asLong(); // 企微默认 7200 秒

            // 写入配置缓存
            config.setAccessToken(token);
            // 提前 200 秒过期，留缓冲防止在过期边缘因时钟偏差导致 42001 错误
            config.setAccessTokenExpireAt(Instant.now().getEpochSecond() + expiresIn - 200);
            log.info("access_token 已刷新，过期时间: {}", config.getAccessTokenExpireAt());
            return token;
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("获取 access_token 异常", e);
            throw new WecomTransientException(-1,
                "获取 access_token 失败: " + e.getMessage(), null);
        } finally {
            tokenLock.writeLock().unlock();
        }
    }

    /**
     * 获取删除日报应用的 access_token（自动缓存与刷新，线程安全）。
     * <p>
     * 用 {@link WecomConfig#getReportCorpSecret()} 独立换取，缓存与主应用分离，
     * 供删除日报的 {@code /message/send} 推送使用。缓存提前 200 秒过期，与
     * {@link #getAccessToken()} 一致。
     * </p>
     *
     * @return 删除日报应用的有效 access_token 字符串
     * @throws WecomApiException 获取失败时抛出
     */
    public String getReportAccessToken() {
        tokenLock.readLock().lock();
        try {
            if (config.getReportAccessToken() != null
                    && Instant.now().getEpochSecond() < config.getReportAccessTokenExpireAt()) {
                return config.getReportAccessToken();
            }
        } finally {
            tokenLock.readLock().unlock();
        }

        tokenLock.writeLock().lock();
        try {
            if (config.getReportAccessToken() != null
                    && Instant.now().getEpochSecond() < config.getReportAccessTokenExpireAt()) {
                return config.getReportAccessToken();
            }

            String url = String.format(TOKEN_URL, config.getCorpId(), config.getReportCorpSecret());
            String resp = restTemplate.getForObject(url, String.class);
            JsonNode node = objectMapper.readTree(resp);

            int errcode = node.has("errcode") ? node.get("errcode").asInt() : -1;
            if (errcode != 0) {
                String errmsg = node.has("errmsg") ? node.get("errmsg").asText() : "";
                throwWecomException(errcode, errmsg, resp);
            }

            String token = node.get("access_token").asText();
            long expiresIn = node.get("expires_in").asLong();

            config.setReportAccessToken(token);
            config.setReportAccessTokenExpireAt(Instant.now().getEpochSecond() + expiresIn - 200);
            log.info("删除日报应用 access_token 已刷新，过期时间: {}", config.getReportAccessTokenExpireAt());
            return token;
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("获取删除日报应用 access_token 异常", e);
            throw new WecomTransientException(-1,
                "获取删除日报应用 access_token 失败: " + e.getMessage(), null);
        } finally {
            tokenLock.writeLock().unlock();
        }
    }

    /**
     * 强制刷新 access_token（用于 Token 过期后的重试前置操作）。
     * <p>
     * 清除缓存后由下次 {@link #getAccessToken()} 调用触发实际刷新。
     */
    public void refreshToken() {
        tokenLock.writeLock().lock();
        try {
            config.setAccessToken(null);
            config.setAccessTokenExpireAt(0);
            log.info("access_token 缓存已清除，下次调用将自动刷新");
        } finally {
            tokenLock.writeLock().unlock();
        }
    }

    // ========================================================================
    //  活码（联系我）
    //  文档: https://developer.work.weixin.qq.com/document/path/92228
    // ========================================================================

    /**
     * 创建「联系我」二维码（活码）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/add_contact_way}
     * <pre>
     * 请求参数示例:
     * {
     *   "type": 1,
     *   "scene": 2,
     *   "user": ["zhangsan"],
     *   "state": "activity_001"
     * }
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "config_id": "a7f0b...",
     *   "qr_code": "https://open.work.weixin.qq.com/...",
     *   "qr_code_base64": "base64..."
     * }
     * </pre>
     *
     * @param requestJson 完整的请求 body JSON 字符串（由上层组装，含 type/scene/user/state 等）
     * @return JsonNode 包含 {@code config_id}（活码配置ID）和 {@code qr_code}（二维码图片URL）
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode createContactWay(String requestJson) {
        String url = BASE_URL + "/externalcontact/add_contact_way?access_token=" + getAccessToken();
        String resp = postForJson(url, requestJson);
        return parseAndCheck(resp, "创建活码");
    }

    /**
     * 更新活码配置。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/update_contact_way}
     * <br>
     * 用于修改活码的接待人员、欢迎语、备注等信息。
     * <br>
     * <b>注意：</b>更新后已生成的二维码图片 URL 不变，但扫码后的行为会立即生效。
     *
     * @param requestJson 包含 {@code config_id} 及待更新字段的 JSON 字符串
     * @return JsonNode {@code {errcode, errmsg}}
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode updateContactWay(String requestJson) {
        String url = BASE_URL + "/externalcontact/update_contact_way?access_token=" + getAccessToken();
        String resp = postForJson(url, requestJson);
        return parseAndCheck(resp, "更新活码");
    }

    /**
     * 更新活码配置的便捷方法，接受 configId 与 user 列表。
     *
     * @param configId 活码配置 ID
     * @param userIds  企微 userid 列表
     * @return JsonNode {@code {errcode, errmsg}}
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode updateContactWay(String configId, List<String> userIds) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            body.put("user", new ArrayList<>(userIds));
            return updateContactWay(objectMapper.writeValueAsString(body));
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "更新活码失败: " + e.getMessage(), null);
        }
    }

    /**
     * 获取活码配置详情。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/get_contact_way}
     *
     * @param configId 活码配置 ID
     * @return JsonNode 包含活码的完整配置信息（含 user 列表）
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getContactWay(String configId) {
        String url = BASE_URL + "/externalcontact/get_contact_way?access_token=" + getAccessToken();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("config_id", configId);
            String json = objectMapper.writeValueAsString(body);
            String resp = postForJson(url, json);
            return parseAndCheck(resp, "获取活码详情");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "获取活码详情失败: " + e.getMessage(), null);
        }
    }

    /**
     * 删除活码配置。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/del_contact_way}
     * <br>
     * 删除后该活码失效，客户扫码将提示「该二维码已过期」。
     *
     * @param configId 活码配置 ID（创建时返回的 config_id）
     * @throws WecomApiException API 调用失败时抛出
     */
    public void deleteContactWay(String configId) {
        String url = BASE_URL + "/externalcontact/del_contact_way?access_token=" + getAccessToken();
        try {
            String body = objectMapper.writeValueAsString(Map.of("config_id", configId));
            String resp = postForJson(url, body);
            parseAndCheck(resp, "删除活码");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "删除活码失败: " + e.getMessage(), null);
        }
    }

    // ========================================================================
    //  企业标签
    //  文档: https://developer.work.weixin.qq.com/document/path/92121
    // ========================================================================

    /**
     * 创建企业标签（可指定标签组或自动归入默认组）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/add_corp_tag}
     * <pre>
     * 请求（指定 group_id）:
     *   {"group_id":"xxx","tag":[{"name":"VIP客户"}]}
     * 请求（不指定组）:
     *   {"tag":[{"name":"VIP客户"}]}
     * 响应:
     *   {"errcode":0,"errmsg":"ok","tag_id":"tag_id_value"}
     * </pre>
     *
     * @param tagName 标签名称，如 "VIP客户"、"已到店"
     * @param groupId 标签组 ID。非 null 时在指定组下创建标签；
     *                null 或空字符串则创建到默认组或不指定组（由企微自动分配）
     * @return JsonNode 包含 {@code tag_id}（新标签的企微 ID）
     * @throws WecomApiException 创建失败时抛出
     */
    public JsonNode addCorpTag(String tagName, String groupId) {
        String url = BASE_URL + "/externalcontact/add_corp_tag?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            if (groupId != null && !groupId.isEmpty()) {
                bodyMap.put("group_id", groupId);
            }
            bodyMap.put("tag", List.of(Map.of("name", tagName)));
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            return parseAndCheck(resp, "创建企业标签");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "创建企业标签失败: " + e.getMessage(), null);
        }
    }

    /**
     * 创建企业标签组及其下的标签（用于首次创建组和标签的场景）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/add_corp_tag}
     * <pre>
     * 请求:
     *   {"group_name":"客户等级","tag":[{"name":"VIP客户"}]}
     * 响应:
     *   {"errcode":0,"errmsg":"ok","tag_group":{"group_id":"xxx","group_name":"客户等级","tag":[{"id":"yyy","name":"VIP客户"}]}}
     * </pre>
     * <b>与 {@link #addCorpTag(String, String)} 的区别：</b><br>
     * 此方法使用 {@code group_name} 参数（而非已有组的 {@code group_id}），
     * 企微会自动创建新的标签组或将标签追加到同名组中。
     *
     * @param tagName   标签名称
     * @param groupName 标签组名称（如果该组名已存在则追加到该组，否则新建组）
     * @return JsonNode 包含 {@code tag_group} 对象，内含新创建的 {@code group_id} 和 {@code tag.id}
     * @throws WecomApiException 创建失败时抛出
     */
    public JsonNode addCorpTagWithGroup(String tagName, String groupName) {
        String url = BASE_URL + "/externalcontact/add_corp_tag?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("group_name", groupName);
            bodyMap.put("tag", List.of(Map.of("name", tagName)));
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            return parseAndCheck(resp, "创建企业标签组");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "创建企业标签组失败: " + e.getMessage(), null);
        }
    }

    /**
     * 获取企业标签列表（所有标签组及其下的标签）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/get_corp_tag_list}
     * <pre>
     * 响应结构:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "tag_group": [
     *     {
     *       "group_id": "etgxxx",
     *       "group_name": "客户等级",
     *       "create_time": 1234567890,
     *       "tag": [
     *         {"id": "etxxx", "name": "VIP客户", "create_time": 1234567890}
     *       ]
     *     }
     *   ]
     * }
     * </pre>
     *
     * @return JsonNode 包含 {@code tag_group} 数组，每个元素含标签组信息和 {@code tag} 子数组
     * @throws WecomApiException 获取失败时抛出
     */
    public JsonNode getCorpTagList() {
        String url = BASE_URL + "/externalcontact/get_corp_tag_list?access_token=" + getAccessToken();
        try {
            // 请求体传空 JSON 对象，不传参数时获取全部标签
            String body = "{}";
            String resp = postForJson(url, body);
            return parseAndCheck(resp, "获取标签列表");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "获取标签列表失败: " + e.getMessage(), null);
        }
    }

    /**
     * 为客户打标签（添加标签）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/mark_tag}
     * <pre>
     * 请求:
     *   {
     *     "userid": "zhangsan",
     *     "external_userid": "wmxxx",
     *     "add_tag": ["etxxx", "etyyy"]
     *   }
     * 响应:
     *   {"errcode": 0, "errmsg": "ok"}
     * </pre>
     * <b>注意：</b>本方法仅支持「添加标签」；接口的移除参数是同级的 {@code remove_tag}
     * （不是 {@code del_tag}，传错不报错但不会移除）。
     *
     * @param externalUserId 外部联系人（客户）的 UserID
     * @param userId         企业成员（服务人员）的 UserID
     * @param tagIds         要添加的标签 ID 列表（企微标签 ID，非名称）
     * @throws WecomApiException 打标签失败时抛出（如标签不存在、客户已删除等）
     */
    public void markTag(String externalUserId, String userId, List<String> tagIds) {
        String url = BASE_URL + "/externalcontact/mark_tag?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("userid", userId);
            bodyMap.put("external_userid", externalUserId);
            bodyMap.put("add_tag", tagIds);
            String body = objectMapper.writeValueAsString(bodyMap);
            String respStr = postForJson(url, body);
            parseAndCheck(respStr, "打标签");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "打标签失败: " + e.getMessage(), null);
        }
    }

    /**
     * 删除企业标签（corp 级）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/del_corp_tag}
     * <pre>
     * 请求: {"tag_id": ["etxxx", "etyyy"]}
     * 响应: {"errcode": 0, "errmsg": "ok"}
     * </pre>
     * 删除后企微会自动把该标签从所有客户身上摘掉。
     *
     * @param tagIds 要删除的企微标签 ID 列表
     * @throws WecomApiException 删除失败时抛出
     */
    public JsonNode delCorpTag(List<String> tagIds) {
        String url = BASE_URL + "/externalcontact/del_corp_tag?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("tag_id", tagIds);
            String body = objectMapper.writeValueAsString(bodyMap);
            String respStr = postForJson(url, body);
            return parseAndCheck(respStr, "删除企业标签");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "删除企业标签失败: " + e.getMessage(), null);
        }
    }

    // ========================================================================
    //  在职继承
    //  文档: https://developer.work.weixin.qq.com/document/path/92124
    // ========================================================================

    /**
     * 发起客户在职继承（客户转移）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/transfer_customer}
     * <br>
     * 员工的客户关系从一个服务人员（原添加人）转移给另一个服务人员。
     * 仅支持在职员工之间的转移。转移成功后，客户会收到一条转移通知。
     * <pre>
     * 请求:
     *   {
     *     "handover_userid": "zhangsan",    // 原添加人
     *     "takeover_userid": "lisi",        // 接替人
     *     "external_userid": ["wmxxxxxx"],  // 待转移的客户列表
     *     "transfer_success_msg": "..."     // 可选，转接成功后发给客户的消息，最多200字符
     *   }
     * 响应:
     *   {"errcode":0,"errmsg":"ok"}
     * </pre>
     *
     * @param handoverUserid 原添加人（转出方）的 userid
     * @param takeoverUserid 接替人（转入方）的 userid
     * @param externalUserid 待转移客户的 external_userid
     * @param transferSuccessMsg 转接成功后发给客户的通知消息，{@code null}=不传字段（企微发默认消息），
     *                           {@code ""}=传空字符串（抑制通知），最多200字符
     * @return JsonNode {@code {errcode, errmsg}}
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode transferCustomer(String handoverUserid, String takeoverUserid,
                                      String externalUserid, String transferSuccessMsg) {
        String url = BASE_URL + "/externalcontact/transfer_customer?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("handover_userid", handoverUserid);
            bodyMap.put("takeover_userid", takeoverUserid);
            bodyMap.put("external_userid", List.of(externalUserid));
            if (transferSuccessMsg != null) {
                // 企微接口限制 200 字符，防御性截断
                String msg = transferSuccessMsg.length() > 200
                        ? transferSuccessMsg.substring(0, 200) : transferSuccessMsg;
                bodyMap.put("transfer_success_msg", msg);
            }
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            return parseAndCheck(resp, "在职继承");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "在职继承失败: " + e.getMessage(), null);
        }
    }

    /**
     * 查询客户转移结果（第一页）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/transfer_result}
     * <br>
     * 在调用 {@link #transferCustomer} 后，通过此接口查询转移状态。
     * 企微转移是异步的，需要轮询此接口确认是否成功。
     * <pre>
     * 请求:
     *   {
     *     "handover_userid": "zhangsan",
     *     "takeover_userid": "lisi"
     *   }
     * 响应:
     *   {
     *     "errcode": 0,
     *     "errmsg": "ok",
     *     "customer": [
     *       {"external_userid": "wmxxx", "status": 1}
     *       // status: 1=接替完毕 2=等待接替 3=客户拒绝 4=接替成员客户达上限 5=无接替记录
     *     ],
     *     "next_cursor": "NEXT_CURSOR"
     *   }
     * </pre>
     * <p>该接口按 handover/takeover 维度返回 {@code customer} 数组，不按 external_userid
     * 精确定位；调用方需在响应中按 external_userid 过滤目标客户。
     *
     * @param handoverUserid 原添加人（转出方）的 userid
     * @param takeoverUserid 接替人（转入方）的 userid
     * @return JsonNode 包含 {@code customer} 数组和可选的 {@code next_cursor}
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getTransferResult(String handoverUserid, String takeoverUserid) {
        return getTransferResult(handoverUserid, takeoverUserid, null);
    }

    /**
     * 查询在职继承结果（带 cursor 分页）。
     * <p>
     * 企微 API 接受 {@code handover_userid}、{@code takeover_userid} 和可选 {@code cursor}
     * 三个参数，按 handover/takeover 维度分页返回客户数组。
     * </p>
     *
     * @param handoverUserid 原添加人（转出方）的 userid
     * @param takeoverUserid 接替人（转入方）的 userid
     * @param cursor         分页游标，{@code null} 或空字符串表示第一页
     * @return JsonNode 包含 {@code customer} 数组和可选的 {@code next_cursor}
     */
    public JsonNode getTransferResult(String handoverUserid, String takeoverUserid, String cursor) {
        String url = BASE_URL + "/externalcontact/transfer_result?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("handover_userid", handoverUserid);
            bodyMap.put("takeover_userid", takeoverUserid);
            if (cursor != null && !cursor.isEmpty()) {
                bodyMap.put("cursor", cursor);
            }
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            return parseAndCheck(resp, "查询继承结果");
        } catch (WecomApiException e) {
            throw e;
         } catch (Exception e) {
            throw new WecomTransientException(-1,
                "查询继承结果失败: " + e.getMessage(), null);
        }
    }

    // ========================================================================
    //  客户管理
    //  文档: https://developer.work.weixin.qq.com/document/path/92114
    // ========================================================================

    /**
     * 获取客户详细信息。
     * <p>
     * <b>企微接口：</b>{@code GET /cgi-bin/externalcontact/get?external_userid=xxx}
     * <pre>
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "external_contact": {
     *     "external_userid": "wmxxx",
     *     "name": "张三",
     *     "avatar": "https://...",
     *     "type": 1,
     *     "gender": 1,
     *     "corp_name": "某某公司",
     *     ...
     *   },
     *   "follow_info": {
     *     "userid": "zhangsan",
     *     "remark": "客户备注",
     *     "description": "客户描述",
     *     "createtime": 1234567890,
     *     "tags": [...]
     *   }
     * }
     * </pre>
     *
     * @param externalUserid 外部联系人（客户）的 UserID
     * @return JsonNode 包含 {@code external_contact}（客户基本信息）和 {@code follow_info}（跟进信息）
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getExternalContact(String externalUserid) {
        String url = BASE_URL + "/externalcontact/get?access_token=" + getAccessToken()
                     + "&external_userid=" + externalUserid;
        String resp = restTemplate.getForObject(url, String.class);
        return parseAndCheck(resp, "获取客户详情");
    }

    /**
     * 获取指定员工的外部联系人（客户）列表。
     * <p>
     * <b>企微接口：</b>{@code GET /cgi-bin/externalcontact/list?userid=xxx}
     * <pre>
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "external_userid": ["wmxxx", "wmyyy", ...]
     * }
     * </pre>
     * 注意：此接口只返回客户 ID 列表，不包含详细信息。
     * 需要详细信息请结合 {@link #getExternalContact(String)} 逐个获取。
     *
     * @param userid 企业成员（服务人员）的 UserID
     * @return JsonNode 包含 {@code external_userid} 数组
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getExternalContactList(String userid) {
        String url = BASE_URL + "/externalcontact/list?access_token=" + getAccessToken()
                     + "&userid=" + userid;
        String resp = restTemplate.getForObject(url, String.class);
        return parseAndCheck(resp, "获取客户列表");
    }

    /**
     * 获取部门成员列表（递归），用于前端下拉框选择接待员。
     * <p>
     * <b>企微接口：</b>{@code GET /cgi-bin/user/simplelist?department_id=1&fetch_child=1}
     * <pre>
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "userlist": [
     *     {"userid": "zhangsan", "name": "张三"},
     *     {"userid": "lisi", "name": "李四"}
     *   ]
     * }
     * </pre>
     * <b>固定参数：</b>
     * <ul>
     *   <li>department_id=1 — 根部门（企业全部成员）</li>
     *   <li>fetch_child=1 — 递归获取子部门成员</li>
     * </ul>
     *
     * @return JsonNode 包含 {@code userlist} 数组，每项含 {@code userid} 和 {@code name}
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getUserSimplelist() {
        String url = BASE_URL + "/user/simplelist?access_token=" + getAccessToken()
                     + "&department_id=" + rootDepartmentId + "&fetch_child=1";
        String resp = restTemplate.getForObject(url, String.class);
        return parseAndCheck(resp, "获取成员列表");
    }

    /**
     * 获取部门成员详情列表（递归），含 status 字段。
     *
     * <p><b>企微接口：</b>{@code GET /cgi-bin/user/list?department_id=1&fetch_child=1}
     * 与 {@link #getUserSimplelist()} 的区别：此接口返回每个用户的
     * {@code status}（1=已激活 2=禁用 4=未激活 5=已离职）
     * 和 {@code enable}（1=启用 0=禁用），用于主动过滤不可用员工。</p>
     *
     * @return JsonNode 包含 {@code userlist} 数组，每项含 userid、name、status 等字段
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode getUserList() {
        String url = BASE_URL + "/user/list?access_token=" + getAccessToken()
                     + "&department_id=" + rootDepartmentId + "&fetch_child=1";
        String resp = restTemplate.getForObject(url, String.class);
        return parseAndCheck(resp, "获取成员详情列表");
    }

    // ========================================================================
    //  消息推送
    //  文档: https://developer.work.weixin.qq.com/document/path/92123
    // ========================================================================

    /**
     * 向客户发送文本消息（主动推送）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/message/send}
     * <pre>
     * 请求:
     *   {
     *     "sender": "zhangsan",              // 发送人（企业成员 userid）
     *     "external_userid": "wmxxx",        // 客户 external_userid
     *     "msgtype": "text",                 // 消息类型
     *     "text": {"content": "您好，很高兴为您服务"}
     *   }
     * 响应:
     *   {"errcode": 0, "errmsg": "ok"}
     * </pre>
     * <b>限制与说明：</b>
     * <ul>
     *   <li>每个客户每天最多接收 1 条主动推送</li>
     *   <li>客户在 48 小时内主动发消息后，推送额度扩展</li>
     *   <li>文本消息长度不超过 2048 字节</li>
     * </ul>
     *
     * @param sender         发送消息的企业成员 userid
     * @param externalUserid 接收消息的客户 external_userid
     * @param text           消息文本内容
     * @throws WecomApiException 发送失败时抛出（如客户已删除员工、被拉黑等）
     */
    public void sendMessage(String sender, String externalUserid, String text) {
        String url = BASE_URL + "/externalcontact/message/send?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("sender", sender);
            bodyMap.put("external_userid", externalUserid);
            bodyMap.put("msgtype", "text");
            bodyMap.put("text", Map.of("content", text));
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            parseAndCheck(resp, "发送消息");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "发送消息失败: " + e.getMessage(), null);
        }
    }

    /**
     * 向企业成员发送应用消息（主动推送）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/message/send}
     * <pre>
     * 请求:
     *   {
     *     "touser": "zhangsan",         // 接收消息的企业成员 userid
     *     "msgtype": "text",            // 消息类型
     *     "agentid": 1000002,           // 应用 AgentId
     *     "text": {"content": "..."}
     *   }
     * </pre>
     * 用于向内部成员（如区县负责人）推送系统通知，区别于 {@link #sendMessage}
     * 面向外部客户的主动推送。文本内容不超过 2048 字节。
     *
     * @param toUser 接收消息的企业成员 userid
     * @param text   消息文本内容
     * @throws WecomApiException 发送失败时抛出
     */
    public void sendAppMessage(String toUser, String text) {
        sendAppMessageWith(toUser, text, getAccessToken(), config.getAgentId());
    }

    /**
     * 向企业成员发送删除日报应用消息（走独立的 report 自建应用）。
     * <p>
     * 与 {@link #sendAppMessage} 的区别在于使用删除日报专用应用的
     * access_token 与 agentId，避免日报通知与转接对账等共用主应用。
     * </p>
     *
     * @param toUser 接收消息的企业成员 userid
     * @param text   消息文本内容
     * @throws WecomApiException 发送失败时抛出
     */
    public void sendReportMessage(String toUser, String text) {
        sendAppMessageWith(toUser, text, getReportAccessToken(), config.getReportAgentId());
    }

    private void sendAppMessageWith(String toUser, String text, String accessToken, Integer agentId) {
        String url = BASE_URL + "/message/send?access_token=" + accessToken;
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("touser", toUser);
            bodyMap.put("msgtype", "text");
            bodyMap.put("agentid", agentId);
            bodyMap.put("text", Map.of("content", text));
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            parseAndCheck(resp, "发送应用消息");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "发送应用消息失败: " + e.getMessage(), null);
        }
    }

    /**
     * 向客户发送文本卡片消息（可点击跳转）。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/message/send}
     * <pre>
     * 请求:
     *   {
     *     "sender": "zhangsan",
     *     "external_userid": "wmxxx",
     *     "msgtype": "textcard",
     *     "textcard": {
     *       "title": "领奖通知",
     *       "description": "&lt;div class=\"normal\"&gt;恭喜中奖&lt;/div&gt;",
     *       "url": "https://work.weixin.qq.com",
     *       "btntxt": "更多"
     *     }
     *   }
     * </pre>
     * <b>注意：</b>description 支持简单 HTML 标签和 class（gray/normal/highlight），
     * 用于控制文字颜色和大小。
     *
     * @param sender         发送消息的企业成员 userid
     * @param externalUserid 接收消息的客户 external_userid
     * @param title          卡片标题（不超过 128 字符）
     * @param description    卡片描述（支持 HTML，不超过 512 字符）
     * @param url            点击卡片跳转的 URL
     * @param btnText        按钮文字（可选，如"去填写"）
     * @throws WecomApiException 发送失败时抛出
     */
    public void sendTextCard(String sender, String externalUserid,
                             String title, String description, String url, String btnText) {
        String apiUrl = BASE_URL + "/externalcontact/message/send?access_token=" + getAccessToken();
        try {
            Map<String, Object> card = new java.util.LinkedHashMap<>();
            card.put("title", title);
            card.put("description", description);
            card.put("url", url);
            if (btnText != null && !btnText.isEmpty()) {
                card.put("btntxt", btnText);
            }
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("sender", sender);
            bodyMap.put("external_userid", externalUserid);
            bodyMap.put("msgtype", "textcard");
            bodyMap.put("textcard", card);
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(apiUrl, body);
            parseAndCheck(resp, "发送卡片消息");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "发送卡片消息失败: " + e.getMessage(), null);
        }
    }

    /**
     * 发送欢迎语给新添加的客户。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/externalcontact/send_welcome_msg}
     * <pre>
     * 请求:
     *   {
     *     "welcome_code": "CODE_FROM_CALLBACK",
     *     "text": {"content": "您好，欢迎添加"},
     *     "attachments": [
     *       {"msgtype": "link", "link": {"title": "表单", "url": "...", ...}}
     *     ]
     *   }
     * </pre>
     * <p><b>与 sendMessage 的区别：</b>
     * <ul>
     *   <li>send_welcome_msg 使用回调返回的 welcome_code，不受每日推送次数限制</li>
     *   <li>welcome_code 仅在 add_external_contact 回调后约 20 秒内有效</li>
     *   <li>一个 welcome_code 只能使用一次</li>
     * </ul>
     *
     * @param welcomeCode 回调 XML 中的 WelcomeCode 字段值
     * @param text        欢迎语文案
     * @param attachments 可选附件（文本卡片等），可为 null
     * @throws WecomApiException 发送失败时抛出（如 welcome_code 已过期、已使用等）
     */
    public void sendWelcomeMsg(String welcomeCode, String text,
                               List<Map<String, Object>> attachments) {
        String url = BASE_URL + "/externalcontact/send_welcome_msg?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("welcome_code", welcomeCode);
            bodyMap.put("text", Map.of("content", text));
            if (attachments != null && !attachments.isEmpty()) {
                bodyMap.put("attachments", attachments);
            }
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            parseAndCheck(resp, "发送欢迎语");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "发送欢迎语失败: " + e.getMessage(), null);
        }
    }

    /**
     * 修改客户备注。
     * POST /cgi-bin/externalcontact/remark
     */
    public void updateRemark(String userId, String externalUserid, String remark) {
        String url = BASE_URL + "/externalcontact/remark?access_token=" + getAccessToken();
        try {
            Map<String, Object> bodyMap = new java.util.LinkedHashMap<>();
            bodyMap.put("userid", userId);
            bodyMap.put("external_userid", externalUserid);
            bodyMap.put("remark", remark != null ? remark : "");
            String body = objectMapper.writeValueAsString(bodyMap);
            String resp = postForJson(url, body);
            parseAndCheck(resp, "修改备注");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "修改备注失败: " + e.getMessage(), null);
        }
    }

    // ========================================================================
    //  素材上传
    //  文档: https://developer.work.weixin.qq.com/document/path/90253
    // ========================================================================

    /**
     * 上传图片素材，返回企微 {@code media_id}。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/media/upload?access_token=...&type=image}
     * <p>以 {@code multipart/form-data} 形式提交，表单字段名为 {@code media}。
     * 上传成功后返回的 media_id 可在欢迎语等消息附件中引用，有效期 3 天。
     *
     * @param bytes    图片字节内容
     * @param filename 文件名（含扩展名，如 {@code cover.jpg}）
     * @return 企微返回的 media_id 字符串
     * @throws WecomApiException 上传失败时抛出；非零 errcode 按现有规则分类
     */
    public String uploadMediaImage(byte[] bytes, String filename) {
        String url = BASE_URL + "/media/upload?access_token=" + getAccessToken() + "&type=image";
        try {
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("media", new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            });
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            HttpEntity<MultiValueMap<String, Object>> entity = new HttpEntity<>(body, headers);
            String resp = restTemplate.postForObject(url, entity, String.class);
            JsonNode node = parseAndCheck(resp, "上传图片素材");
            return node.get("media_id").asText();
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "上传图片素材失败: " + e.getMessage(), null);
        }
    }

    /**
     * 上传视频临时素材到企微。
     * <p>
     * <b>企微接口：</b>{@code POST /cgi-bin/media/upload?access_token=...&type=video}
     * <p>以 {@code multipart/form-data} 形式提交，表单字段名为 {@code media}。
     * 上传成功后返回的 media_id 可在欢迎语等消息附件中引用，有效期 3 天。
     *
     * @param bytes    视频字节内容
     * @param filename 文件名（含扩展名，如 {@code intro.mp4}）
     * @return 企微返回的 media_id 字符串
     * @throws WecomApiException 上传失败时抛出；非零 errcode 按现有规则分类
     */
    public String uploadMediaVideo(byte[] bytes, String filename) {
        String url = BASE_URL + "/media/upload?access_token=" + getAccessToken() + "&type=video";
        try {
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("media", new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            });
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            HttpEntity<MultiValueMap<String, Object>> entity = new HttpEntity<>(body, headers);
            String resp = restTemplate.postForObject(url, entity, String.class);
            JsonNode node = parseAndCheck(resp, "上传视频素材");
            return node.get("media_id").asText();
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "上传视频素材失败: " + e.getMessage(), null);
        }
    }

    // ========================================================================
    //  内部工具方法
    // ========================================================================

    /**
     * POST JSON 字符串到企微 API，强制使用 {@code application/json;charset=UTF-8} 内容类型。
     * <p>解决 {@link RestTemplate} 默认使用 {@code text/plain} 发送 String 正文
     * 导致中文标签名在企微侧显示为乱码的问题。</p>
     */
    private String postForJson(String url, String jsonBody) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("application", "json", StandardCharsets.UTF_8));
        HttpEntity<String> entity = new HttpEntity<>(jsonBody, headers);
        return restTemplate.postForObject(url, entity, String.class);
    }

    /**
     * 解析企微 API 响应并校验错误码，非零 errcode 抛出对应的异常子类。
     * <p>
     * 响应被解析为 {@link JsonNode} 后，检查 {@code errcode} 字段：
     * <ul>
     *   <li>{@code errcode == 0} — 视为成功，返回节点</li>
     *   <li>{@code errcode != 0} — 通过 {@link #throwWecomException(int, String, String)}
     *       抛出对应的 {@link WecomApiException} 子类</li>
     *   <li>JSON 解析失败 — 抛出 {@link WecomTransientException}</li>
     * </ul>
     * <p>
     * 调用方无需再手动检查 errcode，返回的 JsonNode 保证 errcode=0。
     *
     * @param resp   企微返回的原始 JSON 字符串
     * @param action 当前操作名称（仅用于日志，如 "创建活码"、"打标签"）
     * @return 解析后的 JsonNode 对象（保证 errcode=0）
     * @throws WecomApiException 及其子类：errcode != 0 或 JSON 解析失败
     */
    private JsonNode parseAndCheck(String resp, String action) {
        try {
            JsonNode node = objectMapper.readTree(resp);
            int code = node.has("errcode") ? node.get("errcode").asInt() : 0;
            if (code != 0) {
                String errmsg = node.has("errmsg") ? node.get("errmsg").asText() : "未知错误";
                log.error("{} 失败: errcode={} errmsg={}", action, code, errmsg);
                throwWecomException(code, errmsg, resp);
            }
            return node;
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("{} 解析响应异常: {}", action, resp, e);
            throw new WecomTransientException(-1,
                action + " 响应解析失败: " + e.getMessage(), resp);
        }
    }

    /**
     * 根据企微 errcode 抛出对应的异常子类。
     *
     * <p>分类规则：
     * <ul>
     *   <li>42001（token 过期）、40014（access_token 不合法）→ {@link WecomTokenExpiredException}</li>
     *   <li>45009（频率限制）→ {@link WecomRateLimitException}</li>
     *   <li>45035（操作冲突）、41096（欢迎语分发中）、-1（网络/解析异常）、50000–59999（服务端错误）→ {@link WecomTransientException}</li>
     *   <li>其他（如 40205 票据过期、40003、60011 等）→ {@link WecomPermanentException}</li>
     * </ul>
     *
     * @param errcode 企微 API 返回的错误码
     * @param errmsg  企微 API 返回的错误信息
     * @param body    原始响应体
     */
    private void throwWecomException(int errcode, String errmsg, String body) {
        if (errcode == 42001 || errcode == 40014) {
            throw new WecomTokenExpiredException(errcode, errmsg, body);
        }
        if (errcode == 45009) {
            throw new WecomRateLimitException(errcode, errmsg, body, 60);
        }
        if (errcode == 45035 || errcode == 41096 || errcode == -1 || (errcode >= 50000 && errcode < 60000)) {
            throw new WecomTransientException(errcode, errmsg, body);
        }
        // 40205（票据过期）归 Permanent 而非 Transient 是有意的：
        // 它虽可经员工重新登录恢复，但需落库 api_failed 由 retryFailedTransfers 周期重试，
        // 归 Permanent 可避免被 initiate() 的 transient 重抛条件捕获而 rethrow 到 Stream。
        throw new WecomPermanentException(errcode, errmsg, body);
    }

    // ========================================================================
    //  网页授权 (OAuth)
    //  文档: https://developer.work.weixin.qq.com/document/path/91023
    // ========================================================================

    /**
     * 通过 OAuth code 获取企微用户身份。
     * <p>
     * <b>企微接口：</b>{@code GET /cgi-bin/user/getuserinfo?access_token=TOKEN&code=CODE}
     * <pre>
     * 响应示例:
     * {
     *   "errcode": 0,
     *   "errmsg": "ok",
     *   "UserId": "zhangsan",
     *   "DeviceId": "xxx"
     * }
     * </pre>
     * <p>注意：企微返回字段首字母大写 {@code UserId}（与通讯录 API 的 {@code userid} 不同）。</p>
     *
     * @param code OAuth 授权临时 code（有效期 5 分钟，仅可使用一次）
     * @return JsonNode 含 errcode + UserId
     * @throws WecomApiException 接口调用失败时抛出
     */
    public JsonNode getUserInfo(String code) {
        String token = getAccessToken();
        String url = BASE_URL + "/user/getuserinfo?access_token=" + token + "&code=" + code;
        try {
            String resp = restTemplate.getForObject(url, String.class);
            return parseAndCheck(resp, "获取用户信息");
        } catch (WecomApiException e) {
            throw e;
        } catch (Exception e) {
            throw new WecomTransientException(-1,
                "getuserinfo 请求异常: " + e.getMessage(), null);
        }
    }

    /**
     * 构造企微网页授权 URL。
     * <p>
     * 文档: https://developer.work.weixin.qq.com/document/path/91022
     * <p>静默授权（snsapi_base）：不弹窗，仅获取 userid，用于企业内部应用。</p>
     *
     * @param redirectUri 回调地址（需已在企微应用设置的可信域名下）
     * @param state       自定义参数（如防 CSRF token），回调时原样返回
     * @return 完整授权 URL
     */
    public String buildOAuthUrl(String redirectUri, String state) {
        return "https://open.weixin.qq.com/connect/oauth2/authorize"
            + "?appid=" + config.getCorpId()
            + "&redirect_uri=" + java.net.URLEncoder.encode(redirectUri, java.nio.charset.StandardCharsets.UTF_8)
            + "&response_type=code"
            + "&scope=snsapi_base"
            + "&state=" + state
            + "#wechat_redirect";
    }

    /**
     * 获取企微部门列表。
     *
     * <p><b>企微接口：</b>{@code GET /cgi-bin/department/list}
     *
     * @param parentId 父部门 ID，传 null 表示获取全部部门
     * @return 企微 API 响应 JSON，包含 department 数组
     * @throws WecomApiException API 调用失败时抛出
     */
    public JsonNode listDepartments(Long parentId) throws WecomApiException {
        String accessToken = getAccessToken();
        StringBuilder url = new StringBuilder(
            "https://qyapi.weixin.qq.com/cgi-bin/department/list?access_token=" + accessToken);
        if (parentId != null) {
            url.append("&id=").append(parentId);
        }
        String resp = restTemplate.getForObject(url.toString(), String.class);
        return parseAndCheck(resp, "获取部门列表");
    }
}
