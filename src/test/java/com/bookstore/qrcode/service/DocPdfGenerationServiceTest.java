package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DocPdfGenerationService}：只依赖提交行里存档的快照即可重建 PDF。
 *
 * <p>异步生成与同步回退共用本服务，因此「快照 → 上下文」的映射必须完整：
 * 标题/副标题/落款、字段答案、地区变量、监督电话、签字图与原始提交时间。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("文书 PDF 生成 — 从快照重建")
class DocPdfGenerationServiceTest {

    private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G'};

    @Mock private DocSubmissionRepository repo;
    @Mock private DocDocumentStorageService storage;
    @Mock private DocPdfService pdfService;

    private DocPdfGenerationService service;

    @BeforeEach
    void setUp() {
        service = new DocPdfGenerationService(repo, storage, pdfService, new ObjectMapper());
        when(storage.storePdf(any(byte[].class)))
            .thenReturn(new FileStorageService.StoredFile("https://oss/doc.pdf", "doc-pdfs/doc.pdf"));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    @DisplayName("按快照重建上下文并回填 PDF")
    void 按快照重建上下文并回填PDF() {
        DocSubmission row = submission("doc-signatures/sig.png", null);
        when(storage.readByKey("doc-signatures/sig.png")).thenReturn(SIGNATURE);
        when(pdfService.render(any())).thenReturn(new byte[]{1, 2, 3});

        DocSubmission result = service.generateAndStore(row);

        ArgumentCaptor<DocPdfService.DocPdfContext> captor =
            ArgumentCaptor.forClass(DocPdfService.DocPdfContext.class);
        verify(pdfService).render(captor.capture());
        DocPdfService.DocPdfContext ctx = captor.getValue();
        assertThat(ctx.title()).isEqualTo("确认书");
        assertThat(ctx.subtitle()).isEqualTo("请核对信息");
        assertThat(ctx.footerText()).isEqualTo("落款");
        assertThat(ctx.fieldData()).containsEntry("studentName", "张三");
        assertThat(ctx.regionVars()).containsEntry("school_supervision_phone", "0931-1");
        assertThat(ctx.schoolName()).isEqualTo("城关一小");
        assertThat(ctx.grade()).isEqualTo("一年级");
        assertThat(ctx.className()).isEqualTo("2班");
        assertThat(ctx.schoolPhone()).isEqualTo("0931-1");
        assertThat(ctx.signaturePng()).isEqualTo(SIGNATURE);
        assertThat(ctx.submittedAt()).isEqualTo(LocalDateTime.of(2026, 12, 9, 10, 0));

        assertThat(result.getPdfUrl()).isEqualTo("https://oss/doc.pdf");
        assertThat(result.getPdfKey()).isEqualTo("doc-pdfs/doc.pdf");
        verify(repo).save(row);
    }

    @Test
    @DisplayName("已有 PDF 时幂等跳过，不重复渲染")
    void 已有PDF时幂等跳过() {
        DocSubmission row = submission(null, "doc-pdfs/existing.pdf");

        DocSubmission result = service.generateAndStore(row);

        assertThat(result.getPdfKey()).isEqualTo("doc-pdfs/existing.pdf");
        verify(pdfService, never()).render(any());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("无签字图时以 null 渲染（签字非必填模板）")
    void 无签字图时以null渲染() {
        DocSubmission row = submission(null, null);
        when(pdfService.render(any())).thenReturn(new byte[]{1});

        service.generateAndStore(row);

        ArgumentCaptor<DocPdfService.DocPdfContext> captor =
            ArgumentCaptor.forClass(DocPdfService.DocPdfContext.class);
        verify(pdfService).render(captor.capture());
        assertThat(captor.getValue().signaturePng()).isNull();
    }

    @Test
    @DisplayName("模板快照损坏时抛异常交由上层重试")
    void 模板快照损坏时抛异常() {
        DocSubmission row = submission(null, null);
        row.setTemplateSnapshot("not-json");
        when(pdfService.render(any())).thenReturn(new byte[]{1});

        assertThatThrownBy(() -> service.generateAndStore(row))
            .isInstanceOf(IllegalStateException.class);
    }

    @SuppressWarnings("unchecked")
    @Test
    @DisplayName("按提交年级把目录逐页图片追加到成稿 PDF")
    void 按年级追加目录图片() {
        DocSchema.Block link = new DocSchema.Block("link", null, "点击查看教辅目录",
            null, null, null, null, null, null, "directory_pdf", null, null, null, true, false);
        String snapshot = DocPdfService.snapshotJson("确认书", null, null,
            new DocSchema(List.of(new DocSchema.Section("二", List.of(link)))));
        String vars = "{\"directory_pdf\":{\"grades\":{\"一年级\":"
            + "{\"url\":\"https://oss/g1.pdf\",\"key\":\"doc-catalogs/g1.pdf\",\"images\":["
            + "{\"url\":\"a\",\"key\":\"doc-catalogs/g1-p1.png\"},"
            + "{\"url\":\"b\",\"key\":\"doc-catalogs/g1-p2.png\"}]}}}}";
        DocSubmission row = DocSubmission.builder()
            .id(100L).qrCodeId(3L).schoolName("城关一小").grade("一年级").className("2班")
            .templateSnapshot(snapshot).fieldData("{\"studentName\":\"张三\"}")
            .regionVarsSnapshot(vars)
            .submittedAt(LocalDateTime.of(2026, 12, 9, 10, 0)).viewToken("tok").voided(false)
            .build();
        when(pdfService.render(any())).thenReturn(new byte[]{9});
        when(pdfService.appendImages(any(), any())).thenReturn(new byte[]{7, 7});
        when(storage.readByKey("doc-catalogs/g1-p1.png")).thenReturn(new byte[]{1});
        when(storage.readByKey("doc-catalogs/g1-p2.png")).thenReturn(new byte[]{2});

        service.generateAndStore(row);

        ArgumentCaptor<byte[]> baseCaptor = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<List<byte[]>> imgCaptor = ArgumentCaptor.forClass(List.class);
        verify(pdfService).appendImages(baseCaptor.capture(), imgCaptor.capture());
        assertThat(baseCaptor.getValue()).containsExactly(9);
        assertThat(imgCaptor.getValue()).hasSize(2);
        assertThat(imgCaptor.getValue().get(0)).containsExactly(1);
        assertThat(imgCaptor.getValue().get(1)).containsExactly(2);

        ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);
        verify(storage).storePdf(stored.capture());
        assertThat(stored.getValue()).containsExactly(7, 7);
    }

    @Test
    @DisplayName("提交年级无对应目录时不追加，成稿即为原 PDF")
    void 无对应年级不追加() {
        DocSchema.Block link = new DocSchema.Block("link", null, "点击查看教辅目录",
            null, null, null, null, null, null, "directory_pdf", null, null, null, true, false);
        String snapshot = DocPdfService.snapshotJson("确认书", null, null,
            new DocSchema(List.of(new DocSchema.Section("二", List.of(link)))));
        String vars = "{\"directory_pdf\":{\"grades\":{\"一年级\":"
            + "{\"url\":\"https://oss/g1.pdf\",\"key\":\"doc-catalogs/g1.pdf\",\"images\":"
            + "[{\"url\":\"a\",\"key\":\"doc-catalogs/g1-p1.png\"}]}}}}";
        DocSubmission row = DocSubmission.builder()
            .id(100L).qrCodeId(3L).schoolName("城关一小").grade("二年级").className("2班")
            .templateSnapshot(snapshot).fieldData("{}")
            .regionVarsSnapshot(vars)
            .submittedAt(LocalDateTime.of(2026, 12, 9, 10, 0)).viewToken("tok").voided(false)
            .build();
        when(pdfService.render(any())).thenReturn(new byte[]{9});

        service.generateAndStore(row);

        verify(pdfService, never()).appendImages(any(), any());
        verify(storage, never()).readByKey(any());
        ArgumentCaptor<byte[]> stored = ArgumentCaptor.forClass(byte[].class);
        verify(storage).storePdf(stored.capture());
        assertThat(stored.getValue()).containsExactly(9);
    }

    @Test
    @DisplayName("目录图片读取失败时抛异常交由上层重试")
    void 目录图片读取失败时抛异常() {
        DocSchema.Block link = new DocSchema.Block("link", null, "点击查看教辅目录",
            null, null, null, null, null, null, "directory_pdf", null, null, null, true, false);
        String snapshot = DocPdfService.snapshotJson("确认书", null, null,
            new DocSchema(List.of(new DocSchema.Section("二", List.of(link)))));
        String vars = "{\"directory_pdf\":{\"grades\":{\"一年级\":"
            + "{\"url\":\"https://oss/g1.pdf\",\"key\":\"doc-catalogs/g1.pdf\",\"images\":"
            + "[{\"url\":\"a\",\"key\":\"doc-catalogs/g1-p1.png\"}]}}}}";
        DocSubmission row = DocSubmission.builder()
            .id(100L).qrCodeId(3L).schoolName("城关一小").grade("一年级").className("2班")
            .templateSnapshot(snapshot).fieldData("{}")
            .regionVarsSnapshot(vars)
            .submittedAt(LocalDateTime.of(2026, 12, 9, 10, 0)).viewToken("tok").voided(false)
            .build();
        when(pdfService.render(any())).thenReturn(new byte[]{9});
        when(storage.readByKey("doc-catalogs/g1-p1.png")).thenReturn(null);

        assertThatThrownBy(() -> service.generateAndStore(row))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("目录图片");
        verify(storage, never()).storePdf(any());
    }

    private static DocSubmission submission(String signatureKey, String pdfKey) {
        String snapshot = DocPdfService.snapshotJson(
            "确认书", "请核对信息", "落款", new DocSchema(List.of()));
        return DocSubmission.builder()
            .id(100L)
            .qrCodeId(3L)
            .schoolName("城关一小")
            .grade("一年级")
            .className("2班")
            .templateSnapshot(snapshot)
            .fieldData("{\"studentName\":\"张三\"}")
            .regionVarsSnapshot("{\"school_supervision_phone\":\"0931-1\"}")
            .signatureKey(signatureKey)
            .pdfKey(pdfKey)
            .submittedAt(LocalDateTime.of(2026, 12, 9, 10, 0))
            .viewToken("tok")
            .voided(false)
            .build();
    }
}
