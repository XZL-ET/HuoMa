package com.bookstore.qrcode.integration;

import com.bookstore.qrcode.entity.*;
import com.bookstore.qrcode.repository.CustomerRepository;
import com.bookstore.qrcode.repository.*;
import com.bookstore.qrcode.wecom.WecomApiClient;
import com.bookstore.qrcode.worker.OutboundMsgWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证 OutboundMsgWorker 发送欢迎语 + 收集表单链接到客户的完整链路。
 *
 * <p>使用 {@link WecomApiMockConfig} 替换企微 API，
 * 通过反射调用私有方法 {@code processEvent()} 直接验证消息发送逻辑，
 * 无需启动异步 Worker 线程。</p>
 *
 * <h3>覆盖场景</h3>
 * <ul>
 *   <li>有 welcome_code → send_welcome_msg 优先</li>
 *   <li>无 welcome_code → sendMessage 降级</li>
 *   <li>活码绑定 form_template → 300ms 后发送 textcard 表单链接</li>
 *   <li>活码未绑定 form_template → 只发欢迎语，不发表单</li>
 *   <li>欢迎语模板替换 {{school_name}}、{{teacher_name}}</li>
 *   <li>继承链：活码 welcome → 分组 default → 系统 default</li>
 * </ul>
 *
 * @author Bookstore Dev
 * @since 2026-06-25
 */
@Import(WecomApiMockConfig.class)
@DisplayName("OutboundMsgWorker 欢迎语 + 表单发送")
class OutboundMsgSendingTest extends BaseIntegrationTest {

    @Autowired private OutboundMsgWorker outboundWorker;
    @Autowired private WecomApiClient wecomApi;           // Mockito mock

    @Autowired private QrCodeRepository qrCodeRepo;
    @Autowired private FormTemplateRepository formTemplateRepo;
    @Autowired private QrCodeGroupRepository groupRepo;
    @Autowired private CustomerRepository customerRepo;
    @Autowired private DocRegionConfigRepository docRegionRepo;
    @Autowired private RegionWelcomeConfigRepository regionWelcomeRepo;
    @Autowired private ObjectMapper objectMapper;

    private Method processEventMethod;

    @BeforeEach
    void setUp() throws Exception {
        processEventMethod = OutboundMsgWorker.class
            .getDeclaredMethod("processEvent", String.class);
        processEventMethod.setAccessible(true);

        qrCodeRepo.deleteAll();
        formTemplateRepo.deleteAll();
        groupRepo.deleteAll();
        customerRepo.deleteAll();
        docRegionRepo.deleteAll();
        regionWelcomeRepo.deleteAll();

        // 重置 mock 调用记录（WecomApiMockConfig 是单例 mock，跨测试共享）
        reset(wecomApi);
        // 重新应用 WecomApiMockConfig 的基础 stubs
        WecomApiMockConfig.reapplyBaseStubs(wecomApi);
    }

    // ═══════════════════════════════════════════════════════════════
    // 欢迎语发送
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("有 welcome_code + 表单模板 → 合集 send_welcome_msg(带附件)")
    void shouldSendWelcomeAndFormInOneCallWhenCodePresent() throws Exception {
        FormTemplate tpl = formTemplateRepo.save(FormTemplate.builder()
            .name("通用收集表单").fields("[{\"name\":\"grade\"}]")
            .tagMapping("{\"grade\":\"tag\"}").build());

        QrCode qr = createQrCode("测试学校", "SCH-001", null, tpl.getId());
        String event = buildEventJson("wm-ext-001", "agent1", qr.getId(),
            "100", "welcome_code_abc123");

        processEventMethod.invoke(outboundWorker, event);

        // 欢迎语 + 表单链接合集在 send_welcome_msg 的 attachments 里
        verify(wecomApi, times(1)).sendWelcomeMsg(
            eq("welcome_code_abc123"),
            contains("家长您好"),
            argThat(attachments -> attachments != null && attachments.size() == 1
                && "link".equals(attachments.get(0).get("msgtype")))
        );
        // 绝不走 sendTextCard（48002 api forbidden）
        verify(wecomApi, never()).sendTextCard(anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString());
        verify(wecomApi, never()).sendMessage(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("卡片图片 picurl 拼接公网域名（相对路径 → 绝对 URL）")
    void shouldPrefixCardPicUrlWithBaseUrl() throws Exception {
        FormTemplate tpl = formTemplateRepo.save(FormTemplate.builder()
            .name("带卡片图片的表单").fields("[{\"name\":\"grade\"}]")
            .tagMapping("{}").cardPicUrl("/uploads/card-pics/abc123.png").build());

        QrCode qr = createQrCode("测试学校", "SCH-008", null, tpl.getId());
        String event = buildEventJson("wm-ext-008", "agent1", qr.getId(), "107",
            "welcome_code_pic");

        processEventMethod.invoke(outboundWorker, event);

        verify(wecomApi, times(1)).sendWelcomeMsg(
            eq("welcome_code_pic"),
            contains("家长您好"),
            argThat(attachments -> {
                Map<?, ?> link = (Map<?, ?>) attachments.get(0).get("link");
                String picurl = (String) link.get("picurl");
                return picurl.startsWith("http") && picurl.endsWith("/uploads/card-pics/abc123.png");
            })
        );
    }

    @Test
    @DisplayName("无 welcome_code → sendMessage 降级")
    void shouldFallbackToSendMessageWhenNoCode() throws Exception {
        QrCode qr = createQrCode("测试学校", "SCH-002", null, null);
        String event = buildEventJson("wm-ext-002", "agent1", qr.getId(), "101", null);

        processEventMethod.invoke(outboundWorker, event);

        verify(wecomApi, times(1)).sendMessage(
            eq("agent1"),
            eq("wm-ext-002"),
            contains("家长您好")
        );
        verify(wecomApi, never()).sendWelcomeMsg(anyString(), anyString(), any());
    }

    // ═══════════════════════════════════════════════════════════════
    // 表单卡片发送
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("活码绑定 form_template → 300ms 后发送 textcard")
    void shouldSendFormCardWhenTemplateBound() throws Exception {
        // 创建表单模板
        FormTemplate tpl = formTemplateRepo.save(FormTemplate.builder()
            .name("通用收集表单").fields("[{\"name\":\"grade\"}]")
            .tagMapping("{\"grade\":\"tag\"}").build());

        // 创建活码并绑定模板
        QrCode qr = createQrCode("有表单的学校", "SCH-003", "欢迎！", tpl.getId());
        String event = buildEventJson("wm-ext-003", "agent1", qr.getId(), "102", null);

        processEventMethod.invoke(outboundWorker, event);

        // 验证欢迎语内容
        verify(wecomApi, times(1)).sendMessage(
            eq("agent1"), eq("wm-ext-003"), eq("欢迎！"));

        // 验证表单卡片 — 链接包含 qrCodeId 和 customerId
        verify(wecomApi, times(1)).sendTextCard(
            eq("agent1"),
            eq("wm-ext-003"),
            eq("📋 请填写孩子信息"),          // title
            anyString(),                       // description
            contains("/form/" + qr.getId()),   // url 含表单路径
            eq("去填写")                       // btnText
        );
    }

    @Test
    @DisplayName("活码未绑定 form_template → 只发欢迎语，不发表单")
    void shouldNotSendFormCardWhenNoTemplate() throws Exception {
        QrCode qr = createQrCode("无表单的学校", "SCH-004", null, null);
        String event = buildEventJson("wm-ext-004", "agent1", qr.getId(), "103", null);

        processEventMethod.invoke(outboundWorker, event);

        verify(wecomApi, times(1)).sendMessage(anyString(), anyString(), anyString());
        verify(wecomApi, never()).sendTextCard(anyString(), anyString(),
            anyString(), anyString(), anyString(), anyString());
    }

    // ═══════════════════════════════════════════════════════════════
    // 模板变量替换
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("欢迎语模板替换 {{school_name}}")
    void shouldReplaceSchoolNameTemplate() throws Exception {
        QrCode qr = createQrCode("兰州市第一小学", "SCH-005",
            "{{school_name}}家长您好！", null);
        String event = buildEventJson("wm-ext-005", "agent1", qr.getId(), "104", null);

        processEventMethod.invoke(outboundWorker, event);

        verify(wecomApi, times(1)).sendMessage(
            eq("agent1"), eq("wm-ext-005"),
            eq("兰州市第一小学家长您好！"));
    }

    // ═══════════════════════════════════════════════════════════════
    // 继承链
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("活码无欢迎语 → 继承分组默认 → 继承系统默认")
    void shouldInheritWelcomeFromGroupThenSystem() throws Exception {
        // 分组设默认欢迎语
        QrCodeGroup group = groupRepo.save(QrCodeGroup.builder()
            .name("兰州联盟").regionDistrict("城关区")
            .defaultWelcomeText("联盟统一欢迎语").build());

        // 活码不设欢迎语，只关联分组
        QrCode qr = qrCodeRepo.save(QrCode.builder()
            .schoolName("联盟成员校").schoolId("SCH-006")
            .regionCity("兰州市").regionDistrict("城关区")
            .groupId(group.getId())            // ← 关联分组
            .welcomeText(null)                 // ← 不设欢迎语
            .status(QrCode.QrCodeStatus.active)
            .rotateMode(QrCode.RotateMode.auto)
            .createMode(QrCode.CreateMode.manual)
            .scene(Scene.daily_push)
            .build());

        String event = buildEventJson("wm-ext-006", "agent1", qr.getId(), "105", null);

        processEventMethod.invoke(outboundWorker, event);

        verify(wecomApi, times(1)).sendMessage(
            eq("agent1"), eq("wm-ext-006"),
            eq("联盟统一欢迎语"));   // ← 来自分组
    }

    @Test
    @DisplayName("活码有欢迎语但无表单模板 → 表单模板独立继承自分组")
    void shouldInheritFormTemplateFromGroupWhenWelcomeIsSet() throws Exception {
        // 创建表单模板
        FormTemplate tpl = formTemplateRepo.save(FormTemplate.builder()
            .name("联盟收集表单").fields("[{\"name\":\"grade\"}]")
            .tagMapping("{}").build());

        // 分组设默认表单模板（不设欢迎语）
        QrCodeGroup group = groupRepo.save(QrCodeGroup.builder()
            .name("兰州联盟").regionDistrict("城关区")
            .defaultFormTemplateId(tpl.getId()).build());

        // 活码有自定义欢迎语，但没设表单模板
        QrCode qr = qrCodeRepo.save(QrCode.builder()
            .schoolName("联盟成员校").schoolId("SCH-007")
            .regionCity("兰州市").regionDistrict("城关区")
            .groupId(group.getId())
            .welcomeText("自定义欢迎语")          // ← 有欢迎语
            .formTemplateId(null)                 // ← 无表单模板
            .status(QrCode.QrCodeStatus.active)
            .rotateMode(QrCode.RotateMode.auto)
            .createMode(QrCode.CreateMode.manual)
            .scene(Scene.daily_push)
            .build());

        String event = buildEventJson("wm-ext-007", "agent1", qr.getId(), "106", null);

        processEventMethod.invoke(outboundWorker, event);

        // 欢迎语 = 活码自己的
        verify(wecomApi, times(1)).sendMessage(
            eq("agent1"), eq("wm-ext-007"), eq("自定义欢迎语"));

        // 表单模板 = 继承自分组（关键断言：解耦继承）
        verify(wecomApi, times(1)).sendTextCard(
            eq("agent1"), eq("wm-ext-007"),
            anyString(), anyString(),
            contains("/form/" + qr.getId()), anyString());
    }

    // ═══════════════════════════════════════════════════════════════
    // 文书地区欢迎语覆盖
    // ═══════════════════════════════════════════════════════════════

    @Test
    @DisplayName("文书地区欢迎语覆盖地区欢迎语")
    void 文书欢迎语优先() throws Exception {
        regionWelcomeRepo.save(RegionWelcomeConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区")
            .welcomeText("地区欢迎语").enabled(true).build());
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("文书欢迎语").build());
        QrCode qr = createQrCode("测试学校", "SCH-009", "活码欢迎语", null);

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-009", "agent1", qr.getId(), "108", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-009"), eq("文书欢迎语"));
    }

    @Test
    @DisplayName("文书欢迎语空白时回退地区欢迎语")
    void 文书欢迎语空白回退() throws Exception {
        regionWelcomeRepo.save(RegionWelcomeConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区")
            .welcomeText("地区欢迎语").enabled(true).build());
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("   ").build());
        QrCode qr = createQrCode("测试学校", "SCH-010", null, null);

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-010", "agent1", qr.getId(), "109", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-010"), eq("地区欢迎语"));
    }

    @Test
    @DisplayName("停用的文书配置不覆盖欢迎语")
    void 停用文书配置不覆盖() throws Exception {
        regionWelcomeRepo.save(RegionWelcomeConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区")
            .welcomeText("地区欢迎语").enabled(true).build());
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(false)
            .welcomeText("文书欢迎语").build());
        QrCode qr = createQrCode("测试学校", "SCH-011", null, null);

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-011", "agent1", qr.getId(), "110", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-011"), eq("地区欢迎语"));
    }

    @Test
    @DisplayName("文书欢迎语中的学校名变量被替换")
    void 文书欢迎语变量替换() throws Exception {
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("{{school_name}}家长您好，请签署确认单").build());
        QrCode qr = createQrCode("兰州市第一小学", "SCH-012", null, null);

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-012", "agent1", qr.getId(), "111", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-012"),
            eq("兰州市第一小学家长您好，请签署确认单"));
    }

    @Test
    @DisplayName("文书欢迎语中的老师名变量被替换")
    void 文书欢迎语老师名替换() throws Exception {
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("{{teacher_name}}老师您好，请签署确认单").build());
        QrCode qr = createQrCode("兰州市第一小学", "SCH-014", null, null);

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-014", "agent1", qr.getId(), "113", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-014"),
            eq("Agent One老师您好，请签署确认单"));
    }

    @Test
    @DisplayName("活码地区为空时不使用文书配置也不报错")
    void 空地区活码不覆盖() throws Exception {
        // qr_code.region_city/district 为 NOT NULL，DB 层不存在 null 地区；
        // 「地区为空」的退化输入是空串，此时不得套用任何地区文书欢迎语，也不应抛异常。
        docRegionRepo.save(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("不应使用").build());
        QrCode qr = qrCodeRepo.save(QrCode.builder()
            .schoolName("无地区学校").schoolId("SCH-013")
            .regionCity("").regionDistrict("")
            .welcomeText(null)
            .status(QrCode.QrCodeStatus.active)
            .rotateMode(QrCode.RotateMode.auto)
            .createMode(QrCode.CreateMode.manual)
            .scene(Scene.daily_push)
            .build());

        processEventMethod.invoke(outboundWorker,
            buildEventJson("wm-ext-013", "agent1", qr.getId(), "112", null));

        verify(wecomApi).sendMessage(eq("agent1"), eq("wm-ext-013"),
            eq("无地区学校家长您好～欢迎加入XX书店家校服务！"));
    }

    // ═══════════════════════════════════════════════════════════════
    // 构造函数
    // ═══════════════════════════════════════════════════════════════

    /**
     * 创建一个测试活码。
     */
    private QrCode createQrCode(String schoolName, String schoolId,
                                 String welcomeText, Long formTemplateId) {
        return qrCodeRepo.save(QrCode.builder()
            .schoolName(schoolName).schoolId(schoolId)
            .regionCity("兰州市").regionDistrict("城关区")
            .welcomeText(welcomeText)
            .formTemplateId(formTemplateId)
            .status(QrCode.QrCodeStatus.active)
            .rotateMode(QrCode.RotateMode.auto)
            .createMode(QrCode.CreateMode.manual)
            .scene(Scene.daily_push)
            .build());
    }

    /**
     * 构造 OutboundMsgWorker 消费的事件 JSON。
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
