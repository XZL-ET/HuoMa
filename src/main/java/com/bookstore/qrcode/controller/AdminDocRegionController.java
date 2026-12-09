package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.OperationLogService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import com.bookstore.qrcode.service.SchoolSupervisionPhoneService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 文书表单后台：地区配置（模板 + 地区变量 + 启用开关）与学校监督电话。
 *
 * <p>列表页同屏提供新建/编辑地区配置的模态框、模板变量动态输入、目录 PDF 上传，
 * 以及按市/区县筛选的学校监督电话批量保存。表单参数提交到本控制器，校验下沉到
 * {@link DocRegionConfigService} / {@link SchoolSupervisionPhoneService}。
 */
@Slf4j
@Controller
@RequestMapping("/admin/doc-regions")
@RequiredArgsConstructor
public class AdminDocRegionController {

    private static final String PHONE_TARGET_TYPE = "doc_school_phone";

    private final DocRegionConfigService regionService;
    private final DocTemplateService templateService;
    private final SchoolSupervisionPhoneService phoneService;
    private final QrCodeRepository qrCodeRepo;
    private final SchoolRepository schoolRepo;
    private final OperationLogService operationLogService;
    private final ObjectMapper objectMapper;
    private final SchoolSelectionService schoolSelectionService;

    /** 变量渲染行：声明信息 + 已存值（文本）或文件访问地址；byGrade 时附各年级文件与未上传年级。 */
    public record VarRow(String key, String label, String kind, String textValue, String fileUrl,
                         boolean byGrade, Map<String, String> gradeUrls, List<String> missingGrades) {
    }

    /** 地区配置列表行：配置 + 模板名 + 声明变量 / 文件变量 + 未使用旧变量 key + 已存变量 JSON + 年级候选。 */
    public record RegionRow(DocRegionConfig config, String templateName,
                            List<VarRow> vars, List<VarRow> fileVars,
                            List<String> unusedKeys, String valuesJson, List<String> gradeOptions) {
    }

    /** 模板下拉候选：id/name + 声明的变量（供新建模态框动态渲染输入）。 */
    public record TemplateOption(Long id, String name, List<DocSchema.Variable> variables) {
    }

    @GetMapping
    public String list(@RequestParam(required = false) String city,
                       @RequestParam(required = false) String district,
                       Model model) {
        Map<Long, DocTemplate> templatesById = new LinkedHashMap<>();
        List<TemplateOption> templateOptions = new ArrayList<>();
        for (DocTemplate template : templateService.listAll()) {
            templatesById.put(template.getId(), template);
            templateOptions.add(new TemplateOption(template.getId(), template.getName(),
                regionService.variablesOf(template.getId())));
        }

        List<RegionRow> rows = new ArrayList<>();
        for (DocRegionConfig config : regionService.listAll()) {
            rows.add(toRow(config, templatesById.get(config.getTemplateId())));
        }

        // 城市 → 该城市下真实存在的门店单元（区县），供前端联动过滤
        Map<String, List<String>> cityDistricts = new LinkedHashMap<>();
        List<Object[]> pairs = qrCodeRepo.findDistinctCityDistrictPairs();
        if (pairs != null) {
            for (Object[] pair : pairs) {
                if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) {
                    continue;
                }
                cityDistricts.computeIfAbsent((String) pair[0], k -> new ArrayList<>())
                    .add((String) pair[1]);
            }
        }

        model.addAttribute("rows", rows);
        model.addAttribute("templates", templateOptions);
        model.addAttribute("templatesJson", templatesJson(templateOptions));
        model.addAttribute("cities", cityDistricts.keySet());
        model.addAttribute("cityDistricts", cityDistricts);

        populatePhoneSection(model, city, district);
        return "admin/doc-regions";
    }

    @PostMapping("/create")
    public String create(@RequestParam String regionCity,
                         @RequestParam String regionDistrict,
                         @RequestParam Long templateId,
                         @RequestParam(defaultValue = "false") boolean enabled,
                         @RequestParam(defaultValue = "") String welcomeText,
                         HttpServletRequest request,
                         Authentication authentication,
                         RedirectAttributes redirect) {
        try {
            regionService.create(form(regionCity, regionDistrict, templateId, enabled, welcomeText, request),
                operator(authentication));
            redirect.addFlashAttribute("message", "地区配置已创建");
        } catch (Exception e) {
            log.warn("创建地区配置失败", e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return "redirect:/admin/doc-regions";
    }

    @PostMapping("/{id}/update")
    public String update(@PathVariable Long id,
                         @RequestParam String regionCity,
                         @RequestParam String regionDistrict,
                         @RequestParam Long templateId,
                         @RequestParam(defaultValue = "false") boolean enabled,
                         @RequestParam(defaultValue = "") String welcomeText,
                         HttpServletRequest request,
                         Authentication authentication,
                         RedirectAttributes redirect) {
        try {
            regionService.update(id, form(regionCity, regionDistrict, templateId, enabled, welcomeText, request),
                operator(authentication));
            redirect.addFlashAttribute("message", "地区配置已更新");
        } catch (Exception e) {
            log.warn("更新地区配置失败: id={}", id, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return "redirect:/admin/doc-regions";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, Authentication authentication, RedirectAttributes redirect) {
        try {
            regionService.delete(id, operator(authentication));
            redirect.addFlashAttribute("message", "地区配置已删除");
        } catch (Exception e) {
            log.warn("删除地区配置失败: id={}", id, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return "redirect:/admin/doc-regions";
    }

    @PostMapping("/{id}/upload-variable")
    public String uploadVariable(@PathVariable Long id,
                                 @RequestParam String key,
                                 @RequestParam(value = "grade", required = false) String grade,
                                 @RequestParam(value = "file", required = false) MultipartFile[] files,
                                 Authentication authentication,
                                 RedirectAttributes redirect) {
        try {
            regionService.uploadVariable(id, key, grade, files, operator(authentication));
            redirect.addFlashAttribute("message", "目录文件已上传");
        } catch (Exception e) {
            log.warn("上传地区目录文件失败: id={}, key={}", id, key, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return "redirect:/admin/doc-regions";
    }

    /** 批量保存学校监督电话：并行数组 schoolId / phone，空白 phone 删除记录。 */
    @PostMapping("/school-phones")
    public String saveSchoolPhones(@RequestParam(required = false) String city,
                                   @RequestParam(required = false) String district,
                                   @RequestParam(value = "schoolId", required = false) List<String> schoolIds,
                                   @RequestParam(value = "phone", required = false) List<String> phones,
                                   Authentication authentication,
                                   RedirectAttributes redirect) {
        try {
            if (schoolIds == null || schoolIds.isEmpty()) {
                throw new IllegalArgumentException("没有可保存的学校");
            }
            int changed = 0;
            for (int i = 0; i < schoolIds.size(); i++) {
                String phone = phones != null && i < phones.size() ? phones.get(i) : null;
                phoneService.upsert(schoolIds.get(i), phone);
                changed++;
            }
            operationLogService.log(operator(authentication), "update", PHONE_TARGET_TYPE, "batch",
                "批量保存学校监督电话（" + city + "/" + district + "，" + changed + " 所）");
            redirect.addFlashAttribute("message", "学校监督电话已保存");
        } catch (Exception e) {
            log.warn("保存学校监督电话失败: city={}, district={}", city, district, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        if (city != null && district != null && !city.isBlank() && !district.isBlank()) {
            redirect.addAttribute("city", city);
            redirect.addAttribute("district", district);
        }
        return "redirect:/admin/doc-regions";
    }

    private void populatePhoneSection(Model model, String city, String district) {
        model.addAttribute("phoneCity", city);
        model.addAttribute("phoneDistrict", district);
        if (city == null || city.isBlank() || district == null || district.isBlank()) {
            model.addAttribute("phoneSchools", List.of());
            model.addAttribute("phoneMap", Map.of());
            model.addAttribute("missingPhoneCount", 0);
            return;
        }
        List<School> schools = schoolRepo
            .findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(city.trim(), district.trim());
        List<String> ids = schools.stream().map(School::getSchoolId).toList();
        Map<String, String> phoneMap = phoneService.findPhones(ids);
        long missing = schools.stream()
            .filter(s -> !phoneMap.containsKey(s.getSchoolId()))
            .count();
        model.addAttribute("phoneSchools", schools);
        model.addAttribute("phoneMap", phoneMap);
        model.addAttribute("missingPhoneCount", missing);
    }

    private RegionRow toRow(DocRegionConfig config, DocTemplate template) {
        Map<String, Object> stored = regionService.parseVariables(config);
        List<DocSchema.Variable> declared = template == null
            ? List.of() : regionService.variablesOf(template.getId());
        List<String> candidates = schoolSelectionService.listGradesForRegion(
            config.getRegionCity(), config.getRegionDistrict());
        if (candidates == null) {
            candidates = List.of();
        }
        Set<String> declaredKeys = new LinkedHashSet<>();
        List<VarRow> rows = new ArrayList<>();
        for (DocSchema.Variable variable : declared) {
            declaredKeys.add(variable.key());
            Object value = stored.get(variable.key());
            String textValue = value instanceof String s ? s : null;
            Map<String, String> gradeUrls = new LinkedHashMap<>();
            if (variable.byGrade() && value instanceof Map<?, ?> map
                && map.get("grades") instanceof Map<?, ?> grades) {
                grades.forEach((grade, entry) -> {
                    if (entry instanceof Map<?, ?> file && file.get("url") != null) {
                        gradeUrls.put(String.valueOf(grade), String.valueOf(file.get("url")));
                    }
                });
            }
            String fileUrl = null;
            if (!variable.byGrade() && value instanceof Map<?, ?> map && map.get("url") != null) {
                fileUrl = String.valueOf(map.get("url"));
            }
            List<String> missingGrades = variable.byGrade()
                ? candidates.stream().filter(g -> !gradeUrls.containsKey(g)).toList()
                : List.of();
            rows.add(new VarRow(variable.key(), variable.label(), variable.kind(), textValue,
                fileUrl, variable.byGrade(), gradeUrls, missingGrades));
        }
        List<String> unusedKeys = stored.keySet().stream()
            .filter(key -> !declaredKeys.contains(key))
            .toList();
        List<VarRow> fileVars = rows.stream()
            .filter(row -> DocSchema.KIND_FILE.equals(row.kind()))
            .toList();
        Set<String> gradeOptions = new LinkedHashSet<>(candidates);
        rows.stream().filter(VarRow::byGrade)
            .forEach(row -> gradeOptions.addAll(row.gradeUrls().keySet()));
        return new RegionRow(config, template == null ? null : template.getName(),
            rows, fileVars, unusedKeys, valuesJson(stored), new ArrayList<>(gradeOptions));
    }

    private String valuesJson(Map<String, Object> stored) {
        try {
            return objectMapper.writeValueAsString(stored);
        } catch (Exception e) {
            log.warn("序列化地区变量失败", e);
            return "{}";
        }
    }

    private String templatesJson(List<TemplateOption> options) {
        try {
            return objectMapper.writeValueAsString(options);
        } catch (Exception e) {
            log.warn("序列化文书模板变量失败", e);
            return "[]";
        }
    }

    /** 收集 {@code var_<key>} 文本/电话变量为保存表单。 */
    private static DocRegionConfigService.SaveForm form(String city, String district, Long templateId,
                                                        boolean enabled, String welcomeText,
                                                        HttpServletRequest request) {
        Map<String, String> textVars = new LinkedHashMap<>();
        Map<String, String[]> params = request.getParameterMap();
        if (params != null) {
            for (Map.Entry<String, String[]> entry : params.entrySet()) {
                String name = entry.getKey();
                if (name == null || !name.startsWith("var_")
                    || entry.getValue() == null || entry.getValue().length == 0) {
                    continue;
                }
                textVars.put(name.substring("var_".length()), entry.getValue()[0]);
            }
        }
        return new DocRegionConfigService.SaveForm(city, district, templateId, enabled, welcomeText, textVars);
    }

    private static String operator(Authentication authentication) {
        return authentication != null && authentication.getName() != null
            ? authentication.getName() : "system";
    }

    private static String messageOf(Exception e) {
        return e.getMessage() != null ? e.getMessage() : "操作失败，请稍后重试";
    }
}
