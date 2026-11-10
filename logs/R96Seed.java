import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

/** R96 测试数据：插入两条 active 超长告警（device 200 在线避开超时自动恢复）。args: <cjk255> <ascii255> */
public class R96Seed {
    public static void main(String[] args) throws Exception {
        String dbUrl = System.getProperty("DB_URL_CLEAN", System.getenv("DB_URL_CLEAN"));
        try (Connection c = DriverManager.getConnection(dbUrl,
                System.getProperty("DB_USER_CLEAN", System.getenv("DB_USER_CLEAN")),
                System.getProperty("DB_PASS_CLEAN", System.getenv("DB_PASS_CLEAN")));
             PreparedStatement p = c.prepareStatement(
                "INSERT INTO alert_record (tenant_id, site_id, device_id, level, metric, value, message, status, occur_time) " +
                "VALUES (1, 200, 200, 'important', 'test_metric', 1, ?, 'active', now()) RETURNING id")) {
            for (String msg : args) {
                if (msg.length() > 255) throw new IllegalStateException("msg too long: " + msg.length());
                p.setString(1, msg);
                try (ResultSet rs = p.executeQuery()) {
                    rs.next();
                    System.out.println("ALERT_ID=" + rs.getLong(1) + " LEN=" + msg.length() + " HEAD=" + msg.substring(0, 12));
                }
            }
        }
    }
}
