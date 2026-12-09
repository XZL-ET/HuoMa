package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.FileStorageService;
import com.bookstore.qrcode.service.TagService;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文书模板后台：列表、构建器编辑页、CRUD 与标签组候选接口。
 *
 * <p>操作人取自 {@link Authentication#getName()}，创建/更新/删除的审计日志由
 * {@link DocTemplateService} 写入。
 */
@Slf4j
@Controller
@RequestMapping("/admin/doc-templates")
@RequiredArgsConstructor
public class AdminDocTemplateController {

    private final DocTemplateService templateService;
    private final TagService tagService;
    private final ObjectMapper objectMapper;
    private final FileStorageService fileStorageService;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("templates", templateService.listAll());
        return "admin/doc-templates";
    }

    @GetMapping("/create")
    public String createForm(Model model) {
        populateEditor(model, null);
        return "admin/doc-template-edit";
    }

    @PostMapping("/create")
    public String create(@RequestParam String name,
                         @RequestParam(required = false) String description,
                         @RequestParam String title,
                         @RequestParam(required = false) String subtitle,
                         @RequestParam(required = false) String cardTitle,
                         @RequestParam(required = false) String cardDesc,
                         @RequestParam(required = false) MultipartFile cardPicFile,
                         @RequestParam(required = false) String existingCardPicUrl,
                         @RequestParam String schemaJson,
                         @RequestParam(required = false) String footerText,
                         Authentication authentication,
                         Model model,
                         RedirectAttributes redirect) {
        String cardPicUrl = null;
        try {
            String newPicUrl = fileStorageService.store(cardPicFile, "card-pics");
            cardPicUrl = newPicUrl != null ? newPicUrl : existingCardPicUrl;
            templateService.create(name, description, title, subtitle, cardTitle, cardDesc, cardPicUrl,
                schemaJson, footerText, operator(authentication));
            redirect.addFlashAttribute("message", "文书模板创建成功");
            return "redirect:/admin/doc-templates";
        } catch (Exception e) {
            log.warn("创建文书模板失败", e);
            cardPicUrl = cardPicUrl != null ? cardPicUrl : existingCardPicUrl;
            model.addAttribute("error", messageOf(e));
            populateEditor(model, draft(null, name, description, title, subtitle, cardTitle, cardDesc,
                cardPicUrl, schemaJson, footerText));
            return "admin/doc-template-edit";
        }
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable Long id, Model model) {
        populateEditor(model, templateService.get(id));
        return "admin/doc-template-edit";
    }

    @PostMapping("/{id}/update")
    public String update(@PathVariable Long id,
                         @RequestParam String name,
                         @RequestParam(required = false) String description,
                         @RequestParam String title,
                         @RequestParam(required = false) String subtitle,
                         @RequestParam(required = false) String cardTitle,
                         @RequestParam(required = false) String cardDesc,
                         @RequestParam(required = false) MultipartFile cardPicFile,
                         @RequestParam(required = false) String existingCardPicUrl,
                         @RequestParam String schemaJson,
                         @RequestParam(required = false) String footerText,
                         Authentication authentication,
                         Model model,
                         RedirectAttributes redirect) {
        String cardPicUrl = null;
        try {
            String newPicUrl = fileStorageService.store(cardPicFile, "card-pics");
            // 新上传的图片优先；未上传则保留原有图片
            cardPicUrl = newPicUrl != null ? newPicUrl : existingCardPicUrl;
            templateService.update(id, name, description, title, subtitle, cardTitle, cardDesc, cardPicUrl,
                schemaJson, footerText, operator(authentication));
            redirect.addFlashAttribute("message", "文书模板已更新");
            return "redirect:/admin/doc-templates";
        } catch (Exception e) {
            log.warn("更新文书模板失败: id={}", id, e);
            cardPicUrl = cardPicUrl != null ? cardPicUrl : existingCardPicUrl;
            model.addAttribute("error", messageOf(e));
            populateEditor(model, draft(id, name, description, title, subtitle, cardTitle, cardDesc,
                cardPicUrl, schemaJson, footerText));
            return "admin/doc-template-edit";
        }
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable Long id, Authentication authentication, RedirectAttributes redirect) {
        try {
            templateService.delete(id, operator(authentication));
            redirect.addFlashAttribute("message", "文书模板已删除");
        } catch (Exception e) {
            log.warn("删除文书模板失败: id={}", id, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return "redirect:/admin/doc-templates";
    }

    /** 企微当前标签组名，供构建器「标签组名」输入框 datalist 候选。 */
    @GetMapping("/wecom-tag-groups")
    @ResponseBody
    public Map<String, Object> wecomTagGroups() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("groups", tagService.listWecomGroupNames());
        return result;
    }

    /** 构建器编辑页所需数据：可选模板列表、当前 schema、标签组候选。 */
    private void populateEditor(Model model, DocTemplate template) {
        model.addAttribute("template", template);
        model.addAttribute("templatesJson", templatesJson());
        model.addAttribute("schemaJson", template != null ? template.getSchemaJson() : "");
        model.addAttribute("tagGroups", tagService.listWecomGroupNames());
    }

    private String templatesJson() {
        try {
            return objectMapper.writeValueAsString(templateService.listAll());
        } catch (Exception e) {
            log.warn("序列化文书模板列表失败", e);
            return "[]";
        }
    }

    /** 保存校验失败时按刚提交的内容回填编辑器，用户无需重新编排。id 为 null 表示新建。 */
    private static DocTemplate draft(Long id, String name, String description, String title, String subtitle,
                                     String cardTitle, String cardDesc, String cardPicUrl,
                                     String schemaJson, String footerText) {
        return DocTemplate.builder()
            .id(id).name(name).description(description).title(title).subtitle(subtitle)
            .cardTitle(cardTitle).cardDesc(cardDesc).cardPicUrl(cardPicUrl)
            .schemaJson(schemaJson).footerText(footerText)
            .build();
    }

    private static String operator(Authentication authentication) {
        return authentication != null && authentication.getName() != null
            ? authentication.getName() : "system";
    }

    private static String messageOf(Exception e) {
        return e.getMessage() != null ? e.getMessage() : "操作失败，请稍后重试";
    }
}
