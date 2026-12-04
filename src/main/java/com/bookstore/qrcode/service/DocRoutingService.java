package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 文书发送路由：判断活码所在「市 + 区县」是否启用文书表单，并生成企微卡片内容。
 *
 * <p>命中规则：活码的 {@code regionCity/regionDistrict} 存在已启用地区配置，且配置引用的模板存在。
 * 卡片文案优先取模板 {@code cardTitle/cardDesc}，为空时回退默认；链接带
 * {@code HMAC 签名}，家长无需登录即可直接打开文书页。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Service
public class DocRoutingService {

    /** 默认卡片标题。 */
    static final String DEFAULT_TITLE = "请签署意向确认单";
    /** 默认卡片描述。 */
    static final String DEFAULT_DESC = "请点击阅读政策并完成签字";

    /** 发送卡片所需的内容；{@code picUrl} 保持模板原值（可能为相对路径），由发送方补全域名。 */
    public record DocCard(String title, String desc, String picUrl, String url) {
    }

    private final DocRegionConfigService regionConfigService;
    private final DocTemplateRepository templateRepo;
    private final DocLinkSigner linkSigner;
    private final String baseUrl;

    public DocRoutingService(DocRegionConfigService regionConfigService,
                             DocTemplateRepository templateRepo,
                             DocLinkSigner linkSigner,
                             @Value("${app.base-url:https://your-domain.com}") String baseUrl) {
        this.regionConfigService = regionConfigService;
        this.templateRepo = templateRepo;
        this.linkSigner = linkSigner;
        this.baseUrl = baseUrl;
    }

    /**
     * 查找活码对应的文书卡片；未启用地区、模板缺失或关键参数缺失时返回空。
     *
     * @param qr         活码（需有 id 与地区字段）
     * @param customerId 内部客户 ID，用于签名与链接参数
     */
    public Optional<DocCard> findCard(QrCode qr, Long customerId) {
        if (qr == null || qr.getId() == null || customerId == null) {
            return Optional.empty();
        }
        Optional<DocRegionConfig> regionOpt =
            regionConfigService.findEnabled(qr.getRegionCity(), qr.getRegionDistrict());
        if (regionOpt.isEmpty()) {
            return Optional.empty();
        }
        DocTemplate template = templateRepo.findById(regionOpt.get().getTemplateId()).orElse(null);
        if (template == null) {
            return Optional.empty();
        }

        String title = isBlank(template.getCardTitle()) ? DEFAULT_TITLE : template.getCardTitle().trim();
        String desc = isBlank(template.getCardDesc()) ? DEFAULT_DESC : template.getCardDesc().trim();
        String picUrl = isBlank(template.getCardPicUrl()) ? null : template.getCardPicUrl().trim();
        String url = joinBase() + "/doc/" + qr.getId()
            + "?c=" + customerId + "&sig=" + linkSigner.sign(qr.getId(), customerId);
        return Optional.of(new DocCard(title, desc, picUrl, url));
    }

    /** baseUrl 去掉末尾斜杠，避免与路径首斜杠拼出 {@code //}。 */
    private String joinBase() {
        return baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
