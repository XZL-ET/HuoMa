package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.SchoolSupervisionPhone;
import com.bookstore.qrcode.repository.SchoolSupervisionPhoneRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 学校监督电话服务：独立于 school 主数据，运营手填，缺失时前台显示「—」。
 */
@Service
@RequiredArgsConstructor
public class SchoolSupervisionPhoneService {

    private final SchoolSupervisionPhoneRepository repo;

    /** 按学校业务 ID 查电话；未配置或空值返回空。 */
    public Optional<String> findPhone(String schoolId) {
        if (isBlank(schoolId)) {
            return Optional.empty();
        }
        return repo.findBySchoolId(schoolId.trim())
            .map(SchoolSupervisionPhone::getPhone)
            .map(String::trim)
            .filter(phone -> !phone.isEmpty());
    }

    /** 批量查电话：schoolId → phone，跳过未配置/空值。 */
    public Map<String, String> findPhones(Collection<String> schoolIds) {
        Map<String, String> result = new LinkedHashMap<>();
        if (schoolIds == null || schoolIds.isEmpty()) {
            return result;
        }
        List<SchoolSupervisionPhone> rows = repo.findBySchoolIdIn(schoolIds);
        if (rows == null) {
            return result;
        }
        for (SchoolSupervisionPhone row : rows) {
            if (row.getSchoolId() != null && row.getPhone() != null && !row.getPhone().isBlank()) {
                result.put(row.getSchoolId(), row.getPhone().trim());
            }
        }
        return result;
    }

    /**
     * 保存或清空学校监督电话：空白 phone 删除记录，其余 trim 后写入（不存在则新建）。
     *
     * @param schoolId 学校业务 ID，不可为空
     * @param phone    监督电话；空白表示删除
     */
    @Transactional
    public void upsert(String schoolId, String phone) {
        if (isBlank(schoolId)) {
            throw new IllegalArgumentException("学校 ID 不能为空");
        }
        String id = schoolId.trim();
        Optional<SchoolSupervisionPhone> existing = repo.findBySchoolId(id);
        String trimmed = phone == null ? null : phone.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            existing.ifPresent(repo::delete);
            return;
        }
        SchoolSupervisionPhone row = existing
            .orElseGet(() -> SchoolSupervisionPhone.builder().schoolId(id).build());
        row.setPhone(trimmed);
        repo.save(row);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
