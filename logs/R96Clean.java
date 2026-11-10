import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/** R96 清理：删除测试告警（args: ids 逗号分隔） */
public class R96Clean {
    public static void main(String[] args) throws Exception {
        String dbUrl = System.getProperty("DB_URL_CLEAN", System.getenv("DB_URL_CLEAN"));
        try (Connection c = DriverManager.getConnection(dbUrl,
                System.getProperty("DB_USER_CLEAN", System.getenv("DB_USER_CLEAN")),
                System.getProperty("DB_PASS_CLEAN", System.getenv("DB_PASS_CLEAN")));
             Statement s = c.createStatement()) {
            for (String id : args[0].split(",")) {
                System.out.println("alert " + id + " deleted: " + s.executeUpdate("DELETE FROM alert_record WHERE id=" + id.trim()));
            }
        }
    }
}
