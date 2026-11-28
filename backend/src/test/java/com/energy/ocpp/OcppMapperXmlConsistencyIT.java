package com.energy.ocpp;

import com.energy.integration.AbstractIT;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.io.StringReader;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复审 Mapper XML 迁移回归 + V94 真实 PG DDL 回归。
 *
 * <p>① 遍历 19 份 Mapper XML 的 namespace 与 statement id，断言在真实 MyBatis
 * {@code Configuration} 中均可解析、无重复、无孤儿；
 * ② 用 Zonky 进程内真实 PostgreSQL 查系统目录，确认 V94 的
 * {@code charge_session.ocpp_transaction_id} 列、{@code uk_charge_session_ocpp_tx}
 * UNIQUE 部分索引生效，且 DO 块未误删含 version_no 的版本化唯一索引。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15",
        "energy.simulator.enabled=false",
        "energy.bus.enabled=false",
        "mqtt.enabled=false",
        "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000",
        "energy.ocpp.compensation-enabled=false",
        "energy.ocpp.receipt-purge-enabled=false",
        "energy.tenant-module.cache-ttl-seconds=0"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OcppMapperXmlConsistencyIT extends AbstractIT {

    private static final Set<String> STATEMENT_TAGS = Set.of("select", "insert", "update", "delete");

    @Autowired
    private SqlSessionFactory sqlSessionFactory;

    @Test
    @DisplayName("19 个 Mapper XML 的 namespace + statement id 全部可在 MyBatis Configuration 解析，无重复/无孤儿")
    void allMapperStatementsResolve() throws Exception {
        Resource[] resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:/mapper/**/*.xml");
        assertEquals(19, resources.length, "mapper XML 文件数应为 19");

        Configuration configuration = sqlSessionFactory.getConfiguration();
        Set<String> all = new HashSet<>();
        int statementCount = 0;
        for (Resource resource : resources) {
            Document doc = parse(resource);
            Element root = doc.getDocumentElement();
            String namespace = root.getAttribute("namespace");
            assertFalse(namespace.isBlank(), resource + " 缺少 namespace");
            NodeList children = root.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node n = children.item(i);
                if (n.getNodeType() != Node.ELEMENT_NODE) {
                    continue;
                }
                Element e = (Element) n;
                if (!STATEMENT_TAGS.contains(e.getTagName())) {
                    continue;  // <sql>/<resultMap> 等不是 statement，跳过
                }
                String id = e.getAttribute("id");
                assertFalse(id.isBlank(), namespace + " 下有 statement 缺 id");
                String fqId = namespace + "." + id;
                assertTrue(all.add(fqId), "重复 statement id: " + fqId);
                assertTrue(configuration.hasStatement(fqId),
                        "XML statement 未在 MyBatis Configuration 注册（孤儿）: " + fqId);
                statementCount++;
            }
        }
        assertTrue(statementCount >= 40, "应解析出足够数量的 statement，实际=" + statementCount);
    }

    @Test
    @DisplayName("M-01/B-01 新增 statement 已在 Configuration 中可解析")
    void newlyAddedStatementsResolve() {
        Configuration configuration = sqlSessionFactory.getConfiguration();
        assertTrue(configuration.hasStatement(
                        "com.energy.ocpp.mapper.OcppMessageReceiptMapper.deleteReservation"),
                "M-01 占位清理 deleteReservation 必须可解析");
        assertTrue(configuration.hasStatement(
                        "com.energy.ocpp.mapper.OcppTransactionMapper.selectPendingBilling"),
                "B-01 补偿扫描 selectPendingBilling 必须可解析");
    }

    @Test
    @DisplayName("V94：charge_session.ocpp_transaction_id 列存在（BIGINT）")
    void v94AddsOcppTransactionIdColumn() {
        Integer cnt = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_name = 'charge_session' AND column_name = 'ocpp_transaction_id'
                """, Integer.class);
        assertEquals(Integer.valueOf(1), cnt, "V94 必须新增 charge_session.ocpp_transaction_id 列");
        String type = jdbcTemplate.queryForObject("""
                SELECT data_type FROM information_schema.columns
                WHERE table_name = 'charge_session' AND column_name = 'ocpp_transaction_id'
                """, String.class);
        assertEquals("bigint", type, "列类型必须是 BIGINT（存 ocpp_transaction.id 数字主键）");
    }

    @Test
    @DisplayName("V94：uk_charge_session_ocpp_tx 是 UNIQUE 部分索引（谓词 ocpp_transaction_id IS NOT NULL）")
    void v94CreatesUniquePartialIndex() {
        Integer uniqueCount = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
                WHERE c.relname = 'uk_charge_session_ocpp_tx' AND i.indisunique = true
                """, Integer.class);
        assertEquals(Integer.valueOf(1), uniqueCount, "uk_charge_session_ocpp_tx 必须是 UNIQUE 索引");

        List<String> predicates = jdbcTemplate.queryForList("""
                SELECT pg_get_expr(i.indpred, i.indrelid) FROM pg_index i
                JOIN pg_class c ON c.oid = i.indexrelid
                WHERE c.relname = 'uk_charge_session_ocpp_tx'
                """, String.class);
        assertEquals(1, predicates.size());
        String predicate = predicates.get(0);
        assertTrue(predicate != null && predicate.contains("ocpp_transaction_id")
                        && predicate.toUpperCase().contains("IS NOT NULL"),
                "必须是带 ocpp_transaction_id IS NOT NULL 谓词的部分索引，实际=" + predicate);

        List<String> defs = jdbcTemplate.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE indexname = 'uk_charge_session_ocpp_tx'", String.class);
        assertEquals(1, defs.size());
        assertTrue(defs.get(0).contains("tenant_id") && defs.get(0).contains("ocpp_transaction_id"),
                "唯一键列应为 (tenant_id, ocpp_transaction_id)，实际=" + defs.get(0));
    }

    @Test
    @DisplayName("V94 DO 块未误删含 version_no 的版本化唯一索引（thing_register_map / sunspec_point_map）")
    void v94PreservesVersionedUniqueIndexes() {
        for (String index : List.of(
                "uk_thing_register_map_version_metric",
                "uk_sunspec_point_map_version_point")) {
            List<String> defs = jdbcTemplate.queryForList(
                    "SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class, index);
            assertEquals(1, defs.size(), index + " 版本化唯一索引必须存活（V94 DO 块不得误删）");
            assertTrue(defs.get(0).contains("UNIQUE"), index + " 必须是 UNIQUE 索引");
            assertTrue(defs.get(0).contains("version_no"), index + " 必须含 version_no 列");
        }
    }

    /** 安全解析 Mapper XML：禁用 DTD 加载/外部实体（EntityResolver 返回空），不触网、防 XXE。 */
    private Document parse(Resource resource) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setValidating(false);
        factory.setNamespaceAware(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        try (InputStream in = resource.getInputStream()) {
            return builder.parse(in);
        }
    }
}
