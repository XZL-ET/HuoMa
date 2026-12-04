package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocSubmission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 文书提交数据访问层。
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
public interface DocSubmissionRepository extends JpaRepository<DocSubmission, Long> {

    /** 按查看令牌查找（成稿页无鉴权访问）。 */
    Optional<DocSubmission> findByViewToken(String viewToken);

    /** 某客户在某活码下的全部有效提交，按提交时间升序。 */
    List<DocSubmission> findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(Long customerId, Long qrCodeId);

    /** 是否已存在该去重键的有效提交占位。 */
    boolean existsByDedupKey(String dedupKey);

    /** 按去重键查找提交。 */
    Optional<DocSubmission> findByDedupKey(String dedupKey);
}
