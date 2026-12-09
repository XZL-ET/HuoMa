package com.bookstore.qrcode.integration;

import com.bookstore.qrcode.entity.*;
import com.bookstore.qrcode.repository.*;
import com.bookstore.qrcode.wecom.WecomApiClient;
import com.bookstore.qrcode.wecom.WecomTransientException;
import com.bookstore.qrcode.worker.OutboundMsgWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证 {@link OutboundMsgWorker} 接入「地区欢迎语覆盖 + 小程序卡」后的发送行为。
 *
 * <p>通过反射调用私有方法 {@code processEvent()} 直接验证消息发送逻辑，
 * 使用 {@link WecomApiMockConfig} 替换企微 API，无需启动异步 Worker 线程。</p>
 *
 * <h3>覆盖场景</h3>
 * <ul>
 *   <li>命中启用配置 → 覆盖文案 + 表单卡后再追加小程序卡</li>
 *   <li>配置未启用 / 区县未配置 → 沿用原继承文案，仅表单卡</li>
 *   <li>配置缺 appid / 素材过期 → 降级为仅表单卡</li>
 *   <li>带卡发送失败 → 去卡重试一次，成功则不走 sendMessage</li>
 *   <li>事件无 qr_code_id → 系统默认文案，attachments=null</li>
 * </ul>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@Import(WecomApiMockConfig.class)
@DisplayName("地区欢迎语 + 小程序卡发送")
class RegionWelcomeSendingTest extends BaseIntegrationTest {

    @Autowired private OutboundMsgWorker outboundWorker;
    @Autowired private WecomApiClient wecomApi;           // Mockito mock

    @Autowired private QrCodeRepository qrCodeRepo;
    @Autowired private RegionWelcomeConfigRepository regionRepo;
    @Autowired private RegionWelcomeConfigSchoolRepository regionSchoolRepo;
    @Autowired private FormTemplateRepository formTemplateRepo;
    @Autowired private QrCodeGroupRepository groupRepo;
    @Autowired private CustomerRepository customerRepo;
    @Autowired private ObjectMapper objectMapper;

    private Method processEventMethod;
    private int schoolIdSeq;

    @BeforeEach
    void setUp() throws Exception {
        processEventMethod = OutboundMsgWorker.class
            .getDeclaredMethod("processEvent", String.class);
        processEventMethod.setAccessible(true);

        schoolIdSeq = 0;

        // region 配置先清（含学校子表），随后清活码及其它关联表，保证测试隔离
        regionSchoolRepo.deleteAll();
        regionRepo.deleteAll();
        qrCodeRepo.deleteAll();
        formTemplateRepo.deleteAll();
        groupRepo.deleteAll();
        customerRepo.deleteAll();

        // 重置共享 mock 并恢复基础 stub，再固定老师名，避免测试间串扰
        reset(wecomApi);
        WecomApiMockConfig.reapplyBaseStubs(wecomApi);
        when(wecomApi.getUserSimplelist()).thenReturn(objectMapper.readTree(
            "{\"errcode\":0,\"errmsg\":\"ok\"," +
            "\"userlist\":[{\"userid\":\"u1\",\"name\":\"张三\",\"department\":[1]}]}"));
    }

    // ═══════════════════════════════════════════════════════════════
    // 命中地区配置
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("命中配置 → 覆盖文案，表单卡后追加小程序卡")
    void overridesTextAndAppendsMiniProgramAfterForm() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("您好 XX学校的张三老师"), captor.capture());
        List<Map<String, Object>> attachments = captor.getValue();
        assertEquals(2, attachments.size());
        assertEquals("link", attachments.get(0).get("msgtype"));
        assertEquals("miniprogram", attachments.get(1).get("msgtype"));
        Map<?, ?> mp = (Map<?, ?>) attachments.get(1).get("miniprogram");
        assertEquals("wx-test", mp.get("appid"));
        assertEquals("MEDIA1", mp.get("pic_media_id"));
        verify(wecomApi, never()).sendMessage(anyString(), anyString(), anyString());
    }

    // ═══════════════════════════════════════════════════════════════
    // 未覆盖 / 卡片不可用 → 仅表单卡
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("配置未启用 → 原继承文案，仅表单卡")
    void disabledConfigUsesOriginalTextAndNoCard() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().enabled(false).build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("原继承欢迎语"), captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals("link", captor.getValue().get(0).get("msgtype"));
    }

    @Test
    @DisplayName("区县未配置 → 原继承文案，仅表单卡")
    void unconfiguredRegionUsesOriginalTextAndNoCard() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        // 不保存任何地区配置

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("原继承欢迎语"), captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals("link", captor.getValue().get(0).get("msgtype"));
    }

    @Test
    @DisplayName("配置缺 appid → 文案仍覆盖，但只有表单卡")
    void configMissingAppidSendsOnlyLink() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().mpAppid(null).build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("您好 XX学校的张三老师"), captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals("link", captor.getValue().get(0).get("msgtype"));
    }

    @Test
    @DisplayName("素材超过有效期 → 文案仍覆盖，但只有表单卡")
    void expiredMediaSendsOnlyLink() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().mpMediaUploadedAt(LocalDateTime.now().minusDays(4)).build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("您好 XX学校的张三老师"), captor.capture());
        assertEquals(1, captor.getValue().size());
        assertEquals("link", captor.getValue().get(0).get("msgtype"));
    }

    // ═══════════════════════════════════════════════════════════════
    // 带卡失败重试 / 无活码
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("带卡发送失败 → 去卡重试一次，第二次仅表单卡，不走 sendMessage")
    void retriesOnceWithoutCardWhenFirstSendFails() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().build());

        doThrow(new WecomTransientException(-1, "boom", null)).doNothing()
            .when(wecomApi).sendWelcomeMsg(any(), any(), any());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi, times(2)).sendWelcomeMsg(any(), any(), captor.capture());
        // captor.getValue() = 最后一次调用（去卡重试）的附件
        List<Map<String, Object>> retryAttachments = captor.getValue();
        assertEquals(1, retryAttachments.size());
        assertEquals("link", retryAttachments.get(0).get("msgtype"));
        verify(wecomApi, never()).sendMessage(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("事件无 qr_code_id → 系统默认文案，attachments=null，无小程序卡")
    void noQrCodeUsesSystemDefaultWithNullAttachments() throws Exception {
        String event = buildEventJson("wm-ext-007", "u1", null, null, "wc");

        processEventMethod.invoke(outboundWorker, event);

        // 系统默认：{{school_name}}家长您好～欢迎加入XX书店家校服务！ 无活码时 school_name 替换为空
        verify(wecomApi).sendWelcomeMsg(
            eq("wc"), eq("家长您好～欢迎加入XX书店家校服务！"), isNull());
        verify(wecomApi, never()).sendMessage(anyString(), anyString(), anyString());
        verify(wecomApi, never()).sendTextCard(anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString());
    }

    // ═══════════════════════════════════════════════════════════════
    // 视频附件
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("配了视频 → 表单卡、小程序卡之后追加视频，顺序正确")
    void appendsVideoAfterCards() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig()
            .videoMediaId("V1").videoMediaUploadedAt(LocalDateTime.now().minusHours(1)).build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), any(), captor.capture());
        List<Map<String, Object>> a = captor.getValue();
        assertEquals(3, a.size());
        assertEquals("link", a.get(0).get("msgtype"));
        assertEquals("miniprogram", a.get(1).get("msgtype"));
        assertEquals("video", a.get(2).get("msgtype"));
        assertEquals("V1", ((Map<?, ?>) a.get(2).get("video")).get("media_id"));
    }

    @Test
    @DisplayName("视频素材过期 → 不发视频，仍发文本与卡片")
    void expiredVideoDropped() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig()
            .videoMediaId("V1").videoMediaUploadedAt(LocalDateTime.now().minusDays(4)).build());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), any(), captor.capture());
        List<Map<String, Object>> a = captor.getValue();
        assertEquals(2, a.size());
        assertEquals("link", a.get(0).get("msgtype"));
        assertEquals("miniprogram", a.get(1).get("msgtype"));
    }

    @Test
    @DisplayName("带视频发送失败 → 先丢视频重试成功，第二次保持表单卡+小程序卡")
    void retryDropsVideoFirst() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig()
            .videoMediaId("V1").videoMediaUploadedAt(LocalDateTime.now().minusHours(1)).build());
        doThrow(new WecomTransientException(-1, "boom", null)).doNothing()
            .when(wecomApi).sendWelcomeMsg(any(), any(), any());

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(wecomApi, times(2)).sendWelcomeMsg(any(), any(), captor.capture());
        List<Map<String, Object>> retry = captor.getValue();
        assertEquals(2, retry.size());
        assertEquals("link", retry.get(0).get("msgtype"));
        assertEquals("miniprogram", retry.get(1).get("msgtype"));
        verify(wecomApi, never()).sendMessage(anyString(), anyString(), anyString());
    }

    // ═══════════════════════════════════════════════════════════════
    // 学校作用域优先
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("学校专属配置覆盖区县通用文案与卡")
    void schoolRowOverridesDistrict() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());           // schoolId=SCH-RW-1
        regionRepo.save(cardConfig().welcomeText("区县文案").build());   // 区县通用
        RegionWelcomeConfig school = regionRepo.save(cardConfig().welcomeText("学校文案").build());
        linkSchool(school, qr.getSchoolId(), "XX学校");

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String,Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("学校文案"), cap.capture());
        assertEquals(2, cap.getValue().size()); // 表单卡 + 学校小程序卡
    }

    @Test
    @DisplayName("学校配置无卡 → 即使区县通用有卡也不发卡")
    void schoolWithoutCardSuppressesDistrictCard() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().build());                      // 区县通用：有卡
        RegionWelcomeConfig school = regionRepo.save(RegionWelcomeConfig.builder()
            .regionCity("佛山市").regionDistrict("禅城区")
            .welcomeText("学校文案").enabled(true).build());         // 学校：无卡
        linkSchool(school, qr.getSchoolId(), "XX学校");

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String,Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("学校文案"), cap.capture());
        assertEquals(1, cap.getValue().size());
        assertEquals("link", cap.getValue().get(0).get("msgtype"));
    }

    @Test
    @DisplayName("学校配置文案留空 → 用区县文案，学校卡生效")
    void schoolBlankTextInheritsDistrictText() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr = seedQrCode("原继承欢迎语", tpl.getId());
        regionRepo.save(cardConfig().mpAppid(null).mpPicMediaId(null)
            .mpMediaUploadedAt(null).welcomeText("区县文案").build());
        RegionWelcomeConfig school = regionRepo.save(cardConfig().welcomeText(null).build());
        linkSchool(school, qr.getSchoolId(), "XX学校");

        processEventMethod.invoke(outboundWorker, eventWithQrAndWelcomeCode(qr.getId(), "wc"));

        ArgumentCaptor<List<Map<String,Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(wecomApi).sendWelcomeMsg(eq("wc"), eq("区县文案"), cap.capture());
        assertEquals(2, cap.getValue().size());
    }

    @Test
    @DisplayName("一条配置挂多校 → 任一所命中同一配置")
    void oneConfigLinkedToMultipleSchools() throws Exception {
        FormTemplate tpl = seedFormTemplate();
        QrCode qr1 = seedQrCode("原1", tpl.getId());
        QrCode qr2 = seedQrCode("原2", tpl.getId());
        RegionWelcomeConfig shared = regionRepo.save(cardConfig().welcomeText("多校文案").build());
        linkSchool(shared, qr1.getSchoolId(), "XX学校1");
        linkSchool(shared, qr2.getSchoolId(), "XX学校2");

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-m1", "u1", qr1.getId(), "101", "wc"));
        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-m2", "u1", qr2.getId(), "102", "wc"));

        ArgumentCaptor<List<Map<String,Object>>> cap = ArgumentCaptor.forClass(List.class);
        verify(wecomApi, times(2)).sendWelcomeMsg(eq("wc"), eq("多校文案"), cap.capture());
        for (List<Map<String,Object>> attachments : cap.getAllValues()) {
            assertEquals(2, attachments.size());
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 种子数据 & 事件构造
    // ═══════════════════════════════════════════════════════════════

    private FormTemplate seedFormTemplate() {
        return formTemplateRepo.save(FormTemplate.builder()
            .name("地区表单模板")
            .fields("[{\"name\":\"grade\"}]")
            .tagMapping("{}")
            .build());
    }

    /** 创建佛山市禅城区活码，可显式绑定欢迎语与表单模板。 */
    private QrCode seedQrCode(String welcomeText, Long formTemplateId) {
        return qrCodeRepo.save(QrCode.builder()
            .schoolName("XX学校").schoolId("SCH-RW-" + (++schoolIdSeq))
            .regionCity("佛山市").regionDistrict("禅城区")
            .welcomeText(welcomeText)
            .formTemplateId(formTemplateId)
            .status(QrCode.QrCodeStatus.active)
            .rotateMode(QrCode.RotateMode.auto)
            .createMode(QrCode.CreateMode.manual)
            .scene(Scene.daily_push)
            .build());
    }

    /** 佛山市禅城区的一份「完整可用」小程序卡配置，各用例按需改字段。 */
    private RegionWelcomeConfig.RegionWelcomeConfigBuilder cardConfig() {
        return RegionWelcomeConfig.builder()
            .regionCity("佛山市").regionDistrict("禅城区")
            .welcomeText("您好 {{school_name}}的{{teacher_name}}老师")
            .mpAppid("wx-test")
            .mpPage("pages/index/index")
            .mpTitle("卡片")
            .mpPicMediaId("MEDIA1")
            .mpMediaUploadedAt(LocalDateTime.now().minusHours(1))
            .enabled(true);
    }

    /** 把某条配置挂到指定学校（子表一行）。 */
    private void linkSchool(RegionWelcomeConfig cfg, String schoolId, String schoolName) {
        regionSchoolRepo.save(RegionWelcomeConfigSchool.builder()
            .configId(cfg.getId()).schoolId(schoolId).schoolName(schoolName).build());
    }

    private String eventWithQrAndWelcomeCode(Long qrCodeId, String welcomeCode) throws Exception {
        return buildEventJson("wm-ext-001", "u1", qrCodeId, "100", welcomeCode);
    }

    /**
     * 构造 OutboundMsgWorker 消费的事件 JSON（与 OutboundMsgSendingTest 同形）。
     */
    private String buildEventJson(String externalUserId, String userid,
                                   Long qrCodeId, String customerId,
                                   String welcomeCode) throws Exception {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "welcome_and_form");
        event.put("external_userid", externalUserId);
        event.put("userid", userid);
        event.put("state", "dummy-state");
        if (qrCodeId != null) event.put("qr_code_id", qrCodeId.toString());
        if (customerId != null) event.put("customer_id", customerId);
        if (welcomeCode != null) event.put("welcome_code", welcomeCode);
        return objectMapper.writeValueAsString(event);
    }
}
