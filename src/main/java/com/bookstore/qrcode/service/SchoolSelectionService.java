package com.bookstore.qrcode.service;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.entity.*;
import com.bookstore.qrcode.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 县区码选校服务：县区→学校列表、学段→年级枚举、学校→服务老师解析链、发起在职继承。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SchoolSelectionService {

    private final QrCodeRepository qrCodeRepo;
    private final SchoolRepository schoolRepo;
    private final SchoolCategoryRepository categoryRepo;
    private final QrCodeGroupRepository groupRepo;
    private final QrAgentRepository qrAgentRepo;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /** 县区码 school_id 前缀，用于区分县区码与学校活码 */
    public static final String COUNTY_PREFIX = "county:";

    /** 学段 → 年级枚举（见 spec §2.4）。初中统一用「七年级」，与图片版封面图命名一致。 */
    public static final Map<String, List<String>> GRADE_MAP = Map.of(
        "小学", List.of("一年级", "二年级", "三年级", "四年级", "五年级", "六年级"),
        "初中", List.of("七年级", "八年级", "九年级"),
        "高中", List.of("高一", "高二", "高三"),
        "幼儿园", List.of("小班", "中班", "大班")
    );

    /** 学段展开的固定顺序，保证年级顺序稳定（幼儿园→小学→初中→高中）。 */
    public static final List<String> STAGE_ORDER = List.of("幼儿园", "小学", "初中", "高中");

    /** 无分类兜底：不含幼儿园的 12 年级全集（小学 6 + 初中 3 + 高中 3）。 */
    public static final List<String> ALL_GRADES = List.of(
        "一年级", "二年级", "三年级", "四年级", "五年级", "六年级",
        "七年级", "八年级", "九年级", "高一", "高二", "高三");

    /** 含幼儿园的全学段年级全序（小班/中班/大班 → 小学六 → 初中三 → 高中三）。 */
    public static final List<String> ALL_STAGE_GRADES = STAGE_ORDER.stream()
        .flatMap(s -> GRADE_MAP.getOrDefault(s, List.of()).stream())
        .toList();

    public boolean isCountyCode(QrCode qr) {
        return qr != null && qr.getSchoolId() != null
            && qr.getSchoolId().startsWith(COUNTY_PREFIX);
    }

    public List<SchoolOption> listSchools(Long qrCodeId, String categoryName) {
        QrCode qr = qrCodeRepo.findById(qrCodeId).orElse(null);
        if (qr == null || qr.getRegionDistrict() == null) return List.of();
        String district = qr.getRegionDistrict();

        List<School> schools;
        if (categoryName == null || categoryName.isBlank() || "全部".equals(categoryName)) {
            schools = schoolRepo.findByRegionDistrictAndDeletedFalseOrderBySchoolName(district);
        } else if ("未分类".equals(categoryName)) {
            schools = schoolRepo
                .findByRegionDistrictAndCategoryIdIsNullAndDeletedFalseOrderBySchoolName(district);
        } else {
            // 学段 → 学校：按分类 grade_stages 是否包含该学段匹配（含九年一贯制等复合分类）；
            // grade_stages 为空时退回按分类名精确匹配（兼容未配置学段的老分类）
            List<Long> categoryIds = categoryRepo.findAll().stream()
                .filter(c -> {
                    if (c.getGradeStages() != null && !c.getGradeStages().isBlank()) {
                        return List.of(c.getGradeStages().split(",")).contains(categoryName);
                    }
                    return categoryName.equals(c.getName());
                })
                .map(SchoolCategory::getId)
                .toList();
            if (categoryIds.isEmpty()) {
                log.warn("学段无匹配分类: stage={}", categoryName);
                return List.of();
            }
            schools = schoolRepo
                .findByRegionDistrictAndCategoryIdInAndDeletedFalseOrderBySchoolName(district, categoryIds);
        }
        // 按区县查询会跨市混入同名区县的学校（如多个「城关区」）；提交校验要求市州+区县都匹配，
        // 这里先按活码市州收敛，避免选出提交必被拒的死路。同市过滤后为空（历史数据市州为空/异常）
        // 时回退到原区县列表，保持旧收集表单在无同市数据时的原有行为。
        String city = qr.getRegionCity() == null ? null : qr.getRegionCity().trim();
        if (city != null && !city.isEmpty()) {
            List<School> sameCity = schools.stream()
                .filter(s -> city.equals(s.getRegionCity() == null ? null : s.getRegionCity().trim()))
                .toList();
            if (!sameCity.isEmpty()) {
                schools = sameCity;
            }
        }
        return schools.stream()
            .map(s -> new SchoolOption(s.getSchoolId(), s.getSchoolName()))
            .toList();
    }

    public List<String> listGrades(String categoryName) {
        if (categoryName == null) return List.of();
        return GRADE_MAP.getOrDefault(categoryName, List.of());
    }

    /**
     * 按学校解析年级选项：取学校分类的 {@code grade_stages}（逗号分隔学段）按固定顺序展开；
     * 无学校、无分类、分类未配置学段或学段无法识别时返回 12 年级全集。
     */
    public List<String> listGradesForSchool(String schoolId) {
        if (schoolId == null || schoolId.isBlank()) return ALL_GRADES;
        School school = schoolRepo.findBySchoolIdAndDeletedFalse(schoolId).orElse(null);
        if (school == null || school.getCategoryId() == null) return ALL_GRADES;
        SchoolCategory category = categoryRepo.findById(school.getCategoryId()).orElse(null);
        if (category == null || category.getGradeStages() == null || category.getGradeStages().isBlank()) {
            return ALL_GRADES;
        }
        List<String> grades = expandGradeStages(category.getGradeStages());
        return grades.isEmpty() ? ALL_GRADES : grades;
    }

    /** 把逗号分隔的学段按固定顺序展开为年级；无法识别的学段忽略。 */
    public static List<String> expandGradeStages(String gradeStages) {
        if (gradeStages == null || gradeStages.isBlank()) return List.of();
        Set<String> stages = new HashSet<>();
        for (String stage : gradeStages.split(",")) {
            stages.add(stage.trim());
        }
        return STAGE_ORDER.stream()
            .filter(stages::contains)
            .flatMap(s -> GRADE_MAP.getOrDefault(s, List.of()).stream())
            .toList();
    }

    /**
     * 按市州 + 区县推导地区年级候选：取该区县学校分类学段的并集。
     * 任一环节无法确定年级覆盖（区县无学校、学校无分类、分类学段空白、锁定码/联盟码引用了
     * 解析不到的学校）时并入 12 年级全集兜底，保证家长可选的年级都在候选内。
     */
    public List<String> listGradesForRegion(String city, String district) {
        if (city == null || city.isBlank() || district == null || district.isBlank()) {
            return ALL_GRADES;
        }
        List<School> schools =
            schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(city, district);
        Set<String> grades = new LinkedHashSet<>();
        boolean needAll = schools.isEmpty();
        Set<String> schoolNames = new HashSet<>();
        for (School school : schools) {
            if (school.getSchoolName() != null) schoolNames.add(school.getSchoolName().trim());
            if (school.getCategoryId() == null) {
                needAll = true;
                continue;
            }
            SchoolCategory category = categoryRepo.findById(school.getCategoryId()).orElse(null);
            if (category == null || category.getGradeStages() == null || category.getGradeStages().isBlank()) {
                needAll = true;
                continue;
            }
            List<String> expanded = expandGradeStages(category.getGradeStages());
            if (expanded.isEmpty()) {
                needAll = true;
                continue;
            }
            grades.addAll(expanded);
        }
        for (QrCode qr : qrCodeRepo.findByRegionCityAndRegionDistrict(city, district)) {
            if (qr.getGroupId() != null) {
                QrCodeGroup group = groupRepo.findById(qr.getGroupId()).orElse(null);
                if (group != null && group.getSchoolList() != null && !group.getSchoolList().isBlank()) {
                    for (String line : group.getSchoolList().split("\\n")) {
                        String name = line.strip();
                        if (!name.isEmpty() && !schoolNames.contains(name)) {
                            needAll = true;
                            break;
                        }
                    }
                    continue;
                }
            }
            if (!isCountyCode(qr)
                && (qr.getSchoolId() == null || qr.getSchoolId().isBlank()
                    || schoolRepo.findBySchoolIdAndDeletedFalse(qr.getSchoolId()).isEmpty())) {
                needAll = true;
            }
        }
        if (needAll) grades.addAll(ALL_GRADES);
        if (grades.isEmpty()) grades.addAll(ALL_GRADES);
        return ALL_STAGE_GRADES.stream().filter(grades::contains).toList();
    }

    public record SchoolOption(String schoolId, String schoolName) {}
    public record TransferTarget(String state, String toUserid) {}

    /**
     * 学校 → 服务老师解析链（见 spec §3.2）：
     * ① 学校有独立活码 → 取该活码的 service 老师；② 否则包在学区码 → 取学区码活码的 service 老师。
     *
     * @return state=目标活码 schoolId（传给 TransferService.initiate 反查活码），toUserid=目标服务老师
     */
    public Optional<TransferTarget> resolveTransferTarget(String schoolId, String schoolName) {
        // ① 一校一码：学校自己有活码
        QrCode schoolQr = qrCodeRepo.findBySchoolId(schoolId).orElse(null);
        if (schoolQr != null) {
            String toUserid = findServiceAgent(schoolQr);
            if (toUserid != null) return Optional.of(new TransferTarget(schoolId, toUserid));
            log.warn("学校 {} 有活码但未配置服务老师，无法转接", schoolName);
            return Optional.empty();
        }
        // ② 学区码兜底：学校名在联盟 schoolList 里
        if (schoolName == null) return Optional.empty();
        for (QrCodeGroup g : groupRepo.findByGroupType("alliance")) {
            if (!containsSchool(g, schoolName)) continue;
            if (g.getQrCodeId() == null) continue;
            QrCode allianceQr = qrCodeRepo.findById(g.getQrCodeId()).orElse(null);
            if (allianceQr == null) continue;
            String toUserid = findServiceAgent(allianceQr);
            if (toUserid != null) return Optional.of(new TransferTarget(allianceQr.getSchoolId(), toUserid));
        }
        log.warn("学校 {} 既无独立活码也不在学区码，留在县区接待员", schoolName);
        return Optional.empty();
    }

    /**
     * 表单提交后发起县区码在职继承：解析目标老师并写入 TRANSFER_STREAM_KEY 异步转接。
     *
     * @return true=已发布转接事件，false=未解析到目标（留在县区接待员）
     */
    public boolean initiateCountyTransfer(Long customerId, String fromUserid,
                                           String externalUserid, String schoolId, String schoolName) {
        Optional<TransferTarget> target = resolveTransferTarget(schoolId, schoolName);
        if (target.isEmpty()) return false;
        TransferTarget t = target.get();
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("customer_id", String.valueOf(customerId));
            event.put("from_userid", fromUserid);
            event.put("to_userid", t.toUserid());
            event.put("external_userid", externalUserid);
            event.put("state", t.state());
            redisTemplate.opsForStream().add(
                RedisConfig.TRANSFER_STREAM_KEY,
                Map.of("event", objectMapper.writeValueAsString(event)));
            log.info("县区码转接事件已发布: customer={}, to={}, state={}",
                customerId, t.toUserid(), t.state());
            return true;
        } catch (Exception e) {
            log.error("发布县区码转接事件失败: customer={}", customerId, e);
            return false;
        }
    }

    /** 取活码第一个未移除的 service/dual 老师 */
    private String findServiceAgent(QrCode qr) {
        return qrAgentRepo.findByQrCodeId(qr.getId()).stream()
            .filter(a -> a.getStatus() != QrAgent.AgentStatus.removed)
            .filter(a -> a.getRole() == QrAgent.AgentRole.service
                      || a.getRole() == QrAgent.AgentRole.dual)
            .map(QrAgent::getAgentUserid)
            .findFirst().orElse(null);
    }

    /** schoolList 一行一个学校名，精确匹配整行 */
    private boolean containsSchool(QrCodeGroup g, String schoolName) {
        if (g.getSchoolList() == null) return false;
        for (String line : g.getSchoolList().split("\\n")) {
            if (line.strip().equals(schoolName)) return true;
        }
        return false;
    }
}
