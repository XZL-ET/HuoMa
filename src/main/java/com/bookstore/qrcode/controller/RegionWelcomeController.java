package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.entity.RegionWelcomeConfigSchool;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.RegionWelcomeConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 管理后台：地区欢迎语与小程序卡配置页面。
 *
 * <p>按「城市 + 区县」维护覆盖用欢迎语与可选的企微小程序卡；一条配置可勾选多所学校，
 * 不勾选即为区县通用。封面文件即时预上传企微临时素材。
 * 校验全部下沉到 {@link RegionWelcomeConfigService}，控制器只负责绑定表单、跳转与提示。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@Slf4j
@Controller
@RequestMapping("/admin/region-welcome")
@RequiredArgsConstructor
public class RegionWelcomeController {

    private final RegionWelcomeConfigService service;
    private final QrCodeRepository qrCodeRepo;
    private final SchoolRepository schoolRepo;

    /**
     * 列表行：配置实体 + 素材新鲜度 + 卡配置是否不完整 + 关联学校。
     */
    public record Row(RegionWelcomeConfig config, RegionWelcomeConfigService.MediaStatus status,
                      boolean cardIncomplete, List<RegionWelcomeConfigSchool> schools,
                      String schoolNamesDisplay, String schoolIdsCsv,
                      RegionWelcomeConfigService.MediaStatus videoStatus) {}

    @GetMapping
    public String list(Model model) {
        List<RegionWelcomeConfig> all = service.findAll();
        Map<Long, List<RegionWelcomeConfigSchool>> schoolsByConfig = all.isEmpty()
            ? Map.of()
            : service.schoolsOf(all.stream().map(RegionWelcomeConfig::getId).toList()).stream()
                .collect(Collectors.groupingBy(RegionWelcomeConfigSchool::getConfigId));
        List<Row> configs = all.stream()
            .map(c -> {
                List<RegionWelcomeConfigSchool> schools =
                    schoolsByConfig.getOrDefault(c.getId(), List.of());
                String display = schools.isEmpty()
                    ? "（区县通用）"
                    : schools.stream()
                        .map(RegionWelcomeConfigSchool::getSchoolName)
                        .collect(Collectors.joining("、"));
                String idsCsv = schools.stream()
                    .map(RegionWelcomeConfigSchool::getSchoolId)
                    .collect(Collectors.joining(","));
                return new Row(c, service.mediaStatus(c), service.cardConfigIncomplete(c),
                    schools, display, idsCsv, service.videoMediaStatus(c));
            })
            .toList();

        List<String> cities = qrCodeRepo.findDistinctRegionCity();
        List<String> districts = qrCodeRepo.findDistinctRegionDistrict();

        // 城市 → 该城市下实际存在的门店单元（区县），供前端联动过滤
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

        // 城市 → 区县 → 学校候选（{id,name}），供前端三级联动过滤。
        // 取学校主数据表全量（未删除），而非仅已建活码的学校，便于运营为任意学校单独配置。
        Map<String, Map<String, List<Map<String, String>>>> cityDistrictSchools = new LinkedHashMap<>();
        List<Object[]> schoolRows = schoolRepo.findAllCityDistrictSchools();
        if (schoolRows != null) {
            for (Object[] row : schoolRows) {
                if (row == null || row.length < 4
                    || row[0] == null || row[1] == null || row[2] == null || row[3] == null) {
                    continue;
                }
                String city = (String) row[0];
                String district = (String) row[1];
                Map<String, String> school = new LinkedHashMap<>();
                school.put("id", (String) row[2]);
                school.put("name", (String) row[3]);
                cityDistrictSchools
                    .computeIfAbsent(city, k -> new LinkedHashMap<>())
                    .computeIfAbsent(district, k -> new ArrayList<>())
                    .add(school);
            }
        }

        model.addAttribute("configs", configs);
        model.addAttribute("cities", cities);
        model.addAttribute("districts", districts);
        model.addAttribute("cityDistricts", cityDistricts);
        model.addAttribute("cityDistrictSchools", cityDistrictSchools);
        return "admin/region-welcome";
    }

    @PostMapping("/create")
    public String create(@RequestParam(defaultValue = "") String regionCity,
                         @RequestParam(defaultValue = "") String regionDistrict,
                         @RequestParam(defaultValue = "") String welcomeText,
                         @RequestParam(defaultValue = "") String mpAppid,
                         @RequestParam(defaultValue = "") String mpPage,
                         @RequestParam(defaultValue = "") String mpTitle,
                         @RequestParam(defaultValue = "false") boolean enabled,
                         @RequestParam(value = "schoolId", required = false) List<String> schoolIds,
                         @RequestParam(value = "cover", required = false) MultipartFile cover,
                         @RequestParam(value = "video", required = false) MultipartFile video,
                         RedirectAttributes redirect) {
        try {
            RegionWelcomeConfigService.SaveResult result = service.create(
                new RegionWelcomeConfigService.ConfigForm(
                    regionCity, regionDistrict, welcomeText, mpAppid, mpPage, mpTitle, enabled, cover,
                    video, resolveSchools(schoolIds)));
            redirect.addFlashAttribute("message", saveMessage(result));
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    @PostMapping("/{id}/update")
    public String update(@PathVariable Long id,
                         @RequestParam(defaultValue = "") String regionCity,
                         @RequestParam(defaultValue = "") String regionDistrict,
                         @RequestParam(defaultValue = "") String welcomeText,
                         @RequestParam(defaultValue = "") String mpAppid,
                         @RequestParam(defaultValue = "") String mpPage,
                         @RequestParam(defaultValue = "") String mpTitle,
                         @RequestParam(defaultValue = "false") boolean enabled,
                         @RequestParam(value = "schoolId", required = false) List<String> schoolIds,
                         @RequestParam(value = "cover", required = false) MultipartFile cover,
                         @RequestParam(value = "video", required = false) MultipartFile video,
                         RedirectAttributes redirect) {
        try {
            RegionWelcomeConfigService.SaveResult result = service.update(id,
                new RegionWelcomeConfigService.ConfigForm(
                    regionCity, regionDistrict, welcomeText, mpAppid, mpPage, mpTitle, enabled, cover,
                    video, resolveSchools(schoolIds)));
            redirect.addFlashAttribute("message", saveMessage(result));
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    /**
     * 将提交的 schoolId 列表反查为 {id, name}；空列表表示区县通用。
     *
     * <p>校名一律取学校主数据里未删除的学校；主数据查不到（含已删除）即视为未知学校，
     * 由调用处 try/catch 转为 error flash。</p>
     *
     * @throws IllegalArgumentException 学校不存在或已删除
     */
    private List<RegionWelcomeConfigService.SchoolRef> resolveSchools(List<String> schoolIds) {
        if (schoolIds == null || schoolIds.isEmpty()) {
            return List.of();
        }
        Map<String, String> names = new LinkedHashMap<>();
        for (String raw : schoolIds) {
            String sid = raw == null ? "" : raw.trim();
            if (sid.isEmpty() || names.containsKey(sid)) {
                continue;
            }
            String name = schoolRepo.findBySchoolIdAndDeletedFalse(sid)
                .map(School::getSchoolName)
                .filter(n -> n != null && !n.isBlank())
                .orElse(null);
            if (name == null) {
                throw new IllegalArgumentException("学校不存在或已删除：" + sid);
            }
            names.put(sid, name);
        }
        return names.entrySet().stream()
            .map(e -> new RegionWelcomeConfigService.SchoolRef(e.getKey(), e.getValue()))
            .toList();
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            service.delete(id);
            redirect.addFlashAttribute("message", "地区欢迎语配置已删除");
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    @PostMapping("/{id}/reupload-cover")
    public String reuploadCover(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            boolean ok = service.reuploadCover(id);
            if (ok) {
                redirect.addFlashAttribute("message", "封面素材已重新上传");
            } else {
                redirect.addFlashAttribute("error", "重新上传失败：请确认封面文件存在后重试");
            }
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    @PostMapping("/{id}/reupload-video")
    public String reuploadVideo(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            boolean ok = service.reuploadVideo(id);
            if (ok) {
                redirect.addFlashAttribute("message", "视频素材已重新上传");
            } else {
                redirect.addFlashAttribute("error", "重新上传失败：请确认视频文件存在后重试");
            }
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    @PostMapping("/{id}/remove-video")
    public String removeVideo(@PathVariable Long id, RedirectAttributes redirect) {
        try {
            boolean removed = service.removeVideo(id);
            if (removed) {
                redirect.addFlashAttribute("message", "已移除欢迎视频，之后的新客户不再收到视频");
            } else {
                redirect.addFlashAttribute("error", "该配置没有视频可移除");
            }
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("error", e.getMessage());
        }
        return "redirect:/admin/region-welcome";
    }

    private static String saveMessage(RegionWelcomeConfigService.SaveResult result) {
        if (result.mediaUploadFailed() && result.videoUploadFailed()) {
            return "封面与视频素材上传失败，可稍后点『重新上传』";
        }
        if (result.videoUploadFailed()) {
            return "视频已保存，但企微素材上传失败，可稍后点『重新上传视频』";
        }
        if (result.mediaUploadFailed()) {
            return "封面已保存，但企微素材上传失败，可稍后点『重新上传封面』";
        }
        return "地区欢迎语配置已保存";
    }
}
