package com.energy.iot.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SunSpec 官方模型目录：从 classpath 的 JSON 定义加载，不在 Java 里手写点位。
 *
 * <p>定义直接取自 SunSpec Alliance 官方仓库 github.com/sunspec/models 的
 * json/model_*.json。点位偏移由 points 顺序累加得到（16/32 位混排），
 * L = 总寄存器数 - 2（不含 [ID][L] 头）。模型链遍历与 sunssf 换算见
 * {@link SunSpecCodec}。</p>
 */
@Component
public class SunSpecModelCatalog {

    public record PointDef(String name, int offset, String type, int size, String sf, String units) {
    }

    public record ModelDef(int id, String label, int length, List<PointDef> points) {
        /** 按官方字段名找点位；找不到即拒绝解码（不猜点位）。 */
        public PointDef point(String name) {
            return points.stream()
                    .filter(p -> p.name().equals(name))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "SunSpec 模型 " + id + " 无点位 " + name));
        }
    }

    /** 当前内置的模型；新增模型只需放 JSON 并在此登记 ID。 */
    private static final List<Integer> BUILTIN_IDS = List.of(1, 101, 103, 203);

    private final Map<Integer, ModelDef> definitions;

    @Getter
    private final boolean loaded;

    public SunSpecModelCatalog() {
        ObjectMapper mapper = new ObjectMapper();
        Map<Integer, ModelDef> loadedDefs = new HashMap<>();
        for (int id : BUILTIN_IDS) {
            String resource = "sunspec/models/model_" + id + ".json";
            try (InputStream in = new ClassPathResource(resource).getInputStream()) {
                JsonNode group = mapper.readTree(in).path("group");
                List<PointDef> points = new ArrayList<>();
                int offset = 0;
                for (JsonNode p : group.path("points")) {
                    int size = p.path("size").asInt(1);
                    JsonNode sf = p.get("sf");
                    points.add(new PointDef(
                            p.path("name").asText(),
                            offset,
                            p.path("type").asText("uint16"),
                            size,
                            sf != null && !sf.isNull() ? sf.asText() : null,
                            p.path("units").asText("")));
                    offset += size;
                }
                if (offset < 2) {
                    throw new IllegalStateException("SunSpec 模型 " + id + " 寄存器数异常: " + offset);
                }
                loadedDefs.put(id, new ModelDef(id, group.path("label").asText(""),
                        offset - 2, List.copyOf(points)));
            } catch (IOException e) {
                throw new IllegalStateException("无法加载 SunSpec 官方模型定义: " + resource, e);
            }
        }
        this.definitions = Map.copyOf(loadedDefs);
        this.loaded = !definitions.isEmpty();
    }

    /** 官方定义中不存在的模型 ID 返回 null，调用方按 L 跳过（前向兼容）。 */
    public ModelDef get(int modelId) {
        return definitions.get(modelId);
    }
}
