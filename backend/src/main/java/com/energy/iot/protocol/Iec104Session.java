package com.energy.iot.protocol;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * IEC 60870-5-104 逻辑会话状态（MQTT 承载下的最小会话：每 SN 一条）。
 *
 * <p>IEC104 原生是 TCP 连接级会话（启动/停止数据传输握手 + 收发序号滑动窗口）；
 * 本项目 104 帧经 MQTT 承载（energy/{sn}/telemetry），无连接概念，故以 SN 为键
 * 维护逻辑会话，覆盖验收所需的序号语义：
 * <ul>
 *   <li>接收序号模 32768 校验：重放（同序号或落后超半圈）拒绝，乱序
 *       （跳号）告警但仍解码（MQTT 无重传机制，拒收等于丢数据）；
 *       序号回绕 32767→0 视为正常前进</li>
 *   <li>发送序号 15 bit 循环递增（遥控下行编码用）</li>
 *   <li>STARTDT/STOPDT 激活标志（MQTT 无会话握手，仅记录状态，不阻断解码）</li>
 * </ul>
 *
 * <p><b>多实例限制</b>：EMQX 订阅广播下同 SN 帧可能落到不同实例，序号状态按
 * 实例分裂——MQTT 承载的固有限制（无连接亲和），接受并注释；单实例部署无影响。</p>
 */
public class Iec104Session {

    /** 接收序号校验结果 */
    public enum RecvResult {
        /** 序号 == 上次最大 + 1（模 32768），正常 */
        OK,
        /** 序号重复或落后超半圈（模 32768）：重放帧，拒绝 */
        REPLAY,
        /** 序号超前 > 1（模 32768）：跳号乱序（上游丢帧），告警并接受 */
        OUT_OF_ORDER
    }

    private final String sn;
    private final AtomicInteger sendSeq = new AtomicInteger(0);
    private final AtomicInteger recvMax = new AtomicInteger(-1);
    private volatile boolean active;

    public Iec104Session(String sn) {
        this.sn = sn;
    }

    public String sn() {
        return sn;
    }

    public boolean active() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    /** 发送序号（15 bit 循环，从 0 起；字节0=低8位、字节1=高7位低6位） */
    public int nextSendSeq() {
        return sendSeq.getAndIncrement() & 0x7FFF;
    }

    /**
     * 接收序号校验（15 bit 模 32768）：更新已收最大序号并返回结果。
     *
     * <p>按模距离判定而非简单大小比较，序号从 32767 回绕到 0 时仍视为正常
     * 前进（否则设备连续上报约 11 天后会被永久判为重放而停报）。</p>
     *
     * @param seq 帧内序号（0-32767）
     * @return 校验结果
     */
    public RecvResult checkRecv(int seq) {
        int max = recvMax.get();
        if (max < 0) {
            recvMax.set(seq);
            return RecvResult.OK;
        }
        int delta = (seq - max + 32768) & 0x7FFF;
        if (delta == 0 || delta > 16384) {
            // 同序号重放，或模意义下的"过去"（落后超过半圈）
            return RecvResult.REPLAY;
        }
        recvMax.set(seq);
        return delta == 1 ? RecvResult.OK : RecvResult.OUT_OF_ORDER;
    }
}
