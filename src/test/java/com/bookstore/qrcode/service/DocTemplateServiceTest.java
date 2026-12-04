package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.repository.DocRegionConfigRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DocTemplateService 用例：创建/更新时解析校验并规范化 schema，删除受地区配置引用保护。
 */
@ExtendWith(MockitoExtension.class)
class DocTemplateServiceTest {

    @Mock private DocTemplateRepository templateRepo;
    @Mock private DocRegionConfigRepository regionRepo;
    @Mock private OperationLogService operationLogService;

    private DocTemplateService service;

    private static final String VALID = """
      {"sections":[
        {"title":"一、基本信息","blocks":[
          {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
          {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true}
        ]},
        {"title":"二、政策","blocks":[
          {"type":"regionText","key":"policy_text","label":"政策正文"},
          {"type":"consent","text":"我已阅读并同意","required":true},
          {"type":"signature","label":"家长确认签字","required":true}
        ]}
      ]}
      """;

    @BeforeEach
    void setUp() {
        service = new DocTemplateService(templateRepo, regionRepo,
            new DocSchemaParser(new ObjectMapper()), operationLogService, new ObjectMapper());
        lenient().when(templateRepo.save(any(DocTemplate.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    private DocTemplate create(String name, String title, String schemaJson) {
        return service.create(name, "说明", title, null, null, null, null,
            schemaJson, "页脚", "admin");
    }

    @Test
    @DisplayName("创建时校验并规范化 schema")
    void 创建时校验并规范化schema() {
        DocTemplate saved = create("意向确认单", "学生家长自愿购买教辅材料确认书", VALID);

        assertThat(saved.getSchemaJson()).contains("studentName");
        // parse 时补的默认值应写入规范化 JSON
        assertThat(saved.getSchemaJson()).contains("\"maxLength\":200");
        verify(templateRepo).save(any(DocTemplate.class));
        verify(operationLogService).log(eq("admin"), eq("create"), eq("doc_template"), any(), anyString());
    }

    @Test
    @DisplayName("模板被地区配置引用时禁止删除")
    void 模板被地区引用时禁止删除() {
        DocTemplate existing = DocTemplate.builder().id(1L).name("意向确认单").schemaJson(VALID).build();
        when(templateRepo.findById(1L)).thenReturn(java.util.Optional.of(existing));
        when(regionRepo.existsByTemplateId(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.delete(1L, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("被地区配置引用");

        verify(templateRepo, never()).delete(any());
    }

    @Test
    @DisplayName("非法 schema 拒绝保存")
    void 非法schema拒绝保存() {
        String withoutStudentName = VALID.replace("\"studentName\"", "\"studentNo\"");

        assertThatThrownBy(() -> create("坏模板", "标题", withoutStudentName))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("studentName");

        verify(templateRepo, never()).save(any());
        verify(operationLogService, never()).log(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("空名称或空标题拒绝保存")
    void 空名称或标题拒绝保存() {
        assertThatThrownBy(() -> create(" ", "标题", VALID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("名称");
        assertThatThrownBy(() -> create("名", "  ", VALID))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("标题");

        verify(templateRepo, never()).save(any());
    }

    @Test
    @DisplayName("更新时校验并规范化 schema 且写操作日志")
    void 更新时校验并规范化schema() {
        DocTemplate existing = DocTemplate.builder().id(2L).name("旧名").title("旧标题").schemaJson("{}").build();
        when(templateRepo.findById(2L)).thenReturn(java.util.Optional.of(existing));
        when(templateRepo.existsByNameAndIdNot("新名", 2L)).thenReturn(false);

        DocTemplate saved = service.update(2L, "新名", "说明", "新标题", null, null, null,
            null, VALID, "页脚", "admin");

        assertThat(saved.getName()).isEqualTo("新名");
        assertThat(saved.getSchemaJson()).contains("studentName");
        verify(operationLogService).log(eq("admin"), eq("update"), eq("doc_template"), any(), anyString());
    }

    @Test
    @DisplayName("不存在的模板取用/删除均抛异常")
    void 不存在模板抛异常() {
        when(templateRepo.findById(9L)).thenReturn(java.util.Optional.empty());

        assertThatThrownBy(() -> service.get(9L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不存在");
        assertThatThrownBy(() -> service.delete(9L, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不存在");
    }
}
