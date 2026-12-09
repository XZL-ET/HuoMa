-- 文书 PDF 异步生成兜底扫描：按 (pdf_key, submitted_at) 定位滞留提交
ALTER TABLE doc_submission
    ADD KEY idx_doc_sub_pdf_sweep (pdf_key, submitted_at);
