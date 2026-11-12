import java.sql.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * R60 历史数据回填器：为全部注册设备生成 N 天物理自洽遥测（直写 device_telemetry）。
 *
 * <p>物理模型（与 SimulatorCurveEngine 同款曲线 + 增强）：</p>
 * <ul>
 *   <li>电表：日负荷曲线（夜谷/日峰 14 点达峰，负荷率按站点容量定标）+ 单调 importKwh + 电压</li>
 *   <li>逆变器：6-18 点抛物线出力 × 气象因子（阴雨/多云/晴天按伪随机周波次）+ 温度与出力耦合</li>
 *   <li>PCS：充放循环（夜充谷价 0-6 点、晨晚双放）SOC 20↔90，充放电量逐 15min 增量</li>
 *   <li>充电桩：随机会话（工作日多于周末，15-45min、60-120kW）+ 当日 chargeKwh 累计</li>
 *   <li>季节：12-2 月光伏出力 ×0.75；周末负荷 ×0.82、充电桩会话 ×1.4（商场型）</li>
 * </ul>
 *
 * <p>用法：java HistoryBackfill [days=90] [stepMinutes=15]——入库前清空回填窗口内
 * 既有遥测（除今天：今天已有实时模拟器数据，从今天 00:00 起重写会与实时冲突，
 * 故窗口= [today-days, today)）。</p>
 */
public class HistoryBackfill {

    record Dev(String sn, String category, long siteId, double scale) {}

    static final Map<String, List<String>> METRICS = Map.of(
            "meter", List.of("activePower", "importKwh", "voltage"),
            "inverter", List.of("pvPower", "temperature"),
            "pcs", List.of("soc", "activePower", "temperature", "chargeKwh", "dischargeKwh"),
            "charger", List.of("chargingPower", "chargeKwh"));

    public static void main(String[] args) throws Exception {
        int days = args.length > 0 ? Integer.parseInt(args[0]) : 90;
        int stepMin = args.length > 1 ? Integer.parseInt(args[1]) : 15;
        String pwd = System.getenv("DB_PWD");
        try (Connection c = DriverManager.getConnection("jdbc:postgresql://localhost:5432/energy_ems", "energy", pwd)) {
            c.setAutoCommit(false);
            // 站点容量定标（逆变器按 pv_capacity_kw/台数、电表按 transformer_kva、PCS 按额定）
            Map<Long, double[]> siteCap = new HashMap<>();
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                    "SELECT id, COALESCE(pv_capacity_kw,100), COALESCE(transformer_kva,800), COALESCE(storage_power_kw,125) FROM site WHERE deleted=0")) {
                while (r.next()) siteCap.put(r.getLong(1), new double[]{r.getDouble(2), r.getDouble(3), r.getDouble(4)});
            }
            // 设备清单
            List<Dev> devs = new ArrayList<>();
            Map<Long, Integer> invCount = new HashMap<>();
            List<Dev> pre = new ArrayList<>();
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                    "SELECT d.sn, p.category, d.site_id, 0 FROM device_instance d " +
                    "JOIN product_template p ON p.id = d.product_id WHERE d.deleted = 0 AND d.sn IS NOT NULL " +
                    "ORDER BY d.site_id, p.category, d.sn")) {
                while (r.next()) pre.add(new Dev(r.getString(1), r.getString(2), r.getLong(3), r.getDouble(4)));
            }
            for (Dev d : pre) if (d.category().equals("inverter")) invCount.merge(d.siteId(), 1, Integer::sum);
            Map<Long, Integer> invSeen = new HashMap<>();
            for (Dev d : pre) {
                double[] cap = siteCap.getOrDefault(d.siteId(), new double[]{100, 800, 125});
                double scale = switch (d.category()) {
                    case "inverter" -> cap[0] / invCount.get(d.siteId()) / 100.0;   // 单台额定=站光伏/台数
                    case "meter" -> cap[1] / 800.0;                                  // 电表峰 160kW×定标
                    case "pcs" -> cap[2] / 125.0;                                    // PCS 峰 140kW×定标
                    case "charger" -> 1.0;
                    default -> 1.0;
                };
                if (d.category().equals("inverter")) scale = cap[0] / invCount.get(d.siteId()) / 100.0;
                devs.add(new Dev(d.sn(), d.category(), d.siteId(), scale));
            }
            System.out.println("devices: " + devs.size());

            LocalDate today = LocalDate.now();
            LocalDate start = today.minusDays(days);
            // 清空回填窗口（不含今天——今天的留给实时模拟器）
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM device_telemetry WHERE time >= ? AND time < ?")) {
                ps.setTimestamp(1, Timestamp.valueOf(start.atStartOfDay()));
                ps.setTimestamp(2, Timestamp.valueOf(today.atStartOfDay()));
                int n = ps.executeUpdate();
                System.out.println("cleared rows in window: " + n);
            }
            c.commit();

            String insert = "INSERT INTO device_telemetry (time, device_sn, metric, value, site_id) VALUES (?,?,?,?,?)";
            long ticksPerDay = (24 * 60) / stepMin;
            Random weather = new Random(42);
            // 每日气象：0 晴 1 多云 2 阴雨（连续性：沿用昨日 60% 概率）
            int weatherToday = 1;
            long totalRows = 0;
            long t0 = System.currentTimeMillis();
            // 累计读数跨日状态（importKwh 真累计、chargeKwh 当日累计跨日清零）——
            // 必须挂在日循环外：回退读数会让计费分配器判「同刻读数冲突/读数异常」拒绝出账
            Map<String, Double> cumGlobal = new HashMap<>();
            Random socSeed = new Random(7);
            Map<String, double[]> socState = new HashMap<>(); // sn -> {soc, socDir}
            Map<String, long[]> sessState = new HashMap<>();  // sn -> {sessLeft, idleLeft}
            Map<String, Double> sessKwState = new HashMap<>();
            Map<String, Double> tempState = new HashMap<>();

            for (LocalDate day = start; day.isBefore(today); day = day.plusDays(1)) {
                // 气象马尔可夫：0.55 沿用，0.45 变化
                if (weather.nextDouble() > 0.55) weatherToday = weather.nextInt(3);
                boolean weekend = day.getDayOfWeek().getValue() >= 6;
                double season = pvSeasonFactor(day);
                // 充电桩每日会话偏置
                double chargerBias = weekend ? 1.5 : 1.0;
                // PCS 策略：夜充谷(0-6)、晨放峰(7-11)、午可能充(12-14 光伏)、晚放峰(17-21)
                // 电表周末负荷下调
                double loadFactor = weekend ? 0.82 : 1.0;
                List<long[]> batchKeys = new ArrayList<>();
                for (Dev d : devs) {
                    Map<String, Double> cum = new HashMap<>();
                    if (cumGlobal.containsKey(d.sn() + "|chargeKwh")) {
                        cum.put("chargeKwh", 0.0); // 当日累计跨日清零（口径与模拟器一致）
                    }
                    double[] socArr = socState.computeIfAbsent(d.sn(), k -> new double[]{55 + socSeed.nextDouble() * 25, -1});
                    double soc = socArr[0];
                    int socDir = (int) socArr[1];
                    long[] sess = sessState.computeIfAbsent(d.sn(), k -> new long[]{0, 1});
                    int sessLeft = (int) sess[0], idleLeft = (int) sess[1];
                    double sessKw = sessKwState.getOrDefault(d.sn(), 0.0);
                    double temp = tempState.getOrDefault(d.sn(), 25.0);
                    for (long tick = 0; tick < ticksPerDay; tick++) {
                        LocalDateTime t = day.atStartOfDay().plusMinutes(tick * stepMin);
                        double h = tick * stepMin / 60.0;
                        Map<String, BigDecimal> out = new LinkedHashMap<>();
                        double stepH = stepMin / 60.0;
                        switch (d.category()) {
                            case "meter" -> {
                                double load;
                                if (h < 6 || h >= 22) load = 8 + new Random(d.sn().hashCode() + tick).nextInt(9);
                                else {
                                    double daySine = Math.sin(Math.PI * (h - 6) / 16);
                                    load = (15 + 145 * daySine) * (0.9 + new Random(d.sn().hashCode() + tick).nextDouble() * 0.18);
                                }
                                load *= d.scale() * loadFactor;
                                // 全周期真累计：从全局累计起步（跨日单调）
                                double base = cumGlobal.getOrDefault(d.sn() + "|importKwh", 0.0);
                                cumGlobal.put(d.sn() + "|importKwh", base + load * stepH);
                                out.put("activePower", num(load, 2));
                                out.put("importKwh", num(base + load * stepH, 2));
                                out.put("voltage", num(220 + new Random(tick).nextInt(11) - 5, 1));
                            }
                            case "inverter" -> {
                                double pv = 0;
                                if (h >= 6 && h < 18) {
                                    double x = h - 6;
                                    pv = 100 * (x * (12 - x)) / 36;
                                    pv *= weatherFactor(weatherToday, h);
                                    pv *= season * (0.93 + new Random(d.sn().hashCode() + tick).nextDouble() * 0.14);
                                    pv *= d.scale();
                                }
                                double target = 25 + (pv / Math.max(1, 100 * d.scale())) * 18 + new Random(tick).nextInt(4);
                                temp = temp * 0.85 + target * 0.15;
                                out.put("pvPower", num(pv, 2));
                                out.put("temperature", num(temp, 1));
                            }
                            case "pcs" -> {
                                // TOU 策略曲线：充(+)/放(-)
                                double dirTarget = (h >= 0 && h < 6) ? 1 : (h >= 7 && h < 11) ? -1
                                        : (h >= 12 && h < 14) ? 1 : (h >= 17 && h < 21) ? -1 : 0;
                                if (dirTarget != 0) socDir = (int) dirTarget;
                                double powerKw = dirTarget == 0 ? 0 : (80 + new Random(d.sn().hashCode() + tick).nextDouble() * 60) * d.scale();
                                double batteryKwh = 125 * d.scale() * 2; // 2h 倍率
                                soc += socDir * powerKw * stepH / batteryKwh * 100;
                                if (soc >= 90) { soc = 90; }
                                if (soc <= 20) { soc = 20; }
                                double ttarget = 28 + powerKw / 140 * 15 + new Random(tick).nextInt(5);
                                temp = temp * 0.85 + ttarget * 0.15;
                                double eKwh = powerKw * stepH;
                                out.put("soc", num(soc, 1));
                                out.put("activePower", num(socDir * powerKw, 2));
                                out.put("temperature", num(temp, 1));
                                out.put("chargeKwh", num(socDir > 0 ? eKwh : 0, 3));
                                out.put("dischargeKwh", num(socDir <= 0 && dirTarget != 0 ? eKwh : 0, 3));
                            }
                            case "charger" -> {
                                double kw = 0;
                                if (sessLeft > 0) {
                                    sessLeft--;
                                    kw = sessKw * (0.9 + new Random(d.sn().hashCode() + tick).nextDouble() * 0.2);
                                    if (sessLeft == 0) idleLeft = idleTicks(chargerBias, stepMin);
                                } else if (--idleLeft <= 0) {
                                    sessKw = 60 + new Random(d.sn().hashCode() + tick).nextDouble() * 60;
                                    sessLeft = (int) ((15 + new Random(tick).nextDouble() * 30) * 60 / (stepMin * 60.0 * 1.0) * chargerBias);
                                    kw = sessKw;
                                }
                                cum.merge("chargeKwh", Math.max(0, kw) * stepH, Double::sum);
                                out.put("chargingPower", num(kw, 2));
                                out.put("chargeKwh", num(cum.get("chargeKwh"), 2));
                            }
                            default -> { }
                        }
                        if (out.isEmpty()) continue;
                        batchKeys.clear();
                        try (PreparedStatement ps = c.prepareStatement(insert)) {
                            for (Map.Entry<String, BigDecimal> e : out.entrySet()) {
                                ps.setTimestamp(1, Timestamp.valueOf(t));
                                ps.setString(2, d.sn());
                                ps.setString(3, e.getKey());
                                ps.setBigDecimal(4, e.getValue());
                                ps.setLong(5, d.siteId());
                                ps.addBatch();
                            }
                            ps.executeBatch();
                            totalRows += out.size();
                        }
                    }
                    // 日终保存跨日状态
                    socArr[0] = soc;
                    socArr[1] = socDir;
                    sess[0] = sessLeft;
                    sess[1] = idleLeft;
                    sessKwState.put(d.sn(), sessKw);
                    tempState.put(d.sn(), temp);
                }
                c.commit();
                System.out.printf("day %s done (weather=%d weekend=%b), rows=%d, elapsed=%ds%n",
                        day, weatherToday, weekend, totalRows, (System.currentTimeMillis() - t0) / 1000);
            }
            System.out.println("TOTAL rows=" + totalRows);
        }
    }

    static int idleTicks(double bias, int stepMin) {
        return Math.max(1, (int) ((10 + new Random().nextDouble() * 50) * 60 / (stepMin * 60.0)));
    }

    /** 气象因子：晴 0.95-1.0、多云 0.5-0.85（云过桥波动）、阴雨 0.12-0.35 */
    static double weatherFactor(int w, double hour) {
        Random r = new Random((int) (hour * 7) + w * 131);
        return switch (w) {
            case 0 -> 0.95 + r.nextDouble() * 0.05;
            case 1 -> 0.45 + r.nextDouble() * 0.4;
            default -> 0.1 + r.nextDouble() * 0.25;
        };
    }

    /** 季节因子：冬至 0.72、夏至 1.08（正弦，北半球） */
    static double pvSeasonFactor(LocalDate day) {
        int doy = day.getDayOfYear();
        double phase = 2 * Math.PI * (doy - 172) / 365.0; // 172=夏至
        return 0.90 + 0.18 * Math.cos(phase);
    }

    static BigDecimal num(double v, int scale) {
        return BigDecimal.valueOf(v).setScale(scale, RoundingMode.HALF_UP).max(BigDecimal.ZERO);
    }
}
