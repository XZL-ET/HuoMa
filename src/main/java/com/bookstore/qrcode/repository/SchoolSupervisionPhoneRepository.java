package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.SchoolSupervisionPhone;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 学校监督电话数据访问层。
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
public interface SchoolSupervisionPhoneRepository extends JpaRepository<SchoolSupervisionPhone, Long> {

    /** 按学校业务 ID 查找电话。 */
    Optional<SchoolSupervisionPhone> findBySchoolId(String schoolId);

    /** 按学校业务 ID 批量查找电话。 */
    List<SchoolSupervisionPhone> findBySchoolIdIn(Collection<String> schoolIds);
}
