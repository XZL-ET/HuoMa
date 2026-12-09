package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocSubmission;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 文书提交数据访问层。
 *
 * <p>统计/明细/疑似重复查询均只取 {@code voided = false}；日期区间为半开区间
 * （{@code from} 含、{@code toExclusive} 不含），由服务层把「含结束日」换算为
 * {@code 结束日 + 1 天的 0 点}。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
public interface DocSubmissionRepository extends JpaRepository<DocSubmission, Long> {

    /** 按查看令牌查找（成稿页无鉴权访问）。 */
    Optional<DocSubmission> findByViewToken(String viewToken);

    /** 某客户在某活码下的全部有效提交，按提交时间升序。 */
    List<DocSubmission> findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(Long customerId, Long qrCodeId);

    /** 某客户在某活码下的有效提交（疑似重复排查用，{@code from} 为空不限时间）。 */
    @Query("SELECT d FROM DocSubmission d WHERE d.voided = false "
        + "AND d.customerId = :customerId AND d.qrCodeId = :qrCodeId "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "ORDER BY d.submittedAt DESC")
    List<DocSubmission> findByCustomerIdAndQrCodeIdAndVoidedFalse(
        @Param("customerId") Long customerId,
        @Param("qrCodeId") Long qrCodeId,
        @Param("from") LocalDateTime from);

    /** 是否已存在该去重键的有效提交占位。 */
    boolean existsByDedupKey(String dedupKey);

    /** 按去重键查找提交。 */
    Optional<DocSubmission> findByDedupKey(String dedupKey);

    /** 超过宽限期仍无成稿的有效提交（异步生成兜底补偿用），一次取最旧的 50 条。 */
    List<DocSubmission> findTop50ByPdfKeyIsNullAndVoidedFalseAndSubmittedAtBeforeOrderBySubmittedAtAsc(
        LocalDateTime cutoff);

    // ==================== 统计与明细 ====================

    /**
     * 按（市、区县、学校、年级、班级）分组汇总有效份数与去重家长数。
     *
     * <p>返回列：{@code [regionCity, regionDistrict, schoolName, grade, className,
     * count(*), count(distinct customerId)]}。分组值为 NULL 时按 NULL 归组。</p>
     */
    @Query("SELECT d.regionCity, d.regionDistrict, d.schoolName, d.grade, d.className, "
        + "count(d), count(distinct d.customerId) FROM DocSubmission d "
        + "WHERE d.voided = false "
        + "AND (:city IS NULL OR d.regionCity = :city) "
        + "AND (:district IS NULL OR d.regionDistrict = :district) "
        + "AND (:school IS NULL OR d.schoolName = :school) "
        + "AND (:grade IS NULL OR d.grade = :grade) "
        + "AND (:className IS NULL OR d.className = :className) "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "AND (:toExclusive IS NULL OR d.submittedAt < :toExclusive) "
        + "GROUP BY d.regionCity, d.regionDistrict, d.schoolName, d.grade, d.className "
        + "ORDER BY d.regionCity, d.regionDistrict, d.schoolName, d.grade, d.className")
    List<Object[]> aggregate(@Param("city") String city,
                             @Param("district") String district,
                             @Param("school") String school,
                             @Param("grade") String grade,
                             @Param("className") String className,
                             @Param("from") LocalDateTime from,
                             @Param("toExclusive") LocalDateTime toExclusive);

    /** 分页查询有效提交明细，按提交时间倒序。 */
    @Query("SELECT d FROM DocSubmission d WHERE d.voided = false "
        + "AND (:city IS NULL OR d.regionCity = :city) "
        + "AND (:district IS NULL OR d.regionDistrict = :district) "
        + "AND (:school IS NULL OR d.schoolName = :school) "
        + "AND (:grade IS NULL OR d.grade = :grade) "
        + "AND (:className IS NULL OR d.className = :className) "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "AND (:toExclusive IS NULL OR d.submittedAt < :toExclusive) "
        + "ORDER BY d.submittedAt DESC")
    Page<DocSubmission> search(@Param("city") String city,
                               @Param("district") String district,
                               @Param("school") String school,
                               @Param("grade") String grade,
                               @Param("className") String className,
                               @Param("from") LocalDateTime from,
                               @Param("toExclusive") LocalDateTime toExclusive,
                               Pageable pageable);

    /** 不分页查询有效提交明细（导出用），按提交时间倒序。 */
    @Query("SELECT d FROM DocSubmission d WHERE d.voided = false "
        + "AND (:city IS NULL OR d.regionCity = :city) "
        + "AND (:district IS NULL OR d.regionDistrict = :district) "
        + "AND (:school IS NULL OR d.schoolName = :school) "
        + "AND (:grade IS NULL OR d.grade = :grade) "
        + "AND (:className IS NULL OR d.className = :className) "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "AND (:toExclusive IS NULL OR d.submittedAt < :toExclusive) "
        + "ORDER BY d.submittedAt DESC")
    List<DocSubmission> searchAll(@Param("city") String city,
                                  @Param("district") String district,
                                  @Param("school") String school,
                                  @Param("grade") String grade,
                                  @Param("className") String className,
                                  @Param("from") LocalDateTime from,
                                  @Param("toExclusive") LocalDateTime toExclusive);

    // ==================== 筛选项（去重） ====================

    @Query("SELECT DISTINCT d.regionCity FROM DocSubmission d "
        + "WHERE d.voided = false AND d.regionCity IS NOT NULL ORDER BY d.regionCity")
    List<String> findDistinctCities();

    @Query("SELECT DISTINCT d.regionDistrict FROM DocSubmission d "
        + "WHERE d.voided = false AND d.regionDistrict IS NOT NULL ORDER BY d.regionDistrict")
    List<String> findDistinctDistricts();

    @Query("SELECT DISTINCT d.regionCity, d.regionDistrict FROM DocSubmission d "
        + "WHERE d.voided = false AND d.regionCity IS NOT NULL AND d.regionDistrict IS NOT NULL "
        + "ORDER BY d.regionCity, d.regionDistrict")
    List<Object[]> findDistinctDistrictPairs();

    @Query("SELECT DISTINCT d.schoolName FROM DocSubmission d "
        + "WHERE d.voided = false AND d.schoolName IS NOT NULL ORDER BY d.schoolName")
    List<String> findDistinctSchools();

    @Query("SELECT DISTINCT d.grade FROM DocSubmission d "
        + "WHERE d.voided = false AND d.grade IS NOT NULL ORDER BY d.grade")
    List<String> findDistinctGrades();

    @Query("SELECT DISTINCT d.className FROM DocSubmission d "
        + "WHERE d.voided = false AND d.className IS NOT NULL ORDER BY d.className")
    List<String> findDistinctClasses();

    // ==================== 疑似重复 ====================

    /**
     * 同校、同年级、同班、同姓名的多份有效提交分组。
     *
     * <p>返回列：{@code [schoolName, grade, className, studentNameNorm, count]}；
     * 仅返回份数 &gt; 1 的组。{@code from} 为空表示不限时间。</p>
     */
    @Query("SELECT d.schoolName, d.grade, d.className, d.studentNameNorm, count(d) "
        + "FROM DocSubmission d WHERE d.voided = false "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "GROUP BY d.schoolName, d.grade, d.className, d.studentNameNorm "
        + "HAVING count(d) > 1 "
        + "ORDER BY count(d) DESC")
    List<Object[]> findDuplicateStudents(@Param("from") LocalDateTime from);

    /**
     * 同客户、同活码的多份有效提交分组。
     *
     * <p>返回列：{@code [customerId, qrCodeId, count]}；仅返回份数 &gt; 1 的组。
     * {@code from} 为空表示不限时间。</p>
     */
    @Query("SELECT d.customerId, d.qrCodeId, count(d) "
        + "FROM DocSubmission d WHERE d.voided = false AND d.qrCodeId IS NOT NULL "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "GROUP BY d.customerId, d.qrCodeId "
        + "HAVING count(d) > 1 "
        + "ORDER BY count(d) DESC")
    List<Object[]> findDuplicateCustomerQr(@Param("from") LocalDateTime from);

    /**
     * 按「学校+年级+班级+规范化姓名」取同组有效提交（支持 grade/className 为 NULL）。
     *
     * <p>{@code from} 与分组查询保持同一时间窗，避免把窗口外的旧提交混入疑似重复组。</p>
     */
    @Query("SELECT d FROM DocSubmission d WHERE d.voided = false "
        + "AND ((:schoolName IS NULL AND d.schoolName IS NULL) OR d.schoolName = :schoolName) "
        + "AND ((:grade IS NULL AND d.grade IS NULL) OR d.grade = :grade) "
        + "AND ((:className IS NULL AND d.className IS NULL) OR d.className = :className) "
        + "AND d.studentNameNorm = :studentNameNorm "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "ORDER BY d.submittedAt DESC")
    List<DocSubmission> findBySchoolNameAndGradeAndClassNameAndStudentNameNormAndVoidedFalse(
        @Param("schoolName") String schoolName,
        @Param("grade") String grade,
        @Param("className") String className,
        @Param("studentNameNorm") String studentNameNorm,
        @Param("from") LocalDateTime from);

    // ==================== 已作废（恢复入口） ====================

    /** 分页查询已作废提交，筛选维度与明细一致，按作废时间倒序。 */
    @Query("SELECT d FROM DocSubmission d WHERE d.voided = true "
        + "AND (:city IS NULL OR d.regionCity = :city) "
        + "AND (:district IS NULL OR d.regionDistrict = :district) "
        + "AND (:school IS NULL OR d.schoolName = :school) "
        + "AND (:grade IS NULL OR d.grade = :grade) "
        + "AND (:className IS NULL OR d.className = :className) "
        + "AND (:from IS NULL OR d.submittedAt >= :from) "
        + "AND (:toExclusive IS NULL OR d.submittedAt < :toExclusive) "
        + "ORDER BY d.voidedAt DESC")
    Page<DocSubmission> searchVoided(@Param("city") String city,
                                     @Param("district") String district,
                                     @Param("school") String school,
                                     @Param("grade") String grade,
                                     @Param("className") String className,
                                     @Param("from") LocalDateTime from,
                                     @Param("toExclusive") LocalDateTime toExclusive,
                                     Pageable pageable);
}
