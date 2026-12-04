package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 文书模板数据访问层。
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
public interface DocTemplateRepository extends JpaRepository<DocTemplate, Long> {

    /** 按模板名查找。 */
    Optional<DocTemplate> findByName(String name);

    /** 除指定 id 外是否已存在同名模板（编辑时校验唯一性）。 */
    boolean existsByNameAndIdNot(String name, Long id);

    /** 按模板名升序返回全部模板。 */
    List<DocTemplate> findAllByOrderByNameAsc();
}
