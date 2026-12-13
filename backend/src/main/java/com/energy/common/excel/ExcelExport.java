package com.energy.common.excel;

import com.alibaba.excel.EasyExcel;
import com.energy.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Excel 导出辅助：统一的响应头设置与写出失败兜底。
 *
 * <p>约定：调用方<b>先取数再调用本类</b>——站点越权（403）等业务异常必须在输出流打开前
 * 抛出，否则前端只会拿到 HTTP 500 空响应体，丢掉「无权限」语义（与月账单导出的既有教训同源）。</p>
 */
public final class ExcelExport {

    private static final Logger log = LoggerFactory.getLogger(ExcelExport.class);

    private ExcelExport() {
    }

    /**
     * 写出带表头的 xlsx（通用表头 + 数据行）。
     *
     * @param response 响应
     * @param fileName 文件名（不含扩展名，内部做 RFC 5987 编码）
     * @param sheet   工作表名
     * @param head    表头（每列一个元素）
     * @param body    数据行（每行元素与表头一一对应）
     */
    public static void write(HttpServletResponse response, String fileName, String sheet,
                              List<List<String>> head, List<List<Object>> body) {
        try {
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setCharacterEncoding("utf-8");
            response.setHeader("Content-Disposition",
                    "attachment;filename*=utf-8''" + encode(fileName) + ".xlsx");
            EasyExcel.write(response.getOutputStream())
                    .head(head)
                    .sheet(sheet)
                    .doWrite(body);
        } catch (IOException e) {
            // 只兜「写出失败」这一种；异常详情进日志，不回显给客户端（避免内部信息外泄）
            log.warn("导出写出失败: file={}", fileName, e);
            throw new BusinessException(500, "导出失败，请稍后重试");
        }
    }

    /** RFC 5987 文件名编码：空格用 %20（不是 +） */
    private static String encode(String name) {
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
