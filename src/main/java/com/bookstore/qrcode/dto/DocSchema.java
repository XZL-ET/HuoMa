package com.bookstore.qrcode.dto;

import java.util.ArrayList;
import java.util.List;

/**
 * 地区文书模板的 schema 模型（分节 + 块）。
 *
 * <p>由 {@link com.bookstore.qrcode.service.DocSchemaParser} 解析与校验；后续后台构建器、
 * 家长页渲染、PDF 生成、标签回写均消费本模型。所有方法按声明顺序返回，不做排序。
 */
public record DocSchema(List<Section> sections) {

    public static final String KIND_TEXT = "TEXT";
    public static final String KIND_FILE = "FILE";
    public static final String KIND_PHONE = "PHONE";

    public record Section(String title, List<Block> blocks) {
    }

    public record Block(String type,
                        String name,
                        String label,
                        String input,
                        Boolean required,
                        List<String> options,
                        String placeholder,
                        Integer maxLength,
                        TagRule tag,
                        String key,
                        String source,
                        String text,
                        String mode,
                        boolean byGrade,
                        boolean fullWidth) {
    }

    public record TagRule(Boolean enabled, String group) {
    }

    public record Variable(String key, String label, String kind, boolean byGrade) {
    }

    public record TagSpec(String fieldName, String group) {
    }

    /** 全部 {@code field} 块的 name，按声明顺序。 */
    public List<String> fieldNames() {
        List<String> names = new ArrayList<>();
        for (Block block : allBlocks()) {
            if ("field".equals(block.type()) && block.name() != null) {
                names.add(block.name());
            }
        }
        return names;
    }

    /** 仅 {@code input=standard} 且 name ∈ school/grade/class 的字段，按声明顺序。 */
    public List<String> standardFields() {
        List<String> names = new ArrayList<>();
        for (Block block : allBlocks()) {
            if ("field".equals(block.type())
                && "standard".equals(block.input())
                && ("school".equals(block.name()) || "grade".equals(block.name()) || "class".equals(block.name()))) {
                names.add(block.name());
            }
        }
        return names;
    }

    /**
     * 模板声明的地区变量，按声明顺序：regionText→TEXT、link→FILE、readonly→PHONE。
     * readonly 无 key，以 source 作为变量 key。
     */
    public List<Variable> variables() {
        List<Variable> vars = new ArrayList<>();
        for (Block block : allBlocks()) {
            switch (block.type() == null ? "" : block.type()) {
                case "regionText" -> vars.add(new Variable(block.key(), block.label(), KIND_TEXT, false));
                case "link" -> vars.add(new Variable(block.key(), block.label(), KIND_FILE, block.byGrade()));
                case "readonly" -> vars.add(new Variable(block.source(), block.label(), KIND_PHONE, false));
                default -> {
                }
            }
        }
        return vars;
    }

    /** 需要回写企微标签的字段，按声明顺序。grade/class 缺省启用，组名为「年级」「班级」。 */
    public List<TagSpec> tagSpecs() {
        List<TagSpec> specs = new ArrayList<>();
        for (Block block : allBlocks()) {
            if (!"field".equals(block.type()) || block.name() == null) {
                continue;
            }
            if (!tagEnabled(block)) {
                continue;
            }
            String group = tagGroup(block);
            if (group != null) {
                specs.add(new TagSpec(block.name(), group));
            }
        }
        return specs;
    }

    public String consentKey(int sectionIndex, int blockIndex) {
        return "consent:" + sectionIndex + ":" + blockIndex;
    }

    public String dateKey(int sectionIndex, int blockIndex) {
        return "date:" + sectionIndex + ":" + blockIndex;
    }

    private List<Block> allBlocks() {
        List<Block> blocks = new ArrayList<>();
        if (sections == null) {
            return blocks;
        }
        for (Section section : sections) {
            if (section != null && section.blocks() != null) {
                for (Block block : section.blocks()) {
                    if (block != null) {
                        blocks.add(block);
                    }
                }
            }
        }
        return blocks;
    }

    private static boolean tagEnabled(Block block) {
        if (block.tag() != null && block.tag().enabled() != null) {
            return block.tag().enabled();
        }
        return isDefaultTagField(block.name());
    }

    private static String tagGroup(Block block) {
        if (block.tag() != null && block.tag().group() != null && !block.tag().group().isBlank()) {
            return block.tag().group();
        }
        if ("grade".equals(block.name())) {
            return "年级";
        }
        if ("class".equals(block.name())) {
            return "班级";
        }
        return null;
    }

    private static boolean isDefaultTagField(String name) {
        return "grade".equals(name) || "class".equals(name);
    }
}
