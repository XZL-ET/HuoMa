package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.entity.QrCodeGroup;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.entity.SchoolCategory;
import com.bookstore.qrcode.repository.QrAgentRepository;
import com.bookstore.qrcode.repository.QrCodeGroupRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolCategoryRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * SchoolSelectionService.listGradesForSchool：按学校分类 grade_stages 展开年级，无分类/无学校返回 12 年级全集。
 */
@ExtendWith(MockitoExtension.class)
class SchoolSelectionGradeTest {

    @Mock private QrCodeRepository qrCodeRepo;
    @Mock private SchoolRepository schoolRepo;
    @Mock private SchoolCategoryRepository categoryRepo;
    @Mock private QrCodeGroupRepository groupRepo;
    @Mock private QrAgentRepository qrAgentRepo;
    @Mock private StringRedisTemplate redisTemplate;

    private SchoolSelectionService service;

    @BeforeEach
    void setUp() {
        service = new SchoolSelectionService(qrCodeRepo, schoolRepo, categoryRepo, groupRepo,
            qrAgentRepo, redisTemplate, new ObjectMapper());
        lenient().when(schoolRepo.findBySchoolIdAndDeletedFalse("none")).thenReturn(Optional.empty());
    }

    private static School school(String schoolId, Long categoryId) {
        return School.builder().schoolId(schoolId).schoolName("某校")
            .regionCity("白银市").regionDistrict("白银区")
            .categoryId(categoryId).deleted(false).build();
    }

    @Test
    @DisplayName("小学学校返回六个年级")
    void 小学学校返回六个年级() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s-primary"))
            .thenReturn(Optional.of(school("s-primary", 10L)));
        when(categoryRepo.findById(10L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(10L).name("小学").gradeStages("小学").build()));

        assertThat(service.listGradesForSchool("s-primary"))
            .containsExactly("一年级", "二年级", "三年级", "四年级", "五年级", "六年级");
    }

    @Test
    @DisplayName("九年一贯制学校按学段顺序展开九个年级")
    void 九年一贯制展开九个年级() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s-nine"))
            .thenReturn(Optional.of(school("s-nine", 11L)));
        when(categoryRepo.findById(11L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(11L).name("九年一贯制").gradeStages("初中,小学").build()));

        assertThat(service.listGradesForSchool("s-nine")).containsExactly(
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级",
            "七年级", "八年级", "九年级");
    }

    @Test
    @DisplayName("无分类学校返回全部 12 年级")
    void 无分类学校返回全部12年级() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s-none"))
            .thenReturn(Optional.of(school("s-none", null)));

        assertThat(service.listGradesForSchool("s-none")).hasSize(12)
            .startsWith("一年级", "二年级", "三年级", "四年级", "五年级", "六年级")
            .endsWith("七年级", "八年级", "九年级", "高一", "高二", "高三");
    }

    @Test
    @DisplayName("不存在的学校返回全部 12 年级")
    void 不存在学校返回全部12年级() {
        assertThat(service.listGradesForSchool("none")).hasSize(12);
        assertThat(service.listGradesForSchool(null)).hasSize(12);
    }

    @Test
    @DisplayName("分类未配置学段时返回全部 12 年级")
    void 分类未配置学段返回全部12年级() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s-blank"))
            .thenReturn(Optional.of(school("s-blank", 12L)));
        when(categoryRepo.findById(12L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(12L).name("综合").gradeStages(" ").build()));

        assertThat(service.listGradesForSchool("s-blank")).hasSize(12);
    }

    @Test
    @DisplayName("幼儿园分类展开为小班/中班/大班")
    void 幼儿园分类展开三班() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s-kg"))
            .thenReturn(Optional.of(school("s-kg", 13L)));
        when(categoryRepo.findById(13L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(13L).name("幼儿园").gradeStages("幼儿园").build()));

        assertThat(service.listGradesForSchool("s-kg"))
            .containsExactly("小班", "中班", "大班");
    }

    @Test
    @DisplayName("地区年级取学校分类并集并按固定顺序")
    void 地区并集() {
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("白银市", "白银区"))
            .thenReturn(List.of(school("s-primary", 10L), school("s-junior", 11L)));
        when(categoryRepo.findById(10L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(10L).gradeStages("小学").build()));
        when(categoryRepo.findById(11L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(11L).gradeStages("初中").build()));
        when(qrCodeRepo.findByRegionCityAndRegionDistrict("白银市", "白银区")).thenReturn(List.of());

        assertThat(service.listGradesForRegion("白银市", "白银区")).containsExactly(
            "一年级", "二年级", "三年级", "四年级", "五年级", "六年级",
            "七年级", "八年级", "九年级");
    }

    @Test
    @DisplayName("锁定码学校不存在时并入 12 年级全集")
    void 锁定码学校缺失兜底() {
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("白银市", "白银区"))
            .thenReturn(List.of(school("s-primary", 10L)));
        when(categoryRepo.findById(10L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(10L).gradeStages("小学").build()));
        when(qrCodeRepo.findByRegionCityAndRegionDistrict("白银市", "白银区"))
            .thenReturn(List.of(QrCode.builder().regionCity("白银市").regionDistrict("白银区")
                .schoolId("s-gone").build()));

        assertThat(service.listGradesForRegion("白银市", "白银区")).hasSize(12);
    }

    @Test
    @DisplayName("联盟名单含解析不到的名字时并入 12 年级全集")
    void 联盟名单未解析兜底() {
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("白银市", "白银区"))
            .thenReturn(List.of(school("s-primary", 10L)));
        when(categoryRepo.findById(10L)).thenReturn(Optional.of(
            SchoolCategory.builder().id(10L).gradeStages("小学").build()));
        QrCode alliance = QrCode.builder().regionCity("白银市").regionDistrict("白银区")
            .groupId(7L).build();
        when(qrCodeRepo.findByRegionCityAndRegionDistrict("白银市", "白银区"))
            .thenReturn(List.of(alliance));
        when(groupRepo.findById(7L)).thenReturn(Optional.of(
            QrCodeGroup.builder().id(7L).schoolList("某校\n外校").build()));

        assertThat(service.listGradesForRegion("白银市", "白银区")).hasSize(12);
    }

    @Test
    @DisplayName("无学校兜底 12 年级全集")
    void 无学校兜底() {
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("白银市", "白银区"))
            .thenReturn(List.of());
        when(qrCodeRepo.findByRegionCityAndRegionDistrict("白银市", "白银区")).thenReturn(List.of());

        assertThat(service.listGradesForRegion("白银市", "白银区"))
            .containsExactlyElementsOf(SchoolSelectionService.ALL_GRADES);
    }
}
